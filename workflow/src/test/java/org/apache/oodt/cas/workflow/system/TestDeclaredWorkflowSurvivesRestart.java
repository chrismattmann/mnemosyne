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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;

import junit.framework.TestCase;

import org.apache.oodt.cas.workflow.engine.GateCondition;
import org.apache.oodt.cas.workflow.engine.RecordingTask;
import org.apache.oodt.cas.workflow.struct.avrotypes.AvroWorkflowInstance;

/**
 * A run of a workflow declared in the policy files goes on from where it was
 * when the manager is restarted under it, whichever repository holds it.
 */
public class TestDeclaredWorkflowSurvivesRestart extends TestCase {

  private static final String REPOSITORIES =
      "org.apache.oodt.cas.workflow.instrepo.";

  private static final String SETTINGS =
      "org.apache.oodt.cas.workflow.instanceRep.";

  /** Three tasks, the second held by a gate. */
  private static final String WORKFLOW = "urn:oodt:e2e:GuardedMiddle";

  private static final String BEFORE = "urn:oodt:e2e:BeforeGuarded";

  private static final String GUARDED = "urn:oodt:e2e:GuardedTask";

  private static final String AFTER = "urn:oodt:e2e:AfterGuarded";

  /** A task with a condition before it and another after. */
  private static final String PHASED = "urn:oodt:e2e:Phased";

  private Properties before;

  /**
   * How long to wait for something that should happen, in milliseconds. Opening
   * a Lucene index can take seconds, and every read and write opens it.
   */
  private static final long PATIENCE = 180000;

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
    System.setProperty(SETTINGS + "pageSize", "20");
  }

  @Override
  protected void tearDown() throws Exception {
    stopManager();
    System.setProperties(this.before);
    GateCondition.reset();
    RecordingTask.reset();
    super.tearDown();
  }

  public void testAnInterruptedRunOnDataSource() throws Exception {
    useDataSource();
    assertGoesOnFromWhereItWas();
  }

  public void testAnInterruptedRunOnLucene() throws Exception {
    useLucene();
    assertGoesOnFromWhereItWas();
  }

  public void testTwoRunsAreToldApartOnDataSource() throws Exception {
    useDataSource();
    assertTwoRunsAreToldApart();
  }

  public void testTwoRunsAreToldApartOnLucene() throws Exception {
    useLucene();
    assertTwoRunsAreToldApart();
  }

  public void testAWorkflowsConditionsOnDataSource() throws Exception {
    useDataSource();
    assertConditionsAreNotCreatedAgain();
  }

  public void testAWorkflowsConditionsOnLucene() throws Exception {
    useLucene();
    assertConditionsAreNotCreatedAgain();
  }

  /** Its definition is stored with it there, but its tasks' parent was not. */
  public void testADynamicWorkflowOnLucene() throws Exception {
    useLucene();
    startManager();
    String id = this.manager.executeDynamicWorkflow(Arrays.asList(BEFORE,
        GUARDED, AFTER, BEFORE), new HashMap<String, Object>());
    awaitFinished(BEFORE, 1);
    List<String> instances = instances();

    restart();
    GateCondition.open(true);
    awaitStatus(id, "Success");
    letTheEngineLook();

    assertEquals(Arrays.asList("before-guarded", "guarded-task",
        "after-guarded", "before-guarded"), RecordingTask.recorded());
    assertEquals(instances, instances());
  }

  /** What finished stays finished, and the rest runs once and in order. */
  private void assertGoesOnFromWhereItWas() throws Exception {
    startManager();
    String id = start(WORKFLOW);
    awaitFinished(BEFORE, 1);
    List<String> instances = instances();

    restart();
    // A client sends back what it was given, which does not say whose task
    // each one is. Nor does it have to be told, and nor do the tasks.
    for (AvroWorkflowInstance inst : this.manager.getWorkflowInstances()) {
      assertParentIsNotIn(inst.getSharedContext().keySet());
      assertTrue(this.manager.updateWorkflowInstance(inst));
    }
    restart();
    GateCondition.open(true);
    awaitStatus(id, "Success");
    letTheEngineLook();

    assertEquals(Arrays.asList("before-guarded", "guarded-task",
        "after-guarded"), RecordingTask.recorded());
    assertEquals("it should have gone on with the instances it had",
        instances, instances());
    List<String> seen = RecordingTask.keysSeenBy("after-guarded");
    assertTrue("what the first task wrote should reach the last",
        seen.contains("ranBy-before-guarded"));
    assertParentIsNotIn(seen);
  }

  /** They share a workflow id, so only the stored parent separates them. */
  private void assertTwoRunsAreToldApart() throws Exception {
    startManager();
    String one = start(WORKFLOW);
    awaitFinished(BEFORE, 1);
    String other = start(WORKFLOW);
    awaitFinished(BEFORE, 2);
    List<String> instances = instances();

    restart();
    GateCondition.open(true);
    awaitStatus(one, "Success");
    awaitStatus(other, "Success");
    letTheEngineLook();

    for (String task : Arrays.asList("before-guarded", "guarded-task",
        "after-guarded")) {
      assertEquals(task + " in " + RecordingTask.recorded(), 2,
          Collections.frequency(RecordingTask.recorded(), task));
    }
    assertEquals(instances, instances());
  }

  private void assertConditionsAreNotCreatedAgain() throws Exception {
    startManager();
    String id = start(PHASED);
    long deadline = System.currentTimeMillis() + PATIENCE;
    while (System.currentTimeMillis() < deadline && instances().size() < 4) {
      Thread.sleep(100);
    }
    letTheEngineReachTheGate();
    List<String> instances = instances();
    assertEquals("the run, its task and two conditions", 4, instances.size());

    restart();
    assertFalse(RecordingTask.recorded().contains("work"));
    GateCondition.open(true);
    awaitStatus(id, "Success");
    letTheEngineLook();

    assertEquals(1, Collections.frequency(RecordingTask.recorded(), "work"));
    assertEquals(instances, instances());
  }

  private static void assertParentIsNotIn(Collection<String> keys) {
    for (String key : keys) {
      assertFalse(key, key.toLowerCase().contains("parent"));
    }
  }

  /** Starts a run, and says which it is. */
  private String start(String workflowId) throws Exception {
    List<String> already = runsOf(workflowId);
    // A packaged workflow's own id is the event that starts it.
    assertTrue(this.manager.handleEvent(workflowId,
        new HashMap<String, Object>()));
    List<String> now = runsOf(workflowId);
    now.removeAll(already);
    assertEquals(1, now.size());
    return now.get(0);
  }

  private List<String> runsOf(String workflowId) throws Exception {
    List<String> found = new ArrayList<String>();
    for (AvroWorkflowInstance inst : this.manager.getWorkflowInstances()) {
      if (workflowId.equals(inst.getWorkflow().getId())) {
        found.add(inst.getId());
      }
    }
    return found;
  }

  private List<String> instances() throws Exception {
    List<String> found = new ArrayList<String>();
    for (AvroWorkflowInstance inst : this.manager.getWorkflowInstances()) {
      found.add(inst.getWorkflow().getId() + " " + inst.getId());
    }
    Collections.sort(found);
    return found;
  }

  private void restart() throws Exception {
    stopManager();
    startManager();
    letTheEngineReachTheGate();
  }

  /**
   * Until it has asked twice whether the gate is open. However long the
   * querier takes over a pass, it has by then looked at every instance.
   */
  private static void letTheEngineReachTheGate() throws Exception {
    int before = GateCondition.evaluations();
    long deadline = System.currentTimeMillis() + PATIENCE;
    while (System.currentTimeMillis() < deadline
        && GateCondition.evaluations() < before + 2) {
      Thread.sleep(100);
    }
    assertTrue("the engine never got to the gate",
        GateCondition.evaluations() >= before + 2);
  }

  /** Long enough to do something again, if it is going to. */
  private static void letTheEngineLook() throws Exception {
    Thread.sleep(3000);
  }

  private void awaitFinished(String taskId, int times) throws Exception {
    long deadline = System.currentTimeMillis() + PATIENCE;
    int finished = 0;
    while (System.currentTimeMillis() < deadline && finished < times) {
      Thread.sleep(100);
      finished = 0;
      for (AvroWorkflowInstance inst : this.manager.getWorkflowInstances()) {
        String workflowId = inst.getWorkflow().getId();
        if (workflowId.startsWith("task-workflow|")
            && workflowId.endsWith("|" + taskId)
            && "Success".equals(inst.getStatus())) {
          finished++;
        }
      }
    }
    assertEquals(times, finished);
    letTheEngineReachTheGate();
    assertEquals(times, RecordingTask.recorded().size());
  }

  private void awaitStatus(String id, String status) throws Exception {
    long deadline = System.currentTimeMillis() + PATIENCE;
    while (System.currentTimeMillis() < deadline && !status.equals(
        this.manager.getWorkflowInstanceById(id).getStatus())) {
      Thread.sleep(100);
    }
    assertEquals(status, this.manager.getWorkflowInstanceById(id)
        .getStatus());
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

  private static void useLucene() throws Exception {
    System.setProperty("workflow.engine.instanceRep.factory",
        REPOSITORIES + "LuceneWorkflowInstanceRepositoryFactory");
    System.setProperty(SETTINGS + "lucene.idxPath", new File(
        Files.createTempDirectory("winst-declared").toFile(), "index")
        .getAbsolutePath());
  }

  private static void useDataSource() throws Exception {
    String url = "jdbc:hsqldb:file:" + new File(Files.createTempDirectory(
        "winstdb-declared").toFile(), "winst").getAbsolutePath();
    Class.forName("org.hsqldb.jdbcDriver");
    update(url, "CREATE TABLE workflow_instances ("
        + "workflow_instance_id INTEGER GENERATED BY DEFAULT AS IDENTITY"
        + " (START WITH 1) PRIMARY KEY,"
        + "workflow_instance_status varchar(255), workflow_id varchar(255),"
        + "current_task_id varchar(255), start_date_time varchar(255),"
        + "end_date_time varchar(255),"
        + "current_task_start_date_time varchar(255),"
        + "current_task_end_date_time varchar(255), priority float,"
        + "times_blocked int DEFAULT 0)");
    update(url, "CREATE TABLE workflow_instance_metadata ("
        + "workflow_instance_id varchar(255), workflow_met_key varchar(255),"
        + "workflow_met_val varchar(1024))");
    System.setProperty("workflow.engine.instanceRep.factory",
        REPOSITORIES + "DataSourceWorkflowInstanceRepositoryFactory");
    System.setProperty(SETTINGS + "datasource.jdbc.url", url);
    System.setProperty(SETTINGS + "datasource.jdbc.user", "sa");
    System.setProperty(SETTINGS + "datasource.jdbc.pass", "");
    System.setProperty(SETTINGS + "datasource.jdbc.driver",
        "org.hsqldb.jdbcDriver");
  }

  private static void update(String url, String sql) throws Exception {
    try (Connection conn = DriverManager.getConnection(url, "sa", "");
        Statement statement = conn.createStatement()) {
      statement.execute(sql);
      statement.execute("SHUTDOWN");
    }
  }
}
