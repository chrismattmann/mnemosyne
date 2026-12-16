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
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.exceptions.InstanceRepositoryException;

//JDK imports
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The instances an earlier manager created for the tasks and conditions of its
 * runs, by the instance each was created for, so that a run it did not finish
 * can go on with them.
 */
class EarlierInstances {

  private final WorkflowInstanceRepository instances;

  /** Parent id, then workflow id, to instance ids. Null until asked for. */
  private Map<String, Map<String, List<String>>> found;

  EarlierInstances(WorkflowInstanceRepository instances) {
    this.instances = instances;
  }

  /**
   * @param parentId
   *          a run, or a task of one
   * @return the instances created for it, in the order they were created, by
   *         the id of the workflow generated for each. The caller's to use up.
   */
  synchronized Map<String, Deque<String>> createdFor(String parentId) {
    // Read once. This manager holds on to the instances it creates itself, so
    // only those from before it are ever looked for here.
    if (this.found == null) {
      try {
        this.found = readAll();
      } catch (InstanceRepositoryException e) {
        // Left for the next pass, rather than started over.
        throw new IllegalStateException("Unable to read the instances created "
            + "for instance: [" + parentId + "]", e);
      }
    }
    Map<String, Deque<String>> copy = new HashMap<String, Deque<String>>();
    Map<String, List<String>> created = this.found.get(parentId);
    if (created != null) {
      for (Map.Entry<String, List<String>> each : created.entrySet()) {
        copy.put(each.getKey(), new ArrayDeque<String>(each.getValue()));
      }
    }
    return copy;
  }

  private Map<String, Map<String, List<String>>> readAll()
      throws InstanceRepositoryException {
    List<WorkflowInstance> children = new ArrayList<WorkflowInstance>();
    List<?> all = this.instances != null ? this.instances
        .getWorkflowInstances() : null;
    if (all != null) {
      for (Object each : all) {
        WorkflowInstance inst = (WorkflowInstance) each;
        if (inst.getParentInstanceId() != null && inst.getWorkflow() != null) {
          children.add(inst);
        }
      }
    }
    Collections.sort(children, new Comparator<WorkflowInstance>() {
      @Override
      public int compare(WorkflowInstance one, WorkflowInstance other) {
        return Long.compare(created(one), created(other));
      }
    });

    Map<String, Map<String, List<String>>> result =
        new HashMap<String, Map<String, List<String>>>();
    for (WorkflowInstance child : children) {
      Map<String, List<String>> siblings = result.get(child
          .getParentInstanceId());
      if (siblings == null) {
        siblings = new HashMap<String, List<String>>();
        result.put(child.getParentInstanceId(), siblings);
      }
      String workflowId = child.getWorkflow().getId();
      if (!siblings.containsKey(workflowId)) {
        siblings.put(workflowId, new ArrayList<String>());
      }
      siblings.get(workflowId).add(child.getId());
    }
    return result;
  }

  /**
   * Where an instance comes in the order of creation, which tells apart those
   * of a task its workflow lists twice. A database numbers its instances, and
   * Lucene's have time-based UUIDs.
   */
  private static long created(WorkflowInstance inst) {
    try {
      return Long.parseLong(inst.getId());
    } catch (NumberFormatException notANumber) {
      try {
        return UUID.fromString(inst.getId()).timestamp();
      } catch (RuntimeException notTimeBased) {
        return inst.getStartDate() != null ? inst.getStartDate().getTime() : 0;
      }
    }
  }
}
