import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { getMyResources } from '../../api/users'
import { deleteMyResource } from '../../api/resources'
import { session } from '../../state/session'
import MyUploadsView from './MyUploadsView.vue'

vi.mock('../../api/users', () => ({ getMyResources: vi.fn() }))
vi.mock('../../api/resources', () => ({ deleteMyResource: vi.fn() }))
const { confirm } = vi.hoisted(() => ({ confirm: vi.fn() }))
vi.mock('element-plus', async () => {
  const actual = await vi.importActual<typeof import('element-plus')>('element-plus')
  return { ...actual, ElMessage: { success: vi.fn() }, ElMessageBox: { confirm } }
})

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
    vi.mocked(getMyResources).mockResolvedValue({
      records: [{
        resourceId: 20002,
        revision: 1,
        title: '操作系统实验报告模板',
        courseName: '操作系统',
        status: 2,
        rejectReason: '请补充实验截图',
        offlineReason: null,
        createdAt: '2026-07-02T10:30:00',
      }],
      pageNo: 1,
      pageSize: 10,
      total: 1,
      pages: 1,
    })
    confirm.mockResolvedValue(undefined)
  })

  afterEach(() => {
    session.clearSession()
  })

  it('应加载我的上传资料并展示审核原因', async () => {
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

    const wrapper = mount(MyUploadsView, {
      global: { plugins: [ElementPlus, router] },
    })
    await flushPromises()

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
})
