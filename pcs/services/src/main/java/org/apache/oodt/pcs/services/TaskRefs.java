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

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.apache.oodt.cas.workflow.structs.ConditionTaskInstance;
import org.apache.oodt.cas.workflow.structs.Workflow;
import org.apache.oodt.cas.workflow.structs.WorkflowCondition;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;
import org.apache.oodt.cas.workflow.system.WorkflowManagerClient;

/**
 * Says what a task id the engine reported actually names.
 *
 * <p>
 * The engine evaluates a condition by running a stand-in task, so an
 * instance's current task is sometimes a condition. The stand-in's id is
 * derived from the condition's, but a defined task is free to end the same
 * way, so the id alone does not settle it. What the workflow declares does.
 * </p>
 *
 * <p>
 * One of these serves one request: what it looks up is remembered, so a
 * listing asks the manager once per workflow or id rather than once per row.
 * </p>
 */
class TaskRefs {

  static final String TASK = "task";
  static final String CONDITION = "condition";
  static final String UNKNOWN = "unknown";

  private static final Logger LOG = Logger.getLogger(TaskRefs.class.getName());

  private final WorkflowManagerClient client;
  private final Map<String, Workflow> definitions = new HashMap<String, Workflow>();
  private final Map<String, Map<String, Object>> repository =
      new HashMap<String, Map<String, Object>>();

  /**
   * @param client
   *          Where to look up what an instance does not carry, or null to go
   *          by the instance alone.
   */
  TaskRefs(WorkflowManagerClient client) {
    this.client = client;
  }

  /**
   * @return <code>kind</code> and <code>id</code> of what the task id names.
   *         For a condition the id is the condition's own.
   */
  Map<String, Object> resolve(WorkflowInstance inst, String taskId) {
    Workflow workflow = inst == null ? null : inst.getWorkflow();
    Map<String, Object> found = declaredIn(workflow, taskId);
    if (found == null && workflow != null) {
      // Not every store keeps the whole workflow with the instance: Lucene
      // drops workflow post-conditions and the database keeps only the id.
      found = declaredIn(definition(workflow.getId()), taskId);
    }
    if (found == null) {
      // A sequence reports the current task of a workflow nested inside it,
      // which its own definition does not list.
      found = inRepository(taskId);
    }
    return found != null ? found : ref(UNKNOWN, taskId);
  }

  private static Map<String, Object> declaredIn(Workflow workflow, String taskId) {
    if (workflow == null || taskId == null) {
      return null;
    }
    List<WorkflowTask> tasks = workflow.getTasks();
    // Tasks first: a defined task is itself, whatever its id looks like.
    if (tasks != null) {
      for (WorkflowTask task : tasks) {
        if (task != null && taskId.equals(task.getTaskId())) {
          return refTo(task);
        }
      }
    }
    Map<String, Object> found = standInFor(workflow.getPreConditions(), taskId);
    if (found == null) {
      found = standInFor(workflow.getPostConditions(), taskId);
    }
    if (tasks != null) {
      for (int i = 0; found == null && i < tasks.size(); i++) {
        WorkflowTask task = tasks.get(i);
        if (task != null) {
          found = standInFor(task.getPreConditions(), taskId);
          if (found == null) {
            found = standInFor(task.getPostConditions(), taskId);
          }
        }
      }
    }
    return found;
  }

  private static Map<String, Object> standInFor(
      List<WorkflowCondition> conditions, String taskId) {
    if (conditions != null) {
      for (WorkflowCondition cond : conditions) {
        if (cond != null && cond.getConditionId() != null
            && (taskId.equals(ConditionTaskInstance.taskIdFor(cond.getConditionId()))
                || taskId.equals(ConditionTaskInstance.reservedTaskIdFor(
                    cond.getConditionId())))) {
          return ref(CONDITION, cond.getConditionId());
        }
      }
    }
    return null;
  }

  private static Map<String, Object> refTo(WorkflowTask task) {
    String conditionId = conditionOf(task);
    return conditionId != null ? ref(CONDITION, conditionId)
        : ref(TASK, task.getTaskId());
  }

  /**
   * The condition a task stands in for, or null if it is a task in its own
   * right. Its class says which it is, so the id can be trusted here.
   */
  static String conditionOf(WorkflowTask task) {
    return ConditionTaskInstance.isStandIn(task)
        ? ConditionTaskInstance.conditionIdFor(task.getTaskId()) : null;
  }

  private Workflow definition(String workflowId) {
    if (client == null || workflowId == null || workflowId.length() == 0) {
      return null;
    }
    if (!definitions.containsKey(workflowId)) {
      Workflow found = null;
      try {
        found = client.getWorkflowById(workflowId);
      } catch (Exception e) {
        LOG.fine("No definition of workflow " + workflowId + ": "
            + e.getLocalizedMessage());
      }
      definitions.put(workflowId, found);
    }
    return definitions.get(workflowId);
  }

  private Map<String, Object> inRepository(String taskId) {
    if (client == null || taskId == null || taskId.length() == 0) {
      return null;
    }
    if (!repository.containsKey(taskId)) {
      repository.put(taskId, lookUp(taskId));
    }
    return repository.get(taskId);
  }

  private Map<String, Object> lookUp(String taskId) {
    try {
      WorkflowTask task = client.getTaskById(taskId);
      if (task != null) {
        return refTo(task);
      }
    } catch (Exception e) {
      // The manager reports an id it does not have as a failure.
      LOG.fine("No task " + taskId + ": " + e.getLocalizedMessage());
    }
    String conditionId = ConditionTaskInstance.conditionIdFor(taskId);
    if (conditionId != null) {
      try {
        if (client.getConditionById(conditionId) != null) {
          return ref(CONDITION, conditionId);
        }
      } catch (Exception e) {
        LOG.fine("No condition " + conditionId + ": " + e.getLocalizedMessage());
      }
    }
    return null;
  }

  private static Map<String, Object> ref(String kind, String id) {
    Map<String, Object> ref = new LinkedHashMap<String, Object>();
    ref.put("kind", kind);
    ref.put("id", id == null ? "" : id);
    return ref;
  }
}
