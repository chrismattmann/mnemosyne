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

package org.apache.oodt.cas.workflow.instrepo;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import junit.framework.TestCase;

import org.apache.commons.io.FileUtils;
import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.structs.Workflow;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;
import org.apache.oodt.cas.workflow.structs.WorkflowTaskConfiguration;

/**
 * An instance that is being updated is still there.
 *
 * <p>
 * The Lucene repository updated an instance by deleting its document in one
 * commit and adding the new one in another. A reader that opened the index in
 * between was told the instance did not exist, and lists left it out.
 * </p>
 */
public class TestLuceneUpdateKeepsInstanceVisible extends TestCase {

  private static final int UPDATES = 50;

  private File dir;

  private LuceneWorkflowInstanceRepository repo;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    this.dir = Files.createTempDirectory("winst-lucene-update").toFile();
    this.repo = new LuceneWorkflowInstanceRepository(dir.getAbsolutePath(), 20);
  }

  @Override
  protected void tearDown() throws Exception {
    this.repo.release();
    FileUtils.deleteQuietly(this.dir);
    super.tearDown();
  }

  public void testAReaderNeverMissesAnInstanceBeingUpdated() throws Exception {
    WorkflowInstance inst = instance();
    repo.addWorkflowInstance(inst);
    String id = inst.getId();

    AtomicBoolean done = new AtomicBoolean(false);
    AtomicReference<Throwable> writerFailure = new AtomicReference<Throwable>();
    Thread writer = new Thread(() -> {
      try {
        for (int i = 0; i < UPDATES; i++) {
          inst.setTimesBlocked(i);
          repo.updateWorkflowInstance(inst);
        }
      } catch (Throwable t) {
        writerFailure.set(t);
      } finally {
        done.set(true);
      }
    }, "instance-updater");

    int reads = 0;
    int missingById = 0;
    int missingFromList = 0;
    writer.start();
    try {
      while (!done.get()) {
        reads++;
        if (repo.getWorkflowInstanceById(id) == null) {
          missingById++;
        }
        if (repo.getWorkflowInstances().size() != 1) {
          missingFromList++;
        }
      }
    } finally {
      writer.join();
    }

    if (writerFailure.get() != null) {
      throw new AssertionError("an update failed", writerFailure.get());
    }
    assertTrue("nothing was read while the updates ran", reads > 0);
    assertEquals("lookups by id that found nothing, of " + reads, 0,
        missingById);
    assertEquals("lists without exactly the one instance, of " + reads, 0,
        missingFromList);
    assertEquals("the last update is what is stored", UPDATES - 1,
        repo.getWorkflowInstanceById(id).getTimesBlocked());
  }

  public void testUpdatingAnUnknownInstanceIsIgnored() throws Exception {
    WorkflowInstance known = instance();
    repo.addWorkflowInstance(known);

    WorkflowInstance unknown = instance();
    unknown.setId("no-such-instance");
    repo.updateWorkflowInstance(unknown);

    assertNull(repo.getWorkflowInstanceById("no-such-instance"));
    List<?> all = repo.getWorkflowInstances();
    assertEquals(1, all.size());
    assertEquals(known.getId(), ((WorkflowInstance) all.get(0)).getId());
  }

  private WorkflowInstance instance() {
    WorkflowTask task = new WorkflowTask();
    task.setTaskId("urn:oodt:t");
    task.setTaskName("test task");
    task.setTaskInstanceClassName("org.apache.oodt.cas.workflow.tasks.NoOpTask");
    task.setTaskConfig(new WorkflowTaskConfiguration());
    Workflow workflow = new Workflow();
    workflow.setId("urn:oodt:w");
    workflow.setName("test workflow");
    workflow.getTasks().add(task);
    WorkflowInstance inst = new WorkflowInstance();
    inst.setWorkflow(workflow);
    inst.setCurrentTaskId("urn:oodt:t");
    inst.setStatus("Queued");
    inst.setSharedContext(new Metadata());
    return inst;
  }
}
