import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick, ref } from 'vue'
import ResourcePreviewDialog from './ResourcePreviewDialog.vue'
import { session } from '../state/session'
import type { ResourcePreviewTarget, StructuredResourcePreview } from '../types/resource'

const { getResourcePreview, getRestrictedOriginal, createDownloadRecord, downloadFile, saveDownloadBlob } = vi.hoisted(() => ({
  getResourcePreview: vi.fn(),
  getRestrictedOriginal: vi.fn(),
  createDownloadRecord: vi.fn(),
  downloadFile: vi.fn(),
  saveDownloadBlob: vi.fn(),
}))
vi.mock('../api/resources', () => ({ getResourcePreview, getRestrictedOriginal }))
vi.mock('../api/downloads', () => ({ createDownloadRecord, downloadFile }))
vi.mock('../utils/file-download', () => ({ saveDownloadBlob }))

const target: ResourcePreviewTarget = { resourceId: 1, revision: 2, title: '个人资料', scope: 'owner' }
const Dialog = defineComponent({
  props: { modelValue: Boolean },
  emits: ['close'],
  template: `<section v-if="modelValue"><button @click="$emit('close')">关闭</button><slot /></section>`,
})

function mountPreview(selected = target) {
  const selection = ref<ResourcePreviewTarget | null>(selected)
  const shell = defineComponent({
    components: { ResourcePreviewDialog },
    setup: () => ({ selection }),
    template: '<ResourcePreviewDialog v-model="selection" />',
  })
  return { wrapper: mount(shell, { global: { plugins: [ElementPlus], stubs: { ElDialog: Dialog } } }), selection }
}

function arrangeStructured(format: string, preview: Partial<StructuredResourcePreview>) {
  getResourcePreview.mockResolvedValue({
    contentType: 'application/vnd.campushub.preview+json',
    blob: new Blob([JSON.stringify({ format, sections: [], entries: [], truncated: false, message: null, ...preview })]),
  })
}

beforeEach(() => vi.clearAllMocks())
afterEach(() => vi.restoreAllMocks())

describe('ResourcePreviewDialog', () => {
  it('renders text literally and labels a truncated preview', async () => {
    getResourcePreview.mockResolvedValue({ blob: new Blob(['<b>原文</b>']), contentType: 'text/plain', truncated: true })
    const { wrapper } = mountPreview()
    await flushPromises()

    expect(getResourcePreview).toHaveBeenLastCalledWith(target, expect.any(AbortSignal))
    expect(wrapper.get('pre').text()).toBe('<b>原文</b>')
    expect(wrapper.find('pre b').exists()).toBe(false)
    expect(wrapper.text()).toContain('仅显示前 256 KiB 内容')
    wrapper.unmount()
  })

  it('aborts on close and ignores a response that arrives after the next preview', async () => {
    let deliverOld!: (value: { blob: Blob; contentType: string }) => void
    getResourcePreview.mockReturnValueOnce(new Promise((resolve) => { deliverOld = resolve }))
    const { wrapper, selection } = mountPreview()
    const signal = getResourcePreview.mock.lastCall?.[1] as AbortSignal

    await wrapper.get('button').trigger('click')
    expect(signal.aborted).toBe(true)
    expect(selection.value).toBeNull()
    getResourcePreview.mockResolvedValueOnce({ blob: new Blob(['新正文']), contentType: 'text/plain' })
    selection.value = { ...target, resourceId: 3, title: '新资料' }
    await flushPromises()
    deliverOld({ blob: new Blob(['过期正文']), contentType: 'text/plain' })
    await flushPromises()

    expect(wrapper.get('pre').text()).toBe('新正文')
    wrapper.unmount()
  })

  it('revokes the image URL when the active session changes', async () => {
    const create = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:private-preview')
    const revoke = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    getResourcePreview.mockResolvedValueOnce({ blob: new Blob(['image']), contentType: 'image/png' })
    const { wrapper, selection } = mountPreview()
    await flushPromises()
    expect(wrapper.get('img').attributes('src')).toBe('blob:private-preview')
    expect(create.mock.lastCall?.[0]).toHaveProperty('type', 'image/png')

    session.clearSession()
    await nextTick()
    expect(selection.value).toBeNull()
    expect(wrapper.find('img').exists()).toBe(false)
    expect(revoke).toHaveBeenCalledWith('blob:private-preview')
    wrapper.unmount()
  })

  it('shows separate slide text and navigates by presentation order', async () => {
    arrangeStructured('pptx', { sections: [
      { title: '幻灯片 1', text: '第一份提纲' }, { title: '幻灯片 2', text: '第二份提纲' },
    ] })
    const { wrapper } = mountPreview()
    await flushPromises()
    expect(wrapper.text()).toContain('PowerPoint · 逐页文字')
    expect(wrapper.text()).toContain('第一份提纲')
    await wrapper.findAll('button').find(button => button.text() === '下一页')!.trigger('click')
    expect(wrapper.text()).toContain('第二份提纲')
    expect(wrapper.text()).not.toContain('第一份提纲')
    wrapper.unmount()
  })

  it('displays an archive listing as literal names and keeps original download available', async () => {
    arrangeStructured('rar', { entries: [
      { name: '<b>示例.txt</b>', size: 2048, directory: false }, { name: '讲义', size: null, directory: true },
    ] })
    const original = { blob: new Blob(['原件']), fileName: '演示.rar' }
    getRestrictedOriginal.mockResolvedValue(original)
    const { wrapper } = mountPreview()
    await flushPromises()
    expect(wrapper.text()).toContain('RAR · 文件目录')
    expect(wrapper.text()).toContain('<b>示例.txt</b>')
    expect(wrapper.text()).toContain('2.0 KiB')
    expect(wrapper.find('li b').exists()).toBe(false)

    await wrapper.get('[data-test="download-preview-original"]').trigger('click')
    await flushPromises()
    expect(getRestrictedOriginal).toHaveBeenCalledWith(target, expect.any(AbortSignal))
    expect(saveDownloadBlob).toHaveBeenCalledWith(original.blob, original.fileName)
    wrapper.unmount()
  })

  it('uses an exact-version ticket for public downloads', async () => {
    arrangeStructured('doc', { message: '旧版 Word 仅下载' })
    const original = { blob: new Blob(['原件']), fileName: '演示.doc' }
    createDownloadRecord.mockResolvedValue({ downloadRecordId: 9, downloadTicket: 'ticket' })
    downloadFile.mockResolvedValue(original)
    const { wrapper } = mountPreview({ ...target, scope: 'public' })
    await flushPromises()
    await wrapper.get('[data-test="download-preview-original"]').trigger('click')
    await flushPromises()
    expect(createDownloadRecord).toHaveBeenCalledWith(1, 2, expect.any(AbortSignal))
    expect(downloadFile).toHaveBeenCalledWith(9, 'ticket', expect.any(AbortSignal))
    expect(saveDownloadBlob).toHaveBeenCalledWith(original.blob, original.fileName)
    wrapper.unmount()
  })

  it('does not save a delayed download after closing the session', async () => {
    arrangeStructured('rar', { message: '加密压缩包' })
    let deliver!: (file: { blob: Blob; fileName: string }) => void
    getRestrictedOriginal.mockReturnValueOnce(new Promise((resolve) => { deliver = resolve }))
    const { wrapper } = mountPreview()
    await flushPromises()
    await wrapper.get('[data-test="download-preview-original"]').trigger('click')
    const signal = getRestrictedOriginal.mock.lastCall?.[1] as AbortSignal
    session.clearSession()
    deliver({ blob: new Blob(['上一个会话文件']), fileName: 'old.rar' })
    await flushPromises()
    expect(signal.aborted).toBe(true)
    expect(saveDownloadBlob).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
