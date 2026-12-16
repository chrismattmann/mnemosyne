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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Vector;

import junit.framework.TestCase;

import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.structs.Priority;
import org.apache.oodt.cas.workflow.structs.Workflow;
import org.apache.oodt.cas.workflow.structs.WorkflowCondition;
import org.apache.oodt.cas.workflow.structs.WorkflowConditionConfiguration;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;
import org.apache.oodt.cas.workflow.structs.WorkflowTaskConfiguration;
import org.apache.oodt.commons.database.DatabaseConnectionBuilder;

/**
 * The instance repositories are interchangeable by configuration, so the same
 * checks run against each of them here. What a run recorded has to come back
 * from any of them; the workflow's definition may come back as a whole or as
 * its id alone, but never altered.
 */
public class TestInstanceStoresAgree extends TestCase {

  private static final String TASK = "urn:test:Second";

  private static final String START = "2026-12-16T01:02:03.000Z";

  private static final String END = "2026-12-16T01:05:06.000Z";

  private List<WorkflowInstanceRepository> stores;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    this.stores = new ArrayList<WorkflowInstanceRepository>();
    this.stores.add(dataSource());
    this.stores.add(new LuceneWorkflowInstanceRepository(Files
        .createTempDirectory("winst-agree").toFile().getAbsolutePath(), 20));
    this.stores.add(new MemoryWorkflowInstanceRepository(20));
  }

  @Override
  protected void tearDown() throws Exception {
    for (WorkflowInstanceRepository store : this.stores) {
      store.release();
    }
    super.tearDown();
  }

  public void testWhatARunRecordedComesBack() throws Exception {
    for (WorkflowInstanceRepository store : this.stores) {
      WorkflowInstance saved = instance();
      store.addWorkflowInstance(saved);
      assertRunState(name(store), saved, store.getWorkflowInstanceById(saved
          .getId()));
    }
  }

  /** Loading an instance and saving it again must not lose any of it. */
  public void testLoadingAndSavingLosesNothing() throws Exception {
    for (WorkflowInstanceRepository store : this.stores) {
      WorkflowInstance saved = instance();
      store.addWorkflowInstance(saved);
      for (int i = 0; i < 2; i++) {
        store.updateWorkflowInstance(store.getWorkflowInstanceById(saved
            .getId()));
      }
      assertRunState(name(store), saved, store.getWorkflowInstanceById(saved
          .getId()));
    }
  }

  /** A run's times are its own, even where two runs share one definition. */
  public void testRunsOfOneWorkflowKeepTheirOwnTimes() throws Exception {
    for (WorkflowInstanceRepository store : this.stores) {
      Workflow shared = workflow();
      WorkflowInstance first = instance();
      first.setWorkflow(shared);
      first.setCurrentTaskStartDateTimeIsoStr(START);
      WorkflowInstance second = instance();
      second.setWorkflow(shared);
      second.setCurrentTaskStartDateTimeIsoStr(END);
      store.addWorkflowInstance(first);
      store.addWorkflowInstance(second);

      WorkflowInstance firstBack = store.getWorkflowInstanceById(first.getId());
      WorkflowInstance secondBack = store.getWorkflowInstanceById(second
          .getId());
      firstBack.setWorkflow(shared);
      secondBack.setWorkflow(shared);
      assertEquals(name(store), iso(START),
          firstBack.getCurrentTaskStartDateTimeIsoStr());
      assertEquals(name(store), iso(END),
          secondBack.getCurrentTaskStartDateTimeIsoStr());
    }
  }

  /** Whatever a store keeps of the definition, it keeps as it was given. */
  public void testADefinitionIsNeverAltered() throws Exception {
    int whole = 0;
    for (WorkflowInstanceRepository store : this.stores) {
      WorkflowInstance saved = instance();
      store.addWorkflowInstance(saved);
      for (int pass = 0; pass < 2; pass++) {
        WorkflowInstance back = store.getWorkflowInstanceById(saved.getId());
        assertEquals(name(store), "urn:test:Flow", back.getWorkflow().getId());
        if (back.getWorkflow().getName() != null) {
          whole++;
          assertEquals(name(store), describe(saved.getWorkflow()),
              describe(back.getWorkflow()));
        } else {
          assertTrue(name(store) + " kept part of a definition", back
              .getWorkflow().getTasks().isEmpty());
        }
        store.updateWorkflowInstance(back);
      }
    }
    assertEquals("Lucene and memory keep the definition", 4, whole);
  }

  /** Moving on to another task must not carry the last one's times along. */
  public void testTheNextTaskStartsWithoutTimes() {
    WorkflowInstance inst = instance();
    inst.setCurrentTaskId("urn:test:First");
    assertNull(inst.getCurrentTaskStartDateTimeIsoStr());
    inst.setCurrentTaskStartDateTimeIsoStr(END);
    assertEquals(iso(END), inst.getCurrentTaskStartDateTimeIsoStr());
    assertNull(inst.getCurrentTaskEndDateTimeIsoStr());
  }

  private static void assertRunState(String store, WorkflowInstance saved,
      WorkflowInstance back) {
    assertNotNull(store, back);
    assertEquals(store, saved.getStatus(), back.getStatus());
    assertEquals(store, TASK, back.getCurrentTaskId());
    assertEquals(store, saved.getStartDateTimeIsoStr(),
        back.getStartDateTimeIsoStr());
    assertEquals(store, saved.getEndDateTimeIsoStr(),
        back.getEndDateTimeIsoStr());
    assertEquals(store, iso(START), back.getCurrentTaskStartDateTimeIsoStr());
    assertEquals(store, iso(END), back.getCurrentTaskEndDateTimeIsoStr());
    assertEquals(store, saved.getPriority(), back.getPriority());
    assertEquals(store, 3, back.getTimesBlocked());
    assertEquals(store, "task:urn:test:First", back.getWaitingOn());
    assertEquals(store, Arrays.asList("a", "b"), back.getSharedContext()
        .getAllMetadata("Key"));
  }

  /** The instance's times are written in this machine's zone. */
  private static String iso(String time) {
    WorkflowInstance inst = new WorkflowInstance();
    inst.setStartDateTimeIsoStr(time);
    return inst.getStartDateTimeIsoStr();
  }

  private static String name(WorkflowInstanceRepository store) {
    return store.getClass().getSimpleName();
  }

  private static String describe(Workflow workflow) {
    StringBuilder text = new StringBuilder(workflow.getId() + " "
        + workflow.getName());
    text.append("\n pre ").append(workflow.getPreConditionExecutionType())
        .append(describe(workflow.getPreConditions()));
    text.append("\n post ").append(workflow.getPostConditionExecutionType())
        .append(describe(workflow.getPostConditions()));
    for (WorkflowTask task : workflow.getTasks()) {
      text.append("\n task ").append(task.getTaskId()).append(' ')
          .append(task.getTaskName()).append(' ').append(task.getOrder())
          .append(' ').append(task.getTaskInstanceClassName()).append(' ')
          .append(task.getTaskConfig().getProperties()).append(' ')
          .append(new ArrayList<Object>(task.getRequiredMetFields()));
      text.append("\n  pre ").append(describe(task.getPreConditions()));
      text.append("\n  post ").append(describe(task.getPostConditions()));
    }
    return text.toString();
  }

  private static String describe(List<WorkflowCondition> conditions) {
    StringBuilder text = new StringBuilder();
    for (WorkflowCondition cond : conditions) {
      text.append(" [").append(cond.getConditionId()).append(' ')
          .append(cond.getConditionName()).append(' ').append(cond.getOrder())
          .append(' ').append(cond.getConditionInstanceClassName()).append(' ')
          .append(cond.getTimeoutSeconds()).append(' ')
          .append(cond.isOptional()).append(' ')
          .append(cond.getCondConfig().getProperties()).append(']');
    }
    return text.toString();
  }

  private static WorkflowInstance instance() {
    WorkflowInstance inst = new WorkflowInstance();
    inst.setWorkflow(workflow());
    inst.setCurrentTaskId(TASK);
    inst.setStatus("Executing");
    inst.setStartDateTimeIsoStr(START);
    inst.setEndDateTimeIsoStr(END);
    inst.setCurrentTaskStartDateTimeIsoStr(START);
    inst.setCurrentTaskEndDateTimeIsoStr(END);
    inst.setPriority(Priority.getPriority(7.5));
    inst.setTimesBlocked(3);
    inst.setWaitingOn("task:urn:test:First");
    Metadata context = new Metadata();
    context.addMetadata("Key", Arrays.asList("a", "b"));
    inst.setSharedContext(context);
    return inst;
  }

  private static Workflow workflow() {
    Workflow workflow = new Workflow("Flow", "urn:test:Flow",
        new Vector<WorkflowTask>(Arrays.asList(task("urn:test:First"),
            task(TASK))), conditions("urn:test:FlowPre", "urn:test:FlowPre2"),
        conditions("urn:test:FlowPost"));
    workflow.setPreConditionExecutionType("sequential");
    workflow.setPostConditionExecutionType("parallel");
    return workflow;
  }

  private static WorkflowTask task(String id) {
    WorkflowTaskConfiguration config = new WorkflowTaskConfiguration();
    config.addConfigProperty("Where", id);
    return new WorkflowTask(id, "Task " + id, config, conditions(id + "Pre"),
        conditions(id + "Post"), new Vector<String>(Arrays.asList("Needed")),
        "org.apache.oodt.cas.workflow.examples.NoOpTask", null, null, 2);
  }

  private static List<WorkflowCondition> conditions(String... ids) {
    List<WorkflowCondition> conditions = new Vector<WorkflowCondition>();
    for (String id : ids) {
      WorkflowConditionConfiguration config =
          new WorkflowConditionConfiguration();
      config.addConfigProperty("Count", id);
      WorkflowCondition cond = new WorkflowCondition();
      cond.setConditionId(id);
      cond.setConditionName("Condition " + id);
      cond.setConditionInstanceClassName(
          "org.apache.oodt.cas.workflow.examples.TrueCondition");
      cond.setOrder(4);
      cond.setTimeoutSeconds(60);
      cond.setOptional(true);
      cond.setCondConfig(config);
      conditions.add(cond);
    }
    return conditions;
  }

  private static WorkflowInstanceRepository dataSource() throws Exception {
    File dir = Files.createTempDirectory("winstdb-agree").toFile();
    String url = "jdbc:hsqldb:file:" + new File(dir, "winst").getAbsolutePath();
    Class.forName("org.hsqldb.jdbcDriver");
    Connection conn = DriverManager.getConnection(url, "sa", "");
    Statement statement = conn.createStatement();
    statement.execute("CREATE TABLE workflow_instances ("
        + "workflow_instance_id INTEGER GENERATED BY DEFAULT AS IDENTITY"
        + " (START WITH 1) PRIMARY KEY,"
        + "workflow_instance_status varchar(255), workflow_id varchar(255),"
        + "current_task_id varchar(255), start_date_time varchar(255),"
        + "end_date_time varchar(255), current_task_start_date_time varchar(255),"
        + "current_task_end_date_time varchar(255), priority float,"
        + "times_blocked int DEFAULT 0, waiting_on varchar(255) DEFAULT NULL)");
    statement.execute("CREATE TABLE workflow_instance_metadata ("
        + "workflow_instance_id varchar(255), workflow_met_key varchar(255),"
        + "workflow_met_val varchar(255))");
    statement.execute("SHUTDOWN");
    conn.close();
    return new DataSourceWorkflowInstanceRepository(DatabaseConnectionBuilder
        .buildDataSource("sa", "", "org.hsqldb.jdbcDriver", url), false, 20);
  }
}
