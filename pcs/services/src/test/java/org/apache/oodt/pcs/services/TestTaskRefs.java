/**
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
package org.apache.oodt.pcs.services;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import junit.framework.TestCase;

import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.structs.ConditionTaskInstance;
import org.apache.oodt.cas.workflow.structs.Workflow;
import org.apache.oodt.cas.workflow.structs.WorkflowCondition;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;
import org.apache.oodt.cas.workflow.system.WorkflowManagerClient;

/**
 * A task id is told from a condition's stand-in by what is declared, never by
 * how the id ends.
 */
public class TestTaskRefs extends TestCase {

  private final Map<String, Object> known = new HashMap<String, Object>();
  private final List<String> asked = new ArrayList<String>();

  public void testDefinedTaskEndingInTaskIsATask() {
    assertRef("task", "ingest-task",
        resolve(workflow(task("ingest-task")), "ingest-task"));
  }

  public void testConditionsWhereverTheyAreDeclared() {
    Workflow workflow = workflow(task("t"));
    workflow.setPreConditions(conditions("wf-pre"));
    workflow.setPostConditions(conditions("wf-post"));
    workflow.getTasks().get(0).setPreConditions(conditions("t-pre"));
    workflow.getTasks().get(0).setPostConditions(conditions("t-post"));
    for (String id : new String[] { "wf-pre", "wf-post", "t-pre", "t-post" }) {
      assertRef("condition", id, resolve(workflow, id + "-task"));
    }
    assertTrue("the instance carried the answer, asked " + asked, asked.isEmpty());
  }

  public void testConditionWhoseOwnIdEndsInTask() {
    Workflow workflow = workflow(task("t"));
    workflow.setPreConditions(conditions("ready-task"));
    assertRef("condition", "ready-task", resolve(workflow, "ready-task-task"));
  }

  public void testDefinedTaskWinsOverAConditionsStandInId() {
    Workflow workflow = workflow(task("x-task"));
    workflow.setPreConditions(conditions("x"));
    assertRef("task", "x-task", resolve(workflow, "x-task"));
    assertRef("condition", "x", resolve(workflow,
        ConditionTaskInstance.reservedTaskIdFor("x")));
  }

  public void testGeneratedWorkflowListsTheStandIn() {
    WorkflowTask standIn = task("ready-task");
    standIn.setTaskInstanceClassName(ConditionTaskInstance.class.getName());
    assertRef("condition", "ready", resolve(workflow(standIn), "ready-task"));
    assertEquals("ready", WorkflowResource.encodeTask(standIn).get("conditionId"));
    assertFalse(WorkflowResource.encodeTask(task("ingest-task"))
        .containsKey("conditionId"));
  }

  public void testDefinitionFillsInWhatTheInstanceLacks() {
    Workflow definition = workflow(task("ingest-task"));
    definition.setPostConditions(conditions("done"));
    known.put("getWorkflowById:wf", definition);
    Workflow stored = workflow();
    TaskRefs refs = new TaskRefs(client());
    assertRef("condition", "done", refs.resolve(instance(stored), "done-task"));
    assertRef("task", "ingest-task", refs.resolve(instance(stored), "ingest-task"));
    assertEquals("one lookup per workflow",
        Arrays.asList("getWorkflowById:wf"), asked);
  }

  public void testNestedWorkflowIsFoundInTheRepository() {
    known.put("getTaskById:inner-task", task("inner-task"));
    WorkflowCondition gate = conditions("gate").get(0);
    known.put("getConditionById:gate", gate);
    assertRef("task", "inner-task", resolve(workflow(task("t")), "inner-task"));
    assertRef("condition", "gate", resolve(workflow(task("t")), "gate-task"));
  }

  public void testNothingKnownIsUnknown() {
    assertRef("unknown", "gone-task", resolve(workflow(task("t")), "gone-task"));
    assertRef("unknown", "gone", resolve(null, "gone"));
    assertRef("unknown", "-task", resolve(workflow(), "-task"));
  }

  public void testInstanceJsonCarriesTheRefs() {
    Workflow workflow = workflow(task("ingest-task"));
    workflow.setPreConditions(conditions("ready"));
    WorkflowInstance inst = instance(workflow);
    inst.setCurrentTaskId("ready-task");
    Metadata met = new Metadata();
    met.addMetadata("TaskId", "ingest-task");
    Map<String, Object> row = WorkflowResource.encodeInstanceDetail(inst, met);
    assertEquals("ready-task", row.get("currentTaskId"));
    assertRef("condition", "ready", (Map<?, ?>) row.get("currentTaskRef"));
    assertRef("task", "ingest-task", (Map<?, ?>)
        ((Map<?, ?>) row.get("metadataTaskRefs")).get("ingest-task"));
  }

  public void testNoCurrentTaskHasNoRef() {
    assertFalse(WorkflowResource.encodeInstance(instance(workflow()))
        .containsKey("currentTaskRef"));
  }

  private Map<String, Object> resolve(Workflow workflow, String taskId) {
    return new TaskRefs(client()).resolve(instance(workflow), taskId);
  }

  private static void assertRef(String kind, String id, Map<?, ?> ref) {
    assertEquals(kind + ":" + id, ref.get("kind") + ":" + ref.get("id"));
  }

  private static WorkflowInstance instance(Workflow workflow) {
    WorkflowInstance inst = new WorkflowInstance();
    inst.setId("i");
    inst.setWorkflow(workflow);
    return inst;
  }

  private static Workflow workflow(WorkflowTask... tasks) {
    Workflow workflow = new Workflow();
    workflow.setId("wf");
    workflow.setName("wf");
    workflow.setTasks(new ArrayList<WorkflowTask>(Arrays.asList(tasks)));
    return workflow;
  }

  private static WorkflowTask task(String id) {
    WorkflowTask task = new WorkflowTask();
    task.setTaskId(id);
    task.setTaskName(id);
    task.setTaskInstanceClassName("example.Task");
    return task;
  }

  private static List<WorkflowCondition> conditions(String id) {
    WorkflowCondition cond = new WorkflowCondition();
    cond.setConditionId(id);
    cond.setConditionName(id);
    return new ArrayList<WorkflowCondition>(Arrays.asList(cond));
  }

  /** A manager that fails, as the real one does, for an id it lacks. */
  private WorkflowManagerClient client() {
    return (WorkflowManagerClient) Proxy.newProxyInstance(
        getClass().getClassLoader(), new Class<?>[] { WorkflowManagerClient.class },
        new InvocationHandler() {
          public Object invoke(Object proxy, Method method, Object[] args)
              throws Throwable {
            String call = method.getName() + ":" + args[0];
            asked.add(call);
            if (!known.containsKey(call)) {
              throw new Exception("nothing for " + call);
            }
            return known.get(call);
          }
        });
  }
}
