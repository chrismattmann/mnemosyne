/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.oodt.cas.workflow.engine.runner;

import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import junit.framework.TestCase;

import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.resource.structs.JobStatus;
import org.apache.oodt.cas.workflow.engine.QuerierAndRunnerUtils;
import org.apache.oodt.cas.workflow.engine.processor.TaskProcessor;
import org.apache.oodt.cas.workflow.instrepo.LuceneWorkflowInstanceRepository;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;
import org.apache.oodt.cas.workflow.structs.WorkflowTaskConfiguration;
import org.apache.oodt.cas.workflow.structs.WorkflowTaskInstance;
import org.apache.oodt.cas.workflow.structs.exceptions.WorkflowTaskInstanceException;

/**
 * Whichever runner the queue-based engine uses, an instance says when its task
 * started and ended. Read back from a repository, which hands out copies, so
 * what is checked is what was saved.
 */
public class TestTaskTimes extends TestCase {

  private static final String NODE_START = "2026-12-16T01:02:03.000Z";

  private static final String NODE_END = "2026-12-16T01:05:06.000Z";

  private static volatile CountDownLatch started;

  private static volatile CountDownLatch finish;

  private static volatile boolean fail;

  private LuceneWorkflowInstanceRepository repo;

  private EngineRunner runner;

  private MockResourceManagerClient client;

  private TaskProcessor processor;

  private WorkflowInstance instance;

  /** Runs until it is told to finish. */
  public static class HeldTask implements WorkflowTaskInstance {
    @Override
    public void run(Metadata metadata, WorkflowTaskConfiguration config)
        throws WorkflowTaskInstanceException {
      started.countDown();
      try {
        finish.await(30, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        throw new WorkflowTaskInstanceException(e.getMessage());
      }
      if (fail) {
        throw new WorkflowTaskInstanceException("failed on purpose");
      }
    }
  }

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    started = new CountDownLatch(1);
    finish = new CountDownLatch(1);
    fail = false;
    this.repo = new LuceneWorkflowInstanceRepository(Files
        .createTempDirectory("winst-times").toFile().getAbsolutePath(), 20);

    this.processor = (TaskProcessor) new QuerierAndRunnerUtils().getProcessor(
        1.0, "Loaded", "initial");
    this.instance = this.processor.getWorkflowInstance();
    WorkflowTask task = this.instance.getParentChildWorkflow().getTasks()
        .get(0);
    task.setTaskInstanceClassName(HeldTask.class.getName());
    if (this.instance.getParentChildWorkflow().getGraph() != null) {
      this.instance.getParentChildWorkflow().getGraph().setTask(task);
    }
    this.instance.getParentChildWorkflow().setId("urn:test:Timed");
    this.instance.getParentChildWorkflow().setName("Timed");
    this.instance.setCurrentTaskId(task.getTaskId());
    this.instance.setId(null);
    this.repo.addWorkflowInstance(this.instance);
  }

  @Override
  protected void tearDown() throws Exception {
    finish.countDown();
    if (this.runner != null) {
      this.runner.shutdown();
    }
    this.repo.release();
    super.tearDown();
  }

  public void testALocalTaskIsTimedWhileItRunsAndAfter() throws Exception {
    runLocally();
    WorkflowInstance running = stored();
    assertNotNull("a running task has started",
        start(running));
    assertNull("and has not ended", end(running));

    finish.countDown();
    awaitState("ExecutionComplete");
    assertEquals(start(running), start(stored()));
    assertNotNull(end(stored()));
  }

  public void testALocalTaskThatFailsHasEndedToo() throws Exception {
    fail = true;
    runLocally();
    finish.countDown();
    awaitState("Failure");
    assertNotNull(start(stored()));
    assertNotNull(end(stored()));
  }

  /** The node's times are the true ones, and were being written over. */
  public void testTheTimesANodeRecordedAreKept() throws Exception {
    submit();
    client.setJobStatus("job-1", JobStatus.EXECUTED);
    awaitState("Executing");
    assertNotNull("running on a node, so it has started", start(stored()));

    nodeWrites(NODE_START, NODE_END);
    finishJob(JobStatus.SUCCESS);
    awaitState("ExecutionComplete");
    assertEquals(iso(NODE_START), start(stored()));
    assertEquals(iso(NODE_END), end(stored()));
  }

  /** A node records the end of a task only if the task worked. */
  public void testATaskThatFailedOnANodeHasEndedToo() throws Exception {
    submit();
    nodeWrites(NODE_START, "");
    finishJob(JobStatus.FAILURE);
    awaitState("Failure");
    assertEquals(iso(NODE_START), start(stored()));
    assertNotNull(end(stored()));
  }

  public void testATaskThatNeverStartedHasNoTimes() throws Exception {
    startRemoteRunner(null);
    runner.execute(processor);
    awaitState("Failure");
    assertNull(start(stored()));
    assertNull(end(stored()));
  }

  public void testAnotherAttemptDoesNotKeepTheLastOnesTimes()
      throws Exception {
    instance.setCurrentTaskStartDateTimeIsoStr(NODE_START);
    instance.setCurrentTaskEndDateTimeIsoStr(NODE_END);
    repo.updateWorkflowInstance(instance);
    submit();
    assertNull(start(stored()));
    assertNull(end(stored()));
  }

  private void runLocally() throws Exception {
    runner = new AsynchronousLocalEngineRunner();
    runner.setInstanceRepository(repo);
    runner.execute(processor);
    assertTrue(started.await(30, TimeUnit.SECONDS));
  }

  private void submit() throws Exception {
    startRemoteRunner("job-1");
    runner.execute(processor);
    assertEquals(1, ((ResourceRunner) runner).getOutstandingJobCount());
  }

  private void startRemoteRunner(String jobId) {
    client = new MockResourceManagerClient();
    client.setQueueCapacity(10);
    client.setNextJobId(jobId);
    runner = new ResourceRunner(client, repo, 1);
  }

  /** As TaskJob does it: through the manager, so to the stored copy. */
  private void nodeWrites(String start, String end) throws Exception {
    WorkflowInstance copy = stored();
    copy.setCurrentTaskStartDateTimeIsoStr(start);
    copy.setCurrentTaskEndDateTimeIsoStr(end);
    repo.updateWorkflowInstance(copy);
  }

  private void finishJob(String status) {
    client.setJobStatus("job-1", status);
    client.setJobComplete("job-1", true);
  }

  private void awaitState(String name) throws Exception {
    long deadline = System.currentTimeMillis() + 30000;
    String last = null;
    while (System.currentTimeMillis() < deadline) {
      // The index takes an instance out and puts it back to update it, so a
      // read in between finds nothing.
      WorkflowInstance current = stored();
      if (current != null) {
        last = current.getState().getName();
        if (name.equals(last)) {
          return;
        }
      }
      Thread.sleep(50);
    }
    fail("expected " + name + " but it is " + last);
  }

  private WorkflowInstance stored() throws Exception {
    return repo.getWorkflowInstanceById(instance.getId());
  }

  private static String start(WorkflowInstance inst) {
    return inst.getCurrentTaskStartDateTimeIsoStr();
  }

  private static String end(WorkflowInstance inst) {
    return inst.getCurrentTaskEndDateTimeIsoStr();
  }

  /** Times are written in this machine's zone. */
  private static String iso(String time) {
    WorkflowInstance inst = new WorkflowInstance();
    inst.setStartDateTimeIsoStr(time);
    return inst.getStartDateTimeIsoStr();
  }
}
