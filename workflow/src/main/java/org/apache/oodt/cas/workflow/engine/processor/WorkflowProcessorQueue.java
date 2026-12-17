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
import org.apache.oodt.cas.workflow.lifecycle.WorkflowLifecycle;
import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowLifecycleManager;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowState;
import org.apache.oodt.cas.workflow.repository.WorkflowRepository;
import org.apache.oodt.cas.workflow.structs.*;
import org.apache.oodt.cas.workflow.structs.exceptions.InstanceRepositoryException;
import org.apache.oodt.cas.workflow.structs.exceptions.RepositoryException;

//JDK imports
import java.util.concurrent.ConcurrentHashMap;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.Vector;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 
 * The queue of available {@link WorkflowTask}s, that will be fed into the
 * {@link org.apache.oodt.cas.workflow.engine.TaskQuerier}.
 * 
 * @author mattmann
 * @version $Revision$
 * 
 */
public class WorkflowProcessorQueue {

  private static final Logger LOG = Logger
      .getLogger(WorkflowProcessorQueue.class.getName());

  private WorkflowInstanceRepository repo;

  private WorkflowRepository modelRepo;

  private WorkflowLifecycleManager lifecycle;

  private Map<String, WorkflowProcessor> processorCache;

  private final EarlierDynamicWorkflows earlierDynamic;

  private final EarlierInstances earlierInstances;

  protected static final String SEQUENTIAL = "sequential";

  protected static final String PARALLEL = "parallel";

  /**
   * Execution type given to a workflow whose graph does not specify one.
   *
   * A workflow that arrived from a repository with no notion of graphs has no
   * execution type, and the engine has to decide how to run it. Sequential is
   * the safe reading of an ordered task list; setting
   * org.apache.oodt.cas.workflow.wengine.packagedRepo.parallelProcessors to
   * true says the tasks are independent and the graph should be left to run
   * them in parallel.
   */
  private final String defaultExecutionType;

  public WorkflowProcessorQueue(WorkflowInstanceRepository repo,
      WorkflowLifecycleManager lifecycle, WorkflowRepository modelRepo) {
    this.repo = repo;
    this.lifecycle = lifecycle;
    this.modelRepo = modelRepo;
    this.earlierDynamic = new EarlierDynamicWorkflows(repo, modelRepo);
    this.earlierInstances = new EarlierInstances(repo);
    this.processorCache = new ConcurrentHashMap<String, WorkflowProcessor>();
    this.defaultExecutionType = Boolean.parseBoolean(System.getProperty(
        "org.apache.oodt.cas.workflow.wengine.packagedRepo.parallelProcessors",
        "false")) ? PARALLEL : SEQUENTIAL;
  }

  /**
   * Supplies the graph detail the engine needs but the workflow did not carry.
   *
   * The alternative was to make every repository produce graph-shaped
   * workflows, which pushes one engine's model into code the other engine also
   * uses. Doing it here keeps the repositories unaware of graphs and leaves
   * this engine able to run workflows from any of them.
   *
   * Without this the engine fell back to inspecting the workflow id for
   * "task-workflow", "pre-cond" and "post-cond" prefixes to guess whether it
   * held a composite. Those prefixes are still honoured below, because they
   * are structural markers this engine creates itself, but a user's workflow
   * is no longer classified by the shape of its id.
   */
  /**
   * Fills in the workflow model when the instance came back from its
   * repository without one.
   *
   * <p>
   * An instance repository stores instance state -- status, dates, priority,
   * the current task. The model belongs to the model repository, and this
   * queue already holds it. DataSourceWorkflowInstanceRepository reconstructs
   * an instance with a Workflow carrying nothing but its id, so the graph was
   * empty, no execution type matched a processor class, and instances sat in
   * their initial state for ever. Lucene and the in-memory repository happen
   * to retain more, which is why the engine appeared to work with those two
   * and not with JDBC.
   * </p>
   *
   * <p>
   * Looking the model up here fixes every instance repository at once, rather
   * than asking each of them to persist a copy of something the model
   * repository already holds -- two copies being free to drift apart.
   * </p>
   */

  /** Kinds of workflow this queue builds while running. */
  static final String TASK_WORKFLOW = "task-workflow";

  static final String PRE_COND_WORKFLOW = "pre-cond-workflow";

  static final String POST_COND_WORKFLOW = "post-cond-workflow";

  /**
   * Separates the parts of a generated workflow id. Not a character that
   * appears in a URN, so an id can be taken apart again unambiguously.
   */
  static final String ID_SEPARATOR = "|";

  /**
   * Builds the id of a workflow this queue generates during a run.
   *
   * <p>
   * The id names both ends -- what it was generated for, and which task or
   * condition of it -- for two reasons. It has to be unique: every task of a
   * composite workflow used to be given the id "task-workflow-" plus the
   * parent's id, so all of them collided and none could be told from another.
   * And it has to be reversible, so the model can be built again from the
   * workflow files by anything that did not watch the run: see
   * {@link #regenerateModel(String)}.
   * </p>
   */
  static String generatedId(String kind, String ownerId, String childId) {
    String prefix = kind.endsWith("-") ? kind.substring(0, kind.length() - 1)
        : kind;
    return prefix + ID_SEPARATOR + ownerId + ID_SEPARATOR + childId;
  }

  /**
   * Rebuilds a workflow this queue generates during a run, from its id alone.
   *
   * <p>
   * These models used to exist only in the repository instance the engine
   * happened to hold, and only in memory, so nothing else could describe an
   * instance of one and a restart lost them entirely. Generating them on demand
   * from the declared model keeps them out of storage while making them
   * available to anyone holding the workflow files.
   * </p>
   *
   * @return the regenerated model, or null if the id is not one of ours or the
   *         declared parts it refers to are not in the model repository
   */
  ParentChildWorkflow regenerateModel(String id) {
    return regenerateModel(id, true);
  }

  /**
   * As {@link #regenerateModel(String)}, for a caller that only wants to know
   * what the workflow is: nothing is added to the model repository.
   */
  public ParentChildWorkflow describeGenerated(String id) {
    return regenerateModel(id, false);
  }

  private ParentChildWorkflow regenerateModel(String id, boolean register) {
    if (id == null || modelRepo == null || !id.contains(ID_SEPARATOR)) {
      return null;
    }

    String[] parts = id.split(java.util.regex.Pattern.quote(ID_SEPARATOR));
    if (parts.length != 3) {
      return null;
    }
    String kind = parts[0];
    String ownerId = parts[1];
    String childId = parts[2];

    try {
      if (TASK_WORKFLOW.equals(kind)) {
        WorkflowTask task = safeGetTaskById(childId);
        if (task == null) {
          return null;
        }
        Graph taskGraph = new Graph();
        taskGraph.setExecutionType("task");
        taskGraph.setTask(task);
        ParentChildWorkflow workflow = new ParentChildWorkflow(taskGraph);
        workflow.setId(id);
        workflow.setName("Task Workflow-" + task.getTaskName());
        workflow.getTasks().add(task);
        return workflow;
      }

      if (PRE_COND_WORKFLOW.equals(kind) || POST_COND_WORKFLOW.equals(kind)
          || kind.endsWith("cond-workflow")) {
        WorkflowCondition cond = modelRepo.getWorkflowConditionById(childId);
        if (cond == null) {
          return null;
        }
        WorkflowTask conditionTask = toConditionTask(cond, register);
        Graph condGraph = new Graph();
        condGraph.setExecutionType("condition");
        condGraph.setCond(cond);
        condGraph.setTask(conditionTask);
        ParentChildWorkflow workflow = new ParentChildWorkflow(condGraph);
        workflow.setId(id);
        workflow.setName("Condition Workflow-" + cond.getConditionName());
        workflow.getTasks().add(conditionTask);
        return workflow;
      }
    } catch (Exception e) {
      LOG.log(Level.SEVERE, "Unable to regenerate the model for id [" + id
          + "] owned by [" + ownerId + "]", e);
    }
    return null;
  }

  /**
   * Describes a dynamic workflow run by an earlier manager, for a caller that
   * only wants to know what it was: some of its tasks may be missing if that
   * manager stopped while it was starting.
   *
   * @return the workflow, or null if nothing is known of it
   */
  public ParentChildWorkflow describeEarlierDynamic(String id) {
    EarlierDynamicWorkflows.Earlier earlier = earlierDynamic.find(id);
    return earlier != null ? earlier.getWorkflow() : null;
  }

  /**
   * Takes back the instance an interrupted run already had for one of its
   * tasks or conditions, so that resuming the run does not do it again.
   *
   * @param parent
   *          the run being resumed, or the task of one
   * @param existing
   *          what it has left to take back, by generated workflow id
   * @param generatedId
   *          names the task or condition
   * @return its processor, or null if the run had no instance for it
   */
  private WorkflowProcessor takeBack(WorkflowInstance parent,
      Map<String, Deque<String>> existing, String generatedId) {
    Deque<String> ids = existing.get(generatedId);
    if (ids == null || ids.isEmpty()) {
      return null;
    }
    String id = ids.remove();
    WorkflowProcessor processor = processorCache.get(id);
    if (processor == null) {
      WorkflowInstance child;
      try {
        child = repo.getWorkflowInstanceById(id);
      } catch (InstanceRepositoryException e) {
        // Left for the next pass, rather than started over.
        throw new IllegalStateException("Unable to read instance: [" + id
            + "] of interrupted instance: [" + parent.getId() + "]", e);
      }
      if (child == null) {
        return null;
      }
      resolveModelFromRepository(child);
      resolveStateCategory(child);
      WorkflowState state = child.getState();
      if (state != null && state.getCategory() != null
          && "done".equals(state.getCategory().getName())) {
        // A new processor starts its instance over. This one has finished.
        Date ended = child.getEndDate();
        processor = "condition".equals(child.getParentChildWorkflow()
            .getGraph().getExecutionType()) ? new ConditionProcessor(lifecycle,
            child) : new TaskProcessor(lifecycle, child);
        child.setState(state);
        child.setEndDate(ended);
        // What it wrote was for whatever comes after it.
        if (child.getSharedContext() != null) {
          if (parent.getSharedContext() == null) {
            parent.setSharedContext(new Metadata());
          }
          parent.getSharedContext().replaceMetadata(child.getSharedContext());
        }
        synchronized (processorCache) {
          processorCache.put(id, processor);
        }
      } else {
        processor = fromWorkflowInstance(child);
      }
    }
    if (processor != null) {
      shareContext(parent, processor.getWorkflowInstance());
    }
    return processor;
  }

  private void resolveModelFromRepository(WorkflowInstance instance) {
    if (modelRepo == null || instance.getWorkflow() == null) {
      return;
    }

    ParentChildWorkflow current = instance.getParentChildWorkflow();
    boolean alreadyModelled = current != null && current.getGraph() != null
        && current.getGraph().getExecutionType() != null
        && !current.getGraph().getExecutionType().equals("");
    if (alreadyModelled) {
      return;
    }

    String modelId = instance.getWorkflow().getId();
    if (modelId == null || modelId.equals("")) {
      return;
    }

    try {
      Workflow model = modelRepo.getWorkflowById(modelId);
      if (model == null) {
        // Generated during a run rather than declared in a file, so it is not
        // in the repository; build it again from the declared parts.
        model = regenerateModel(modelId);
      }
      if (model == null) {
        model = describeEarlierDynamic(modelId);
      }
      if (model == null) {
        LOG.log(Level.FINE, "Instance: [" + instance.getId()
            + "] refers to workflow: [" + modelId
            + "], which the model repository does not hold");
        return;
      }
      if (model instanceof ParentChildWorkflow) {
        instance.setParentChildWorkflow((ParentChildWorkflow) model);
      } else {
        instance.setWorkflow(model);
      }
      LOG.log(Level.FINE, "Instance: [" + instance.getId()
          + "] carried no model; resolved [" + modelId
          + "] from the model repository");
    } catch (Exception e) {
      LOG.log(Level.SEVERE, "Unable to resolve workflow model [" + modelId
          + "] for instance: [" + instance.getId() + "]", e);
    }
  }

  /**
   * Fills in a state's lifecycle category when the instance came back carrying
   * only the state's name.
   *
   * <p>
   * Which category a state belongs to is defined by the lifecycle, not by the
   * instance, so an instance repository has no reason to store it. But
   * getProcessors skips any instance whose state has no category, and
   * WorkflowInstance.setStatus -- which is all
   * DataSourceWorkflowInstanceRepository has to work with, since the schema
   * holds workflow_instance_status as a string -- builds a state with a name
   * and nothing else. Such instances were therefore invisible to the querier
   * and never ran.
   * </p>
   *
   * <p>
   * Resolved here for the same reason the model is: the lifecycle is already
   * held by this queue, and doing it once at the boundary fixes every
   * repository rather than asking each to persist something it does not own.
   * </p>
   */
  private void resolveStateCategory(WorkflowInstance instance) {
    WorkflowState state = instance.getState();
    if (state == null || state.getCategory() != null || state.getName() == null) {
      return;
    }

    try {
      WorkflowLifecycle cycle = instance.getParentChildWorkflow() != null
          ? lifecycle.getLifecycleForWorkflow(instance.getParentChildWorkflow())
          : null;
      if (cycle == null) {
        cycle = lifecycle.getDefaultLifecycle();
      }
      if (cycle == null) {
        return;
      }

      WorkflowState known = cycle.getStateByName(state.getName());
      if (known != null && known.getCategory() != null) {
        state.setCategory(known.getCategory());
        LOG.log(Level.FINE, "Instance: [" + instance.getId() + "] state ["
            + state.getName() + "] carried no category; resolved ["
            + known.getCategory().getName() + "] from the lifecycle");
      } else {
        LOG.log(Level.FINE, "Instance: [" + instance.getId() + "] is in state ["
            + state.getName() + "], which the lifecycle does not define");
      }
    } catch (Exception e) {
      LOG.log(Level.SEVERE, "Unable to resolve the lifecycle category for state ["
          + state.getName() + "] on instance: [" + instance.getId() + "]", e);
    }
  }

  private void ensureExecutionType(WorkflowInstance instance) {
    ParentChildWorkflow workflow = instance.getParentChildWorkflow();
    if (workflow == null || workflow.getGraph() == null) {
      return;
    }
    String executionType = workflow.getGraph().getExecutionType();
    if (executionType == null || executionType.equals("")) {
      workflow.getGraph().setExecutionType(this.defaultExecutionType);
      LOG.log(Level.FINE, "Workflow instance: [" + instance.getId()
          + "] carried no execution type; defaulting to ["
          + this.defaultExecutionType + "]");
    }
  }

  /**
   * Builds a processor that runs one condition.
   *
   * A condition executes as a task: ConditionTaskInstance evaluates it and
   * throws when the answer is false, which the runner records as a failure.
   * The instance is persisted like any other, so the querier finds it and runs
   * it; what makes it a gate rather than just more work is that the processors
   * it governs hold a reference to it.
   *
   * @param parent
   *          The instance the condition belongs to.
   * @param cond
   *          The condition to run.
   * @param kind
   *          The kind of generated workflow, for its id.
   * @param existing
   *          What the parent has left to take back, by generated workflow id.
   * @return The processor for that condition.
   */
  private WorkflowProcessor buildConditionProcessor(WorkflowInstance parent,
      WorkflowCondition cond, String kind,
      Map<String, Deque<String>> existing) {
    return buildConditionProcessor(parent, cond, kind, parent
        .getParentChildWorkflow().getId(), "Condition Workflow-", existing);
  }

  /**
   * Builds the processor for one condition of <code>parent</code>.
   *
   * <p>
   * Every condition sub-workflow is built here, whatever it guards. There
   * used to be four copies of this, one per place a condition can be
   * attached, and the two under a task omitted {@link #shareContext} -- so a
   * task-level condition was evaluated against an empty context and any
   * condition that reads what the workflow is working on held forever. The
   * copies were identical apart from the generated id and the name, which is
   * why the omission was invisible; those two are parameters now and there is
   * one copy.
   * </p>
   *
   * @param parent
   *          The instance the condition belongs to, whose context the
   *          condition is evaluated against.
   * @param cond
   *          The condition to build a processor for.
   * @param kind
   *          The kind of generated workflow, for its id.
   * @param ownerId
   *          What the generated id names as the condition's owner.
   * @param namePrefix
   *          Prepended to the condition's name to name the workflow.
   * @param existing
   *          What the parent has left to take back, by generated workflow id.
   * @return The {@link WorkflowProcessor} for the condition.
   */
  private WorkflowProcessor buildConditionProcessor(WorkflowInstance parent,
      WorkflowCondition cond, String kind, String ownerId, String namePrefix,
      Map<String, Deque<String>> existing) {
    String workflowId = generatedId(kind, ownerId, cond.getConditionId());
    WorkflowProcessor earlier = takeBack(parent, existing, workflowId);
    if (earlier != null) {
      return earlier;
    }

    WorkflowInstance instance = new WorkflowInstance();
    instance.setParentInstanceId(parent.getId());
    instance.setState(lifecycle.getDefaultLifecycle().createState("Null",
        "initial", "Condition created for workflow instance: ["
            + parent.getId() + "]"));
    instance.setPriority(parent.getPriority());
    shareContext(parent, instance);

    WorkflowTask conditionTask = toConditionTask(cond);
    instance.setCurrentTaskId(conditionTask.getTaskId());
    Graph condGraph = new Graph();
    condGraph.setExecutionType("condition");
    condGraph.setCond(cond);
    condGraph.setTask(conditionTask);
    ParentChildWorkflow workflow = new ParentChildWorkflow(condGraph);
    workflow.setId(workflowId);
    workflow.setName(namePrefix + cond.getConditionName());
    workflow.getTasks().add(conditionTask);
    instance.setParentChildWorkflow(workflow);
    this.addToModelRepo(workflow);
    persist(instance);

    WorkflowProcessor condProcessor = fromWorkflowInstance(instance);
    synchronized (processorCache) {
      processorCache.put(instance.getId(), condProcessor);
    }
    return condProcessor;
  }

  /**
   * Gives a sub-instance the context its parent is carrying.
   *
   * A workflow's tasks are run as sub-instances built here, and each one used
   * to be constructed with a fresh, empty Metadata. Nothing ever copied the
   * parent's context into them, so metadata handed to startWorkflow never
   * reached a task, and nothing a task wrote was visible to the task after it:
   * every task ran against an empty context and its output went nowhere.
   *
   * The same object is shared rather than copied, which is what a shared
   * context means and matches how the ThreadPool engine has always carried one
   * Metadata for the life of an instance. Writes therefore flow in both
   * directions, which is what makes a sequential workflow able to pass work
   * along.
   *
   * @param parent
   *          The instance the sub-instance was derived from.
   * @param child
   *          The sub-instance being built.
   */
  private void shareContext(WorkflowInstance parent, WorkflowInstance child) {
    if (parent.getSharedContext() == null) {
      parent.setSharedContext(new Metadata());
    }
    child.setSharedContext(parent.getSharedContext());
  }

  /**
   * Should return the list of available, Queued, {@link WorkflowProcessor}s.
   * 
   * @return the list of available, Queued, {@link WorkflowProcessor}s.
   */
  public synchronized List<WorkflowProcessor> getProcessors() {
    // Ask the repository for the instances that are not done, rather than
    // paging through everything and discarding the finished ones here. Once a
    // deployment has run for a while the done instances outnumber the live
    // ones, and a page of them yields no runnable work at all.
    List<WorkflowInstance> instances;
    try {
      instances = (List<WorkflowInstance>) (List<?>) repo
          .getWorkflowInstancesNotByCategory("done");
    } catch (Exception e) {
      LOG.log(Level.SEVERE, e.getMessage());
      LOG.log(Level.WARNING, "Unable to load workflow processors: Message: "
          + e.getMessage());
      return null;
    }

    List<WorkflowProcessor> processors = new Vector<WorkflowProcessor>(
        instances != null ? instances.size() : 0);
    for (WorkflowInstance inst : instances) {
      // Before the test below, not after it. A repository may return an
      // instance whose state carries only a name -- the JDBC one always does,
      // since the schema stores the status as a string -- and the category is
      // the lifecycle's to supply, not the repository's. Resolving it after
      // the test would never run, because the test is what rejects it.
      resolveModelFromRepository(inst);
      resolveStateCategory(inst);

      // Retained as a guard: an instance with no state cannot be categorised,
      // and repositories are free to return those from the excluding query.
      if (inst.getState() != null && inst.getState().getCategory() != null
          && !inst.getState().getCategory().getName().equals("done")) {
        WorkflowProcessor processor;
        try {
          processor = fromWorkflowInstance(inst);
        } catch (Exception e) {
          LOG.log(Level.SEVERE, e.getMessage());
          LOG.log(Level.WARNING,
              "Unable to convert workflow instance: [" + inst.getId()
                  + "] into WorkflowProcessor: Message: " + e.getMessage());
          continue;
        }
        if (processor != null) {
          processors.add(processor);
        }
      }
    }

    return processors;
  }
  

  public synchronized void persist(WorkflowInstance inst) {
    try {
      if (inst.getId() == null || (inst.getId().equals(""))) {
        // we have to persist it by adding it
        // rather than updating it
        repo.addWorkflowInstance(inst);
      } else {
        // persist by update
        repo.updateWorkflowInstance(inst);
      }
    } catch (InstanceRepositoryException e) {
      LOG.log(Level.SEVERE, e.getMessage());
      LOG.log(Level.WARNING,
          "Unable to update workflow instance: [" + inst.getId()
              + "] with status: [" + inst.getState().getName() + "]: Message: "
              + e.getMessage());
    }
  }  

  /** Builds the processor, and the instance, for one task of a workflow. */
  private WorkflowProcessor buildTaskProcessor(WorkflowInstance inst,
      WorkflowTask task, String workflowId) {
    WorkflowInstance instance = new WorkflowInstance();
    instance.setParentInstanceId(inst.getId());
    WorkflowState taskWorkflowState = lifecycle.getDefaultLifecycle()
        .createState(
            "Null",
            "initial",
            "Sub Task Workflow created by Workflow Processor Queue for workflow instance: "
                + "[" + inst.getId() + "]");
    instance.setState(taskWorkflowState);
    instance.setPriority(inst.getPriority());
    shareContext(inst, instance);
    instance.setCurrentTaskId(task.getTaskId());
    Graph taskGraph = new Graph();
    taskGraph.setExecutionType("task");
    taskGraph.setTask(task);
    ParentChildWorkflow workflow = new ParentChildWorkflow(taskGraph);
    workflow.setId(workflowId);
    workflow.setName("Task Workflow-" + task.getTaskName());
    workflow.getTasks().add(task);
    workflow.getGraph().setTask(task);
    instance.setParentChildWorkflow(workflow);
    this.addToModelRepo(workflow);
    persist(instance);
    return fromWorkflowInstance(instance);
  }

  private WorkflowProcessor fromWorkflowInstance(WorkflowInstance inst) {
    WorkflowProcessor processor = null;
    if (processorCache.containsKey(inst.getId())) {
      return processorCache.get(inst.getId());
    } else {
      // Convert here, at this engine's boundary, rather than requiring the
      // repository to have produced a graph.
      resolveModelFromRepository(inst);
      resolveStateCategory(inst);
      ensureExecutionType(inst);
      if (inst.getParentChildWorkflow().getGraph() == null) {
        LOG.log(Level.SEVERE,
            "Unable to process Graph for workflow instance: [" + inst.getId()
                + "]");
        return null;
      }

      if (isCompositeProcessor(inst)) {
        EarlierDynamicWorkflows.Earlier earlier = earlierDynamic.find(inst
            .getParentChildWorkflow().getId());
        boolean resuming = earlier != null;
        if (resuming && !earlier.isComplete()) {
          // Finishing it could report a success it did not have, and nothing
          // will ever say which tasks are missing.
          LOG.log(Level.WARNING, "Instance: [" + inst.getId() + "] of dynamic "
              + "workflow [" + inst.getParentChildWorkflow().getId() + "] was "
              + "interrupted before all of its tasks were stored");
          inst.setState(getLifecycle(inst.getParentChildWorkflow())
              .createState("Failure", "done", "Interrupted before all of its "
                  + "tasks were stored, so it cannot be finished."));
          persist(inst);
          return null;
        }

        processor = getProcessorFromInstanceGraph(inst, lifecycle);
        WorkflowState processorState = getLifecycle(
            inst.getParentChildWorkflow()).createState(
            "Loaded",
            "initial",
            "Sequential Workflow instance with id: [" + inst.getId()
                + "] loaded by processor queue.");
        inst.setState(processorState);

        // A run that was interrupted has instances already. Those of a dynamic
        // workflow are found by its id, which also finds the ones stored
        // before instances recorded their parent.
        Map<String, Deque<String>> existing = resuming ? earlier
            .getInstanceIds() : this.earlierInstances.createdFor(inst.getId());
        if (!resuming) {
          // Stored as Loaded until its tasks are stored too, which is how a
          // run interrupted in between is recognised. One being resumed has
          // them, and must not be taken for one that may not.
          persist(inst);
        }

        // handle its pre-conditions
        // Collected as they are built so that the tasks they guard can be
        // told what governs them. A task is discovered from the instance
        // repository on its own, so its parent is not on the path when the
        // querier decides whether to run it.
        List<WorkflowProcessor> gatingConditions =
            new Vector<WorkflowProcessor>();
        for (WorkflowCondition cond : inst.getParentChildWorkflow()
            .getPreConditions()) {
          WorkflowProcessor subProcessor = buildConditionProcessor(inst, cond,
              PRE_COND_WORKFLOW, inst.getParentChildWorkflow().getId(),
              "Pre Condition Workflow-", existing);
          // Every condition is persisted as an instance of its own and the
          // querier offers each non-done instance independently, so conditions
          // have always been evaluated all at once no matter what their block
          // asked for. A block that asked to be sequential gets each condition
          // gated on the one before it, using the same prerequisite mechanism
          // that gates a task on its conditions. A block that said nothing is
          // left exactly as it was.
          if (Workflow.SEQUENTIAL_CONDITIONS.equalsIgnoreCase(inst
              .getParentChildWorkflow().getPreConditionExecutionType())
              && !gatingConditions.isEmpty()) {
            subProcessor.setPrerequisites(Collections
                .singletonList(gatingConditions.get(gatingConditions.size() - 1)));
          }
          processor.getSubProcessors().add(subProcessor);
          gatingConditions.add(subProcessor);
          // The parent listens to the child, so a child finishing is acted on
          // at once instead of on the querier's next pass. The parent still
          // recomputes from all its children when it reacts, so a lost
          // notification costs latency rather than correctness.
          subProcessor.getListeners().add(processor);
        }

        // handle its tasks
        List<WorkflowProcessor> taskProcessors =
            new Vector<WorkflowProcessor>();
        boolean sequential = inst.getParentChildWorkflow().getGraph() != null
            && "sequential".equals(inst.getParentChildWorkflow().getGraph()
                .getExecutionType());
        WorkflowProcessor previousTask = null;
        for (WorkflowTask task : inst.getParentChildWorkflow().getTasks()) {
          String taskWorkflowId = generatedId(TASK_WORKFLOW, inst
              .getParentChildWorkflow().getId(), task.getTaskId());
          WorkflowProcessor subProcessor = takeBack(inst, existing,
              taskWorkflowId);
          if (subProcessor == null) {
            subProcessor = buildTaskProcessor(inst, task, taskWorkflowId);
          }
          processor.getSubProcessors().add(subProcessor);
          // What the workflow's conditions say applies to its tasks. The
          // check is already written -- TaskProcessor will not offer itself
          // as runnable while passedPreConditions is false -- and until now
          // there was simply nothing for it to check, so a condition ran
          // beside the task it was supposed to guard and gated nothing.
          // Conditions written on the task itself gate it too, alongside the
          // workflow's. Nothing used to build these at all, which is why a
          // task-level condition was never so much as evaluated.
          List<WorkflowProcessor> taskGates =
              new Vector<WorkflowProcessor>(gatingConditions);
          for (Object taskCondObj : task.getConditions()) {
            WorkflowCondition taskCond = (WorkflowCondition) taskCondObj;
            WorkflowProcessor condProcessor = buildConditionProcessor(inst,
                taskCond, "task-cond-workflow", existing);
            processor.getSubProcessors().add(condProcessor);
            condProcessor.getListeners().add(processor);
            taskGates.add(condProcessor);
          }
          // In a sequential workflow, the task before this one gates it.
          //
          // The parent decides what to hand out, but it is not the only thing
          // handing work out: every task is persisted as an instance of its
          // own and the querier finds each one independently, so the parent's
          // ordering governs nothing once they exist. Sequential meant only
          // that the tasks were created in order, and they then all ran at
          // once -- a pipeline of four phases started all four within two
          // seconds, each reading what the one before it had not yet
          // produced.
          //
          // The mechanism is the one already used to make a sequential block
          // of conditions run in order: a prerequisite the querier honours
          // wherever it finds the instance.
          if (sequential && previousTask != null) {
            taskGates.add(previousTask);
          }
          subProcessor.setPrerequisites(taskGates);
          previousTask = subProcessor;
          taskProcessors.add(subProcessor);
          // The parent listens to the child, so a child finishing is acted on
          // at once instead of on the querier's next pass. The parent still
          // recomputes from all its children when it reacts, so a lost
          // notification costs latency rather than correctness.
          subProcessor.getListeners().add(processor);
        }

        // handle its post conditions
        // Gated on the tasks, so they run after the work rather than beside
        // it. A post-condition exists to judge what the tasks produced, so one
        // evaluated while they are still running is judging nothing.
        List<WorkflowProcessor> postConditions =
            new Vector<WorkflowProcessor>();
        boolean postSequential = Workflow.SEQUENTIAL_CONDITIONS
            .equalsIgnoreCase(inst.getParentChildWorkflow()
                .getPostConditionExecutionType());
        for (WorkflowCondition cond : inst.getParentChildWorkflow()
            .getPostConditions()) {
          WorkflowProcessor condProcessor = buildConditionProcessor(inst, cond,
              POST_COND_WORKFLOW, existing);
          // The tasks, plus -- when the block asked to be sequential -- the
          // post-condition before this one. See the note on the pre-conditions.
          List<WorkflowProcessor> gates =
              new Vector<WorkflowProcessor>(taskProcessors);
          if (postSequential && !postConditions.isEmpty()) {
            gates.add(postConditions.get(postConditions.size() - 1));
          }
          condProcessor.setPrerequisites(gates);
          postConditions.add(condProcessor);
          processor.getSubProcessors().add(condProcessor);
          condProcessor.getListeners().add(processor);
        }

      } else {
        // it's not a composite workflow, and it's either just a task processor
        // or a condition processor
        if (inst.getParentChildWorkflow().getGraph().getExecutionType()
            .equals("task")) {
          processor = new TaskProcessor(lifecycle, inst);
          WorkflowState taskProcessorState = getLifecycle(
              inst.getParentChildWorkflow()).createState(
              "Loaded",
              "initial",
              "Task Workflow instance with id: [" + inst.getId()
                  + "] loaded by processor queue.");
          inst.setState(taskProcessorState);

          Map<String, Deque<String>> existing = this.earlierInstances
              .createdFor(inst.getId());

          // handle its pre-conditions
          for (WorkflowCondition cond : inst.getParentChildWorkflow()
              .getGraph().getTask().getPreConditions()) {
            processor.getSubProcessors().add(
                buildConditionProcessor(inst, cond, PRE_COND_WORKFLOW, inst
                    .getParentChildWorkflow().getGraph().getTask().getTaskId(),
                    "Task Pre Condition Workflow-", existing));
          }

          // handle its post-conditions
          for (WorkflowCondition cond : inst.getParentChildWorkflow()
              .getGraph().getTask().getPostConditions()) {
            processor.getSubProcessors().add(
                buildConditionProcessor(inst, cond, POST_COND_WORKFLOW, inst
                    .getParentChildWorkflow().getGraph().getTask().getTaskId(),
                    "Task Post Condition Workflow-", existing));
          }

        } else if (inst.getParentChildWorkflow().getGraph().getExecutionType()
            .equals("condition")) {
          processor = new ConditionProcessor(lifecycle, inst);
          WorkflowState condProcessorState = getLifecycle(
              inst.getParentChildWorkflow()).createState(
              "Loaded",
              "initial",
              "Condition Workflow instance with id: [" + inst.getId()
                  + "] loaded by processor queue.");
          inst.setState(condProcessorState);
        }
        persist(inst);
      }

      synchronized (processorCache) {
        processorCache.put(inst.getId(), processor);
      }
      return processor;
    }

  }
  
  private synchronized void addTaskToModelRepo(WorkflowTask task){
    if(modelRepo != null){
      try{
        modelRepo.addTask(task);
      }
      catch(RepositoryException e){
        LOG.log(Level.SEVERE, e.getMessage());
      }
    }
  }

  private synchronized void addToModelRepo(Workflow workflow) {
    if (modelRepo != null) {
      try {
        modelRepo.addWorkflow(workflow);
      } catch (RepositoryException e) {
        LOG.log(Level.SEVERE, e.getMessage());
      }
    }
  }

  private WorkflowLifecycle getLifecycle(Workflow workflow) {
    return lifecycle.getLifecycleForWorkflow(workflow) != null ? lifecycle
        .getLifecycleForWorkflow(workflow) : lifecycle.getDefaultLifecycle();
  }

  private boolean isCompositeProcessor(WorkflowInstance instance) {
    if (instance.getParentChildWorkflow().getGraph() != null
        && instance.getParentChildWorkflow().getGraph().getExecutionType() != null
        && !instance.getParentChildWorkflow().getGraph().getExecutionType()
            .equals("")) {
      return instance.getParentChildWorkflow().getGraph().getExecutionType()
          .equals("parallel")
          || instance.getParentChildWorkflow().getGraph().getExecutionType()
              .equals("sequential");
    } else {
      // we don't have a Graph to work with, so we'll default to whether or not
      // so we'll assume this is a workflow instance delivered to us by the
      // instRep
      // which doesn't understand Graphs yet (TODO: make instRep understand
      // graphs
      // and persist them)
      // so the simple solution is to check whether or not the ID starts with
      // task-workflow or pre-cond or post-cond
      return !(instance.getParentChildWorkflow().getId()
          .startsWith("task-workflow")
          || instance.getParentChildWorkflow().getId().startsWith("pre-cond") || instance
          .getParentChildWorkflow().getId().startsWith("post-cond"));
    }
  }

  private WorkflowProcessor getProcessorFromInstanceGraph(
      WorkflowInstance instance, WorkflowLifecycleManager lifecycle) {
    Graph graph = instance.getParentChildWorkflow().getGraph();
    if (graph != null && graph.getExecutionType() != null
        && graph.getExecutionType().equals("sequential")) {
      return new SequentialProcessor(lifecycle, instance);
    } else {
      return new ParallelProcessor(lifecycle, instance);
    }
  }
  
  /**
   * Describes the task that stands in for a condition, whether or not this
   * queue has run it. Nothing is added to the model repository.
   *
   * @return the task, or null if no condition's stand-in goes by this id
   */
  public WorkflowTask describeStandIn(String taskId) throws RepositoryException {
    String conditionId = ConditionTaskInstance.conditionIdFor(taskId);
    if (conditionId == null || modelRepo == null) {
      return null;
    }
    WorkflowCondition cond = modelRepo.getWorkflowConditionById(conditionId);
    if (cond == null) {
      return null;
    }
    WorkflowTask standIn = toConditionTask(cond, false);
    return taskId.equals(standIn.getTaskId()) ? standIn : null;
  }

  private WorkflowTask toConditionTask(WorkflowCondition cond){
    return toConditionTask(cond, true);
  }

  private synchronized WorkflowTask toConditionTask(WorkflowCondition cond,
      boolean register){
    String taskId = ConditionTaskInstance.taskIdFor(cond.getConditionId()); // TODO: this is incompat with DataSourceWorkflowRepository
    WorkflowTask condTask = safeGetTaskById(taskId);
    if(condTask != null && !ConditionTaskInstance.isStandIn(condTask)) {
      // A workflow defines a task by this name. Reusing it would run that task
      // in place of the condition, so the stand-in goes by another.
      taskId = ConditionTaskInstance.reservedTaskIdFor(cond.getConditionId());
      condTask = safeGetTaskById(taskId);
    }
    if(condTask != null) {
      return condTask;
    }
    condTask = new WorkflowTask();
    condTask.setTaskId(taskId);
    condTask.setTaskInstanceClassName(ConditionTaskInstance.class.getCanonicalName());
    condTask.setTaskName(cond.getConditionName()+" Task");
    WorkflowTaskConfiguration config = new WorkflowTaskConfiguration();
    config.getProperties().putAll(cond.getCondConfig().getProperties());
    // this one is a special one that will be removed by the ConditionTaskInstance class
    config.addConfigProperty("ConditionClassName", cond.getConditionInstanceClassName()); 
    condTask.setTaskConfig(config);
    if(register) {
      this.addTaskToModelRepo(condTask);
    }
    return condTask;
  }
  
  private WorkflowTask safeGetTaskById(String taskId){
    WorkflowTask task = null;
      try{
        if((task = this.modelRepo.getTaskById(taskId)) != null){
          return task;
        }
      }
      catch(RepositoryException e){
        LOG.log(Level.SEVERE, e.getMessage());
      }
    
    return null;
  }

}
