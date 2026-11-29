<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { spaces } from '../api/spaces'
import { getCategories } from '../api/categories'
import { cancelUploadSession, checkFileDuplicate, getUploadSessionConfig, uploadFile } from '../api/files'
import { createResource, getMyResourceForEdit, updateMyResource } from '../api/resources'
import type { CategoryItem } from '../types/category'
import type { CreateResourceResult, MyResourceEdit, ResourceVisibility } from '../types/resource'
import { getResourceStatusLabel, getResourceTypeLabel } from '../types/enums'
import { calculateFileMd5 } from '../utils/file-md5'
import { uploadResumableFile } from '../utils/resumable-upload'
import { session } from '../state/session'

const props = defineProps<{ editResourceId?: number; requestedVisibility?: unknown; requestedTeamId?: unknown }>()
const createVisibility = computed<ResourceVisibility | null>(() => {
  if (props.requestedVisibility === undefined && props.requestedTeamId === undefined) return 'PUBLIC'
  if (props.requestedVisibility === 'PRIVATE' && props.requestedTeamId === undefined) return 'PRIVATE'
  if (props.requestedVisibility === 'TEAM' && typeof props.requestedTeamId === 'string'
      && /^\d+$/.test(props.requestedTeamId) && Number.isSafeInteger(Number(props.requestedTeamId))
      && Number(props.requestedTeamId) > 0) return 'TEAM'
  return null
})
const teamId = computed(() => createVisibility.value === 'TEAM' ? Number(props.requestedTeamId) : undefined)
const teamName = ref('')
const scopeError = ref('')
const editVisibility = ref<ResourceVisibility>('PUBLIC')
const protectedUpload = computed(() => isEditing.value ? editVisibility.value !== 'PUBLIC' : createVisibility.value !== 'PUBLIC')
const destination = computed(() => createVisibility.value === 'TEAM' ? teamName.value || '团队空间'
  : createVisibility.value === 'PRIVATE' ? '个人私有空间' : '公开分享')


const selectedFile = ref<File | null>(null)
const fileId = ref<number | null>(null)
const md5Progress = ref(0)
const uploadProgress = ref(0)
const processing = ref(false)
const errorMessage = ref('')
const resultMessage = ref('')
const categories = ref<CategoryItem[]>([])
const metadata = ref({ title: '', description: '', categoryId: undefined as number | undefined, courseName: '', resourceType: undefined as number | undefined, tags: '' })
const submitting = ref(false)
const submitError = ref('')
const createResult = ref<CreateResourceResult | null>(null)
const editResult = ref<MyResourceEdit | null>(null)
const editRevision = ref<number | null>(null)
const originalFileId = ref<number | null>(null)
const formError = ref('')
const formLoading = ref(false)
const isEditing = computed(() => props.editResourceId !== undefined)
const uploadSessionId = ref<string | null>(null)
const paused = ref(false)
const completing = ref(false)
const cancelling = ref(false)
let activeUpload: AbortController | undefined
let activeCancellation: AbortController | undefined
const canUseDestination = computed(() => isEditing.value || (createVisibility.value !== null
  && (teamId.value === undefined || !!teamName.value)))
const fileInputDisabled = computed(() => !canUseDestination.value || processing.value || cancelling.value || submitting.value || (isEditing.value && editRevision.value === null))
const singleRequestLimit = 50 * 1024 * 1024
const chunkThreshold = 8 * 1024 * 1024

/** 资料创建前的必填项由前端快速提示，后端仍负责最终参数和业务校验。 */
const canSubmitResource = computed(() => canUseDestination.value && fileId.value !== null
  && !processing.value
  && !cancelling.value
  && !formLoading.value
  && !submitting.value
  && (!isEditing.value || editRevision.value !== null)
  && metadata.value.title.trim() !== ''
  && metadata.value.categoryId !== undefined
  && metadata.value.courseName.trim() !== ''
  && metadata.value.resourceType !== undefined)

/** 选择文件后完成 MD5、秒传预检和必要的物理上传；本步不创建资料记录。 */
async function processSelectedFile(file: File) {
  activeUpload?.abort()
  const controller = new AbortController()
  activeUpload = controller
  const { signal } = controller
  if (selectedFile.value !== file) uploadSessionId.value = null
  selectedFile.value = file
  fileId.value = null
  md5Progress.value = 0
  uploadProgress.value = 0
  errorMessage.value = ''
  resultMessage.value = ''
  submitError.value = ''
  createResult.value = null
  processing.value = true
  completing.value = false
  paused.value = false

  try {
    if (file.size >= chunkThreshold) {
      const config = await getUploadSessionConfig(signal)
      signal.throwIfAborted()
      if (config.enabled && globalThis.crypto?.subtle) {
        const result = await uploadResumableFile(file, config, signal, {
          preparing: (percent) => { if (!signal.aborted) md5Progress.value = percent },
          progress: (percent) => { if (!signal.aborted) uploadProgress.value = percent },
          session: (id) => { uploadSessionId.value = id },
          completing: () => { completing.value = true },
        })
        signal.throwIfAborted()
        fileId.value = result.fileId
        uploadProgress.value = 100
        resultMessage.value = result.secondUpload ? '已复用相同文件，可以填写资料信息。' : '分片上传完成，可以填写资料信息。'
        return
      }
      if (file.size > singleRequestLimit) {
        throw new Error(config.enabled ? '超过 50 MiB 的文件请通过 HTTPS 或 localhost 上传。' : '当前服务未开启分片上传，文件上限为 50 MiB。')
      }
    }
    const fileMd5 = await calculateFileMd5(file, (percent) => {
      if (!signal.aborted) md5Progress.value = percent
    })
    signal.throwIfAborted()
    const checkResult = await checkFileDuplicate({ fileMd5, fileSize: file.size }, signal)
    signal.throwIfAborted()

    if (checkResult.secondUpload && checkResult.fileId != null) {
      // 未命中时 fileId 可能是 null 或缺省，只有命中且 ID 有效才跳过上传。
      fileId.value = checkResult.fileId
      resultMessage.value = '已命中秒传，复用已有文件。'
      return
    }

    const uploadResult = await uploadFile(file, (percent) => {
      if (!signal.aborted) uploadProgress.value = percent
    }, signal)
    signal.throwIfAborted()
    fileId.value = uploadResult.fileId
    uploadProgress.value = 100
    resultMessage.value = '文件上传成功，下一步可填写资料信息。'
  } catch (error) {
    if (!signal.aborted) errorMessage.value = error instanceof Error ? error.message : '文件处理失败'
  } finally {
    if (activeUpload === controller) {
      activeUpload = undefined
      processing.value = false
      completing.value = false
    }
  }
}

function pauseUpload() {
  activeUpload?.abort()
  paused.value = true
}

function resumeUpload() {
  if (selectedFile.value && !processing.value && !cancelling.value) void processSelectedFile(selectedFile.value)
}

async function cancelUpload() {
  activeUpload?.abort()
  const snapshot = session.snapshot()
  const controller = new AbortController()
  activeCancellation = controller
  const stillCurrent = () => session.matches(snapshot, false) && !controller.signal.aborted && activeCancellation === controller
  cancelling.value = true
  try {
    if (uploadSessionId.value) await cancelUploadSession(uploadSessionId.value, controller.signal)
    if (stillCurrent()) keepOriginalFile()
  } catch (error) {
    if (stillCurrent()) errorMessage.value = error instanceof Error ? error.message : '取消上传失败'
  } finally {
    if (activeCancellation === controller) {
      activeCancellation = undefined
      cancelling.value = false
    }
  }
}

function handleFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''

  if (file) {
    void processSelectedFile(file)
  }
}

function keepOriginalFile() {
  uploadSessionId.value = null
  paused.value = false
  selectedFile.value = null
  fileId.value = originalFileId.value
  errorMessage.value = ''
  resultMessage.value = ''
}

onBeforeUnmount(() => {
  activeUpload?.abort()
  activeCancellation?.abort()
})
watch([session.generation, session.logoutPending], () => {
  activeUpload?.abort()
  activeCancellation?.abort()
  selectedFile.value = null
  uploadSessionId.value = null
  fileId.value = null
})

async function loadCategories() {
  try {
    categories.value = await getCategories({ parentId: 0 })
  } catch (error) {
    formError.value = error instanceof Error ? error.message : '分类加载失败'
  }
}

watch([() => props.editResourceId, session.generation, session.logoutPending], async ([resourceId], _, onCleanup) => {
  activeUpload?.abort()
  activeCancellation?.abort()
  let active = true
  onCleanup(() => { active = false })
  editRevision.value = null
  editVisibility.value = 'PUBLIC'
  submitting.value = false
  editResult.value = null
  originalFileId.value = null
  keepOriginalFile()
  formError.value = ''
  submitError.value = ''
  createResult.value = null
  formLoading.value = false
  metadata.value = { title: '', description: '', categoryId: undefined, courseName: '', resourceType: undefined, tags: '' }
  if (resourceId === undefined || session.logoutPending.value) return
  if (!Number.isSafeInteger(resourceId) || resourceId <= 0) {
    formError.value = '资料 ID 不合法'
    return
  }
  formLoading.value = true
  try {
    const item = await getMyResourceForEdit(resourceId)
    if (!active) return
    editVisibility.value = item.visibility ?? 'PUBLIC'
    editRevision.value = item.revision
    originalFileId.value = item.fileId
    fileId.value = item.fileId
    metadata.value = { title: item.title, description: item.description ?? '', categoryId: item.categoryId,
      courseName: item.courseName, resourceType: item.resourceType, tags: item.tags.join(', ') }
  } catch (error) {
    if (active) formError.value = error instanceof Error ? error.message : '资料加载失败'
  } finally {
    if (active) formLoading.value = false
  }
}, { immediate: true })

/** 将逗号输入转换为请求数组；后端还会继续执行去空白、去重和保序。 */
function normalizeTags(tags: string): string[] | undefined {
  const values = tags.split(',').map((item) => item.trim()).filter(Boolean)

  return values.length > 0 ? values : undefined
}

/** 复用文件 ID 创建业务资料，失败时不清空用户已经填写的表单。 */
async function submitResource() {
  if (!canSubmitResource.value || fileId.value === null || metadata.value.categoryId === undefined || metadata.value.resourceType === undefined) {
    submitError.value = '请先完成文件上传，并填写标题、分类、课程和资料类型。'
    return
  }

  const expected = session.snapshot()
  const stillCurrent = () => session.matches(expected, false) && !session.logoutPending.value
  submitting.value = true
  submitError.value = ''

  try {
    const data = {
      fileId: fileId.value,
      ...(selectedFile.value ? { fileName: selectedFile.value.name } : {}),
      title: metadata.value.title.trim(),
      description: metadata.value.description.trim() || undefined,
      categoryId: metadata.value.categoryId,
      courseName: metadata.value.courseName.trim(),
      resourceType: metadata.value.resourceType,
      tags: normalizeTags(metadata.value.tags),
    }
    const resourceId = props.editResourceId
    if (resourceId !== undefined && editRevision.value !== null) {
      const saved = await updateMyResource(resourceId, { ...data, revision: editRevision.value })
      if (!stillCurrent()) return
      editRevision.value = saved.revision
      originalFileId.value = saved.fileId
      editResult.value = saved
    } else {
      const target = createVisibility.value
      if (!target) return
      const result = await createResource(target === 'PUBLIC' ? data : { ...data, visibility: target, teamId: teamId.value })
      if (stillCurrent()) createResult.value = result
    }
  } catch (error) {
    if (stillCurrent()) submitError.value = error instanceof Error ? error.message : '提交资料失败'
  } finally {
    if (stillCurrent()) submitting.value = false
  }
}

watch([teamId, session.generation, session.logoutPending], async ([id], _, onCleanup) => {
  teamName.value = ''
  scopeError.value = createVisibility.value === null ? '上传空间无效，请从我的空间重新进入。' : ''
  if (id === undefined || session.logoutPending.value) return
  const controller = new AbortController()
  onCleanup(() => controller.abort())
  try {
    const team = await spaces.team(id, controller.signal)
    if (!controller.signal.aborted) teamName.value = team.name
  } catch (error) {
    if (!controller.signal.aborted) scopeError.value = error instanceof Error ? error.message : '团队不可用'
  }
}, { immediate: true })
onMounted(() => {
  void loadCategories()
})
</script>

<template>
  <section class="upload-view">
    <el-card v-loading="formLoading" shadow="never">
      <template #header>{{ isEditing ? '编辑资料' : '上传文件' }}</template>
      <el-alert v-if="formError" type="error" :title="formError" :closable="false" show-icon />
      <el-alert v-if="scopeError" type="error" :title="scopeError" :closable="false" />
      <p v-if="!isEditing && protectedUpload && !scopeError" class="description">上传到 {{ destination }}</p>
      <p v-if="isEditing" class="description">{{ protectedUpload ? '可保留或替换当前文件，修改后仍在原空间可见。' : '可保留或替换当前文件。提交后资料重新进入审核，审核期间暂不公开。' }}</p>
      <div class="upload-view__picker" :class="{ 'is-busy': fileInputDisabled }">
        <label class="upload-view__picker-label">
          <span>{{ selectedFile ? '重新选择' : isEditing ? '替换文件' : '选择文件' }}</span>
          <input
            data-test="file-input"
            type="file"
            accept=".pdf,.doc,.docx,.ppt,.pptx,.xls,.xlsx,.rar,.zip,.7z,.jpg,.jpeg,.png,.txt,.md"
            aria-describedby="upload-file-formats"
            :disabled="fileInputDisabled"
            @change="handleFileChange"
          />
        </label>
        <p id="upload-file-formats" class="upload-view__formats">支持 PDF、Office 文档、图片、文本和 ZIP、RAR、7Z 压缩包。</p>
      </div>
      <el-button v-if="isEditing && selectedFile" text :disabled="processing || submitting" @click="keepOriginalFile">保留原文件</el-button>

      <div v-if="selectedFile" class="upload-view__progress">
        <p>已选择：{{ selectedFile.name }}</p>
        <p>文件校验进度</p>
        <el-progress :percentage="md5Progress" />
        <p v-if="completing" role="status">正在校验并合并文件…</p>
        <p v-else-if="paused" role="status">已暂停，成功的分片会保留。</p>
        <p v-else>上传进度</p>
        <el-progress :percentage="uploadProgress" />
        <div v-if="fileId === null" class="upload-view__transfer-actions">
          <el-button v-if="processing && uploadSessionId && !completing" round text @click="pauseUpload">暂停</el-button>
          <el-button v-if="!processing && (paused || errorMessage)" round type="primary" @click="resumeUpload">重试上传</el-button>
          <el-button round text :disabled="completing" :loading="cancelling" @click="cancelUpload">取消上传</el-button>
        </div>
      </div>

      <el-alert v-if="errorMessage" class="upload-view__alert" type="error" :title="errorMessage" :closable="false" show-icon />
      <el-alert v-if="resultMessage" class="upload-view__alert" type="success" :title="resultMessage" :closable="false" show-icon />
      <el-tag v-if="fileId" type="success">文件 ID：{{ fileId }}</el-tag>

      <el-divider>资料信息</el-divider>
      <el-form :model="metadata" label-position="top" @submit.prevent="submitResource">
        <el-form-item label="标题"><el-input v-model="metadata.title" data-test="metadata-title" /></el-form-item>
        <el-form-item label="简介"><el-input v-model="metadata.description" data-test="metadata-description" type="textarea" /></el-form-item>
        <el-row :gutter="16">
          <el-col :span="12"><el-form-item label="分类"><el-select v-model="metadata.categoryId" data-test="metadata-category" class="upload-view__control"><el-option v-for="item in categories" :key="item.categoryId" :label="item.categoryName" :value="item.categoryId" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="课程"><el-input v-model="metadata.courseName" data-test="metadata-course" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="类型"><el-select v-model="metadata.resourceType" data-test="metadata-type" class="upload-view__control"><el-option v-for="type in [1, 2, 3, 4, 5, 99]" :key="type" :label="getResourceTypeLabel(type)" :value="type" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="标签"><el-input v-model="metadata.tags" data-test="metadata-tags" placeholder="逗号分隔" /></el-form-item></el-col>
        </el-row>
        <el-alert v-if="submitError" class="upload-view__alert" type="error" :title="submitError" :closable="false" show-icon />
        <el-button data-test="metadata-submit" type="primary" :loading="submitting" :disabled="!canSubmitResource" native-type="submit">{{ isEditing ? (protectedUpload ? '保存修改' : '提交审核') : (protectedUpload ? '保存到空间' : '提交资料') }}</el-button>
      </el-form>

      <el-result v-if="createResult" icon="success" :title="protectedUpload ? '资料已保存到空间' : '资料已创建，等待管理员审核'" :sub-title="protectedUpload ? destination : `资料 ID：${createResult.resourceId}；状态：${getResourceStatusLabel(createResult.status)}`">
        <template #extra>
          <RouterLink v-if="protectedUpload" :to="{ name: 'space-resource-detail', params: { resourceId: createResult.resourceId } }">查看空间资料</RouterLink>
          <el-link v-else data-test="my-uploads-link" href="/me/uploads" type="primary">查看我的上传</el-link>
        </template>
      </el-result>
      <el-result v-if="editResult" icon="success" :title="protectedUpload ? '空间资料已更新' : '资料已更新，等待管理员审核'">
        <template #extra><el-link href="/me/uploads" type="primary">返回我的上传</el-link></template>
      </el-result>
    </el-card>
  </section>
</template>

<style scoped>
.upload-view__picker { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 16px; margin-block: 14px; padding: 16px; border: 1px solid #e2e9f2; border-radius: 16px; background: #f3f6fa; }
.upload-view__picker-label { position: relative; display: inline-flex; min-height: 42px; align-items: center; padding-inline: 17px; border-radius: 22px; background: #2262ac; color: white; font-size: 0.9rem; font-weight: 600; cursor: pointer; }
.upload-view__picker-label:focus-within { outline: 2px solid #2262ac; outline-offset: 3px; }
.upload-view__picker-label input { position: absolute; width: 1px; height: 1px; padding: 0; overflow: hidden; clip-path: inset(50%); }
.upload-view__picker.is-busy .upload-view__picker-label { background: #4e6077; cursor: default; }
.upload-view__formats { flex: 1 1 15rem; margin: 0; color: #4d5c70; font-size: 0.83rem; line-height: 1.6; }
.upload-view__transfer-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
.upload-view__transfer-actions .el-button { margin: 0; }
@media (prefers-reduced-motion: no-preference) {
  .upload-view__picker-label { transition: background-color 140ms, transform 140ms; }
  .upload-view__picker:not(.is-busy) .upload-view__picker-label:hover { background: #19528f; }
  .upload-view__picker:not(.is-busy) .upload-view__picker-label:active { transform: scale(0.97); }
}
</style>
