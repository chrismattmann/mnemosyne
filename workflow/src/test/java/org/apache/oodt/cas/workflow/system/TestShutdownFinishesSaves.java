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

package org.apache.oodt.cas.workflow.system;

import java.io.File;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import junit.framework.TestCase;

import org.apache.oodt.cas.workflow.engine.GateCondition;
import org.apache.oodt.cas.workflow.engine.RecordingTask;
import org.apache.oodt.cas.workflow.engine.SleepingTask;
import org.apache.oodt.cas.workflow.instrepo.MemoryWorkflowInstanceRepository;
import org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository;
import org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepositoryFactory;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.exceptions.InstanceRepositoryException;

/**
 * Shutting the manager down lets what is being saved be saved, and only then
 * closes the instance repository.
 */
public class TestShutdownFinishesSaves extends TestCase {

  private static final String WORKFLOW = "urn:oodt:e2e:GuardedWorkflow";

  private Properties before;

  private AvroRpcWorkflowManager manager;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    this.before = (Properties) System.getProperties().clone();
    RecordingTask.reset();
    SleepingTask.reset();
    GateCondition.reset();
    GateCondition.open(false);
    SlowRepository.reset();
    System.setProperty("workflow.engine.factory", "org.apache.oodt.cas.workflow"
        + ".engine.PrioritizedQueueBasedWorkflowEngineFactory");
    System.setProperty("workflow.wengine.runner.factory",
        "org.apache.oodt.cas.workflow.engine.runner"
            + ".AsynchronousLocalEngineRunnerFactory");
    System.setProperty("workflow.repo.factory", "org.apache.oodt.cas.workflow"
        + ".repository.PackagedWorkflowRepositoryFactory");
    System.setProperty(
        "org.apache.oodt.cas.workflow.wengine.packagedRepo.dir.path",
        new File("./src/test/resources/wengine-e2e").getCanonicalPath());
    System.setProperty("org.apache.oodt.cas.workflow.wengine.prioritizer",
        "org.apache.oodt.cas.workflow.structs.HighestPrioritySorter");
    System.setProperty(
        "org.apache.oodt.cas.workflow.wengine.taskquerier.waitSeconds", "1");
    System.setProperty("org.apache.oodt.cas.workflow.lifecycle.filePath",
        new File("./src/main/resources/examples/wengine/wengine-lifecycle.xml")
            .getCanonicalPath());
    System.setProperty("workflow.engine.instanceRep.factory",
        SlowRepositoryFactory.class.getName());
  }

  @Override
  protected void tearDown() throws Exception {
    if (this.manager != null) {
      this.manager.shutdown();
    }
    System.setProperties(this.before);
    GateCondition.reset();
    RecordingTask.reset();
    SleepingTask.reset();
    super.tearDown();
  }

  public void testWhatTheEngineIsSaving() throws Exception {
    startAWorkflow(WORKFLOW);
    shutDownDuring("WaitingOnResources");
  }

  /** Or a task that has been done would be done again. */
  public void testThatATaskHasFinished() throws Exception {
    GateCondition.open(true);
    startAWorkflow(WORKFLOW);
    shutDownDuring("ExecutionComplete");
  }

  private void shutDownDuring(String status) throws Exception {
    long deadline = System.currentTimeMillis() + 60000;
    String id = null;
    while (id == null && System.currentTimeMillis() < deadline) {
      Thread.sleep(5);
      for (Map.Entry<String, String> save : SlowRepository.SAVING.entrySet()) {
        if (status.equals(save.getValue())) {
          id = save.getKey();
        }
      }
    }
    assertNotNull("nothing was saved as " + status, id);

    this.manager.shutdown();
    this.manager = null;
    // For anything still going to say so.
    Thread.sleep(1500);

    assertEquals("cut off", Collections.emptyList(), SlowRepository.CUT_OFF);
    assertEquals("after the repository was closed", Collections.emptyList(),
        SlowRepository.LATE);
    assertTrue(SlowRepository.SAVED.contains(id + " " + status));
  }

  /** It may return as if it had finished, and has to be run again. */
  public void testATaskThatIsCutShortHasNotFinished() throws Exception {
    System.setProperty(
        "org.apache.oodt.cas.workflow.wengine.packagedRepo.dir.path",
        new File("./src/test/resources/wengine-stop").getCanonicalPath());
    startAWorkflow("urn:oodt:stop:LongRunning");
    assertTrue(SleepingTask.started.await(60, TimeUnit.SECONDS));

    this.manager.shutdown();
    this.manager = null;

    assertTrue(SleepingTask.interrupted.get());
    assertEquals(Collections.emptyList(), SlowRepository.CUT_OFF);
    assertEquals(Collections.emptyList(), SlowRepository.LATE);
    for (String saved : SlowRepository.SAVED) {
      assertFalse(saved, saved.endsWith(" ExecutionComplete")
          || saved.endsWith(" Success") || saved.endsWith(" Failure"));
    }
  }

  private void startAWorkflow(String workflowId) throws Exception {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    this.manager = new AvroRpcWorkflowManager(port);
    assertTrue(this.manager.handleEvent(workflowId,
        new HashMap<String, Object>()));
  }

  /** Named in a property, so it has to be public. */
  public static class SlowRepositoryFactory implements
      WorkflowInstanceRepositoryFactory {
    @Override
    public WorkflowInstanceRepository createInstanceRepository() {
      return new SlowRepository();
    }
  }

  /** Takes a while to save, and says what became of each one. */
  private static class SlowRepository extends
      MemoryWorkflowInstanceRepository {

    static final Map<String, String> SAVING =
        new ConcurrentHashMap<String, String>();
    static final List<String> SAVED = synchronizedList();
    static final List<String> CUT_OFF = synchronizedList();
    static final List<String> LATE = synchronizedList();

    private volatile boolean closed;

    SlowRepository() {
      super(20);
    }

    static void reset() {
      SAVING.clear();
      SAVED.clear();
      CUT_OFF.clear();
      LATE.clear();
    }

    private static List<String> synchronizedList() {
      return Collections.synchronizedList(new ArrayList<String>());
    }

    @Override
    public void updateWorkflowInstance(WorkflowInstance inst)
        throws InstanceRepositoryException {
      String save = inst.getId() + " " + inst.getStatus();
      if (this.closed) {
        LATE.add(save);
      }
      SAVING.put(inst.getId(), inst.getStatus());
      try {
        Thread.sleep(300);
        super.updateWorkflowInstance(inst);
        (this.closed ? LATE : SAVED).add(save);
      } catch (InterruptedException e) {
        CUT_OFF.add(save);
        throw new InstanceRepositoryException("interrupted: " + save);
      } finally {
        SAVING.remove(inst.getId());
      }
    }

    @Override
    public void release() {
      this.closed = true;
      super.release();
    }
  }
}
