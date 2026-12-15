/*
 * A workflow condition gate is persisted by the engine as a synthetic
 * current-task id ending in "-task". It is not a WorkflowTask resource.
 */
export function conditionIdFromCurrentTask(id) {
  const value = String(id || '')
  return value.endsWith('-task') ? value.slice(0, -'-task'.length) : ''
}
