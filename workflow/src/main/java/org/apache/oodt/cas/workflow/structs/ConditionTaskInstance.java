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

package org.apache.oodt.cas.workflow.structs;

//JDK imports
import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.structs.exceptions.WorkflowTaskInstanceException;
import org.apache.oodt.cas.workflow.util.GenericWorkflowObjectFactory;

import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

//OODT imports

/**
 * 
 * This is a {@link WorkflowTaskInstance} that is able to run a
 * {@link WorkflowConditionInstance}, identified by the provided task config
 * property name "ConditionClassName". If the run of the
 * {@link WorkflowConditionInstance} does not return true, then a
 * {@link WorkflowTaskInstanceException} is thrown. Note, this exception is also
 * thrown if there is an error with the provided ConditionClassName, or if it's
 * not provided.
 * 
 * If the underlying {@link WorkflowConditionInstance} returns true, then this
 * task completes successfully, and does not throw any Exceptions.
 * 
 * @author mattmann
 * @version $Revision$
 * 
 */
public class ConditionTaskInstance implements WorkflowTaskInstance {

  private static final String TASK_ID_SUFFIX = "-task";

  private static final String RESERVED_PREFIX = "oodt-condition:";

  /**
   * The id of the task the engine synthesises to evaluate a condition.
   *
   * @param conditionId
   *          The condition's own id.
   * @return The id its stand-in task runs under.
   */
  public static String taskIdFor(String conditionId) {
    return conditionId + TASK_ID_SUFFIX;
  }

  /**
   * The id of the stand-in when a workflow defines a task that already has
   * {@link #taskIdFor(String)}. The prefix is reserved for this.
   *
   * @param conditionId
   *          The condition's own id.
   * @return The id its stand-in task runs under instead.
   */
  public static String reservedTaskIdFor(String conditionId) {
    return RESERVED_PREFIX + taskIdFor(conditionId);
  }

  /**
   * The condition a stand-in task id was made from. Only meaningful for an id
   * known to belong to a stand-in: a task somebody defined may end the same
   * way, so the answer has to be checked against something other than the id.
   *
   * @param taskId
   *          The id of a stand-in task.
   * @return The condition's id, or null if no stand-in is named this way.
   */
  public static String conditionIdFor(String taskId) {
    if (taskId == null || !taskId.endsWith(TASK_ID_SUFFIX)
        || taskId.length() == TASK_ID_SUFFIX.length()) {
      return null;
    }
    String conditionId = taskId.substring(0,
        taskId.length() - TASK_ID_SUFFIX.length());
    return conditionId.startsWith(RESERVED_PREFIX)
        ? conditionId.substring(RESERVED_PREFIX.length()) : conditionId;
  }

  /**
   * Whether a task is a stand-in for a condition rather than one a workflow
   * defines.
   */
  public static boolean isStandIn(WorkflowTask task) {
    return task != null && ConditionTaskInstance.class.getName().equals(
        task.getTaskInstanceClassName());
  }

  private static final Logger LOG = Logger
      .getLogger(ConditionTaskInstance.class.getName());

  /*
   * (non-Javadoc)
   * 
   * @see
   * org.apache.oodt.cas.workflow.structs.WorkflowTaskInstance#run(org.apache
   * .oodt.cas.metadata.Metadata,
   * org.apache.oodt.cas.workflow.structs.WorkflowTaskConfiguration)
   */
  @Override
  public void run(Metadata metadata, WorkflowTaskConfiguration config)
      throws WorkflowTaskInstanceException {
    String conditionClassName = config.getProperty("ConditionClassName");
    if (conditionClassName == null || (conditionClassName.equals(""))) {
      throw new WorkflowTaskInstanceException(
          "Condition class name is null or " + "unreadable: ["
              + conditionClassName + "]: unable to run ConditionTaskInstance!");
    }

    LOG.log(Level.INFO, "ConditionTaskInstance: evaluating condition: ["
        + conditionClassName + "]");
    WorkflowConditionInstance cond = GenericWorkflowObjectFactory
        .getConditionObjectFromClassName(conditionClassName);
    WorkflowConditionConfiguration condConfig = fromWorkflowTaskConfig(config);
    if (!cond.evaluate(metadata, condConfig)) {
      throw new WorkflowTaskInstanceException("Condition: ["
          + conditionClassName + "] failed!");
    }

  }

  private WorkflowConditionConfiguration fromWorkflowTaskConfig(
      WorkflowTaskConfiguration config) {
    WorkflowConditionConfiguration cfg = new WorkflowConditionConfiguration();
    for (String propName : (Set<String>) (Set<?>) config.getProperties()
        .keySet()) {
      if (!propName.equals("ConditionClassName")) {
        cfg.addConfigProperty(propName, config.getProperty(propName));
      }
    }

    return cfg;
  }

}
