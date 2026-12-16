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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;

import junit.framework.TestCase;

import org.apache.oodt.cas.workflow.engine.GateCondition;
import org.apache.oodt.cas.workflow.engine.RecordingTask;
import org.apache.oodt.cas.workflow.struct.avrotypes.AvroWorkflow;
import org.apache.oodt.cas.workflow.struct.avrotypes.AvroWorkflowInstance;
import org.apache.oodt.cas.workflow.struct.avrotypes.AvroWorkflowTask;

/**
 * A dynamic workflow is defined only in the memory of the manager that was
 * asked to run it, and the DataSource repository keeps no more of it than its
 * id. A run of one has to be described, and finished, by the next manager all
 * the same.
 */
public class TestDynamicWorkflowSurvivesRestart extends TestCase {

  private static final String JDBC =
      "org.apache.oodt.cas.workflow.instanceRep.datasource.jdbc.";

  private static final String FIRST = "urn:oodt:e2e:First";

  private static final String SECOND = "urn:oodt:e2e:Second";

  private static final String GUARDED = "urn:oodt:e2e:GuardedTask";

  private Properties before;

  private String url;

  private AvroRpcWorkflowManager manager;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    this.before = (Properties) System.getProperties().clone();
    RecordingTask.reset();
    GateCondition.reset();
    // Closed, so a run that reaches it is still unfinished at the restart.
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
    System.setProperty("workflow.engine.instanceRep.factory",
        "org.apache.oodt.cas.workflow.instrepo"
            + ".DataSourceWorkflowInstanceRepositoryFactory");
    this.url = "jdbc:hsqldb:file:" + new File(Files.createTempDirectory(
        "winstdb-dynamic").toFile(), "winst").getAbsolutePath();
    createTables();
    System.setProperty(JDBC + "url", this.url);
    System.setProperty(JDBC + "user", "sa");
    System.setProperty(JDBC + "pass", "");
    System.setProperty(JDBC + "driver", "org.hsqldb.jdbcDriver");
    startManager();
  }

  @Override
  protected void tearDown() throws Exception {
    stopManager();
    System.setProperties(this.before);
    GateCondition.reset();
    RecordingTask.reset();
    super.tearDown();
  }

  public void testAFinishedRunKeepsItsNameAndTasks() throws Exception {
    String id = run(FIRST, SECOND);
    awaitStatus(id, "Success");
    String workflowId = get(id).getWorkflow().getId();

    restart();

    assertDescribed(get(id).getWorkflow(), workflowId, FIRST, SECOND);
    assertDescribed(find(this.manager.getWorkflowInstances(), id)
        .getWorkflow(), workflowId, FIRST, SECOND);
    assertDescribed(this.manager.getWorkflowById(workflowId), workflowId,
        FIRST, SECOND);
  }

  public void testATaskListedTwiceIsKeptTwice() throws Exception {
    String id = run(FIRST, SECOND, FIRST);
    awaitStatus(id, "Success");
    String workflowId = get(id).getWorkflow().getId();

    restart();

    assertDescribed(get(id).getWorkflow(), workflowId, FIRST, SECOND, FIRST);
  }

  /** What finished stays finished, and the rest runs once and in order. */
  public void testAnInterruptedRunFinishesWithoutRepeatingItself()
      throws Exception {
    String id = run(FIRST, GUARDED, SECOND);
    awaitFirstToFinish();
    String workflowId = get(id).getWorkflow().getId();
    List<String> instances = instancesOf(workflowId);
    assertEquals(5, instances.size());
    String ended = child(FIRST).getEndDateTimeIsoStr();

    restart();
    assertDescribed(get(id).getWorkflow(), workflowId, FIRST, GUARDED, SECOND);
    // Again, in case one restart spoils what the next one goes by.
    restart();
    GateCondition.open(true);
    awaitStatus(id, "Success");
    letTheEngineLook();

    assertEquals(Arrays.asList("first", "guarded-task", "second"),
        RecordingTask.recorded());
    assertEquals("it should have gone on with the instances it had",
        instances, instancesOf(workflowId));
    assertEquals(ended, child(FIRST).getEndDateTimeIsoStr());
    assertTrue("what the first task wrote should reach the last",
        RecordingTask.keysSeenBy("second").contains("ranBy-first"));
  }

  /**
   * Interrupted while its tasks were being written down, a run may list too
   * few, and finishing it would report a success it did not have.
   */
  public void testARunWhoseTasksMayBeMissingIsNotFinished() throws Exception {
    String id = run(FIRST, GUARDED);
    awaitFirstToFinish();
    stopManager();
    update("UPDATE workflow_instances SET workflow_instance_status = 'Loaded'"
        + " WHERE workflow_instance_id = " + id);
    update("DELETE FROM workflow_instances WHERE workflow_id LIKE '%" + GUARDED
        + "'");

    startManager();
    letTheEngineLook();
    // Nor by the manager after that, which finds what this one left.
    restart();
    letTheEngineLook();

    assertEquals("Failure", get(id).getStatus());
    assertTrue(get(id).getWorkflow().getName().startsWith(
        "Dynamic Workflow-"));
  }

  /** Nothing is made up for a workflow that was taken out of the files. */
  public void testOnlyADynamicWorkflowIsRebuilt() throws Exception {
    String id = run(FIRST);
    awaitStatus(id, "Success");
    String workflowId = get(id).getWorkflow().getId();
    stopManager();
    update("UPDATE workflow_instances SET workflow_id = 'urn:gone'"
        + " WHERE workflow_id = '" + workflowId + "'");
    update("UPDATE workflow_instances SET workflow_id = 'task-workflow|urn:gone"
        + "|" + FIRST + "' WHERE workflow_id = 'task-workflow|" + workflowId
        + "|" + FIRST + "'");

    startManager();

    assertEquals("urn:gone", get(id).getWorkflow().getId());
    assertNull(get(id).getWorkflow().getName());
  }

  private String run(String... taskIds) throws Exception {
    return this.manager.executeDynamicWorkflow(Arrays.asList(taskIds),
        new HashMap<String, Object>());
  }

  private void restart() throws Exception {
    stopManager();
    startManager();
    letTheEngineLook();
  }

  /** Long enough for a few of the querier's passes. */
  private static void letTheEngineLook() throws Exception {
    Thread.sleep(3000);
  }

  private static void assertDescribed(AvroWorkflow workflow, String workflowId,
      String... taskIds) {
    assertEquals(workflowId, workflow.getId());
    assertEquals("Dynamic Workflow-" + workflowId, workflow.getName());
    List<String> found = new ArrayList<String>();
    for (AvroWorkflowTask task : workflow.getTasks()) {
      found.add(task.getTaskId());
    }
    assertEquals(Arrays.asList(taskIds), found);
  }

  private AvroWorkflowInstance get(String id) throws Exception {
    return this.manager.getWorkflowInstanceById(id);
  }

  /** The run, and those of its tasks and of the conditions they wait for. */
  private List<String> instancesOf(String workflowId) throws Exception {
    List<String> found = new ArrayList<String>();
    for (AvroWorkflowInstance inst : this.manager.getWorkflowInstances()) {
      if (inst.getWorkflow().getId().contains(workflowId)) {
        found.add(inst.getId() + " " + inst.getWorkflow().getId());
      }
    }
    return found;
  }

  private AvroWorkflowInstance child(String taskId) throws Exception {
    for (AvroWorkflowInstance inst : this.manager.getWorkflowInstances()) {
      String workflowId = inst.getWorkflow().getId();
      if (workflowId.startsWith("task-workflow|")
          && workflowId.endsWith("|" + taskId)) {
        return inst;
      }
    }
    fail("no run of " + taskId);
    return null;
  }

  private void awaitFirstToFinish() throws Exception {
    long deadline = System.currentTimeMillis() + 30000;
    while (System.currentTimeMillis() < deadline
        && RecordingTask.recorded().isEmpty()) {
      Thread.sleep(100);
    }
    assertEquals(Collections.singletonList("first"), RecordingTask.recorded());
    awaitStatus(child(FIRST).getId(), "Success");
  }

  private void awaitStatus(String id, String status) throws Exception {
    long deadline = System.currentTimeMillis() + 30000;
    while (System.currentTimeMillis() < deadline
        && !status.equals(get(id).getStatus())) {
      Thread.sleep(100);
    }
    assertEquals(status, get(id).getStatus());
  }

  private static AvroWorkflowInstance find(List<AvroWorkflowInstance> in,
      String id) {
    for (AvroWorkflowInstance inst : in) {
      if (id.equals(inst.getId())) {
        return inst;
      }
    }
    fail("no instance " + id);
    return null;
  }

  private void startManager() throws Exception {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    this.manager = new AvroRpcWorkflowManager(port);
  }

  private void stopManager() throws Exception {
    if (this.manager != null) {
      this.manager.shutdown();
      this.manager = null;
    }
  }

  private void createTables() throws Exception {
    Class.forName("org.hsqldb.jdbcDriver");
    update("CREATE TABLE workflow_instances ("
        + "workflow_instance_id INTEGER GENERATED BY DEFAULT AS IDENTITY"
        + " (START WITH 1) PRIMARY KEY,"
        + "workflow_instance_status varchar(255), workflow_id varchar(255),"
        + "current_task_id varchar(255), start_date_time varchar(255),"
        + "end_date_time varchar(255),"
        + "current_task_start_date_time varchar(255),"
        + "current_task_end_date_time varchar(255), priority float,"
        + "times_blocked int DEFAULT 0,"
        + "waiting_on varchar(255) DEFAULT NULL)");
    update("CREATE TABLE workflow_instance_metadata ("
        + "workflow_instance_id varchar(255), workflow_met_key varchar(255),"
        + "workflow_met_val varchar(1024))");
  }

  private void update(String sql) throws Exception {
    try (Connection conn = DriverManager.getConnection(this.url, "sa", "");
        Statement statement = conn.createStatement()) {
      statement.execute(sql);
      statement.execute("SHUTDOWN");
    }
  }
}
