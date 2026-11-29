<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { getSearchSuggestions } from '../api/search'

const props = withDefaults(defineProps<{
  modelValue: string
  placeholder: string
  label?: string
  size?: 'large' | 'default' | 'small'
}>(), { label: '关键词', size: 'default' })

const emit = defineEmits<{
  'update:modelValue': [keyword: string]
  submit: []
}>()

const listId = `${useId()}-search-suggestions`
const suggestions = ref<string[]>([])
const activeIndex = ref(-1)
const active = ref(false)
const composing = ref(false)
const open = computed(() => active.value && suggestions.value.length > 0)
const optionId = (index: number) => `${listId}-${index}`

watch([() => props.modelValue, active, composing], ([keyword, enabled, pendingComposition], _, cleanup) => {
  suggestions.value = []
  activeIndex.value = -1
  const prefix = keyword.trim()
  if (!enabled || pendingComposition || prefix.length > 100 || Array.from(prefix).length < 2) return

  const request = new AbortController()
  const delay = window.setTimeout(async () => {
    try {
      const values = await getSearchSuggestions(prefix, request.signal)
      if (!request.signal.aborted) suggestions.value = values
    } catch {
      // 建议服务暂不可用时，表单搜索仍可用。
    }
  }, 240)
  cleanup(() => {
    window.clearTimeout(delay)
    request.abort()
  })
}, { flush: 'sync' })

watch(activeIndex, (index) => {
  if (index >= 0) document.getElementById(optionId(index))?.scrollIntoView?.({ block: 'nearest' })
}, { flush: 'post' })

function update(keyword: string) {
  active.value = true
  emit('update:modelValue', keyword)
}

function submit(suggestion?: string) {
  active.value = false
  if (suggestion !== undefined) emit('update:modelValue', suggestion)
  emit('submit')
}

function handleKeys(event: KeyboardEvent) {
  if (composing.value || event.isComposing || event.keyCode === 229) return
  switch (event.key) {
    case 'ArrowDown':
    case 'ArrowUp': {
      if (!open.value) {
        active.value = true
        return
      }
      event.preventDefault()
      const size = suggestions.value.length
      const step = event.key === 'ArrowDown' ? 1 : -1
      activeIndex.value = activeIndex.value < 0
        ? (step === 1 ? 0 : size - 1)
        : (activeIndex.value + step + size) % size
      break
    }
    case 'Enter':
      event.preventDefault()
      if (event.repeat) return
      submit(open.value ? suggestions.value[activeIndex.value] : undefined)
      break
    case 'Escape':
      if (open.value) event.preventDefault()
      active.value = false
      break
  }
}
</script>

<template>
  <div
    class="search-keyword"
    @keydown="handleKeys"
    @compositionstart.capture="composing = true"
    @compositionend.capture="composing = false"
  >
    <el-input
      :model-value="modelValue"
      :placeholder="placeholder"
      :size="size"
      :aria-label="label"
      :aria-expanded="open"
      :aria-controls="open ? listId : undefined"
      :aria-activedescendant="open && activeIndex >= 0 ? optionId(activeIndex) : undefined"
      aria-autocomplete="list"
      container-role="combobox"
      autocomplete="off"
      clearable
      @update:model-value="update"
      @focus="active = true"
      @blur="active = false"
    />
    <ul v-if="open" :id="listId" class="search-keyword__suggestions" role="listbox" aria-label="搜索建议">
      <li
        v-for="(suggestion, index) in suggestions"
        :id="optionId(index)"
        :key="suggestion"
        :aria-selected="index === activeIndex"
        role="option"
        @mousedown.prevent
        @click="submit(suggestion)"
      >{{ suggestion }}</li>
    </ul>
  </div>
</template>

<style scoped>
.search-keyword { position: relative; width: 100%; min-width: 0; }
.search-keyword__suggestions {
  position: absolute;
  z-index: 20;
  top: calc(100% + 6px);
  inset-inline: 0;
  max-height: 16rem;
  overflow-y: auto;
  margin: 0;
  padding: 4px;
  list-style: none;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 12px;
  background: var(--el-bg-color-overlay);
  box-shadow: var(--el-box-shadow-light);
}
.search-keyword__suggestions li {
  padding: 8px 10px;
  line-height: 1.45;
  border-radius: 8px;
  color: var(--el-text-color-primary);
  overflow-wrap: anywhere;
  cursor: pointer;
}
.search-keyword__suggestions li:hover,
.search-keyword__suggestions li[aria-selected="true"] {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
</style>
