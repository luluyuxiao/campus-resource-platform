<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useRouter } from 'vue-router'
import { removeFavorite } from '../../api/favorites'
import { getMyFavorites } from '../../api/users'
import { session } from '../../state/session'
import type { PageResult } from '../../types/api'
import type { FavoriteResourceItem } from '../../types/favorite'
import { formatDateTime, formatNumber } from '../../utils/format'
import { useSessionRequestScope } from '../../utils/session-request-scope'

const router = useRouter()
const loading = ref(false)
const removingResourceId = ref<number | null>(null)
const errorMessage = ref('')
const emptyPage = (): PageResult<FavoriteResourceItem> => ({
  records: [], pageNo: 1, pageSize: 10, total: 0, pages: 0,
})
const result = ref(emptyPage())
let latest = 0
const scopeFor = useSessionRequestScope(() => {
  latest++
  result.value = emptyPage()
  errorMessage.value = ''
  removingResourceId.value = null
  loading.value = false
}, () => { void loadFavorites() })

/** 未登录用户不进入个人收藏列表，避免发出必定失败的受保护请求。 */
async function ensureLogin(): Promise<boolean> {
  session.hydrateSession()

  if (session.isLoggedIn.value) {
    return true
  }

  await router.replace({ name: 'login', query: { redirect: '/me/favorites' } })
  return false
}

async function loadFavorites() {
  if (!await ensureLogin()) {
    return
  }

  const scope = scopeFor()
  if (!scope) return
  const id = ++latest
  const current = () => scope.isCurrent() && id === latest
  loading.value = true
  errorMessage.value = ''

  try {
    const page = await getMyFavorites({ pageNo: result.value.pageNo, pageSize: result.value.pageSize }, scope.signal)
    if (current()) result.value = page
  } catch (error) {
    if (current()) errorMessage.value = error instanceof Error ? error.message : '我的收藏加载失败'
  } finally {
    if (current()) loading.value = false
  }
}

function changePage(pageNo: number) {
  result.value.pageNo = pageNo
  void loadFavorites()
}

/** 取消收藏以后重新读取后端列表，保证计数和分页仍以后端为准。 */
async function cancelFavorite(resourceId: number) {
  const scope = scopeFor()
  if (!scope || removingResourceId.value !== null) {
    return
  }

  removingResourceId.value = resourceId
  errorMessage.value = ''

  try {
    await removeFavorite(resourceId, scope.signal)
    if (!scope.isCurrent()) return
    ElMessage.success('已取消收藏')
    await loadFavorites()
  } catch (error) {
    if (scope.isCurrent()) errorMessage.value = error instanceof Error ? error.message : '取消收藏失败'
  } finally {
    if (scope.isCurrent()) removingResourceId.value = null
  }
}

function refreshProtectedHistory() {
  if (result.value.records.some(item => item.visibility && item.visibility !== 'PUBLIC')) {
    result.value = { ...result.value, records: [] }
    void loadFavorites()
  }
}
onMounted(() => {
  void loadFavorites()
  window.addEventListener('focus', refreshProtectedHistory)
})
onBeforeUnmount(() => window.removeEventListener('focus', refreshProtectedHistory))
</script>

<template>
  <section class="my-favorites-view">
    <el-card shadow="never">
      <template #header>
        <div class="my-favorites-view__header">
          <span>我的收藏</span>
          <el-button text :loading="loading" @click="loadFavorites">刷新</el-button>
        </div>
      </template>

      <el-alert v-if="errorMessage" class="my-favorites-view__alert" type="error" :title="errorMessage" :closable="false" show-icon />

      <el-table v-loading="loading" :data="result.records" empty-text="暂无收藏资料">
        <el-table-column label="资料标题" min-width="220">
          <template #default="scope">
            <RouterLink v-if="scope.row.title" :to="{ name: scope.row.visibility && scope.row.visibility !== 'PUBLIC' ? 'space-resource-detail' : 'resource-detail', params: { resourceId: scope.row.resourceId } }">{{ scope.row.title }}</RouterLink>
            <span v-else>资料暂不可用</span>
          </template>
        </el-table-column>
        <el-table-column prop="courseName" label="课程" min-width="130" />
        <el-table-column label="下载" width="90">
          <template #default="scope">{{ formatNumber(scope.row.downloadCount) }}</template>
        </el-table-column>
        <el-table-column label="收藏" width="90">
          <template #default="scope">{{ formatNumber(scope.row.favoriteCount) }}</template>
        </el-table-column>
        <el-table-column label="资料创建时间" min-width="170">
          <template #default="scope">{{ formatDateTime(scope.row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="收藏时间" min-width="170">
          <template #default="scope">{{ formatDateTime(scope.row.favoriteAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="scope">
            <el-button :data-test="`remove-favorite-${scope.row.resourceId}`" text type="danger" :loading="removingResourceId === scope.row.resourceId" @click="cancelFavorite(scope.row.resourceId)">取消收藏</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-if="result.total > 0"
        class="my-favorites-view__pagination"
        background
        layout="total, prev, pager, next"
        :current-page="result.pageNo"
        :page-size="result.pageSize"
        :total="result.total"
        @current-change="changePage"
      />
    </el-card>
  </section>
</template>
