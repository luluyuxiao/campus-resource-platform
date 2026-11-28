<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { createDownloadRecord, downloadFile } from '../api/downloads'
import { getResourcePreview, getRestrictedOriginal } from '../api/resources'
import { session } from '../state/session'
import type { ResourcePreviewTarget, StructuredResourcePreview } from '../types/resource'
import { saveDownloadBlob } from '../utils/file-download'
import StructuredPreviewContent from './StructuredPreviewContent.vue'

const target = defineModel<ResourcePreviewTarget | null>({ required: true })
const visible = computed(() => target.value !== null)
type PdfRenderer = typeof import('./ReviewPdfPreview.vue')['default']
type PreviewContent = { kind: 'pdf'; file: Blob; renderer: PdfRenderer } | { kind: 'image'; url: string }
  | { kind: 'text'; text: string; truncated: boolean } | { kind: 'error'; message: string }
  | { kind: 'structured'; data: StructuredResourcePreview }
const content = shallowRef<PreviewContent | null>(null)
const format = ref('')
const downloadError = ref('')
const downloading = ref(false)
let activeController: AbortController | undefined
const formatDescriptions: Record<string, { label: string; tone: string }> = {
  pdf: { label: 'PDF 文档', tone: 'slides' },
  png: { label: 'PNG 图片', tone: 'document' },
  jpg: { label: 'JPEG 图片', tone: 'document' },
  jpeg: { label: 'JPEG 图片', tone: 'document' },
  txt: { label: '纯文本', tone: 'document' },
  md: { label: 'Markdown 原文', tone: 'document' },
  docx: { label: 'Word · 正文预览', tone: 'document' },
  doc: { label: '旧版 Word 文档', tone: 'document' },
  pptx: { label: 'PowerPoint · 逐页文字', tone: 'slides' },
  ppt: { label: '旧版 PowerPoint 文档', tone: 'slides' },
  xlsx: { label: 'Excel · 工作表目录', tone: 'worksheet' },
  xls: { label: '旧版 Excel 工作簿', tone: 'worksheet' },
  zip: { label: 'ZIP · 文件目录', tone: 'archive' },
  rar: { label: 'RAR · 文件目录', tone: 'archive' },
  '7z': { label: '7Z 压缩包', tone: 'archive' },
}
const formatDescription = computed(() => Object.hasOwn(formatDescriptions, format.value) ? formatDescriptions[format.value] : undefined)

function closePreview() {
  activeController?.abort()
  target.value = null
}

function handleImageError() {
  if (content.value?.kind === 'image') content.value = { kind: 'error', message: '无法预览此图片，请下载原文件查看。' }
}

async function downloadOriginal() {
  const selected = target.value
  const signal = activeController?.signal
  if (!selected || !signal || signal.aborted || downloading.value) return

  const expected = session.snapshot()
  const stillOpen = () => session.matches(expected, false) && !session.logoutPending.value
    && !signal.aborted && target.value === selected
  downloading.value = true
  downloadError.value = ''
  try {
    let original
    if (selected.scope === 'public') {
      const ticket = await createDownloadRecord(selected.resourceId, selected.revision, signal)
      if (!stillOpen()) return
      original = await downloadFile(ticket.downloadRecordId, ticket.downloadTicket, signal)
    } else {
      original = await getRestrictedOriginal(selected, signal)
    }
    if (stillOpen()) saveDownloadBlob(original.blob, original.fileName)
  } catch (error) {
    if (stillOpen()) downloadError.value = error instanceof Error ? error.message : '无法下载原文件'
  } finally {
    if (stillOpen()) downloading.value = false
  }
}

watch([session.generation, session.logoutPending, () => session.currentUser.value?.role], closePreview, { flush: 'sync' })

watch(target, async (selected, _, onCleanup) => {
  content.value = null
  format.value = ''
  downloadError.value = ''
  downloading.value = false
  if (!selected) return

  const controller = new AbortController()
  activeController = controller
  let imageUrl: string | undefined
  onCleanup(() => {
    controller.abort()
    if (imageUrl) URL.revokeObjectURL(imageUrl)
    activeController = undefined
  })

  try {
    const { blob, contentType, truncated, format: fileFormat } = await getResourcePreview(selected, controller.signal)
    if (controller.signal.aborted || target.value !== selected) return
    format.value = fileFormat ?? ''

    if (contentType === 'application/pdf') {
      const { default: renderer } = await import('./ReviewPdfPreview.vue')
      if (!controller.signal.aborted && target.value === selected) content.value = { kind: 'pdf', file: blob, renderer }
    } else if (contentType === 'image/png' || contentType === 'image/jpeg') {
      imageUrl = URL.createObjectURL(blob.slice(0, blob.size, contentType))
      content.value = { kind: 'image', url: imageUrl }
    } else if (contentType === 'text/plain') {
      const text = await blob.text()
      if (!controller.signal.aborted && target.value === selected) content.value = { kind: 'text', text, truncated }
    } else if (contentType === 'application/vnd.campushub.preview+json') {
      const data: StructuredResourcePreview = JSON.parse(await blob.text())
      if (!controller.signal.aborted && target.value === selected) {
        format.value = data.format
        content.value = { kind: 'structured', data }
      }
    } else {
      content.value = { kind: 'error', message: '此文件格式暂不支持在线预览' }
    }
  } catch (error) {
    if (!controller.signal.aborted && target.value === selected) {
      content.value = { kind: 'error', message: error instanceof Error ? error.message : '资料预览加载失败' }
    }
  }
}, { immediate: true })
</script>

<template>
  <el-dialog :model-value="visible" class="resource-preview-dialog" title="资料预览" transition="resource-preview-fade" align-center append-to-body destroy-on-close @close="closePreview">
    <div v-if="target" class="resource-preview">
      <div class="resource-preview__heading">
        <span v-if="formatDescription" class="resource-preview__format" :data-tone="formatDescription.tone" aria-hidden="true">{{ format.toUpperCase() }}</span>
        <div>
          <h2 class="resource-preview__title">{{ target.title }}</h2>
          <p v-if="formatDescription" class="resource-preview__type">{{ formatDescription.label }}</p>
        </div>
      </div>
      <div class="resource-preview__body">
        <p v-if="!content" class="resource-preview__message" role="status">正在加载预览…</p>
        <p v-else-if="content.kind === 'error'" class="resource-preview__message" role="alert">{{ content.message }}</p>
        <component :is="content.renderer" v-else-if="content.kind === 'pdf'" :file="content.file" />
        <img v-else-if="content.kind === 'image'" class="resource-preview__image" :src="content.url" :alt="target.title" @error="handleImageError" />
        <StructuredPreviewContent v-else-if="content.kind === 'structured'" :preview="content.data" />
        <template v-else-if="content.kind === 'text'">
          <pre class="resource-preview__text" tabindex="0">{{ content.text }}</pre>
          <p v-if="content.truncated" class="resource-preview__note">仅显示前 256 KiB 内容。</p>
        </template>
      </div>
      <footer v-if="content" class="resource-preview__footer">
        <p v-if="downloadError" class="resource-preview__download-error" role="alert">{{ downloadError }}</p>
        <el-button round :loading="downloading" data-test="download-preview-original" @click="downloadOriginal">下载原文件</el-button>
      </footer>
    </div>
  </el-dialog>
</template>

<style scoped>
:global(.el-dialog.resource-preview-dialog) {
  --el-dialog-width: min(860px, calc(100vw - 32px));
  --el-dialog-padding-primary: clamp(16px, 4vw, 28px);
  --el-dialog-border-radius: 24px;
  --el-dialog-bg-color: #fbfcfe;
  box-shadow: 0 28px 100px rgb(22 34 54 / 22%);
}

.resource-preview__heading { display: flex; align-items: center; gap: 13px; margin-bottom: 18px; }
.resource-preview__title { margin: 0; color: #243043; font-size: clamp(1.08rem, 3vw, 1.45rem); line-height: 1.35; overflow-wrap: anywhere; }
.resource-preview__type { margin: 5px 0 0; color: #535f70; font-size: 0.85rem; }
.resource-preview__format { display: grid; flex: 0 0 47px; min-height: 48px; place-items: center; border: 1px solid rgb(31 61 97 / 9%); border-radius: 13px; background: #e6effb; color: #24518c; font: 700 0.66rem/1 system-ui, sans-serif; }
.resource-preview__format[data-tone='slides'] { background: #f8ebe8; color: #963d30; }
.resource-preview__format[data-tone='worksheet'] { background: #e7f2eb; color: #266147; }
.resource-preview__format[data-tone='archive'] { background: #f5eedc; color: #714d18; }
.resource-preview__body { padding: clamp(12px, 3vw, 24px); border: 1px solid #e8ebf0; border-radius: 16px; background: #f3f5f8; }
.resource-preview__message { margin: 14px 0; color: #435063; line-height: 1.6; text-align: center; }
.resource-preview__image { display: block; margin: auto; max-width: 100%; max-height: 60dvh; object-fit: contain; }
.resource-preview__text { max-height: 55dvh; margin: 0; overflow: auto; color: #202936; font: 0.9rem/1.7 ui-monospace, monospace; white-space: pre-wrap; overflow-wrap: anywhere; }
.resource-preview__text:focus-visible { outline: 2px solid #2262ac; outline-offset: 3px; }
.resource-preview__note { margin: 16px 0 0; font-size: 0.8rem; color: #535f70; }
.resource-preview__footer { display: flex; flex-wrap: wrap; justify-content: flex-end; align-items: center; gap: 12px; margin-top: 16px; }
.resource-preview__footer .el-button { min-height: 38px; }
.resource-preview__download-error { flex: 1 1 200px; margin: 0; color: #9c362d; }
@media (prefers-reduced-motion: no-preference) {
  :global(.resource-preview-fade-enter-active), :global(.resource-preview-fade-leave-active) { transition: opacity 160ms ease; }
  :global(.resource-preview-fade-enter-from), :global(.resource-preview-fade-leave-to) { opacity: 0; }
}
</style>
