import { test } from 'node:test'
import assert from 'node:assert/strict'
import { currentTaskRef, listedTaskRef, metadataTaskRef } from './taskRef.js'

const condition = { kind: 'condition', id: 'urn:drat:MapsDone' }
const task = { kind: 'task', id: 'ingest-task' }
const unknown = { kind: 'unknown', id: 'gone-task' }

test('the current task opens as whatever the server says it is', () => {
  assert.deepEqual(currentTaskRef({ currentTaskId: 'urn:drat:MapsDone-task', currentTaskRef: condition }), condition)
  assert.deepEqual(currentTaskRef({ currentTaskId: 'ingest-task', currentTaskRef: task }), task)
})

test('a current task the server cannot place is not a link', () => {
  assert.equal(currentTaskRef({ currentTaskId: 'gone-task', currentTaskRef: unknown }), null)
  assert.equal(currentTaskRef({ currentTaskId: 'gone-task' }), null)
  assert.equal(currentTaskRef(null), null)
})

test('a listed task is a task unless the server names its condition', () => {
  assert.deepEqual(listedTaskRef({ id: 'ingest-task' }), task)
  assert.deepEqual(listedTaskRef({ id: 'urn:drat:MapsDone-task', conditionId: 'urn:drat:MapsDone' }), condition)
  assert.equal(listedTaskRef({ name: 'no id' }), null)
})

test('a metadata TaskId follows its ref, or is a task where there are none', () => {
  const refs = { 'urn:drat:MapsDone-task': condition, 'gone-task': unknown }
  assert.deepEqual(metadataTaskRef(refs, 'urn:drat:MapsDone-task'), condition)
  assert.equal(metadataTaskRef(refs, 'gone-task'), null)
  assert.equal(metadataTaskRef(refs, 'not-listed'), null)
  assert.deepEqual(metadataTaskRef(null, 'ingest-task'), task)
})
