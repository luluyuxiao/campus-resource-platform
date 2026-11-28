<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { getResourcePreview } from '../api/resources'
import { session } from '../state/session'
import type { ResourcePreviewTarget } from '../types/resource'

const target = defineModel<ResourcePreviewTarget | null>({ required: true })
const visible = computed(() => target.value !== null)
type PdfRenderer = typeof import('./ReviewPdfPreview.vue')['default']
type PreviewContent = { kind: 'pdf'; file: Blob; renderer: PdfRenderer } | { kind: 'image'; url: string }
  | { kind: 'text'; text: string; truncated: boolean } | { kind: 'error'; message: string }
const content = shallowRef<PreviewContent | null>(null)

function closePreview() {
  target.value = null
}

function handleImageError() {
  if (content.value?.kind === 'image') content.value = { kind: 'error', message: '无法预览此图片，请下载原文件查看。' }
}

watch([session.generation, session.logoutPending], closePreview, { flush: 'sync' })

watch(target, async (selected, _, onCleanup) => {
  content.value = null
  if (!selected) return

  const controller = new AbortController()
  let imageUrl: string | undefined
  onCleanup(() => {
    controller.abort()
    if (imageUrl) URL.revokeObjectURL(imageUrl)
  })

  try {
    const { blob, contentType, truncated } = await getResourcePreview(selected, controller.signal)
    if (controller.signal.aborted || target.value !== selected) return

    if (contentType === 'application/pdf') {
      const { default: renderer } = await import('./ReviewPdfPreview.vue')
      if (!controller.signal.aborted && target.value === selected) content.value = { kind: 'pdf', file: blob, renderer }
    } else if (contentType === 'image/png' || contentType === 'image/jpeg') {
      imageUrl = URL.createObjectURL(blob.slice(0, blob.size, contentType))
      content.value = { kind: 'image', url: imageUrl }
    } else if (contentType === 'text/plain') {
      const text = await blob.text()
      if (!controller.signal.aborted && target.value === selected) content.value = { kind: 'text', text, truncated }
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
      <p class="resource-preview__title">{{ target.title }}</p>
      <div class="resource-preview__body">
        <p v-if="!content" class="resource-preview__message" role="status">正在加载预览…</p>
        <p v-else-if="content.kind === 'error'" class="resource-preview__message" role="alert">{{ content.message }}</p>
        <component :is="content.renderer" v-else-if="content.kind === 'pdf'" :file="content.file" />
        <img v-else-if="content.kind === 'image'" class="resource-preview__image" :src="content.url" :alt="target.title" @error="handleImageError" />
        <template v-else>
          <pre class="resource-preview__text" tabindex="0">{{ content.text }}</pre>
          <p v-if="content.truncated" class="resource-preview__note">仅显示前 256 KiB 内容。</p>
        </template>
      </div>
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

.resource-preview__title { margin: 0 0 18px; color: #4d5869; line-height: 1.5; overflow-wrap: anywhere; }
.resource-preview__body { padding: clamp(12px, 3vw, 24px); border: 1px solid #e8ebf0; border-radius: 16px; background: #f3f5f8; }
.resource-preview__message { margin: 14px 0; color: #435063; line-height: 1.6; text-align: center; }
.resource-preview__image { display: block; margin: auto; max-width: 100%; max-height: 60dvh; object-fit: contain; }
.resource-preview__text { max-height: 55dvh; margin: 0; overflow: auto; color: #202936; font: 0.9rem/1.7 ui-monospace, monospace; white-space: pre-wrap; overflow-wrap: anywhere; }
.resource-preview__text:focus-visible { outline: 2px solid #2262ac; outline-offset: 3px; }
.resource-preview__note { margin: 16px 0 0; font-size: 0.8rem; color: #535f70; }
@media (prefers-reduced-motion: no-preference) {
  :global(.resource-preview-fade-enter-active), :global(.resource-preview-fade-leave-active) { transition: opacity 160ms ease; }
  :global(.resource-preview-fade-enter-from), :global(.resource-preview-fade-leave-to) { opacity: 0; }
}
</style>
