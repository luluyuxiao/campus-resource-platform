import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { getMyResources } from '../../api/users'
import { deleteMyResource } from '../../api/resources'
import { session } from '../../state/session'
import type { PageResult } from '../../types/api'
import type { MyResourceItem } from '../../types/resource'
import MyUploadsView from './MyUploadsView.vue'

vi.mock('../../api/users', () => ({ getMyResources: vi.fn() }))
vi.mock('../../api/resources', () => ({ deleteMyResource: vi.fn() }))
const { confirm } = vi.hoisted(() => ({ confirm: vi.fn() }))
vi.mock('element-plus', async () => {
  const actual = await vi.importActual<typeof import('element-plus')>('element-plus')
  return { ...actual, ElMessage: { success: vi.fn() }, ElMessageBox: { confirm } }
})

const initialPage: PageResult<MyResourceItem> = {
  records: [{ resourceId: 20002, revision: 1, title: '操作系统实验报告模板', courseName: '操作系统',
    status: 2, rejectReason: '请补充实验截图', offlineReason: null, createdAt: '2026-07-02T10:30:00' }],
  pageNo: 1, pageSize: 10, total: 1, pages: 1,
}

async function renderUploads() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/me/uploads', name: 'my-uploads', component: MyUploadsView },
      { path: '/me/uploads/:resourceId/edit', name: 'edit-my-resource', component: { template: '<div>编辑</div>' } },
      { path: '/login', name: 'login', component: { template: '<div>登录</div>' } },
    ],
  })
  await router.push('/me/uploads')
  await router.isReady()
  const wrapper = mount(MyUploadsView, { global: { plugins: [ElementPlus, router] } })
  await flushPromises()
  return wrapper
}

describe('MyUploadsView', () => {
  beforeEach(() => {
    session.setSession('upload-list-token', {
      userId: 10001,
      username: '20260001',
      nickname: '张三',
      email: null,
      role: 1,
      status: 1,
    })
    vi.mocked(getMyResources).mockResolvedValue(initialPage)
    confirm.mockResolvedValue(undefined)
  })

  afterEach(() => {
    session.clearSession()
  })

  it('应加载我的上传资料并展示审核原因', async () => {
    const wrapper = await renderUploads()

    expect(getMyResources).toHaveBeenCalledWith({ status: undefined, pageNo: 1, pageSize: 10 })
    expect(wrapper.text()).toContain('操作系统实验报告模板')
    expect(wrapper.text()).toContain('已拒绝')
    expect(wrapper.text()).toContain('请补充实验截图')
    expect(wrapper.get('a').attributes('href')).toBe('/me/uploads/20002/edit')
    await wrapper.get('[data-test="delete-upload-20002"]').trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalled()
    expect(deleteMyResource).toHaveBeenCalledWith(20002, 1)
    expect(getMyResources).toHaveBeenCalledTimes(2)
  })

  it('删除后的最新列表不会被较晚到达的旧刷新覆盖', async () => {
    const wrapper = await renderUploads()
    let completeDelete!: () => void
    vi.mocked(deleteMyResource).mockReturnValueOnce(new Promise<void>((resolve) => { completeDelete = resolve }))
    let completeOldRefresh!: (page: PageResult<MyResourceItem>) => void
    vi.mocked(getMyResources)
      .mockReturnValueOnce(new Promise((resolve) => { completeOldRefresh = resolve }))
      .mockResolvedValueOnce({ ...initialPage, records: [], total: 0, pages: 0 })

    const remove = wrapper.get('[data-test="delete-upload-20002"]')
    await remove.trigger('click')
    await flushPromises()
    const refresh = wrapper.findAll('button').find((button) => button.text() === '刷新')!
    await refresh.trigger('click')
    await flushPromises()
    completeDelete()
    await flushPromises()
    expect(wrapper.text()).not.toContain('操作系统实验报告模板')

    completeOldRefresh(initialPage)
    await flushPromises()
    expect(wrapper.text()).not.toContain('操作系统实验报告模板')
  })
})
