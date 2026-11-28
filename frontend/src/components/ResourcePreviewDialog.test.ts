import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick, ref } from 'vue'
import ResourcePreviewDialog from './ResourcePreviewDialog.vue'
import { session } from '../state/session'
import type { ResourcePreviewTarget } from '../types/resource'

const { getResourcePreview } = vi.hoisted(() => ({ getResourcePreview: vi.fn() }))
vi.mock('../api/resources', () => ({ getResourcePreview }))

const target: ResourcePreviewTarget = { resourceId: 1, revision: 2, title: '个人资料', scope: 'owner' }
const Dialog = defineComponent({
  props: { modelValue: Boolean },
  emits: ['close'],
  template: `<section v-if="modelValue"><button @click="$emit('close')">关闭</button><slot /></section>`,
})

function mountPreview() {
  const selection = ref<ResourcePreviewTarget | null>(target)
  const shell = defineComponent({
    components: { ResourcePreviewDialog },
    setup: () => ({ selection }),
    template: '<ResourcePreviewDialog v-model="selection" />',
  })
  return { wrapper: mount(shell, { global: { stubs: { ElDialog: Dialog } } }), selection }
}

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
})
