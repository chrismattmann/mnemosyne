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

package org.apache.oodt.cas.workflow.engine.runner;

//OODT imports
import java.io.IOException;
import org.apache.oodt.cas.resource.structs.Job;
import org.apache.oodt.cas.resource.structs.JobStatus;
import org.apache.oodt.cas.resource.structs.exceptions.JobExecutionException;
import org.apache.oodt.cas.resource.structs.exceptions.JobRepositoryException;
import org.apache.oodt.cas.resource.system.ResourceManagerClient;
import org.apache.oodt.cas.resource.system.rpc.ResourceManagerFactory;
import org.apache.oodt.cas.workflow.engine.processor.TaskProcessor;
import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowLifecycle;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowState;
import org.apache.oodt.cas.workflow.metadata.CoreMetKeys;
import org.apache.oodt.cas.workflow.structs.TaskJobInput;
import org.apache.oodt.cas.workflow.structs.WorkflowStatus;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;

//JDK imports
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * Submits a {@link WorkflowTask} to the Resource Manager.
 *
 * Unlike {@link AsynchronousLocalEngineRunner}, which runs a task in a local
 * thread and can therefore mark it complete when that thread returns, this
 * runner hands the task to the Resource Manager and returns immediately. The
 * job outlives the call, so completion has to be observed rather than awaited:
 * submitted jobs are tracked and polled on a background monitor, which moves
 * the owning {@link org.apache.oodt.cas.workflow.structs.WorkflowInstance}
 * to its terminal state and persists it.
 *
 * @author mattmann
 * @version $Revision$
 *
 */
public class ResourceRunner extends AbstractEngineRunnerBase implements CoreMetKeys,
    WorkflowStatus {

  private static final Logger LOG = Logger.getLogger(ResourceRunner.class
      .getName());

  protected static final String DEFAULT_QUEUE_NAME = "high";

  /**
   * How often the monitor asks the Resource Manager whether outstanding jobs
   * have finished.
   */
  protected static final long DEFAULT_POLL_INTERVAL_SECONDS = 5;

  /**
   * Used when the Resource Manager cannot report its queue capacity. Allowing
   * a single outstanding submission keeps the engine moving without flooding a
   * resource manager whose capacity is unknown.
   */
  protected static final int UNKNOWN_CAPACITY_SLOTS = 1;

  protected ResourceManagerClient rClient;

  /**
   * Jobs submitted but not yet observed to finish, keyed by resource manager
   * job id. Concurrent because the monitor reads it while the engine's
   * TaskRunner thread submits into it.
   */
  private final Map<String, TaskProcessor> outstandingJobs;
  /** Polls spent waiting for a status the resource manager will not report. */
  private final Map<String, Integer> unreadableStatusPolls;

  private final ScheduledExecutorService monitor;

  /**
   * Most recently submitted job. Retained for {@link #stopJob(String)}, which
   * predates multi-job tracking.
   */
  private String currentJobId;

  public ResourceRunner(URL resUrl, WorkflowInstanceRepository instRep) {
    this(resUrl, instRep, DEFAULT_POLL_INTERVAL_SECONDS);
  }

  public ResourceRunner(URL resUrl, WorkflowInstanceRepository instRep,
      long pollIntervalSeconds) {
    // Obtained from the factory rather than constructed directly, so the
    // runner speaks whichever transport the Resource Manager is configured
    // for. Hardcoding the XML-RPC client here meant this runner could not
    // talk to an Avro resource manager at all.
    this(ResourceManagerFactory.getResourceManagerClient(resUrl), instRep,
        pollIntervalSeconds);
  }

  /**
   * Takes an already-built client, so the runner can be exercised against a
   * stand-in Resource Manager rather than requiring a live one.
   */
  public ResourceRunner(ResourceManagerClient rClient,
      WorkflowInstanceRepository instRep, long pollIntervalSeconds) {
    super();
    this.rClient = rClient;
    this.instRep = instRep;
    this.outstandingJobs = new ConcurrentHashMap<String, TaskProcessor>();
    this.unreadableStatusPolls = new ConcurrentHashMap<String, Integer>();
    this.monitor = Executors.newSingleThreadScheduledExecutor(runnable -> {
      Thread t = new Thread(runnable, "ResourceRunner-job-monitor");
      t.setDaemon(true);
      return t;
    });
    this.monitor.scheduleWithFixedDelay(new JobMonitor(), pollIntervalSeconds,
        pollIntervalSeconds, TimeUnit.SECONDS);
  }

  /* (non-Javadoc)
   * @see org.apache.oodt.cas.workflow.engine.runner.EngineRunner#execute(org.apache.oodt.cas.workflow.engine.processor.TaskProcessor)
   */
  @Override
  public void execute(TaskProcessor taskProcessor) {
    Job workflowTaskJob = new Job();
    WorkflowTask workflowTask = getTaskFromProcessor(taskProcessor);
    workflowTaskJob.setName(workflowTask.getTaskId());
    workflowTaskJob
        .setJobInstanceClassName("org.apache.oodt.cas.workflow.structs.TaskJob");
    workflowTaskJob
        .setJobInputClassName("org.apache.oodt.cas.workflow.structs.TaskJobInput");
    workflowTaskJob.setLoadValue(2);
    workflowTaskJob.setQueueName(workflowTask.getTaskConfig().getProperty(
        QUEUE_NAME) != null ? workflowTask.getTaskConfig().getProperty(
        QUEUE_NAME) : DEFAULT_QUEUE_NAME);

    if (workflowTask.getTaskConfig().getProperty(TASK_LOAD) != null) {
      workflowTaskJob.setLoadValue(Integer.valueOf(workflowTask.getTaskConfig()
          .getProperty(TASK_LOAD)));
    }

    // Before the context is read, not after: the shared context is what
    // travels to the node, and the keys stamped here are the ones a task
    // cannot start without. AsynchronousLocalEngineRunner has always called
    // this; ResourceRunner inherited it and never did, so a task that ran
    // locally failed remotely with "Must specify WorkflowInstId" from
    // PGETaskInstance -- which is most of what a deployment runs.
    stampTaskMetadata(taskProcessor, workflowTask);
    forgetLastAttempt(taskProcessor.getWorkflowInstance());

    TaskJobInput in = new TaskJobInput();
    in.setDynMetadata(taskProcessor.getWorkflowInstance().getSharedContext());
    in.setTaskConfig(workflowTask.getTaskConfig());
    in.setWorkflowTaskInstanceClassName(workflowTask.getTaskInstanceClassName());

    try {
      String jobId = rClient.submitJob(workflowTaskJob, in);
      this.currentJobId = jobId;
      if (jobId != null) {
        this.outstandingJobs.put(jobId, taskProcessor);
        LOG.log(Level.INFO, "Submitted task: [" + workflowTask.getTaskName()
            + "] for instance id: ["
            + taskProcessor.getWorkflowInstance().getId()
            + "] to the resource manager as job: [" + jobId + "]");
      } else {
        // A null job id means the submission was not accepted. Without this
        // the task would sit in the running category forever, because no job
        // exists for the monitor to observe.
        failTask(taskProcessor, workflowTask,
            "Resource manager returned no job id for task: ["
                + workflowTask.getTaskName() + "]");
      }
    } catch (JobExecutionException e) {
      LOG.log(Level.WARNING,
          "Job execution exception using resource manager to execute job: Message: "
              + e.getMessage());
      failTask(taskProcessor, workflowTask,
          "Unable to submit task: [" + workflowTask.getTaskName()
              + "] to the resource manager: Message: " + e.getMessage());
    }
  }

  /*
   * (non-Javadoc)
   *
   * @see org.apache.oodt.cas.workflow.engine.EngineRunner#shutdown()
   */
  @Override
  public void shutdown() {
    this.monitor.shutdownNow();
    this.outstandingJobs.clear();
    // The runner owns this client for its whole life and never released it.
    if (this.rClient != null) {
      try {
        this.rClient.close();
      } catch (IOException e) {
        LOG.log(Level.WARNING, "Unable to close resource manager client: "
            + e.getMessage());
      }
    }
  }

  /* (non-Javadoc)
   * @see org.apache.oodt.cas.workflow.engine.runner.EngineRunner#hasOpenSlots(org.apache.oodt.cas.workflow.engine.processor.TaskProcessor)
   */
  @Override
  public boolean hasOpenSlots(TaskProcessor taskProcessor) {
    try {
      int capacity = rClient.getJobQueueCapacity();
      int queued = rClient.getJobQueueSize();
      if (capacity <= 0) {
        // Capacity unknown or unreported; fall back rather than refusing all
        // work, which is what made this runner unusable.
        return this.outstandingJobs.size() < UNKNOWN_CAPACITY_SLOTS;
      }
      return queued < capacity;
    } catch (JobRepositoryException e) {
      LOG.log(Level.WARNING,
          "Unable to read resource manager queue capacity: Message: "
              + e.getMessage());
      return false;
    }
  }

  /* (non-Javadoc)
   * @see org.apache.oodt.cas.workflow.engine.runner.EngineRunner#setInstanceRepository(org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository)
   */
  @Override
  public void setInstanceRepository(WorkflowInstanceRepository instRep) {
    this.instRep = instRep;
  }

  /**
   * Number of jobs submitted and not yet observed to finish.
   */
  protected int getOutstandingJobCount() {
    return this.outstandingJobs.size();
  }

  /**
   * Move a task to Executing once the Resource Manager has actually placed it
   * on a node.
   *
   * <p>
   * Nothing set this for a task. A task went to WaitingOnResources when it was
   * handed to a runner and stayed there until it finished, so "queued, waiting
   * for a free node" and "running on the GPU right now" were the same state.
   * The Resource Manager would show both nodes saturated while the Workflow
   * Manager, OPSUI and Gloss all reported nothing executing, and there was no
   * way to tell from the workflow side how much of a run was actually moving.
   * </p>
   *
   * <p>
   * Taken from what the Resource Manager reports rather than set at
   * submission, because a submitted job may sit in its queue. Marking it
   * Executing on acceptance would trade one wrong answer for another, with
   * every queued task claiming to run.
   * </p>
   */
  private void markExecuting(TaskProcessor taskProcessor, String jobId) {
    WorkflowState current = taskProcessor.getWorkflowInstance().getState();
    if (current != null && "Executing".equals(current.getName())) {
      return;
    }
    WorkflowLifecycle lifecycle = getLifecycle(taskProcessor);
    WorkflowState state = lifecycle.createState("Executing", "running",
        "Resource manager job: [" + jobId + "] placed on a node");
    // What is about to be saved is this runner's copy, so it takes on the start
    // the node has recorded first. A node that has not got that far yet writes
    // its own over this one.
    WorkflowInstance instance = taskProcessor.getWorkflowInstance();
    adoptTimesWrittenByTheNode(instance);
    if (isBlank(instance.getCurrentTaskStartDateTimeIsoStr())) {
      recordTaskStart(instance);
    }
    taskProcessor.setState(state);
    persist(instance);
  }

  /**
   * Whether the Resource Manager has this job running on a node.
   *
   * <p>
   * EXECUTED only. SCHEDULED sounds like the same thing and is not: the job
   * queue sets it when a job is taken off the queue to be considered, and the
   * scheduler puts the job back if no node has room for it. EXECUTED is set by
   * the batch manager immediately before the blocking call that runs the job,
   * so it is the first moment a node is actually working on it.
   * </p>
   *
   * <p>
   * Counting SCHEDULED reported 374 tasks executing against 16 processes
   * actually running, because the state is recorded once and never revised: a
   * task briefly dequeued and put back kept the label for the rest of the run.
   * A status that overstates what is happening is worse than the
   * WaitingOnResources it replaced, which at least never claimed anything.
   * </p>
   */
  static boolean isOnANode(String status) {
    return JobStatus.EXECUTED.equals(status);
  }

  /**
   * The job's status, or null if it could not be read. Null means "ask again
   * next pass", never "something has changed".
   */
  protected String safeGetJobStatus(String jobId) {
    try {
      Job job = rClient.getJobInfo(jobId);
      return job != null ? job.getStatus() : null;
    } catch (Exception e) {
      LOG.log(Level.FINE, "Could not read status for job: [" + jobId
          + "]: Message: " + e.getMessage());
      return null;
    }
  }

  protected boolean safeCheckJobComplete(String jobId) {
    try {
      return rClient.isJobComplete(jobId);
    } catch (Exception e) {
      LOG.log(Level.WARNING, "Exception checking completion status for job: ["
          + jobId + "]: Messsage: " + e.getMessage());
      return false;
    }
  }

  protected boolean stopJob(String jobId) {
    if (this.rClient != null && jobId != null) {
      if (!this.rClient.killJob(jobId)) {
        LOG.log(Level.WARNING, "Attempt to kill " + "current resmgr job: ["
            + jobId + "]: failed");
        return false;
      } else {
        this.outstandingJobs.remove(jobId);
        return true;
      }
    } else {
      return false;
    }
  }

  /**
   * Moves a task to its terminal state and persists the owning instance,
   * mirroring what {@link AsynchronousLocalEngineRunner} does when a local
   * task returns.
   */
  private void completeTask(TaskProcessor taskProcessor, String msg) {
    adoptMetadataWrittenByTheNode(taskProcessor);
    settleTimes(taskProcessor.getWorkflowInstance());
    WorkflowLifecycle lifecycle = getLifecycle(taskProcessor);
    WorkflowState state = lifecycle.createState("ExecutionComplete",
        "transition", msg);
    taskProcessor.setState(state);
    persist(taskProcessor.getWorkflowInstance());
  }

  /**
   * Take back what the node wrote while the task was away.
   *
   * <p>The processor holds a copy of the instance read before the job was
   * submitted. While the task runs elsewhere, TaskJob on that node writes to
   * the same instance through the workflow manager: the node it actually ran
   * on, and its task start and end times. Those updates land in the
   * repository, not in this copy -- and persisting this copy afterwards puts
   * the pre-dispatch values back over them.</p>
   *
   * <p>ProcessingNode is where it showed: an instance that ran on a compute
   * node kept reporting the manager's own host, because the correction was
   * written and then overwritten a moment later. The node is the authority on
   * what happened to a task it ran, so its keys win here.</p>
   *
   * <p>Only the shared context is taken. State belongs to this runner, which
   * is about to set it.</p>
   */
  private void adoptMetadataWrittenByTheNode(TaskProcessor taskProcessor) {
    WorkflowInstance mine = taskProcessor.getWorkflowInstance();
    if (instRep == null || mine == null || mine.getId() == null) {
      return;
    }
    try {
      WorkflowInstance stored = instRep.getWorkflowInstanceById(mine.getId());
      if (stored == null || stored.getSharedContext() == null) {
        return;
      }
      Metadata context = mine.getSharedContext();
      if (context == null) {
        context = new Metadata();
        mine.setSharedContext(context);
      }
      context.replaceMetadata(stored.getSharedContext());
    } catch (Exception e) {
      // Worth saying, not worth failing the task over: the work is done and
      // the instance still advances, it just reports the pre-dispatch values.
      LOG.log(Level.WARNING, "Unable to read back the metadata written by the "
          + "node for instance [" + mine.getId() + "]: " + e.getMessage(), e);
    }
  }

  /**
   * Take back the start and end the node recorded for the task. Left alone if
   * they cannot be read, or if the node recorded none.
   */
  private void adoptTimesWrittenByTheNode(WorkflowInstance mine) {
    if (instRep == null || mine.getId() == null) {
      return;
    }
    try {
      WorkflowInstance stored = instRep.getWorkflowInstanceById(mine.getId());
      if (stored == null
          || isBlank(stored.getCurrentTaskStartDateTimeIsoStr())) {
        return;
      }
      String start = stored.getCurrentTaskStartDateTimeIsoStr();
      String end = stored.getCurrentTaskEndDateTimeIsoStr();
      mine.setCurrentTaskStartDateTimeIsoStr(start);
      mine.setCurrentTaskEndDateTimeIsoStr(end);
    } catch (Exception e) {
      LOG.log(Level.WARNING, "Unable to read back the task times written by "
          + "the node for instance [" + mine.getId() + "]: " + e.getMessage(),
          e);
    }
  }

  /**
   * The times of a task that is over. A node records no end for a task that
   * failed or that it did not live to finish, so that one ends when this
   * runner learns of it. One that never started has neither.
   */
  private void settleTimes(WorkflowInstance instance) {
    adoptTimesWrittenByTheNode(instance);
    if (!isBlank(instance.getCurrentTaskStartDateTimeIsoStr())
        && isBlank(instance.getCurrentTaskEndDateTimeIsoStr())) {
      recordTaskEnd(instance);
    }
  }

  /**
   * Clears the times of an earlier attempt, here and where they are stored, so
   * that they are not taken for what the next node writes.
   */
  private void forgetLastAttempt(WorkflowInstance instance) {
    if (!isBlank(instance.getCurrentTaskStartDateTimeIsoStr())) {
      instance.setCurrentTaskStartDateTimeIsoStr(null);
      instance.setCurrentTaskEndDateTimeIsoStr(null);
      persist(instance);
    }
  }

  private static boolean isBlank(String time) {
    return time == null || time.equals("");
  }

  /**
   * A finished job is not a job that worked.
   *
   * <p>
   * This asked only whether the job was finished, and a finished job was
   * handed straight to completeTask. The Resource Manager calls a job
   * finished when it has reached either terminal state:
   * </p>
   *
   * <pre>
   *   jobFinished(spec) == status.equals(SUCCESS) || status.equals(FAILURE)
   * </pre>
   *
   * <p>
   * So a job the Resource Manager had recorded as FAILURE became a task the
   * workflow recorded as complete. Nothing retried it, because as far as the
   * instance was concerned it had worked, and MaxRetries never came into it.
   * </p>
   *
   * <p>
   * Measured on a two node run: sixteen chunks of 458 were translated on the
   * compute node and then failed to ingest, because the manager was briefly
   * unreachable from there:
   * </p>
   *
   * <pre>
   *   PGETask FAILED!!! : java.net.ConnectException: Connection timed out
   *   JobInputException: Failed to run task
   * </pre>
   *
   * <p>
   * The node reported false, the Resource Manager marked the job FAILURE, and
   * all sixteen instances read Success. The run ended sixteen chunks short
   * with every task green and nothing in the workflow log, and the stage that
   * gathers them waited for products that were never coming.
   * </p>
   *
   * <p>
   * An unreadable status is treated as a failure rather than a success. The
   * job is known to have finished, so the only question is how, and a wrong
   * guess of failure costs one bounded retry while a wrong guess of success
   * loses the work silently.
   * </p>
   */
  /**
   * How many polls to spend waiting for a status we can read before treating
   * the job as failed. The monitor runs every few seconds, so this is a
   * minute or so of a resource manager that answers isJobComplete but not
   * getJobInfo. Bounded, because a job that is never readable must not stay
   * tracked forever and stall the instance.
   */
  private static final int UNREADABLE_STATUS_POLLS = 12;

  private boolean givingUpOnStatus(String jobId) {
    Integer seen = unreadableStatusPolls.get(jobId);
    int next = (seen == null ? 0 : seen.intValue()) + 1;
    unreadableStatusPolls.put(jobId, Integer.valueOf(next));
    return next >= UNREADABLE_STATUS_POLLS;
  }

  private void finishTask(TaskProcessor taskProcessor, String jobId,
      String status) {
    if (JobStatus.SUCCESS.equals(status)) {
      completeTask(taskProcessor, "Resource manager job: [" + jobId
          + "] completed");
      return;
    }
    failTask(taskProcessor, getTaskFromProcessor(taskProcessor),
        "Resource manager job: [" + jobId + "] finished as ["
            + (status == null ? "unreadable" : status) + "]");
  }

  private void failTask(TaskProcessor taskProcessor, WorkflowTask task,
      String msg) {
    LOG.log(Level.WARNING, msg);
    settleTimes(taskProcessor.getWorkflowInstance());
    // The task decides whether this is the end of it. A task with retries
    // configured goes back in the queue instead, where the scheduler may well
    // place it on a different node -- which is the whole point of retrying
    // here rather than inside the task itself.
    taskProcessor.setState(taskProcessor.failureOrRetry(msg));
    persist(taskProcessor.getWorkflowInstance());
  }

  /**
   * Polls the Resource Manager for jobs this runner submitted and advances the
   * owning workflow instances when they finish.
   */
  private class JobMonitor implements Runnable {

    @Override
    public void run() {
      // Iterating the entry set of a ConcurrentHashMap is safe against
      // concurrent submission; removal during iteration is likewise supported.
      for (Map.Entry<String, TaskProcessor> entry : outstandingJobs.entrySet()) {
        String jobId = entry.getKey();
        TaskProcessor taskProcessor = entry.getValue();
        try {
          if (safeCheckJobComplete(jobId)) {
            String status = safeGetJobStatus(jobId);
            if (status == null && !givingUpOnStatus(jobId)) {
              // Finished, but we could not read how. Ask again next time
              // round rather than guess: calling it a success loses the work
              // silently, and calling it a failure re-runs a task that was
              // fine because one RPC did not answer.
              continue;
            }
            outstandingJobs.remove(jobId);
            unreadableStatusPolls.remove(jobId);
            finishTask(taskProcessor, jobId, status);
          } else if (isOnANode(safeGetJobStatus(jobId))) {
            // Only for jobs that are not finished, and only until the state
            // has been recorded once. Completion is what this monitor is
            // really for and its handling is left exactly as it was.
            markExecuting(taskProcessor, jobId);
          }
        } catch (Exception e) {
          // A failure observing one job must not stop the monitor, or every
          // other outstanding job would stall behind it.
          LOG.log(Level.WARNING, "Exception advancing job: [" + jobId
              + "]: Message: " + e.getMessage());
        }
      }
    }
  }

}
