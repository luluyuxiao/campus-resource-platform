<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { getNotificationFailures, notificationPageSize, replayNotification, type NotificationDeliveryFailure } from '../../api/notifications'
import { formatDateTime } from '../../utils/format'
import { useSessionRequestScope } from '../../utils/session-request-scope'

const failures = ref<NotificationDeliveryFailure[]>([])
const loading = ref(false)
const hasMore = ref(false)
const retrying = ref<number | null>(null)
const error = ref('')
const requestScope = useSessionRequestScope(() => {
  failures.value = []
  loading.value = false
  hasMore.value = false
  retrying.value = null
  error.value = ''
}, () => void load(), true)

async function load(more = false) {
  const scope = requestScope()
  if (!scope || loading.value || retrying.value !== null) return
  loading.value = true
  error.value = ''
  try {
    const page = await getNotificationFailures(more ? failures.value.at(-1)?.id : undefined, scope.signal)
    if (!scope.isCurrent()) return
    failures.value = more ? [...failures.value, ...page] : page
    hasMore.value = page.length === notificationPageSize
  } catch (failure) {
    if (scope.isCurrent()) error.value = failure instanceof Error ? failure.message : '待补发通知加载失败'
  } finally {
    if (scope.isCurrent()) loading.value = false
  }
}

async function replay(id: number) {
  const scope = requestScope()
  if (!scope || retrying.value !== null || loading.value || !failures.value.some((failure) => failure.id === id)) return
  retrying.value = id
  error.value = ''
  try {
    await replayNotification(id, scope.signal)
    if (scope.isCurrent()) failures.value = failures.value.filter((failure) => failure.id !== id)
  } catch (failure) {
    if (scope.isCurrent()) error.value = failure instanceof Error ? failure.message : '重新排队失败'
  } finally {
    if (scope.isCurrent()) retrying.value = null
  }
}

onMounted(() => void load())
</script>

<template>
  <el-card shadow="never" v-loading="loading">
    <template #header>
      <div class="notification-delivery__header">
        <h1>通知补发</h1>
        <el-button text :disabled="retrying !== null" @click="load()">刷新</el-button>
      </div>
    </template>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-table v-if="failures.length" :data="failures" row-key="id">
      <el-table-column prop="id" label="事件" />
      <el-table-column prop="attempts" label="已尝试" />
      <el-table-column label="登记时间">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作">
        <template #default="{ row }">
          <el-button text type="primary" :loading="retrying === row.id"
            :disabled="retrying !== null && retrying !== row.id" @click="replay(row.id)">重新排队</el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-else-if="!loading && !error" description="暂无待补发通知" />
    <el-button v-if="hasMore" text @click="load(true)">加载更多</el-button>
  </el-card>
</template>

<style scoped>
.notification-delivery__header { display: flex; align-items: center; justify-content: space-between; gap: 1rem; }
.notification-delivery__header h1 { margin: 0; font-size: 1.2rem; }
</style>
