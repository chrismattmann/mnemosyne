<!--
 Licensed to the Apache Software Foundation (ASF) under one or more
 contributor license agreements.  See the NOTICE file distributed with
 this work for additional information regarding copyright ownership.
 The ASF licenses this file to You under the Apache License, Version 2.0
 (the "License"); you may not use this file except in compliance with
 the License.  You may obtain a copy of the License at

     http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing, software
 distributed under the License is distributed on an "AS IS" BASIS,
 WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 See the License for the specific language governing permissions and
 limitations under the License.
-->
<template>
  <div class="shell">
    <header class="mast">
      <div class="brand">
        <!--
          Mannaz, of the Elder Futhark. Four straight strokes on a hundred
          unit grid; square caps, because it is cut rather than written.
          The canonical files live in .github/assets, but a war cannot
          reach those, so the mark is inline here.
        -->
        <svg class="mark" viewBox="0 0 100 100" aria-hidden="true" fill="none">
          <g stroke="currentColor" stroke-width="9" stroke-linecap="square">
            <path d="M28 22 V 78"/><path d="M72 22 V 78"/>
            <path d="M28 22 L 72 50"/><path d="M72 22 L 28 50"/>
          </g>
        </svg>
        <div>
          <h1>OPSUI</h1>
          <p>Mnemosyne</p>
        </div>
      </div>
      <nav>
        <button :class="{ active: route.view === 'status' || route.view === 'config' }" @click="go({ view: 'status' })">Status</button>
        <button :class="{ active: route.view === 'catalog' || route.view === 'type' || route.view === 'product' || route.view === 'search' }" @click="go({ view: 'catalog' })">Catalog</button>
        <button :class="{ active: route.view === 'instances' || route.view === 'instance' }" @click="go({ view: 'instances' })">Instances</button>
        <button :class="{ active: route.view === 'workflows' || route.view === 'workflow' || route.view === 'task' || route.view === 'condition' }" @click="go({ view: 'workflows' })">Workflows</button>
        <button :class="{ active: route.view === 'resources' }" @click="go({ view: 'resources' })">Resources</button>
      </nav>
    </header>

    <StatusView v-if="route.view === 'status'" :report="health" :loading="loading" :refreshed-at="refreshedAt" :stale="stale" @open-product="openLatestFile" @open-instances="openInstances" @open-config="openConfig"/>
    <ConfigView v-else-if="route.view === 'config'" :payload="configPayload" :loading="loading" @back="go({ view: 'status' })"/>
    <CatalogView v-else-if="route.view === 'catalog'" :types="types" :unavailable="catalogUnavailable" :loading="loading" :refreshed-at="refreshedAt" :stale="stale" @open="openType" @query="openSearch" @find="openProduct"/>
    <SearchView v-else-if="route.view === 'search'" :payload="searchPayload" :loading="loading" @query="openSearch" @open="openProduct" @open-type="openType" @back="go({ view: 'catalog' })"/>
    <TypeView v-else-if="route.view === 'type'" :payload="typePayload" :loading="loading" :refreshed-at="refreshedAt" :stale="stale" @more="openTypeMore" @refresh="refreshType" @open="openProduct" @back="go({ view: 'catalog' })"/>
    <ProductView v-else-if="route.view === 'product'" :payload="productPayload" :pedigree="pedigree" :loading="loading" @open-type="openType" @open-instance="openInstance" @open-workflow="openWorkflow" @open-task="openCurrentTask" @open-product="openProduct" @back="go({ view: 'catalog' })"/>
    <InstancesView v-else-if="route.view === 'instances'" :payload="instancePayload" :workflows="workflows" :statuses="lifecycleStatuses" :status="route.status || 'ALL'" :workflow="route.workflow || ''" :since="route.since || ''" :sort="route.sort || ''" :dir="route.dir || 'asc'" :loading="loading" :refreshed-at="refreshedAt" :stale="stale" @status="openInstances" @page="openInstancesPage" @filter-workflow="setInstanceWorkflow" @filter-since="setInstanceSince" @sort="setInstanceSort" @open-workflow="openWorkflow" @open-task="openTaskFromInstanceRow" @open-instance="openInstance" @open-product="openProduct"/>
    <InstanceView v-else-if="route.view === 'instance'" :payload="instanceDetail" :loading="loading" @open-workflow="openWorkflow" @open-task="openTaskFromInstance" @open-current-task="openCurrentTaskFromInstance" @open-instance="openInstance" @open-type="openType" @open-product="openProduct" @back="backFromInstance"/>
    <ResourcesView v-else-if="route.view === 'resources'" :payload="resourcePayload" :stubs="resourceStubs" :loading="loading"/>
    <WorkflowsView v-else-if="route.view === 'workflows'" :workflows="workflows" :loading="loading" @open="openWorkflow"/>
    <WorkflowView v-else-if="route.view === 'workflow'" :payload="workflowPayload" :loading="loading" @open-task="openTaskFromWorkflow" @open-current-task="openCurrentTaskFromWorkflow" @open-condition="openConditionFromWorkflow" @open-instance="openInstance" @open-product="openProduct" @back="go({ view: 'workflows' })"/>
    <TaskView v-else-if="route.view === 'task'" :payload="taskPayload" :back-label="route.workflowId ? 'Workflow' : 'Workflows'" :loading="loading" @open-condition="openConditionFromTask" @back="backFromTask"/>
    <ConditionView v-else-if="route.view === 'condition'" :payload="conditionPayload" :back-label="route.taskId ? 'Task' : (route.workflowId ? 'Workflow' : 'Workflows')" :loading="loading" @back="backFromCondition"/>

    <p v-if="error" class="banner">{{ error }}</p>

    <!--
      Said once, quietly, at the bottom. This is an operations console, so
      the attribution stays out of the way of the work.
    -->
    <footer class="colophon">
      <svg class="colophon-mark" viewBox="0 0 100 100" aria-hidden="true" fill="none">
        <g stroke="currentColor" stroke-width="10" stroke-linecap="square">
          <path d="M28 22 V 78"/><path d="M72 22 V 78"/>
          <path d="M28 22 L 72 50"/><path d="M72 22 L 28 50"/>
        </g>
      </svg>
      <p>
        Powered by
        <a href="https://github.com/chrismattmann/mnemosyne" target="_blank"
           rel="noopener noreferrer">Mnemosyne</a>
        &middot;
        <a href="https://www.mattmann.ai/" target="_blank"
           rel="noopener noreferrer">Mattmann.AI</a>
      </p>
    </footer>
  </div>
</template>

<script>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import StatusView from './components/StatusView.vue'
import CatalogView from './components/CatalogView.vue'
import SearchView from './components/SearchView.vue'
import TypeView from './components/TypeView.vue'
import ProductView from './components/ProductView.vue'
import InstancesView from './components/InstancesView.vue'
import InstanceView from './components/InstanceView.vue'
import ResourcesView from './components/ResourcesView.vue'
import WorkflowsView from './components/WorkflowsView.vue'
import WorkflowView from './components/WorkflowView.vue'
import TaskView from './components/TaskView.vue'
import ConditionView from './components/ConditionView.vue'
import ConfigView from './components/ConfigView.vue'
import {
  getCondition, getConfig, getHealth, getInstance, getInstances, getPedigree, getProduct,
  getResources, getStatuses, getTask, getTypeProducts, getTypes, getWorkflow, getWorkflows, queryCatalog
} from './api.js'
import { loadResourceOverview, runSecondary } from './resourceLoad.js'
import { catalogSqlError } from './sqlQuery.js'
import { productRoute } from './productRef.js'
import { instancesRequest } from './instancesRequest.js'
import { loadTypePages } from './catalogPages.js'
import { instancesQuery, splitHash } from './instanceHash.js'
import { toggleSort } from './sort.js'
import { POLL_MS, shouldPoll } from './pollViews.js'
import { shouldResetTypeVisit, typeFromParts, typeHash } from './typeVisit.js'
import { conditionIdFromCurrentTask } from './currentTaskRoute.js'

export default {
  name: 'App',
  components: {
    StatusView, CatalogView, SearchView, TypeView, ProductView, InstancesView, InstanceView,
    ResourcesView, WorkflowsView, WorkflowView, TaskView, ConditionView, ConfigView
  },
  setup() {
    const route = ref(parseHash())
    const loading = ref(false)
    const error = ref('')
    const health = ref(null)
    const types = ref([])
    const lifecycleStatuses = ref([])
    const catalogUnavailable = ref(null)
    const typePayload = ref(null)
    const productPayload = ref(null)
    const pedigree = ref(null)
    const instancePayload = ref(null)
    const instanceDetail = ref(null)
    const workflows = ref([])
    const workflowPayload = ref(null)
    const taskPayload = ref(null)
    const conditionPayload = ref(null)
    const configPayload = ref(null)
    const searchPayload = ref(null)
    const resourcePayload = ref(null)
    const refreshedAt = ref(0)
    const stale = ref(false)
    let timer = null
    let loadSeq = 0
    const typePage = ref(1)

    function parseHash() {
      const split = splitHash(window.location.hash || '')
      const parts = split.path.split('/').filter(Boolean).map((p) => {
        try {
          return decodeURIComponent(p)
        } catch (e) {
          return p
        }
      })
      if (!parts.length || parts[0] === 'status') {
        return { view: 'status' }
      }
      const head = parts[0]
      if (head === 'catalog' && parts[1]) {
        return typeFromParts(parts)
      }
      if (head === 'catalog') {
        return { view: 'catalog' }
      }
      if (head === 'search') {
        return { view: 'search', sql: parts.slice(1).join('/') }
      }
      if (head === 'resources') {
        return { view: 'resources' }
      }
      if (head === 'product' && parts[1]) {
        return { view: 'product', id: parts[1] }
      }
      if (head === 'instance' && parts[1]) {
        return { view: 'instance', id: parts[1] }
      }
      if (head === 'instances') {
        return {
          view: 'instances',
          status: parts[1] || 'ALL',
          page: Number(parts[2] || 1),
          workflow: split.query.workflow || '',
          since: split.query.since || '',
          sort: split.query.sort || '',
          dir: split.query.dir === 'desc' ? 'desc' : 'asc'
        }
      }
      if (head === 'workflows') {
        return { view: 'workflows' }
      }
      if (head === 'workflow' && parts[1]) {
        return { view: 'workflow', id: parts[1] }
      }
      if (head === 'task' && parts[1]) {
        return { view: 'task', id: parts[1], workflowId: parts[2] || '' }
      }
      if (head === 'condition' && parts[1]) {
        return { view: 'condition', id: parts[1], taskId: parts[2] || '', workflowId: parts[3] || '' }
      }
      if (head === 'config' && parts[1]) {
        return { view: 'config', id: parts[1] }
      }
      return { view: 'status' }
    }

    function hashFor(next) {
      if (next.view === 'status') {
        return 'status'
      }
      if (next.view === 'catalog') {
        return 'catalog'
      }
      if (next.view === 'search') {
        return 'search/' + encodeURIComponent(next.sql || '')
      }
      if (next.view === 'resources') {
        return 'resources'
      }
      if (next.view === 'type') {
        return typeHash(next.name)
      }
      if (next.view === 'product') {
        return 'product/' + encodeURIComponent(next.id)
      }
      if (next.view === 'instance') {
        return 'instance/' + encodeURIComponent(next.id)
      }
      if (next.view === 'instances') {
        const status = next.status || 'ALL'
        const page = next.page && next.page !== 1 ? '/' + next.page : ''
        return 'instances/' + encodeURIComponent(status) + page
          + instancesQuery(next.workflow, next.since, next.sort, next.dir)
      }
      if (next.view === 'workflows') {
        return 'workflows'
      }
      if (next.view === 'workflow') {
        return 'workflow/' + encodeURIComponent(next.id)
      }
      if (next.view === 'task') {
        const workflow = next.workflowId ? '/' + encodeURIComponent(next.workflowId) : ''
        return 'task/' + encodeURIComponent(next.id) + workflow
      }
      if (next.view === 'condition') {
        const task = next.taskId ? '/' + encodeURIComponent(next.taskId) : ''
        const workflow = next.taskId && next.workflowId ? '/' + encodeURIComponent(next.workflowId) : ''
        return 'condition/' + encodeURIComponent(next.id) + task + workflow
      }
      if (next.view === 'config') {
        return 'config/' + encodeURIComponent(next.id)
      }
      return 'status'
    }

    function go(next) {
      route.value = next
    }

    function writeHash() {
      const next = hashFor(route.value)
      if (window.location.hash.replace(/^#/, '') !== next) {
        window.location.hash = next
      }
    }

    function openType(name) {
      go({ view: 'type', name })
    }

    function openTypePage(page) {
      typePage.value = page || 1
      load()
    }

    function openTypeMore(page) {
      const catalog = typePayload.value && typePayload.value.catalog
      const current = catalog && catalog.page ? catalog.page : typePage.value
      const total = catalog && catalog.totalPages ? catalog.totalPages : 1
      const next = page || current + 1
      if (next > total || loading.value) {
        return
      }
      typePage.value = next
      load()
    }

    function refreshType() {
      load({ quiet: true, refreshType: true })
    }

    function hasExistingData(view) {
      if (view === 'status') {
        return Boolean(health.value)
      }
      if (view === 'catalog') {
        return types.value.length > 0
      }
      if (view === 'type') {
        return Boolean(typePayload.value)
      }
      if (view === 'instances') {
        return Boolean(instancePayload.value)
      }
      if (view === 'instance') {
        return Boolean(instanceDetail.value)
      }
      if (view === 'resources') {
        return Boolean(resourcePayload.value)
      }
      if (view === 'workflow') {
        return Boolean(workflowPayload.value)
      }
      return false
    }

    // Resolved here rather than at each call site. Only one of them guarded
    // for a path, so the same click worked from the status page and failed
    // from a workflow instance, where InputFiles hands over absolute paths.
    function openProduct(id) {
      const route = productRoute(id)
      if (route) {
        go(route)
      }
    }

    function openProductByPath(id) {
      openProduct(id)
    }

    function openLatestFile(id) {
      if (!id) {
        return
      }
      if (String(id).indexOf('/') >= 0) {
        openProductByPath(id)
      } else {
        openProduct(id)
      }
    }

    function instanceRoute(extra) {
      return Object.assign({
        view: 'instances',
        status: route.value.status || 'ALL',
        page: route.value.page || 1,
        workflow: route.value.workflow || '',
        since: route.value.since || '',
        sort: route.value.sort || '',
        dir: route.value.dir || 'asc'
      }, extra || {})
    }

    function openInstances(status) {
      go(instanceRoute({ status: status || 'ALL', page: 1 }))
    }

    function openInstancesPage(page) {
      go(instanceRoute({ page: page }))
    }

    function setInstanceWorkflow(workflow) {
      go(instanceRoute({ workflow: workflow || '', page: 1 }))
    }

    function setInstanceSince(since) {
      go(instanceRoute({ since: since || '', page: 1 }))
    }

    // The order is part of the question asked of the service, so changing it
    // asks again from the first page rather than re-arranging the page in
    // hand.
    function setInstanceSort(field) {
      const next = toggleSort(field, route.value.sort || '', route.value.dir || 'asc')
      go(instanceRoute({ sort: next.field, dir: next.dir, page: 1 }))
    }

    function backFromInstance() {
      go(instanceRoute({ view: 'instances' }))
    }

    function openInstance(id) {
      go({
        view: 'instance',
        id,
        status: route.value.status,
        workflow: route.value.workflow,
        since: route.value.since,
        sort: route.value.sort,
        dir: route.value.dir,
        page: route.value.page
      })
    }

    function openWorkflow(id) {
      go({ view: 'workflow', id })
    }

    // For a task the workflow defines. Its id is taken as written, even if
    // it happens to end in "-task".
    function openTask(id, workflowId) {
      go({
        view: 'task',
        id,
        workflowId: workflowId || ''
      })
    }

    // For a task id the engine reported at run time. It exposes a condition
    // gate as the current task with a synthetic "-task" suffix, which the
    // task endpoint does not know.
    function openCurrentTask(id, workflowId) {
      const conditionId = conditionIdFromCurrentTask(id)
      if (conditionId) {
        go({
          view: 'condition',
          id: conditionId,
          taskId: '',
          workflowId: workflowId || ''
        })
        return
      }
      openTask(id, workflowId)
    }

    function openTaskFromWorkflow(id) {
      openTask(id, route.value.id)
    }

    function openCurrentTaskFromWorkflow(id) {
      openCurrentTask(id, route.value.id)
    }

    function openTaskFromInstance(id) {
      const inst = instanceDetail.value && instanceDetail.value.instance
      openTask(id, (inst && inst.workflowId) || '')
    }

    function openCurrentTaskFromInstance(id) {
      const inst = instanceDetail.value && instanceDetail.value.instance
      openCurrentTask(id, (inst && inst.workflowId) || '')
    }

    function openTaskFromInstanceRow(id, workflowId) {
      openCurrentTask(id, workflowId)
    }

    function openCondition(id) {
      go({
        view: 'condition',
        id,
        taskId: route.value.view === 'task' ? route.value.id : '',
        workflowId: route.value.workflowId || ''
      })
    }

    // A condition can now be reached from a workflow as well as from a task,
    // because a workflow carries conditions of its own. Remember which one we
    // came from so "back" returns there rather than to the workflow list.
    function openConditionFromWorkflow(id) {
      go({
        view: 'condition',
        id,
        taskId: '',
        workflowId: route.value.id
      })
    }

    function openConditionFromTask(id) {
      go({
        view: 'condition',
        id,
        taskId: route.value.id,
        workflowId: route.value.workflowId || ''
      })
    }

    function backFromTask() {
      if (route.value.workflowId) {
        openWorkflow(route.value.workflowId)
      } else {
        go({ view: 'workflows' })
      }
    }

    function backFromCondition() {
      if (route.value.taskId) {
        openTask(route.value.taskId, route.value.workflowId)
      } else if (route.value.workflowId) {
        openWorkflow(route.value.workflowId)
      } else {
        go({ view: 'workflows' })
      }
    }

    function openConfig(id) {
      go({ view: 'config', id })
    }

    function openSearch(sql) {
      const trimmed = String(sql || '').trim()
      if (!trimmed) {
        go({ view: 'catalog' })
        return
      }
      go({ view: 'search', sql: trimmed })
    }

    async function load(options) {
      const r = route.value
      const quiet = Boolean(options && options.quiet && hasExistingData(r.view))
      if (quiet && loading.value) {
        return
      }
      const seq = ++loadSeq
      if (!quiet) {
        loading.value = true
      }
      try {
        if (r.view === 'status') {
          const body = await getHealth()
          health.value = body.report || body
        } else if (r.view === 'catalog') {
          const body = await getTypes()
          types.value = body.types || []
          // available is false only when the File Manager could not be
          // reached. An empty catalog and an unreachable one both arrive as
          // an empty list, and they mean opposite things to whoever is
          // looking at the page.
          catalogUnavailable.value = body.available === false
            ? { error: body.error, fileManagerUrl: body.fileManagerUrl }
            : null
        } else if (r.view === 'search') {
          const sql = r.sql || ''
          const sqlError = catalogSqlError(sql)
          if (sqlError) {
            searchPayload.value = { query: { sql, error: sqlError, results: [] } }
          } else {
            searchPayload.value = await queryCatalog(sql)
          }
        } else if (r.view === 'resources') {
          await loadResourceOverview({
            getResources,
            getHealth,
            current: () => seq === loadSeq,
            resource: res => { resourcePayload.value = res },
            health: healthBody => { health.value = healthBody.report || healthBody }
          })
        } else if (r.view === 'type') {
          typePayload.value = await loadTypePages({
            name: r.name,
            through: typePage.value,
            previous: typePayload.value,
            refresh: Boolean(options && options.refreshType) || quiet,
            getPage: getTypeProducts
          })
        } else if (r.view === 'product') {
          const body = await getProduct(r.id)
          if (body && body.missing) {
            productPayload.value = body
            pedigree.value = null
          } else {
            productPayload.value = body.product || body
            pedigree.value = null
            const name = (body.product && body.product.name) || r.id
            runSecondary(
              () => getPedigree(name),
              () => seq === loadSeq,
              value => { pedigree.value = value },
              e => { pedigree.value = { error: e.message } }
            )
          }
        } else if (r.view === 'instances') {
          // Status vocabulary and workflow definitions support the filters,
          // but neither is required to show the instance page itself. During
          // a busy manager they must not hold an available page behind a
          // spinner.
          if (!lifecycleStatuses.value.length) {
            runSecondary(
              getStatuses,
              () => seq === loadSeq,
              body => { lifecycleStatuses.value = body.statuses || [] },
              () => { lifecycleStatuses.value = [] }
            )
          }
          // Filter where the instances are, not after a page of them has
          // arrived. Filtering the page meant paging still walked every
          // instance in the repository: a workflow with one run sat eight
          // pages in, behind pages that looked empty because everything on
          // them belonged to some other workflow.
          const ask = instancesRequest(r)
          instancePayload.value = await getInstances(
            ask.status, ask.page, ask.workflow, ask.sort, ask.dir)
          runSecondary(
            getWorkflows,
            () => seq === loadSeq,
            defs => { workflows.value = defs.workflows || [] }
          )
        } else if (r.view === 'instance') {
          instanceDetail.value = await getInstance(r.id)
        } else if (r.view === 'workflows') {
          const body = await getWorkflows()
          workflows.value = body.workflows || []
        } else if (r.view === 'workflow') {
          const def = await getWorkflow(r.id)
          workflowPayload.value = {
            workflow: def.workflow || def,
            page: { instances: [] }
          }
          runSecondary(
            () => getInstances('ALL', 1, r.id),
            () => seq === loadSeq,
            insts => {
              workflowPayload.value = {
                workflow: def.workflow || def,
                page: (insts && insts.page) || { instances: [] }
              }
            }
          )
        } else if (r.view === 'task') {
          taskPayload.value = await getTask(r.id)
        } else if (r.view === 'condition') {
          conditionPayload.value = await getCondition(r.id)
        } else if (r.view === 'config') {
          configPayload.value = await getConfig(r.id)
        }
        if (seq !== loadSeq) {
          return
        }
        error.value = ''
        if (shouldPoll(r.view)) {
          refreshedAt.value = Date.now()
          stale.value = false
        }
      } catch (e) {
        if (seq !== loadSeq) {
          return
        }
        if (hasExistingData(r.view)) {
          stale.value = true
          error.value = ''
        } else {
          error.value = e.message || String(e)
        }
      } finally {
        if (seq === loadSeq && !quiet) {
          loading.value = false
        }
      }
    }

    watch(route, (next, prev) => {
      if (shouldResetTypeVisit(prev, next)) {
        typePayload.value = null
        typePage.value = 1
      }
      writeHash()
      load()
    })

    onMounted(() => {
      window.addEventListener('hashchange', () => {
        route.value = parseHash()
      })
      writeHash()
      load()
      timer = setInterval(() => {
        if (shouldPoll(route.value.view)) {
          load({ quiet: true })
        }
      }, POLL_MS)
    })

    onUnmounted(() => {
      if (timer) {
        clearInterval(timer)
      }
    })

    const resourceStubs = computed(() => {
      const status = (health.value && health.value.daemonStatus) || {}
      return Array.isArray(status.stubs) ? status.stubs : []
    })

    return {
      route, loading, error, health, refreshedAt, stale, types, lifecycleStatuses, catalogUnavailable, typePayload, productPayload,
      pedigree, instancePayload, instanceDetail, workflows, workflowPayload, taskPayload,
      conditionPayload, configPayload, searchPayload, resourcePayload, resourceStubs, go, openType, openTypePage, openTypeMore, refreshType, openProduct,
      openProductByPath, openLatestFile, openInstances, openInstancesPage, setInstanceWorkflow, setInstanceSince, setInstanceSort, backFromInstance, openInstance, openWorkflow, openTask, openCurrentTask, openTaskFromWorkflow, openCurrentTaskFromWorkflow, openTaskFromInstance, openCurrentTaskFromInstance, openTaskFromInstanceRow, openCondition, openConditionFromTask, openConditionFromWorkflow, backFromTask, backFromCondition, openConfig, openSearch
    }
  }
}
</script>

<style scoped>
.shell {
  max-width: 1180px;
  margin: 0 auto;
  padding: 0 1.25rem 3rem;
}

.mast {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 1rem;
  padding: 1.4rem 0 1rem;
  border-bottom: 3px solid var(--copper);
}

.brand {
  display: flex;
  align-items: center;
  gap: 0.8rem;
  color: var(--copper);
}

.mark {
  width: 2.3rem;
  height: 2.3rem;
}

h1 {
  font-size: 1.85rem;
  line-height: 1;
  margin: 0;
  letter-spacing: 0.04em;
}

.brand p {
  margin: 0.15rem 0 0;
  font-size: 0.78rem;
  letter-spacing: 0.18em;
  text-transform: uppercase;
  color: var(--muted);
}

.colophon {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 0.6rem;
  margin-top: 3rem;
  padding-top: 1.1rem;
  border-top: 1px solid var(--rule, rgba(127, 127, 127, 0.22));
  color: var(--muted);
  font-size: 0.78rem;
}

.colophon-mark {
  width: 0.95rem;
  height: 0.95rem;
  color: var(--copper);
  flex: none;
}

.colophon p { margin: 0; }

.colophon a {
  color: inherit;
  text-decoration: none;
  border-bottom: 1px solid currentColor;
  padding-bottom: 1px;
}

.colophon a:hover,
.colophon a:focus-visible {
  color: var(--copper);
}

nav {
  display: flex;
  gap: 0.35rem;
}

nav button {
  background: transparent;
  color: var(--muted);
  border-bottom: 2px solid transparent;
  border-radius: 0;
  padding: 0.35rem 0.55rem;
}

nav button.active {
  color: var(--copper);
  border-bottom-color: var(--gold);
}
</style>
