<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { getNotifications, markNotificationRead, notificationPageSize, type AuditNotification } from '../../api/notifications'
import { formatDateTime } from '../../utils/format'
import { useSessionRequestScope } from '../../utils/session-request-scope'

const messages = ref<AuditNotification[]>([])
const enabled = ref(true)
const loading = ref(false)
const hasMore = ref(false)
const readingId = ref<number | null>(null)
const error = ref('')
const labels = { 1: '已通过', 2: '未通过', 3: '已下架' } as const
const variants = { 1: 'success', 2: 'danger', 3: 'warning' } as const
const requestScope = useSessionRequestScope(() => {
  messages.value = []
  enabled.value = true
  hasMore.value = false
  loading.value = false
  readingId.value = null
  error.value = ''
}, () => void load())

async function load(more = false) {
  const scope = requestScope()
  if (!scope || loading.value || readingId.value !== null) return
  loading.value = true
  error.value = ''
  try {
    const inbox = await getNotifications(more ? messages.value.at(-1)?.id : undefined, scope.signal)
    if (!scope.isCurrent()) return
    enabled.value = inbox.enabled
    messages.value = more ? [...messages.value, ...inbox.messages] : inbox.messages
    hasMore.value = inbox.messages.length === notificationPageSize
  } catch (failure) {
    if (scope.isCurrent()) error.value = failure instanceof Error ? failure.message : '消息加载失败'
  } finally {
    if (scope.isCurrent()) loading.value = false
  }
}

async function markRead(message: AuditNotification) {
  const scope = requestScope()
  if (!scope || scope.signal.aborted || readingId.value !== null || loading.value
    || !messages.value.includes(message)) return
  readingId.value = message.id
  error.value = ''
  try {
    await markNotificationRead(message.id, scope.signal)
    if (scope.isCurrent()) message.readAt = new Date().toISOString()
  } catch (failure) {
    if (scope.isCurrent()) error.value = failure instanceof Error ? failure.message : '已读状态更新失败'
  } finally {
    if (scope.isCurrent()) readingId.value = null
  }
}

onMounted(() => void load())
</script>

<template>
  <el-card class="inbox-view" shadow="never" v-loading="loading">
    <template #header>
      <div class="inbox-view__header">
        <h1>消息中心</h1>
        <el-button text :disabled="readingId !== null" @click="load()">刷新</el-button>
      </div>
    </template>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-empty v-if="!loading && !error && !messages.length"
      :description="enabled ? '暂无审核通知' : '当前环境暂未启用审核通知'" />
    <ul v-if="messages.length" class="inbox-view__list">
      <li v-for="message in messages" :key="message.id" class="inbox-view__item">
        <div>
          <div class="inbox-view__heading">
            <el-tag :type="variants[message.actionType]" effect="light">{{ labels[message.actionType] }}</el-tag>
            <strong>{{ message.resourceTitle }}</strong>
            <span v-if="!message.readAt" class="inbox-view__unread">未读</span>
          </div>
          <p v-if="message.auditReason">{{ message.auditReason }}</p>
          <small>{{ formatDateTime(message.createdAt) }}</small>
        </div>
        <el-button v-if="!message.readAt" text type="primary" :loading="readingId === message.id"
          :disabled="readingId !== null && readingId !== message.id" @click="markRead(message)">标为已读</el-button>
      </li>
    </ul>
    <el-button v-if="hasMore" text @click="load(true)">加载更多</el-button>
    <RouterLink v-if="messages.length" class="inbox-view__uploads" to="/me/uploads">前往我的上传</RouterLink>
  </el-card>
</template>

<style scoped>
.inbox-view { max-width: 58rem; margin-inline: auto; border-radius: 20px; }
.inbox-view__header, .inbox-view__heading, .inbox-view__item { display: flex; align-items: center; gap: .65rem; }
.inbox-view__header, .inbox-view__item { justify-content: space-between; }
.inbox-view__header h1 { margin: 0; font-size: 1.2rem; }
.inbox-view__heading { flex-wrap: wrap; overflow-wrap: anywhere; }
.inbox-view__list { margin: 0 0 1rem; padding: 0; list-style: none; }
.inbox-view__item { align-items: flex-start; padding: .9rem 0; border-bottom: 1px solid var(--el-border-color-lighter); }
.inbox-view__item > div { min-width: 0; }
.inbox-view__item p { margin: .35rem 0; overflow-wrap: anywhere; white-space: pre-wrap; }
.inbox-view__item small { display: inline-block; margin-top: .35rem; color: var(--el-text-color-secondary); }
.inbox-view__unread, .inbox-view__uploads { color: var(--el-color-primary); font-size: .84rem; }
.inbox-view__uploads { display: inline-block; margin: .55rem; }
</style>
