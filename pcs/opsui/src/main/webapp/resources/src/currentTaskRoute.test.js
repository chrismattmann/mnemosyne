import { test } from 'node:test'
import assert from 'node:assert/strict'
import { conditionIdFromCurrentTask } from './currentTaskRoute.js'

test('synthetic condition task ids resolve to condition ids', () => {
  assert.equal(conditionIdFromCurrentTask('urn:drat:MapsDone-task'),
    'urn:drat:MapsDone')
})

test('ordinary task ids are not treated as conditions', () => {
  assert.equal(conditionIdFromCurrentTask('urn:drat:RatAggregator'), '')
  assert.equal(conditionIdFromCurrentTask(''), '')
})
