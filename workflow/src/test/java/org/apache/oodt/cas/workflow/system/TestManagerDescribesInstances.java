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
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import junit.framework.TestCase;

import org.apache.oodt.cas.workflow.engine.GateCondition;
import org.apache.oodt.cas.workflow.engine.RecordingTask;
import org.apache.oodt.cas.workflow.struct.avrotypes.AvroWorkflow;
import org.apache.oodt.cas.workflow.struct.avrotypes.AvroWorkflowInstance;
import org.apache.oodt.cas.workflow.struct.avrotypes.AvroWorkflowTask;
import org.apache.oodt.cas.workflow.structs.ConditionTaskInstance;

/**
 * What the manager says about an instance does not depend on which instance
 * repository it was configured with, nor on which call was used to ask.
 */
public class TestManagerDescribesInstances extends TestCase {

  private static final String REPO = "org.apache.oodt.cas.workflow.instrepo.";

  private static final String JDBC =
      "org.apache.oodt.cas.workflow.instanceRep.datasource.jdbc.";

  private static final String GATED = "urn:oodt:e2e:GuardedTaskWorkflow";

  private static final String TASK_FLOW =
      "task-workflow|" + GATED + "|urn:oodt:e2e:GuardedTask";

  private Properties before;

  private AvroRpcWorkflowManager manager;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    this.before = (Properties) System.getProperties().clone();
    RecordingTask.reset();
    GateCondition.reset();
    // Closed, so the workflow is still there to be asked about and stopped.
    GateCondition.open(false);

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
    System.setProperty("org.apache.oodt.cas.workflow.instanceRep.pageSize",
        "20");
  }

  @Override
  protected void tearDown() throws Exception {
    if (this.manager != null) {
      this.manager.shutdown();
    }
    System.setProperties(this.before);
    GateCondition.reset();
    RecordingTask.reset();
    super.tearDown();
  }

  public void testWithTheDataSourceRepository() throws Exception {
    String url = "jdbc:hsqldb:file:" + new File(Files.createTempDirectory(
        "winstdb-manager").toFile(), "winst").getAbsolutePath();
    createTables(url);
    System.setProperty("workflow.engine.instanceRep.factory", REPO
        + "DataSourceWorkflowInstanceRepositoryFactory");
    System.setProperty(JDBC + "url", url);
    System.setProperty(JDBC + "user", "sa");
    System.setProperty(JDBC + "pass", "");
    System.setProperty(JDBC + "driver", "org.hsqldb.jdbcDriver");
    checkWhatTheManagerSays();
  }

  public void testWithTheLuceneRepository() throws Exception {
    System.setProperty("workflow.engine.instanceRep.factory", REPO
        + "LuceneWorkflowInstanceRepositoryFactory");
    System.setProperty(
        "org.apache.oodt.cas.workflow.instanceRep.lucene.idxPath", Files
            .createTempDirectory("winst-manager").toFile().getAbsolutePath());
    checkWhatTheManagerSays();
  }

  /**
   * An instance of a condition names the task that stands in for it, which is
   * in no file. It can be looked up by the manager that ran it or a later one.
   */
  public void testTheTaskThatStandsInForACondition() throws Exception {
    System.setProperty("workflow.engine.instanceRep.factory", REPO
        + "MemoryWorkflowInstanceRepositoryFactory");
    startManager();

    assertStandsIn("urn:oodt:e2e:Gate-task", "Gate Task");
    // A workflow defines a task by this name, so the stand-in has another.
    assertEquals(RecordingTask.class.getName(), this.manager.getTaskById(
        "urn:oodt:e2e:Clash-task").getTaskInstanceClassName());
    assertStandsIn("oodt-condition:urn:oodt:e2e:Clash-task", "Clash Task");

    assertNoTask("urn:oodt:e2e:NoSuchCondition-task");
    assertNoTask("urn:oodt:e2e:Gate");
    // Not what the stand-in for this one is called.
    assertNoTask("oodt-condition:urn:oodt:e2e:Gate-task");
  }

  private void assertStandsIn(String taskId, String name) throws Exception {
    AvroWorkflowTask task = this.manager.getTaskById(taskId);
    assertEquals(taskId, task.getTaskId());
    assertEquals(name, task.getTaskName());
    assertEquals(ConditionTaskInstance.class.getName(), task
        .getTaskInstanceClassName());
  }

  private void assertNoTask(String taskId) {
    try {
      this.manager.getTaskById(taskId);
    } catch (Exception expected) {
      return;
    }
    fail("there is no task " + taskId);
  }

  private void checkWhatTheManagerSays() throws Exception {
    startManager();
    assertTrue(this.manager.handleEvent(GATED, new HashMap<String, Object>()));
    AvroWorkflowInstance flow = await(GATED);
    AvroWorkflowInstance task = await(TASK_FLOW);

    assertDescribed(flow.getId(), GATED, "Guarded Task");
    // One the engine made, which is in no workflow file.
    assertDescribed(task.getId(), TASK_FLOW, "Task Workflow-Guarded Task");

    assertTrue("a pause that worked was reported as one that did not",
        this.manager.pauseWorkflowInstance(flow.getId()));
    assertTrue(this.manager.resumeWorkflowInstance(flow.getId()));
    assertTrue("a stop that worked was reported as one that did not",
        this.manager.stopWorkflowInstance(flow.getId()));

    // After a restart nothing of the run is in memory any more.
    this.manager.shutdown();
    startManager();
    assertDescribed(flow.getId(), GATED, "Guarded Task");
    assertDescribed(task.getId(), TASK_FLOW, "Task Workflow-Guarded Task");
    AvroWorkflow found = this.manager.getWorkflowById(TASK_FLOW);
    assertEquals("Task Workflow-Guarded Task", found.getName());
  }

  /** Asked for alone, in a list and on a page, the answer is the same. */
  private void assertDescribed(String id, String workflowId, String name)
      throws Exception {
    Map<String, AvroWorkflowInstance> answers =
        new HashMap<String, AvroWorkflowInstance>();
    answers.put("by id", this.manager.getWorkflowInstanceById(id));
    answers.put("in the list", find(this.manager.getWorkflowInstances(), id));
    answers.put("on the first page", find(this.manager.getFirstPage()
        .getPageWorkflows(), id));
    answers.put("by status", findByItsStatus(id));
    for (Map.Entry<String, AvroWorkflowInstance> each : answers.entrySet()) {
      assertNotNull(each.getKey(), each.getValue());
      AvroWorkflow workflow = each.getValue().getWorkflow();
      assertEquals(each.getKey(), workflowId, workflow.getId());
      assertEquals(each.getKey(), name, workflow.getName());
      assertEquals(each.getKey(), 1, workflow.getTasks().size());
      assertEquals(each.getKey(), "urn:oodt:e2e:GuardedTask", workflow
          .getTasks().get(0).getTaskId());
    }
  }

  private AvroWorkflowInstance await(String workflowId) throws Exception {
    long deadline = System.currentTimeMillis() + 30000;
    while (System.currentTimeMillis() < deadline) {
      for (AvroWorkflowInstance inst : this.manager.getWorkflowInstances()) {
        if (workflowId.equals(inst.getWorkflow().getId())) {
          return inst;
        }
      }
      Thread.sleep(200);
    }
    fail("no instance of " + workflowId + " appeared");
    return null;
  }

  /**
   * The engine is running, so the instance can leave the status it was in
   * before the search for that status is made. It is missing from the answer
   * only if it still had the status afterwards.
   */
  private AvroWorkflowInstance findByItsStatus(String id) throws Exception {
    long deadline = System.currentTimeMillis() + 30000;
    while (true) {
      String status = this.manager.getWorkflowInstanceById(id).getStatus();
      AvroWorkflowInstance found = find(this.manager
          .getWorkflowInstancesByStatus(status), id);
      if (found != null || System.currentTimeMillis() > deadline
          || status.equals(this.manager.getWorkflowInstanceById(id)
              .getStatus())) {
        return found;
      }
    }
  }

  private static AvroWorkflowInstance find(List<AvroWorkflowInstance> in,
      String id) {
    for (AvroWorkflowInstance inst : in) {
      if (id.equals(inst.getId())) {
        return inst;
      }
    }
    return null;
  }

  private void startManager() throws Exception {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    this.manager = new AvroRpcWorkflowManager(port);
  }

  private static void createTables(String url) throws Exception {
    Class.forName("org.hsqldb.jdbcDriver");
    try (Connection conn = DriverManager.getConnection(url, "sa", "");
        Statement statement = conn.createStatement()) {
      statement.execute("CREATE TABLE workflow_instances ("
          + "workflow_instance_id INTEGER GENERATED BY DEFAULT AS IDENTITY"
          + " (START WITH 1) PRIMARY KEY,"
          + "workflow_instance_status varchar(255), workflow_id varchar(255),"
          + "current_task_id varchar(255), start_date_time varchar(255),"
          + "end_date_time varchar(255),"
          + "current_task_start_date_time varchar(255),"
          + "current_task_end_date_time varchar(255), priority float,"
          + "times_blocked int DEFAULT 0,"
          + "waiting_on varchar(255) DEFAULT NULL)");
      statement.execute("CREATE TABLE workflow_instance_metadata ("
          + "workflow_instance_id varchar(255), workflow_met_key varchar(255),"
          + "workflow_met_val varchar(1024))");
      statement.execute("SHUTDOWN");
    }
  }
}
