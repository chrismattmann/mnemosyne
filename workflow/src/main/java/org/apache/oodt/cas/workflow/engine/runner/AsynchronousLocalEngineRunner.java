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

//JDK imports
import org.apache.oodt.cas.workflow.engine.processor.TaskProcessor;
import org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowLifecycle;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowState;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;
import org.apache.oodt.cas.workflow.structs.WorkflowTaskInstance;
import org.apache.oodt.cas.workflow.util.GenericWorkflowObjectFactory;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

//OODT imports

/**
 * Runs a local version of a {@link TaskProcessor} asynchronously.
 * 
 * @author mattmann (Chris Mattmann)
 * @author bfoster (Brian Foster)
 */
public class AsynchronousLocalEngineRunner extends AbstractEngineRunnerBase {

  private static final Logger LOG = Logger
      .getLogger(AsynchronousLocalEngineRunner.class.getName());

  public static final int DEFAULT_NUM_THREADS = 25;

  private final ExecutorService executor;

  /*
   * What the pool is running, keyed by the instance it is running it for.
   *
   * These were the Thread objects the work was written as, which is not what
   * runs it: a Thread handed to an ExecutorService is used as a Runnable, so
   * it is never started and a pool thread calls its run() instead.
   * Interrupting one of those objects therefore reached nothing -- the task
   * carried on, and so did shutdown's attempt to stop everything. A Future
   * knows whether the work has started, and the Worker which thread it is on.
   */
  private final Map<String, Worker> workerMap;

  public AsynchronousLocalEngineRunner() {
    this(DEFAULT_NUM_THREADS);
  }

  public AsynchronousLocalEngineRunner(int numThreads) {
    super();
    this.executor = Executors.newFixedThreadPool(numThreads);
    this.workerMap = new ConcurrentHashMap<String, Worker>();
  }

  /*
   * (non-Javadoc)
   * 
   * @see
   * org.apache.oodt.cas.workflow.engine.runner.EngineRunner#execute(org.apache
   * .oodt.cas.workflow.engine.processor.TaskProcessor)
   */
  @Override
  public void execute(final TaskProcessor taskProcessor) {
    Worker worker = new Worker() {

      @Override
      public void run() {
        WorkflowLifecycle lifecycle = getLifecycle(taskProcessor);
        WorkflowTask workflowTask = getTaskFromProcessor(taskProcessor);
        // Before the task is built, so what it reads from the shared context
        // is there when it runs. See stampTaskMetadata.
        stampTaskMetadata(taskProcessor, workflowTask);
        WorkflowTaskInstance inst = GenericWorkflowObjectFactory
            .getTaskObjectFromClassName(workflowTask.getTaskInstanceClassName());
        // Saved before the task runs, so it can be seen to be running.
        recordTaskStart(taskProcessor.getWorkflowInstance());
        persist(taskProcessor.getWorkflowInstance());
        // A task may return as usual when it is interrupted, so how it ended
        // does not say whether it finished. If it was stopped, what becomes
        // of the instance is for whoever stopped it to say.
        boolean stoppedPartWay = false;
        try {
          taskStarts();
          try {
            inst.run(taskProcessor.getWorkflowInstance().getSharedContext(),
                workflowTask.getTaskConfig());
          } finally {
            stoppedPartWay = taskIsOver();
          }
          if (stoppedPartWay) {
            LOG.log(Level.INFO, notFinished(workflowTask, taskProcessor));
            return;
          }
          recordTaskEnd(taskProcessor.getWorkflowInstance());
          String msg = "Task: [" + workflowTask.getTaskName()
              + "] for instance id: ["
              + taskProcessor.getWorkflowInstance().getId()
              + "] completed successfully";
          LOG.log(Level.INFO, msg);
          WorkflowState state = lifecycle.createState("ExecutionComplete", "transition", msg);
          taskProcessor.setState(state);
          persist(taskProcessor.getWorkflowInstance());
        } catch (Exception e) {
          if (stoppedPartWay) {
            LOG.log(Level.INFO, notFinished(workflowTask, taskProcessor));
            return;
          }
          recordTaskEnd(taskProcessor.getWorkflowInstance());
          LOG.log(Level.SEVERE, e.getMessage());
          String msg = "Exception executing task: ["
              + workflowTask.getTaskName() + "]: Message: " + e.getMessage();
          LOG.log(Level.WARNING, msg);
          // As in ResourceRunner: a task with retries left goes back in the
          // queue rather than ending here.
          taskProcessor.setState(taskProcessor.failureOrRetry(msg));
          persist(taskProcessor.getWorkflowInstance());
        } finally {
          workerMap.remove(taskProcessor.getWorkflowInstance().getId());
        }

      }

    };

    // Keyed by the instance being run, and removed when the run ends.
    //
    // It was keyed by a fresh UUID and never cleared, so it grew for the life
    // of the process and could not answer the one question worth asking of
    // it: which instances is this engine running? Nothing asked, because the
    // engine returned the interface's empty default instead, and so anything
    // reading "is this instance running" was told no about every instance --
    // which is how live work came to be reported as abandoned, and why none
    // of it had a wall clock.
    synchronized (this.workerMap) {
      this.workerMap.put(taskProcessor.getWorkflowInstance().getId(),
          worker);
      worker.future = this.executor.submit(worker);
    }
  }

  private static String notFinished(WorkflowTask task,
      TaskProcessor taskProcessor) {
    return "Task: [" + task.getTaskName() + "] for instance id: ["
        + taskProcessor.getWorkflowInstance().getId()
        + "] was stopped before it finished";
  }

  /**
   * One task's run. Only the task can be interrupted: what comes before and
   * after it is saving the instance, and an interrupt would lose that.
   */
  private abstract static class Worker implements Runnable {

    private volatile Future<?> future;

    /** What the task is running on, or null if it is not running. */
    private Thread thread;

    private boolean stopped;

    /** Told to stop before it began, the task finds itself interrupted. */
    synchronized void taskStarts() {
      this.thread = Thread.currentThread();
      if (this.stopped) {
        this.thread.interrupt();
      }
    }

    /** @return whether it was told to stop before it was over */
    synchronized boolean taskIsOver() {
      this.thread = null;
      // Whatever is saved next is not to be interrupted.
      Thread.interrupted();
      return this.stopped;
    }

    /** @return whether there was anything left to stop */
    synchronized boolean stop() {
      this.stopped = true;
      if (this.thread != null) {
        this.thread.interrupt();
      }
      // Dropped altogether if no thread has taken it yet.
      return this.future != null && this.future.cancel(false);
    }
  }

  /**
   * The instances this runner is running right now.
   *
   * <p>
   * A task that is blocked is still running: a redirector waiting for the
   * workflow it started has a thread, has begun, and has not finished.
   * </p>
   */
  public java.util.Collection<String> getExecutingInstanceIds() {
    return new java.util.ArrayList<String>(this.workerMap.keySet());
  }

  /**
   * Interrupts the task this runner is running for one instance.
   *
   * <p>
   * Whoever asked for the stop needs to know whether there was anything to
   * stop, so this says whether a worker was actually running. The thread is
   * interrupted rather than killed: Thread.stop leaves whatever it was in the
   * middle of half done, and a pge run is usually in the middle of writing to
   * the catalog.
   * </p>
   *
   * @return whether a worker was found and interrupted
   */
  public boolean stop(String instanceId) {
    if (instanceId == null) {
      return false;
    }

    Worker worker;
    synchronized (this.workerMap) {
      worker = this.workerMap.remove(instanceId);
    }

    if (worker == null) {
      return false;
    }

    LOG.info("Stopping the task running for instance " + instanceId);
    return worker.stop();
  }

  /*
   * (non-Javadoc)
   * 
   * @see org.apache.oodt.cas.workflow.engine.EngineRunner#shutdown()
   */
  @Override
  public void shutdown() {
    synchronized (this.workerMap) {
      for (Worker worker : this.workerMap.values()) {
        worker.stop();
      }
    }
    this.workerMap.clear();
    // Otherwise the pool's own threads keep the JVM alive after everything
    // running on them has been cancelled.
    finish(this.executor);
  }

  /*
   * (non-Javadoc)
   * 
   * @see
   * org.apache.oodt.cas.workflow.engine.runner.EngineRunner#hasOpenSlots(org
   * .apache.oodt.cas.workflow.engine.processor.TaskProcessor)
   */
  @Override
  public boolean hasOpenSlots(TaskProcessor taskProcessor) {
    // TODO Auto-generated method stub
    return true;
  }

  /* (non-Javadoc)
   * @see org.apache.oodt.cas.workflow.engine.runner.EngineRunner#setInstanceRepository(org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository)
   */
  @Override
  public void setInstanceRepository(WorkflowInstanceRepository instRep) {
    this.instRep = instRep;    
  }

}
