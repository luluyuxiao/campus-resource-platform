<script setup lang="ts">
import { computed, ref } from 'vue'
import type { StructuredResourcePreview } from '../types/resource'

const { preview } = defineProps<{ preview: StructuredResourcePreview }>()
const index = ref(0)
const slide = computed(() => preview.sections[index.value])

function sizeLabel(size: number | null) {
  if (size === null) return '—'
  if (size < 1024) return `${size} B`
  if (size < 1024 ** 2) return `${(size / 1024).toFixed(1)} KiB`
  return `${(size / 1024 ** 2).toFixed(1)} MiB`
}
</script>

<template>
  <p v-if="preview.message" class="structured-preview__message" role="status">{{ preview.message }}</p>

  <template v-else-if="preview.format === 'pptx'">
    <div v-if="slide" class="structured-preview__slide" aria-live="polite">
      <h3>{{ slide.title }}</h3>
      <p class="structured-preview__content" tabindex="0">{{ slide.text || '此页没有可提取的文字。' }}</p>
    </div>
    <p v-else class="structured-preview__message">此演示文稿没有幻灯片。</p>
    <div v-if="preview.sections.length > 1" class="structured-preview__controls" role="group" aria-label="幻灯片翻页">
      <el-button round :disabled="index === 0" @click="index--">上一页</el-button>
      <span>{{ index + 1 }} / {{ preview.sections.length }}</span>
      <el-button round :disabled="index + 1 === preview.sections.length" @click="index++">下一页</el-button>
    </div>
  </template>

  <template v-else-if="preview.format === 'zip' || preview.format === 'rar'">
    <ul v-if="preview.entries.length" class="structured-preview__list" aria-label="压缩包文件目录" tabindex="0">
      <li v-for="(item, position) in preview.entries" :key="position" class="structured-preview__item">
        <span>{{ item.name }}</span>
        <span class="structured-preview__size">{{ item.directory ? '文件夹' : sizeLabel(item.size) }}</span>
      </li>
    </ul>
    <p v-else class="structured-preview__message">压缩包没有可显示的条目。</p>
  </template>

  <template v-else-if="preview.format === 'xlsx'">
    <ol v-if="preview.sections.length" class="structured-preview__list" aria-label="工作表目录" tabindex="0">
      <li v-for="(sheet, position) in preview.sections" :key="position" class="structured-preview__item">{{ sheet.title }}</li>
    </ol>
    <p v-else class="structured-preview__message">此文件没有可显示的工作表。</p>
  </template>

  <p v-else class="structured-preview__content" tabindex="0">{{ preview.sections[0]?.text || '此文档没有可提取的正文。' }}</p>
  <p v-if="preview.truncated" class="structured-preview__note">当前显示部分内容，下载原文件可查看完整版。</p>
</template>

<style scoped>
.structured-preview__content { max-height: 50dvh; margin: 0; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.75; }
.structured-preview__message { margin: 10px 0; color: #435063; line-height: 1.65; }
.structured-preview__slide { padding: clamp(12px, 4vw, 24px); border: 1px solid #e3e8ee; border-radius: 13px; background: white; }
.structured-preview__slide h3 { margin: 0 0 12px; color: #344051; font-size: 0.9rem; }
.structured-preview__slide .structured-preview__content { min-height: 5rem; }
.structured-preview__controls { display: flex; flex-wrap: wrap; align-items: center; justify-content: center; gap: 12px; margin-top: 16px; font-variant-numeric: tabular-nums; }
.structured-preview__controls .el-button { margin: 0; }
.structured-preview__list { max-height: 48dvh; margin: 0; padding: 0; overflow: auto; list-style: none; }
.structured-preview__item { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: start; gap: 16px; padding: 10px 4px; border-bottom: 1px solid #e0e6ef; overflow-wrap: anywhere; }
.structured-preview__item:last-child { border-bottom: 0; }
.structured-preview__size, .structured-preview__note { color: #535f70; font-size: 0.8rem; }
.structured-preview__size { white-space: nowrap; font-variant-numeric: tabular-nums; }
.structured-preview__note { margin: 14px 0 0; }
</style>
