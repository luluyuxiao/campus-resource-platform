<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { addFavorite, getFavoriteStatus, removeFavorite } from '../api/favorites'
import { createDownloadRecord, downloadFile } from '../api/downloads'
import { getResourceDetail } from '../api/resources'
import { spaces } from '../api/spaces'
import ResourcePreviewDialog from '../components/ResourcePreviewDialog.vue'
import { session } from '../state/session'
import type { ResourceDetail, ResourcePreviewTarget } from '../types/resource'
import { getResourceStatusLabel, getResourceTypeLabel } from '../types/enums'
import { formatDateTime } from '../utils/format'
import { saveDownloadBlob } from '../utils/file-download'
import { ApiBusinessError } from '../utils/request'
import { useSessionRequestScope } from '../utils/session-request-scope'

const props = defineProps<{ space?: boolean }>()
const route = useRoute()
const router = useRouter()
const detail = ref<ResourceDetail | null>(null)
const loading = ref(false)
const errorMessage = ref('')
const favorited = ref(false)
const favoriteLoading = ref(false)
const favoriteError = ref('')
// 将嵌套会话计算属性提升为顶层绑定，确保模板按布尔值而非 Ref 对象判断。
const isLoggedIn = session.isLoggedIn
const downloadLoading = ref(false)
const downloadError = ref('')
const downloadNotice = ref('')
const preview = ref<ResourcePreviewTarget | null>(null)
const backRoute = { name: props.space ? 'personal-space' : 'search' }
const backLabel = props.space ? '返回我的空间' : '返回资料搜索'
let latest = 0

function clearSpaceDetail() {
  latest++
  detail.value = null
  preview.value = null
  favorited.value = false
  errorMessage.value = favoriteError.value = downloadError.value = downloadNotice.value = ''
  favoriteLoading.value = downloadLoading.value = loading.value = false
}

const begin = useSessionRequestScope(() => {
  if (props.space) clearSpaceDetail()
}, () => {
  if (props.space) void refreshSpaceDetail()
})

async function refreshSpaceDetail() {
  if (!props.space) return
  clearSpaceDetail()
  await loadDetail()
  if (detail.value) await loadFavoriteStatus()
}

function hideRevokedSpace(error: unknown) {
  if (props.space && error instanceof ApiBusinessError && [40301, 40401].includes(error.code)) {
    clearSpaceDetail()
    errorMessage.value = error.message
  }
}

function getResourceId(): number | null {
  const rawResourceId = route.params.resourceId
  const resourceId = Number(rawResourceId)

  return Number.isInteger(resourceId) && resourceId > 0 ? resourceId : null
}

async function loadDetail() {
  const resourceId = getResourceId()

  if (!resourceId) {
    errorMessage.value = '资料 ID 不合法'
    return
  }

  const scope = props.space ? begin() : undefined
  if (scope === null) return
  const call = ++latest
  const isCurrent = () => call === latest && (!scope || scope.isCurrent())
  loading.value = true
  errorMessage.value = ''

  try {
    const result = scope ? await spaces.resource(resourceId, scope.signal) : await getResourceDetail(resourceId)
    if (isCurrent()) detail.value = result
  } catch (error) {
    if (isCurrent()) errorMessage.value = error instanceof Error ? error.message : '资料详情加载失败'
  } finally {
    if (isCurrent()) loading.value = false
  }
}

/** 仅在已有会话时读取收藏关系，游客不应调用受保护的收藏状态接口。 */
async function loadFavoriteStatus() {
  const resourceId = getResourceId()

  if (!resourceId || !session.isLoggedIn.value) {
    return
  }

  const scope = props.space ? begin() : undefined
  if (scope === null) return
  const call = latest
  const isCurrent = () => !scope || (call === latest && scope.isCurrent())
  favoriteError.value = ''
  try {
    const result = await getFavoriteStatus(resourceId)
    if (isCurrent()) favorited.value = result.favorited
  } catch (error) {
    if (!isCurrent()) return
    hideRevokedSpace(error)
    favoriteError.value = error instanceof Error ? error.message : '收藏状态加载失败'
  }
}

/** 切换收藏前先处理游客入口，成功后以服务端返回的收藏数为准。 */
async function toggleFavorite() {
  const resourceId = getResourceId()

  if (!resourceId) {
    errorMessage.value = '资料 ID 不合法'
    return
  }

  if (!session.isLoggedIn.value) {
    void router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }

  const scope = props.space ? begin() : undefined
  if (scope === null) return
  favoriteLoading.value = true
  favoriteError.value = ''

  try {
    const result = favorited.value ? await removeFavorite(resourceId) : await addFavorite(resourceId)
    if (scope && !scope.isCurrent()) return
    favorited.value = result.favorited

    if (detail.value) {
      detail.value.favoriteCount = result.favoriteCount
    }

    ElMessage.success(result.favorited ? '已收藏资料' : '已取消收藏')
  } catch (error) {
    if (scope && !scope.isCurrent()) return
    hideRevokedSpace(error)
    favoriteError.value = error instanceof Error ? error.message : '收藏操作失败'
  } finally {
    if (!scope || scope.isCurrent()) favoriteLoading.value = false
  }
}

/** 严格保持后端定义的两步下载链路，避免前端直接拼接任何存储路径。 */
async function startDownload() {
  const resourceId = getResourceId()

  if (!resourceId) {
    errorMessage.value = '资料 ID 不合法'
    return
  }

  if (!session.isLoggedIn.value) {
    void router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }

  const scope = props.space ? begin() : undefined
  if (scope === null) return
  downloadLoading.value = true
  downloadError.value = ''
  downloadNotice.value = ''

  try {
    const record = scope ? await createDownloadRecord(resourceId, detail.value?.revision, scope.signal)
      : await createDownloadRecord(resourceId)
    if (scope && !scope.isCurrent()) return
    const file = scope ? await downloadFile(record.downloadRecordId, record.downloadTicket, scope.signal)
      : await downloadFile(record.downloadRecordId, record.downloadTicket)
    if (scope && !scope.isCurrent()) return

    saveDownloadBlob(file.blob, file.fileName)
    downloadNotice.value = record.counted ? '下载已开始，本次下载已计入统计。' : '下载已开始，本次下载未确认计入统计。'
  } catch (error) {
    // 42901 等业务错误在请求层已保留后端 message，页面不伪造限流文案。
    if (scope && !scope.isCurrent()) return
    hideRevokedSpace(error)
    downloadError.value = error instanceof Error ? error.message : '下载失败'
  } finally {
    if (!scope || scope.isCurrent()) downloadLoading.value = false
  }
}

function openPreview() {
  if (!detail.value) return
  if (!isLoggedIn.value) {
    void router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  const { resourceId, revision, title } = detail.value
  preview.value = { resourceId, revision, title, scope: 'public' }
}

function restoreProtectedDetail(event: PageTransitionEvent) {
  if (event.persisted) void refreshSpaceDetail()
}

onMounted(() => {
  if (props.space) {
    void refreshSpaceDetail()
    window.addEventListener('focus', refreshSpaceDetail)
    window.addEventListener('pageshow', restoreProtectedDetail)
  } else {
    void loadDetail()
    void loadFavoriteStatus()
  }
})
onBeforeUnmount(() => {
  window.removeEventListener('focus', refreshSpaceDetail)
  window.removeEventListener('pageshow', restoreProtectedDetail)
})
</script>

<template>
  <section class="resource-detail-view" v-loading="loading">
    <el-alert v-if="errorMessage" type="error" :title="errorMessage" :closable="false" show-icon>
      <template #default>
        <RouterLink :to="backRoute">{{ backLabel }}</RouterLink>
      </template>
    </el-alert>

    <article v-else-if="detail" class="resource-detail-view__surface">
      <RouterLink class="resource-detail-view__back" :to="backRoute">‹ {{ backLabel }}</RouterLink>
      <header class="resource-detail-view__header">
        <h1>{{ detail.title }}</h1>
        <el-tag round type="success">{{ space ? '空间资料' : getResourceStatusLabel(detail.status) }}</el-tag>
      </header>

      <p class="resource-detail-view__description">{{ detail.description || '暂无资料简介' }}</p>

      <div class="resource-detail-view__actions">
        <el-button class="resource-detail-view__primary" round data-test="preview-button" type="primary" @click="openPreview">
          {{ isLoggedIn ? '预览资料' : '登录后预览' }}
        </el-button>
        <el-button round data-test="download-button" :loading="downloadLoading" :disabled="downloadLoading" @click="startDownload">
          {{ isLoggedIn ? '下载资料' : '登录后下载' }}
        </el-button>
        <el-button round data-test="favorite-button" :loading="favoriteLoading" :disabled="favoriteLoading" @click="toggleFavorite">
          {{ isLoggedIn ? (favorited ? '取消收藏' : '收藏资料') : '登录后收藏' }}
        </el-button>
      </div>

      <el-alert
        v-if="favoriteError"
        class="resource-detail-view__favorite-alert"
        type="warning"
        :title="favoriteError"
        :closable="false"
        show-icon
      />
      <el-alert v-if="downloadError" class="resource-detail-view__favorite-alert" type="error" :title="downloadError" :closable="false" show-icon />
      <el-alert v-if="downloadNotice" class="resource-detail-view__favorite-alert" type="success" :title="downloadNotice" :closable="false" show-icon />

      <dl class="resource-detail-view__metadata">
        <div><dt>资料 ID</dt><dd>{{ detail.resourceId }}</dd></div>
        <div><dt>分类</dt><dd>{{ detail.categoryName }}</dd></div>
        <div><dt>课程</dt><dd>{{ detail.courseName }}</dd></div>
        <div><dt>资料类型</dt><dd>{{ getResourceTypeLabel(detail.resourceType) }}</dd></div>
        <div><dt>创建时间</dt><dd>{{ formatDateTime(detail.createdAt) }}</dd></div>
        <div>
          <dt>标签</dt>
          <dd class="resource-detail-view__tags">
            <el-tag v-for="tag in detail.tags" :key="tag" round size="small">{{ tag }}</el-tag>
            <span v-if="detail.tags.length === 0">无</span>
          </dd>
        </div>
      </dl>

      <div class="resource-detail-view__statistics">
        <el-statistic title="下载量" :value="detail.downloadCount" />
        <el-statistic title="收藏量" :value="detail.favoriteCount" />
        <el-statistic v-if="!space" title="热度分" :value="detail.hotScore" />
      </div>
    </article>
    <ResourcePreviewDialog v-model="preview" />
  </section>
</template>

<style scoped>
.resource-detail-view { width: min(880px, 100%); }
.resource-detail-view__surface {
  padding: clamp(20px, 5vw, 44px);
  border: 1px solid #e8ebf0;
  border-radius: 26px;
  background: #fcfdff;
  color: #202733;
  box-shadow: 0 14px 44px rgb(28 43 72 / 7%);
}
.resource-detail-view__back { display: inline-block; margin-bottom: 22px; color: #215e9c; font-size: 0.875rem; text-decoration: none; }
.resource-detail-view__back:hover { text-decoration: underline; }
.resource-detail-view__header { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 12px; }
.resource-detail-view__header h1 { flex: 1 1 12em; margin: 0; color: #1d2633; font-size: clamp(1.5rem, 4vw, 2.35rem); line-height: 1.24; overflow-wrap: anywhere; }
.resource-detail-view__description { margin: 14px 0 22px; color: #515d6d; line-height: 1.75; white-space: pre-wrap; overflow-wrap: anywhere; }
.resource-detail-view__actions { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 26px; }
.resource-detail-view__actions :deep(.el-button) { min-height: 42px; margin: 0; padding-inline: 17px; }
.resource-detail-view__primary { --el-button-bg-color: #2262ac; --el-button-border-color: #2262ac; --el-button-hover-bg-color: #19528f; --el-button-hover-border-color: #19528f; --el-button-active-bg-color: #174779; --el-button-active-border-color: #174779; }
.resource-detail-view__favorite-alert { margin-bottom: 16px; }
.resource-detail-view__metadata { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 165px), 1fr)); gap: 20px 24px; margin: 0; padding: 20px; border-radius: 17px; background: #f1f4f8; }
.resource-detail-view__metadata dt { margin-bottom: 4px; color: #526071; font-size: 0.8rem; }
.resource-detail-view__metadata dd { margin: 0; overflow-wrap: anywhere; }
.resource-detail-view__tags { display: flex; flex-wrap: wrap; gap: 4px; }
.resource-detail-view__statistics { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin-top: 24px; font-variant-numeric: tabular-nums; }
@media (prefers-reduced-motion: no-preference) {
  .resource-detail-view__actions :deep(.el-button) { transition: background-color 140ms, border-color 140ms, transform 140ms; }
  .resource-detail-view__actions :deep(.el-button:active:not(.is-disabled)) { transform: scale(0.97); }
}
</style>
