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

package org.apache.oodt.cas.workflow.engine.processor;

//OODT imports
import org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository;
import org.apache.oodt.cas.workflow.repository.WorkflowRepository;
import org.apache.oodt.cas.workflow.structs.Graph;
import org.apache.oodt.cas.workflow.structs.ParentChildWorkflow;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;

//JDK imports
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * The dynamic workflows an earlier manager was running, put together again
 * from the instances they left behind.
 *
 * <p>
 * A dynamic workflow is in no file. It is defined in the memory of the manager
 * asked to run it, and an instance repository may keep only its id, so a
 * restart used to lose it: its runs had no name and no tasks, and one that was
 * still going never finished. But {@link WorkflowProcessorQueue} gives each of
 * its tasks an instance whose workflow id names both the dynamic workflow and
 * the task, and creates them in order, so together they are the definition.
 * </p>
 */
class EarlierDynamicWorkflows {

  private static final Logger LOG = Logger
      .getLogger(EarlierDynamicWorkflows.class.getName());

  /** What a repository gives a workflow that arrives without an id. */
  private static final Pattern GIVEN_ID = Pattern.compile(
      "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

  private final WorkflowInstanceRepository instances;

  private final WorkflowRepository models;

  /** By workflow id. Null until something asks. */
  private Map<String, Earlier> found;

  EarlierDynamicWorkflows(WorkflowInstanceRepository instances,
      WorkflowRepository models) {
    this.instances = instances;
    this.models = models;
  }

  /**
   * @param workflowId
   *          the id of a workflow the model repository does not hold
   * @return what could be put together, or null if it was not a dynamic
   *         workflow or left too little behind
   */
  synchronized Earlier find(String workflowId) {
    if (workflowId == null || !GIVEN_ID.matcher(workflowId).matches()
        || this.instances == null || this.models == null) {
      return null;
    }
    // Read once. A dynamic workflow this manager started is in the model
    // repository, so whatever is asked for here was complete before now.
    if (this.found == null) {
      try {
        this.found = readAll();
      } catch (Exception e) {
        LOG.log(Level.WARNING, "Unable to read the instances of workflow ["
            + workflowId + "]: " + e.getMessage());
        return null;
      }
    }
    return this.found.get(workflowId);
  }

  private Map<String, Earlier> readAll() throws Exception {
    Map<String, List<WorkflowInstance>> runs =
        new HashMap<String, List<WorkflowInstance>>();
    Map<String, List<WorkflowInstance>> children =
        new HashMap<String, List<WorkflowInstance>>();
    List<?> all = this.instances.getWorkflowInstances();
    if (all != null) {
      for (Object each : all) {
        WorkflowInstance inst = (WorkflowInstance) each;
        String id = inst.getWorkflow() != null ? inst.getWorkflow().getId()
            : null;
        if (id == null) {
          continue;
        }
        String[] parts = split(id);
        if (parts.length == 3) {
          add(children, parts[1], inst);
        } else if (GIVEN_ID.matcher(id).matches()) {
          add(runs, id, inst);
        }
      }
    }

    Map<String, Earlier> result = new HashMap<String, Earlier>();
    for (Map.Entry<String, List<WorkflowInstance>> run : runs.entrySet()) {
      List<WorkflowInstance> parts = children.get(run.getKey());
      // Run more than once, its children cannot be told apart.
      if (parts != null && run.getValue().size() == 1) {
        Earlier earlier = putTogether(run.getKey(), run.getValue().get(0),
            parts);
        if (earlier != null) {
          result.put(run.getKey(), earlier);
        }
      }
    }
    return result;
  }

  private Earlier putTogether(String workflowId, WorkflowInstance run,
      List<WorkflowInstance> children) throws Exception {
    try {
      Collections.sort(children, new Comparator<WorkflowInstance>() {
        @Override
        public int compare(WorkflowInstance one, WorkflowInstance other) {
          return Long.compare(Long.parseLong(one.getId()),
              Long.parseLong(other.getId()));
        }
      });
    } catch (NumberFormatException e) {
      // Ids that do not count up do not say which task came first.
      return null;
    }

    Graph graph = new Graph();
    graph.setExecutionType(WorkflowProcessorQueue.SEQUENTIAL);
    ParentChildWorkflow workflow = new ParentChildWorkflow(graph);
    workflow.setId(workflowId);
    workflow.setName("Dynamic Workflow-" + workflowId);
    for (WorkflowInstance child : children) {
      String[] parts = split(child.getWorkflow().getId());
      if (!WorkflowProcessorQueue.TASK_WORKFLOW.equals(parts[0])) {
        continue;
      }
      WorkflowTask task = this.models.getTaskById(parts[2]);
      if (task == null) {
        LOG.log(Level.WARNING, "Dynamic workflow [" + workflowId
            + "] ran task [" + parts[2] + "], which is no longer defined");
        return null;
      }
      workflow.getTasks().add(task);
    }
    if (workflow.getTasks().isEmpty()) {
      return null;
    }

    // The run is stored as Loaded, its tasks are, and only then does it move
    // on. Found no further along than that, it may be missing some of them.
    String status = run.getState() != null ? run.getState().getName() : null;
    boolean complete = status != null && !"Null".equals(status)
        && !"Loaded".equals(status);
    return new Earlier(workflow, children, complete);
  }

  private static String[] split(String workflowId) {
    return workflowId.split(Pattern.quote(WorkflowProcessorQueue.ID_SEPARATOR));
  }

  private static void add(Map<String, List<WorkflowInstance>> to, String key,
      WorkflowInstance inst) {
    List<WorkflowInstance> list = to.get(key);
    if (list == null) {
      list = new ArrayList<WorkflowInstance>();
      to.put(key, list);
    }
    list.add(inst);
  }

  /** One dynamic workflow, and the instances its run already has. */
  static class Earlier {

    private final ParentChildWorkflow workflow;

    private final boolean complete;

    private final Map<String, List<String>> instanceIds =
        new HashMap<String, List<String>>();

    private Earlier(ParentChildWorkflow workflow,
        List<WorkflowInstance> children, boolean complete) {
      this.workflow = workflow;
      this.complete = complete;
      for (WorkflowInstance child : children) {
        String id = child.getWorkflow().getId();
        if (!this.instanceIds.containsKey(id)) {
          this.instanceIds.put(id, new ArrayList<String>());
        }
        this.instanceIds.get(id).add(child.getId());
      }
    }

    ParentChildWorkflow getWorkflow() {
      return this.workflow;
    }

    /** Whether every task it was given is known to be in the workflow. */
    boolean isComplete() {
      return this.complete;
    }

    /**
     * The instances the run already has, in the order they were created, by
     * the id of the workflow generated for each. The caller's to use up.
     */
    Map<String, Deque<String>> getInstanceIds() {
      Map<String, Deque<String>> copy = new HashMap<String, Deque<String>>();
      for (Map.Entry<String, List<String>> each : this.instanceIds
          .entrySet()) {
        copy.put(each.getKey(), new ArrayDeque<String>(each.getValue()));
      }
      return copy;
    }
  }
}
