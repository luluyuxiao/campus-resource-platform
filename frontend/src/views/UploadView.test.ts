import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import UploadView from './UploadView.vue'

const { calculateFileMd5 } = vi.hoisted(() => ({ calculateFileMd5: vi.fn() }))
const { checkFileDuplicate, uploadFile } = vi.hoisted(() => ({ checkFileDuplicate: vi.fn(), uploadFile: vi.fn() }))
const { getCategories } = vi.hoisted(() => ({ getCategories: vi.fn() }))
const { createResource, getMyResourceForEdit, updateMyResource } = vi.hoisted(() => ({
  createResource: vi.fn(), getMyResourceForEdit: vi.fn(), updateMyResource: vi.fn(),
}))

vi.mock('../utils/file-md5', () => ({ calculateFileMd5 }))
vi.mock('../api/files', () => ({ checkFileDuplicate, uploadFile }))
vi.mock('../api/categories', () => ({ getCategories }))
vi.mock('../api/resources', () => ({ createResource, getMyResourceForEdit, updateMyResource }))

// 简化 Select 的 DOM 交互，专注验证页面向创建资料接口传递的业务数据。
const selectStub = {
  props: ['modelValue'],
  emits: ['update:modelValue'],
  template: '<select v-bind="$attrs" :value="modelValue" @change="$emit(\'update:modelValue\', Number($event.target.value))"><slot /></select>',
}
const optionStub = {
  props: ['label', 'value'],
  template: '<option :value="value">{{ label }}</option>',
}

describe('UploadView', () => {
  beforeEach(() => {
    calculateFileMd5.mockImplementation(async (_file: File, progress: (percent: number) => void) => {
      progress(100)
      return 'file-md5'
    })
    checkFileDuplicate.mockResolvedValue({ secondUpload: true, fileId: 30001 })
    getCategories.mockResolvedValue([{ categoryId: 10, parentId: 0, categoryName: '计算机基础', description: null, sortOrder: 1 }])
    createResource.mockResolvedValue({ resourceId: 20001, fileId: 30001, status: 0, statusName: 'PENDING_REVIEW', message: '资料已创建，等待管理员审核' })
  })

  it('命中秒传时应复用 fileId 而不上传文件', async () => {
    const wrapper = mount(UploadView, { global: { plugins: [ElementPlus] } })
    const file = new File(['hello'], 'hello.txt', { type: 'text/plain' })
    const input = wrapper.get('[data-test="file-input"]')

    Object.defineProperty(input.element, 'files', { value: [file] })
    await input.trigger('change')
    await flushPromises()

    expect(checkFileDuplicate).toHaveBeenCalledWith({ fileMd5: 'file-md5', fileSize: 5 }, expect.any(AbortSignal))
    expect(uploadFile).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('文件 ID：30001')
    expect(wrapper.text()).toContain('命中秒传')
  })

  it('没有 fileId 时应禁用资料提交入口', () => {
    const wrapper = mount(UploadView, { global: { plugins: [ElementPlus] } })

    expect((wrapper.get('[data-test="metadata-submit"]').element as HTMLButtonElement).disabled).toBe(true)
  })

  it('应提交资料字段，并显示待审核结果', async () => {
    const wrapper = mount(UploadView, {
      global: {
        plugins: [ElementPlus],
        stubs: { ElSelect: selectStub, ElOption: optionStub },
      },
    })
    const file = new File(['hello'], 'hello.txt', { type: 'text/plain' })
    const input = wrapper.get('[data-test="file-input"]')

    Object.defineProperty(input.element, 'files', { value: [file] })
    await input.trigger('change')
    await flushPromises()
    await wrapper.get('[data-test="metadata-title"]').setValue('数据结构笔记')
    await wrapper.get('[data-test="metadata-description"]').setValue('重点复习内容')
    await wrapper.get('[data-test="metadata-course"]').setValue('数据结构')
    await wrapper.get('[data-test="metadata-tags"]').setValue('复习, 期末')
    const selects = wrapper.findAllComponents(selectStub)
    await selects[0].vm.$emit('update:modelValue', 10)
    await selects[1].vm.$emit('update:modelValue', 2)
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(createResource).toHaveBeenCalledWith({
      fileId: 30001,
      fileName: 'hello.txt',
      title: '数据结构笔记',
      description: '重点复习内容',
      categoryId: 10,
      courseName: '数据结构',
      resourceType: 2,
      tags: ['复习', '期末'],
    })
    expect(wrapper.text()).toContain('资料 ID：20001')
    expect(wrapper.text()).toContain('待审核')
    expect(wrapper.get('[data-test="my-uploads-link"]').attributes('href')).toBe('/me/uploads')
  })

  it('应恢复拒绝资料的原文件并按版本重新提交', async () => {
    const rejected = { resourceId: 20001, revision: 1, fileId: 30001, title: '被拒绝的资料', description: null,
      categoryId: 10, courseName: '数据结构', resourceType: 2, tags: ['复习'], status: 2 }
    getMyResourceForEdit.mockResolvedValue(rejected)
    updateMyResource.mockResolvedValue({ ...rejected, title: '重新提交的资料', revision: 2, status: 0 })
    const wrapper = mount(UploadView, { props: { editResourceId: 20001 }, global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect((wrapper.get('[data-test="metadata-title"]').element as HTMLInputElement).value).toBe(rejected.title)
    await wrapper.get('[data-test="metadata-title"]').setValue('重新提交的资料')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(updateMyResource).toHaveBeenCalledWith(20001, expect.objectContaining({ revision: 1, fileId: 30001, title: '重新提交的资料' }))
    expect(createResource).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('资料已更新，等待管理员审核')
  })

  it('替换失败后可以重选同一文件并用新文件提交审核', async () => {
    const resource = { resourceId: 20001, revision: 3, fileId: 30001, title: '原资料', description: null,
      categoryId: 10, courseName: '数据结构', resourceType: 2, tags: [], status: 1 }
    getMyResourceForEdit.mockResolvedValueOnce(resource)
    checkFileDuplicate.mockResolvedValueOnce({ secondUpload: false, fileId: null })
      .mockResolvedValueOnce({ secondUpload: false, fileId: null })
    uploadFile.mockRejectedValueOnce(new Error('替换上传失败'))
      .mockResolvedValueOnce({ fileId: 30002 })
    updateMyResource.mockResolvedValueOnce({ ...resource, revision: 4, fileId: 30002, status: 0 })
    const wrapper = mount(UploadView, { props: { editResourceId: 20001 }, global: { plugins: [ElementPlus] } })
    await flushPromises()

    const file = new File(['new content'], '资料.txt', { type: 'text/plain' })
    const input = wrapper.get<HTMLInputElement>('[data-test="file-input"]')
    Object.defineProperty(input.element, 'files', { value: [file] })
    Object.defineProperty(input.element, 'value', { value: file.name, writable: true })
    await input.trigger('change')
    await flushPromises()

    expect(wrapper.text()).toContain('替换上传失败')
    expect(input.element.value).toBe('')

    input.element.value = file.name
    await input.trigger('change')
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(uploadFile).toHaveBeenCalledTimes(2)
    expect(updateMyResource).toHaveBeenCalledWith(20001, expect.objectContaining({ revision: 3, fileId: 30002 }))
  })

  it('从个人空间上传时明确提交 PRIVATE 并显示空间成功结果', async () => {
    createResource.mockResolvedValue({ resourceId: 42, fileId: 30001, status: 1, statusName: 'AVAILABLE', message: '资料已保存到空间' })
    const wrapper = mount(UploadView, {
      props: { requestedVisibility: 'PRIVATE' },
      global: {
        plugins: [ElementPlus],
        stubs: { ElSelect: selectStub, ElOption: optionStub, RouterLink: true },
      },
    })
    const input = wrapper.get('[data-test="file-input"]')
    Object.defineProperty(input.element, 'files', { value: [new File(['private'], '个人文件.txt')] })
    await input.trigger('change')
    await flushPromises()
    await wrapper.get('[data-test="metadata-title"]').setValue('个人文件')
    await wrapper.get('[data-test="metadata-course"]').setValue('私人笔记')
    const [category, type] = wrapper.findAllComponents(selectStub)
    category!.vm.$emit('update:modelValue', 10)
    type!.vm.$emit('update:modelValue', 2)
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(createResource).toHaveBeenCalledWith(expect.objectContaining({ visibility: 'PRIVATE', fileName: '个人文件.txt' }))
    expect(wrapper.text()).toContain('资料已保存到空间')
    wrapper.unmount()
  })

  it('缺失团队标识的旧上传链接保持禁用', () => {
    const wrapper = mount(UploadView, { props: { requestedVisibility: 'TEAM' }, global: { plugins: [ElementPlus] } })
    expect((wrapper.get('[data-test="file-input"]').element as HTMLInputElement).disabled).toBe(true)
    expect(wrapper.text()).toContain('上传空间无效')
    wrapper.unmount()
  })
})
