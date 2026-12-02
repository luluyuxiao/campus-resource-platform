<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { claims, type ClaimActivity, type ClaimJob, type ClaimPage } from '../../api/claims'
import { formatDateTime } from '../../utils/format'
import { useSessionRequestScope } from '../../utils/session-request-scope'

function localDateTime(ms: number) {
  const date = new Date(ms)
  return new Date(ms - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 16)
}

function defaultForm() {
  const now = Date.now()
  return { title: '', description: '', total: 100, starts: localDateTime(now), ends: localDateTime(now + 86_400_000) }
}

const form = reactive(defaultForm())
const page = ref<ClaimPage | null>(null)
const beforeId = ref<number>()
const selected = ref<ClaimActivity | null>(null)
const jobs = ref<ClaimJob[]>([])
const busy = ref(false)
const loading = ref(false)
const jobsLoading = ref(false)
const message = ref('')
const error = ref('')
let listVersion = 0
let jobsVersion = 0
const failureNames: Record<string, string> = {
  UNROUTABLE: '消息无路由',
  BROKER_NACK: 'Broker 拒绝',
  PUBLISH_FAILED: '消息发送失败',
  PUBLISH_INTERRUPTED: '发送中断',
  CONFIRM_UNKNOWN: '发布确认未知',
  CONSUMER_FAILED: '兑现事务失败',
}

function reset() {
  listVersion++
  jobsVersion++
  Object.assign(form, defaultForm())
  beforeId.value = undefined
  page.value = selected.value = null
  jobs.value = []
  busy.value = loading.value = jobsLoading.value = false
  message.value = error.value = ''
}
const begin = useSessionRequestScope(reset, () => { void load() }, true)
const failureText = (failure: unknown) => failure instanceof Error ? failure.message : '操作未完成'

async function load(id = beforeId.value) {
  const scope = begin()
  if (!scope) return
  const version = ++listVersion
  const current = () => version === listVersion && scope.isCurrent()
  loading.value = true
  try {
    const result = await claims.adminList(id, scope.signal)
    if (current()) {
      beforeId.value = id
      page.value = result
    }
  } catch (failure) {
    if (current()) error.value = failureText(failure)
  } finally {
    if (current()) loading.value = false
  }
}

async function publish() {
  const scope = begin()
  if (!scope || busy.value) return
  error.value = message.value = ''
  const startsAt = new Date(form.starts).getTime()
  const endsAt = new Date(form.ends).getTime()
  if (!Number.isFinite(startsAt) || !Number.isFinite(endsAt) || endsAt <= startsAt) {
    error.value = '结束时间须晚于开始时间'
    return
  }
  busy.value = true
  try {
    await claims.publish({ title: form.title.trim(), description: form.description.trim(), total: form.total, startsAt, endsAt }, scope.signal)
    if (!scope.isCurrent()) return
    Object.assign(form, defaultForm())
    message.value = '活动已发布'
    beforeId.value = undefined
    await load()
  } catch (failure) {
    if (scope.isCurrent()) error.value = failureText(failure)
  } finally {
    if (scope.isCurrent()) busy.value = false
  }
}

async function inspect(activity: ClaimActivity) {
  const scope = begin()
  if (!scope) return
  const version = ++jobsVersion
  const current = () => version === jobsVersion && scope.isCurrent()
  selected.value = activity
  jobs.value = []
  jobsLoading.value = true
  try {
    const result = await claims.jobs(activity.id, scope.signal)
    if (current()) jobs.value = result
  } catch (failure) {
    if (current()) error.value = failureText(failure)
  } finally {
    if (current()) jobsLoading.value = false
  }
}

async function retry() {
  const scope = begin()
  const activity = selected.value
  if (!scope || !activity || busy.value) return
  busy.value = true
  error.value = message.value = ''
  try {
    const expedited = await claims.retry(activity.id, scope.signal)
    if (!scope.isCurrent()) return
    message.value = expedited ? `已提前调度 ${expedited} 条任务` : '没有可提前调度的任务'
    if (selected.value?.id === activity.id) await inspect(activity)
    await load()
  } catch (failure) {
    if (scope.isCurrent()) error.value = failureText(failure)
  } finally {
    if (scope.isCurrent()) busy.value = false
  }
}

onMounted(() => { void load() })
</script>

<template>
  <section class="claim-admin">
    <h1>限量领取管理</h1>
    <p v-if="message" role="status">{{ message }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>

    <el-card shadow="never">
      <template #header>发布活动</template>
      <form class="publish-form" @submit.prevent="publish">
        <label>活动标题<input v-model="form.title" required maxlength="120"></label>
        <label>总名额<input v-model.number="form.total" type="number" min="1" max="1000" required></label>
        <label class="description">领取说明<textarea v-model="form.description" rows="3" maxlength="1000" required></textarea></label>
        <label>开始时间（浏览器时区）<input v-model="form.starts" type="datetime-local" required></label>
        <label>结束时间（浏览器时区）<input v-model="form.ends" type="datetime-local" required></label>
        <el-button type="primary" native-type="submit" :loading="busy">发布活动</el-button>
      </form>
    </el-card>

    <el-card shadow="never">
      <template #header><div class="heading">活动<el-button text :loading="loading" @click="load()">刷新</el-button></div></template>
      <el-table :data="page?.records ?? []" empty-text="暂无活动">
        <el-table-column prop="title" label="活动" min-width="180"/>
        <el-table-column prop="total" label="总名额" width="84"/>
        <el-table-column prop="claimed" label="已领取" width="84"/>
        <el-table-column label="处理中" width="84">
          <template #default="{ row }">{{ row.reserved - row.claimed }}</template>
        </el-table-column>
        <el-table-column label="剩余" width="84">
          <template #default="{ row }">{{ row.total - row.reserved }}</template>
        </el-table-column>
        <el-table-column label="异步任务" width="125">
          <template #default="{ row }"><el-button text type="primary" @click="inspect(row)">查看任务</el-button></template>
        </el-table-column>
      </el-table>
      <div v-if="beforeId || page?.nextBeforeId" class="pagination">
        <el-button v-if="beforeId" :disabled="loading" @click="beforeId = undefined; load()">返回最新</el-button>
        <el-button v-if="page?.nextBeforeId" :disabled="loading" @click="load(page.nextBeforeId)">查看更多</el-button>
      </div>
    </el-card>

    <el-card v-if="selected" shadow="never">
      <template #header>
        <div class="heading"><span>{{ selected.title }} · 待处理任务</span>
          <div>
            <el-button text :loading="jobsLoading" @click="inspect(selected)">刷新任务</el-button>
            <el-button type="primary" :loading="busy" @click="retry">提前重试</el-button>
          </div>
        </div>
      </template>
      <el-table :data="jobs" :aria-busy="jobsLoading" empty-text="暂无待处理任务">
        <el-table-column prop="requestId" label="领取编号" min-width="290"/>
        <el-table-column prop="attempts" label="投递次数" width="105"/>
        <el-table-column label="下次投递" min-width="180">
          <template #default="{ row }">{{ formatDateTime(row.nextAttemptAt) }}</template>
        </el-table-column>
        <el-table-column label="最近失败" min-width="175">
          <template #default="{ row }">{{ row.lastFailure ? (failureNames[row.lastFailure] ?? row.lastFailure) : '—' }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </section>
</template>

<style scoped>
.claim-admin { display: grid; gap: 1rem; width: min(1080px, 100%); color: #222a37; }
.claim-admin h1 { margin: 0; font-size: clamp(1.55rem, 4vw, 2.45rem); }
.claim-admin p { margin: 0; }
.publish-form { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; max-width: 740px; }
.publish-form label { display: grid; gap: 5px; font-size: .9rem; font-weight: 600; }
.publish-form :is(input, textarea) { width: 100%; border-radius: 8px; padding: 9px; border: 1px solid #ced7e4; font: inherit; color: inherit; }
.description { grid-column: 1 / -1; }
.publish-form button { justify-self: start; }
.heading { display: flex; justify-content: space-between; align-items: center; gap: 8px; flex-wrap: wrap; }
.pagination { display: flex; justify-content: flex-end; margin-top: 12px; }
.error { color: #a02938; }
@media (max-width: 690px) { .publish-form { grid-template-columns: 1fr; } }
</style>
