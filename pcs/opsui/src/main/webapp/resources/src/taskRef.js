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

/*
 * What a task link opens: { kind: 'task' | 'condition', id }, or null when
 * there is nothing to open.
 *
 * The engine runs a condition as a stand-in task. Its id looks like any other
 * task's, so the server says which is which and nothing here reads the id.
 */
function openable(ref) {
  return ref && ref.id && (ref.kind === 'task' || ref.kind === 'condition')
    ? ref : null
}

export function currentTaskRef(inst) {
  return openable(inst && inst.currentTaskRef)
}

/* For a task listed by a workflow, which may be one the engine generated. */
export function listedTaskRef(task) {
  if (!task) {
    return null
  }
  return openable(task.conditionId
    ? { kind: 'condition', id: task.conditionId }
    : { kind: 'task', id: task.id })
}

/*
 * For a TaskId in metadata. Without refs, as on a product, there is no
 * instance to ask about and the id is taken as a task's.
 */
export function metadataTaskRef(refs, id) {
  return openable(refs ? refs[id] : { kind: 'task', id })
}
