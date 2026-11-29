<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  getSearchIndexOverview,
  retrySearchIndexJob,
  type SearchIndexJob,
  type SearchIndexOverview,
} from '../../api/admin/search-index'
import { formatDateTime, formatNumber } from '../../utils/format'
import { useSessionRequestScope } from '../../utils/session-request-scope'

const overview = ref<SearchIndexOverview | null>(null)
const resourceFilter = ref('')
const queriedResource = ref<number>()
const loading = ref(false)
const retrying = ref<number | null>(null)
const error = ref('')
const notice = ref('')

const stateLabel = {
  READY: '已到调度时间',
  WAITING: '等待完成',
  BACKOFF: '等待重试',
  INDEXED: '已写入索引',
  STALE: '资料版本已变化',
} as const
const stateType = { READY: 'info', WAITING: 'info', BACKOFF: 'warning', INDEXED: 'success', STALE: 'danger' } as const
const failureLabels: Record<string, string> = {
  RABBITMQ_PUBLISH_FAILED: 'RabbitMQ 投递未确认',
  FILE_UNAVAILABLE: '资料文件暂不可用',
  EXTRACTION_FAILED: '正文提取失败',
  ELASTICSEARCH_WRITE_FAILED: 'Elasticsearch 写入失败',
  COMPLETION_FAILED: '任务完成状态回写失败',
}

const requestScope = useSessionRequestScope(() => {
  overview.value = null
  resourceFilter.value = ''
  queriedResource.value = undefined
  loading.value = false
  retrying.value = null
  error.value = ''
  notice.value = ''
}, () => void load(), true)

async function load() {
  const scope = requestScope()
  if (!scope || loading.value || retrying.value !== null) return
  const raw = resourceFilter.value.trim()
  const resourceId = raw ? Number(raw) : undefined
  error.value = ''
  if (resourceId !== undefined && (!/^[1-9][0-9]*$/.test(raw) || !Number.isSafeInteger(resourceId))) {
    error.value = '请输入有效的资料 ID'
    return
  }
  loading.value = true
  try {
    const result = await getSearchIndexOverview(resourceId, scope.signal)
    if (!scope.isCurrent()) return
    overview.value = result
    queriedResource.value = resourceId
  } catch (failure) {
    if (scope.isCurrent()) error.value = failure instanceof Error ? failure.message : '索引任务加载失败'
  } finally {
    if (scope.isCurrent()) loading.value = false
  }
}

async function retry(job: SearchIndexJob) {
  const scope = requestScope()
  if (!scope || !job.retryToken || loading.value || retrying.value !== null) return
  retrying.value = job.resourceId
  error.value = ''
  notice.value = ''
  try {
    await retrySearchIndexJob(job.resourceId, job.revision, job.retryToken, scope.signal)
    if (!scope.isCurrent()) return
    notice.value = `资料 ${job.resourceId} 已重新排队`
  } catch (failure) {
    if (scope.isCurrent()) error.value = failure instanceof Error ? failure.message : '重新排队失败'
  } finally {
    if (scope.isCurrent()) retrying.value = null
  }
  if (scope.isCurrent() && notice.value) await load()
}

onMounted(() => void load())
</script>

<template>
  <el-card shadow="never" class="search-operations" v-loading="loading">
    <template #header>
      <div class="search-operations__header">
        <h1>全文索引运维</h1>
        <el-button text :disabled="retrying !== null" @click="load">刷新</el-button>
      </div>
    </template>

    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-alert v-if="notice" :title="notice" type="success" :closable="false" />
    <form v-if="overview?.enabled !== false" class="search-operations__filter" @submit.prevent="load">
      <el-input v-model="resourceFilter" aria-label="资料 ID" placeholder="按资料 ID 查询" inputmode="numeric" clearable />
      <el-button native-type="submit" :disabled="retrying !== null">查询</el-button>
    </form>
    <el-empty v-if="overview && !overview.enabled" description="当前环境未启用全文索引" />
    <template v-else-if="overview">
      <dl v-if="overview.backlog" class="search-operations__stats" aria-label="索引积压">
        <div><dt>未完成</dt><dd>{{ formatNumber(overview.backlog.pending) }}</dd></div>
        <div><dt>已到调度时间</dt><dd>{{ formatNumber(overview.backlog.ready) }}</dd></div>
        <div><dt>有失败记录</dt><dd>{{ formatNumber(overview.backlog.withFailures) }}</dd></div>
      </dl>

      <el-alert v-if="overview.elasticsearchProbe?.probeFailureCode" type="warning" :closable="false"
        :title="`Elasticsearch 探测失败 · ${formatDateTime(overview.elasticsearchProbe.probeAt)}`" />
      <p v-else class="search-operations__probe">
        {{ overview.elasticsearchProbe ? `Elasticsearch 最近探测正常 · ${formatDateTime(overview.elasticsearchProbe.probeAt)}` : '等待 Elasticsearch 首次探测' }}
      </p>

      <p v-if="queriedResource === undefined" class="search-operations__probe">按下次调度时间显示前 30 条未完成记录。</p>

      <el-table :data="overview.jobs" row-key="resourceId" :empty-text="queriedResource ? '暂无该资料的索引任务' : '暂无未完成的索引任务'">
        <el-table-column prop="resourceId" label="资料 ID" min-width="100" />
        <el-table-column label="版本" min-width="120">
          <template #default="{ row }">
            <div>任务 {{ row.revision }}</div>
            <small>当前 {{ row.currentRevision ?? '—' }} · 索引 {{ row.indexedRevision ?? '—' }}</small>
          </template>
        </el-table-column>
        <el-table-column label="调度状态" min-width="160">
          <template #default="{ row }">
            <el-tag :type="stateType[(row as SearchIndexJob).state]" effect="light">{{ stateLabel[(row as SearchIndexJob).state] }}</el-tag>
            <div>尝试 {{ row.attempts }} 次</div>
            <small v-if="row.nextAttemptAt">下次 {{ formatDateTime(row.nextAttemptAt) }}</small>
          </template>
        </el-table-column>
        <el-table-column label="最近失败" min-width="170">
          <template #default="{ row }">
            <template v-if="row.failureCode">
              <div>{{ failureLabels[row.failureCode] ?? '索引任务失败' }}</div>
              <small>{{ formatDateTime(row.failedAt) }}</small>
            </template>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column label="手动补偿" min-width="160">
          <template #default="{ row }">
            <el-button v-if="row.retryToken" type="primary" text
              :loading="retrying === row.resourceId" :disabled="retrying !== null && retrying !== row.resourceId"
              @click="retry(row)">立即重试</el-button>
            <small v-if="row.lastRetriedAt" class="search-operations__audit">
              管理员 {{ row.lastRetriedBy }} · {{ formatDateTime(row.lastRetriedAt) }}
            </small>
            <span v-if="!row.retryToken && !row.lastRetriedAt">—</span>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </el-card>
</template>

<style scoped>
.search-operations { min-width: 0; }
.search-operations__header, .search-operations__filter { display: flex; align-items: center; gap: 12px; }
.search-operations__header { justify-content: space-between; }
.search-operations__header h1 { margin: 0; font-size: 1.2rem; }
.search-operations__filter { max-width: 24rem; margin: 14px 0; }
.search-operations__stats { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin: 0 0 12px; }
.search-operations__stats > div { padding: 12px; border-radius: 14px; background: var(--el-fill-color-light); }
.search-operations__stats dt, .search-operations__probe, .search-operations small { color: var(--el-text-color-secondary); }
.search-operations__stats dd { margin: 4px 0 0; font-size: 1.5rem; font-weight: 650; font-variant-numeric: tabular-nums; }
.search-operations__audit { display: block; }
.search-operations :deep(.el-alert + .el-alert),
.search-operations :deep(.el-alert + .search-operations__stats) { margin-top: 12px; }
</style>
