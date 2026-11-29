<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getCategories } from '../api/categories'
import { searchResources } from '../api/search'
import ResourcePreviewDialog from '../components/ResourcePreviewDialog.vue'
import SearchKeywordInput from '../components/SearchKeywordInput.vue'
import { session } from '../state/session'
import type { PageResult } from '../types/api'
import type { CategoryItem } from '../types/category'
import type { ResourcePreviewTarget } from '../types/resource'
import type { SearchResourceItem, SearchResourceQuery, SearchResourceSortBy } from '../types/search'
import { getResourceTypeLabel } from '../types/enums'
import { formatDateTime, formatNumber } from '../utils/format'

const route = useRoute()
const router = useRouter()
const pageSize = 10
const resourceTypes = [1, 2, 3, 4, 5, 99]
const categories = ref<CategoryItem[]>([])
const results = ref<PageResult<SearchResourceItem>>({
  records: [],
  pageNo: 1,
  pageSize,
  total: 0,
  pages: 0,
})
const loading = ref(false)
const categoryError = ref('')
const searchError = ref('')
const preview = ref<ResourcePreviewTarget | null>(null)
const previewLabel = computed(() => session.isLoggedIn.value ? '预览' : '登录后预览')
type PublicSearchQuery = Omit<SearchResourceQuery, 'metadataOnly'>
let displayedQuery: PublicSearchQuery | undefined
let searchRequest = 0

watch(() => route.fullPath, () => { preview.value = null })

const sortOptions: Array<{ value: SearchResourceSortBy; label: string }> = [
  { value: 'relevance', label: '相关度' },
  { value: 'createdAt', label: '最新创建' },
  { value: 'hotScore', label: '热度最高' },
  { value: 'downloadCount', label: '下载最多' },
  { value: 'favoriteCount', label: '收藏最多' },
]

function routeText(key: keyof SearchResourceQuery) {
  const value = route.query[key]
  return typeof value === 'string' ? value : undefined
}

function routePositiveInt(key: keyof SearchResourceQuery, maximum = Number.MAX_SAFE_INTEGER) {
  const value = Number(routeText(key))
  return Number.isSafeInteger(value) && value > 0 && value <= maximum ? value : undefined
}

const routeResourceType = routePositiveInt('resourceType')
// 后端以有符号 int 计算分页偏移。
const maxPageNo = Math.floor((2 ** 31 - 1) / pageSize) + 1
const filters = ref<PublicSearchQuery>({
  keyword: routeText('keyword') ?? '',
  categoryId: routePositiveInt('categoryId'),
  courseName: routeText('courseName'),
  resourceType: resourceTypes.find((type) => type === routeResourceType),
  tag: routeText('tag'),
  sortBy: sortOptions.find(({ value }) => value === routeText('sortBy'))?.value ?? 'relevance',
  order: routeText('order') === 'asc' ? 'asc' : 'desc',
  pageNo: routePositiveInt('pageNo', maxPageNo) ?? 1,
  pageSize,
})

const resultStart = computed(() => (results.value.total === 0 ? 0 : (results.value.pageNo - 1) * results.value.pageSize + 1))

function buildQuery(): PublicSearchQuery {
  const keyword = filters.value.keyword?.trim()

  return {
    ...filters.value,
    keyword: keyword || undefined,
    sortBy: !keyword && filters.value.sortBy === 'relevance' ? 'createdAt' : filters.value.sortBy,
  }
}

function titleParts(item: SearchResourceItem) {
  return item.highlights?.find(({ field }) => field === 'title')?.parts
    ?? [{ text: item.title, matched: false }]
}

function excerpt(item: SearchResourceItem) {
  return item.highlights?.find(({ field }) => field === 'body')
    ?? item.highlights?.find(({ field }) => field === 'description')
}

async function loadCategories() {
  categoryError.value = ''

  try {
    categories.value = await getCategories({ parentId: 0 })
  } catch (error) {
    categoryError.value = error instanceof Error ? error.message : '分类加载失败'
  }
}

async function loadResources() {
  const currentRequest = ++searchRequest
  loading.value = true
  searchError.value = ''

  try {
    const query = buildQuery()
    const result = await searchResources(query)
    if (currentRequest !== searchRequest) return
    results.value = result
    displayedQuery = { ...query, pageNo: results.value.pageNo }
  } catch (error) {
    if (currentRequest === searchRequest) {
      searchError.value = error instanceof Error ? error.message : '资料搜索失败'
    }
  } finally {
    if (currentRequest === searchRequest) loading.value = false
  }
}

function openPreview({ resourceId, revision, title }: SearchResourceItem) {
  if (!session.isLoggedIn.value) {
    const redirect = router.resolve({
      name: 'search',
      query: { ...displayedQuery, pageSize: undefined },
    }).fullPath
    void router.push({ name: 'login', query: { redirect } })
    return
  }
  if (revision === undefined) {
    ElMessage.warning('缺少资料版本，请重新搜索后再预览。')
    return
  }
  preview.value = { resourceId, revision, title, scope: 'public' }
}

function submitSearch() {
  filters.value.pageNo = 1
  const keyword = filters.value.keyword?.trim()

  // 只同步关键词到 URL，方便演示页刷新或分享时复现入口搜索条件。
  void router.replace({
    name: 'search',
    query: keyword ? { keyword } : {},
  })
  void loadResources()
}

function resetFilters() {
  filters.value = {
    keyword: '',
    sortBy: 'relevance',
    order: 'desc',
    pageNo: 1,
    pageSize,
  }
  void router.replace({ name: 'search' })
  void loadResources()
}

function changePage(pageNo: number) {
  filters.value.pageNo = pageNo
  void loadResources()
}

onMounted(() => {
  void loadCategories()
  void loadResources()
})
</script>

<template>
  <section class="search-view">
    <el-card shadow="never">
      <template #header>
        <div class="search-view__header">
          <span>公开资料搜索</span>
          <span class="search-view__summary">当前展示第 {{ resultStart }} 条起的已审核通过资料</span>
        </div>
      </template>

      <el-alert
        v-if="categoryError"
        class="search-view__alert"
        type="warning"
        :title="`分类筛选不可用：${categoryError}`"
        :closable="false"
        show-icon
      />
      <el-alert v-if="searchError" class="search-view__alert" type="error" :title="searchError" :closable="false" show-icon />

      <el-form class="search-view__form" :model="filters" label-position="top" @submit.prevent="submitSearch">
        <el-row :gutter="16">
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="关键词">
              <SearchKeywordInput
                :model-value="filters.keyword ?? ''"
                placeholder="标题、课程、标签或文档正文"
                @update:model-value="filters.keyword = $event"
                @submit="submitSearch"
              />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="分类">
              <el-select v-model="filters.categoryId" placeholder="全部分类" clearable class="search-view__control">
                <el-option v-for="category in categories" :key="category.categoryId" :label="category.categoryName" :value="category.categoryId" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="课程名称">
              <el-input v-model="filters.courseName" placeholder="例如：数据结构" clearable />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="资料类型">
              <el-select v-model="filters.resourceType" placeholder="全部类型" clearable class="search-view__control">
                <el-option v-for="type in resourceTypes" :key="type" :label="getResourceTypeLabel(type)" :value="type" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="标签">
              <el-input v-model="filters.tag" placeholder="例如：复习" clearable />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="4">
            <el-form-item label="排序字段">
              <el-select v-model="filters.sortBy" class="search-view__control">
                <el-option v-for="option in sortOptions" :key="option.value" :label="option.label" :value="option.value" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="4">
            <el-form-item label="排序方向">
              <el-radio-group v-model="filters.order" :disabled="filters.sortBy === 'relevance'">
                <el-radio value="desc">降序</el-radio>
                <el-radio value="asc">升序</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
        </el-row>

        <el-space>
          <el-button type="primary" native-type="submit">搜索资料</el-button>
          <el-button @click="resetFilters">重置筛选</el-button>
        </el-space>
      </el-form>
    </el-card>

    <el-card class="search-view__results" shadow="never">
      <el-table v-loading="loading" :data="results.records" empty-text="暂无符合条件的公开资料">
        <el-table-column label="资料标题" min-width="230">
          <template #default="{ row }">
            <div class="search-view__resource">
              <span>
                <template v-for="(part, index) in titleParts(row)" :key="index">
                  <mark v-if="part.matched">{{ part.text }}</mark><span v-else>{{ part.text }}</span>
                </template>
              </span>
              <el-button
                class="search-view__preview"
                round
                :data-test="`search-preview-${row.resourceId}`"
                :aria-label="`${previewLabel}：${row.title}`"
                @click="openPreview(row)"
              >{{ previewLabel }}</el-button>
            </div>
            <div v-if="excerpt(row)" class="search-view__excerpt">
              <span class="search-view__excerpt-label">{{ excerpt(row)?.field === 'body' ? '正文' : '简介' }}</span>
              <template v-for="(part, index) in excerpt(row)?.parts" :key="index">
                <mark v-if="part.matched">{{ part.text }}</mark><span v-else>{{ part.text }}</span>
              </template>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="courseName" label="课程" min-width="120" />
        <el-table-column label="类型" width="110">
          <template #default="scope">{{ getResourceTypeLabel(scope.row.resourceType) }}</template>
        </el-table-column>
        <el-table-column label="标签" min-width="150">
          <template #default="scope">
            <el-tag v-for="tag in scope.row.tags" :key="tag" class="search-view__tag" size="small">{{ tag }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="下载" width="90">
          <template #default="scope">{{ formatNumber(scope.row.downloadCount) }}</template>
        </el-table-column>
        <el-table-column label="收藏" width="90">
          <template #default="scope">{{ formatNumber(scope.row.favoriteCount) }}</template>
        </el-table-column>
        <el-table-column label="热度" width="90">
          <template #default="scope">{{ formatNumber(scope.row.hotScore) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" min-width="170">
          <template #default="scope">{{ formatDateTime(scope.row.createdAt) }}</template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-if="results.total > 0"
        class="search-view__pagination"
        background
        layout="total, prev, pager, next"
        :current-page="results.pageNo"
        :page-size="results.pageSize"
        :total="results.total"
        @current-change="changePage"
      />
    </el-card>
    <ResourcePreviewDialog v-model="preview" />
  </section>
</template>

<style scoped>
.search-view__resource { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: center; gap: 8px; overflow-wrap: anywhere; }
.search-view__excerpt { margin-top: 5px; color: var(--el-text-color-secondary); overflow-wrap: anywhere; }
.search-view__excerpt-label { margin-inline-end: 6px; font-size: .75rem; }
mark { background: #f9e9a5; color: #372b04; border-radius: 2px; padding-inline: 1px; }
.search-view__preview {
  --el-button-text-color: #215e9c;
  --el-button-bg-color: #f1f5fa;
  --el-button-border-color: #e0e8f2;
  --el-button-hover-text-color: #174779;
  --el-button-hover-bg-color: #e7eff8;
  --el-button-hover-border-color: #c9d8e9;
  padding-inline: 12px;
}
@media (prefers-reduced-motion: no-preference) {
  .search-view__preview { transition: background-color 140ms, border-color 140ms, transform 140ms; }
  .search-view__preview:active { transform: scale(0.97); }
}
</style>
