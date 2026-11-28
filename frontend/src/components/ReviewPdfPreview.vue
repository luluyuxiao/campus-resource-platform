<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { AnnotationMode, getDocument, GlobalWorkerOptions, type PDFDocumentLoadingTask, type PDFDocumentProxy, type RenderTask } from 'pdfjs-dist'
import workerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url'

const props = defineProps<{ file: Blob }>()
const canvas = ref<HTMLCanvasElement>()
const currentPage = ref(0)
const pageCount = ref(0)
const loading = ref(true)
const failed = ref(false)
let documentTask: PDFDocumentLoadingTask | undefined
let pdfDocument: PDFDocumentProxy | undefined
let renderTask: RenderTask | undefined
let closed = false

GlobalWorkerOptions.workerSrc = workerUrl
const assets = import.meta.env.DEV ? '/node_modules/pdfjs-dist/' : `${import.meta.env.BASE_URL}pdfjs/`

async function showPage(pageNumber: number) {
  if (!pdfDocument || !canvas.value || pageNumber < 1 || pageNumber > pageCount.value) return
  loading.value = true
  try {
    const page = await pdfDocument.getPage(pageNumber)
    if (closed || !canvas.value) return
    const natural = page.getViewport({ scale: 1 })
    const scale = Math.min(1.5, 1200 / natural.width, 1600 / natural.height)
    const viewport = page.getViewport({ scale })
    canvas.value.width = Math.max(1, Math.ceil(viewport.width))
    canvas.value.height = Math.max(1, Math.ceil(viewport.height))
    // 只绘制页面像素，不渲染表单、链接和脚本交互层。
    renderTask = page.render({ canvas: canvas.value, viewport, annotationMode: AnnotationMode.DISABLE })
    try {
      await renderTask.promise
      if (!closed) currentPage.value = pageNumber
    } finally {
      renderTask = undefined
      page.cleanup()
    }
  } catch {
    if (!closed) failed.value = true
  } finally {
    if (!closed) loading.value = false
  }
}

onMounted(async () => {
  try {
    const bytes = await props.file.arrayBuffer()
    if (closed) return
    documentTask = getDocument({
      data: bytes,
      cMapUrl: `${assets}cmaps/`,
      standardFontDataUrl: `${assets}standard_fonts/`,
      wasmUrl: `${assets}wasm/`,
      iccUrl: `${assets}iccs/`,
      enableXfa: false,
      maxImageSize: 16_000_000,
      canvasMaxAreaInBytes: 64_000_000,
    })
    pdfDocument = await documentTask.promise
    if (closed) return
    pageCount.value = pdfDocument.numPages
    await showPage(1)
  } catch {
    if (!closed) {
      loading.value = false
      failed.value = true
    }
  }
})

onBeforeUnmount(() => {
  closed = true
  renderTask?.cancel()
  if (documentTask) void documentTask.destroy().catch(() => {})
})
</script>

<template>
  <div class="review-pdf">
    <p v-if="loading" role="status">正在渲染 PDF…</p>
    <p v-if="failed" role="alert">无法预览此 PDF，可下载原文件查看。</p>
    <div v-show="currentPage > 0 && !failed" class="review-pdf__page">
      <canvas ref="canvas" role="img" :aria-label="`PDF 第 ${currentPage} 页`" />
    </div>
    <el-space v-if="pageCount > 1 && !failed">
      <el-button :disabled="loading || currentPage <= 1" @click="showPage(currentPage - 1)">上一页</el-button>
      <span>{{ currentPage }} / {{ pageCount }}</span>
      <el-button :disabled="loading || currentPage >= pageCount" @click="showPage(currentPage + 1)">下一页</el-button>
    </el-space>
  </div>
</template>

<style scoped>
.review-pdf__page { max-height: 58vh; overflow: auto; margin-bottom: 8px; }
.review-pdf__page canvas { display: block; max-width: 100%; height: auto; margin: auto; }
</style>
