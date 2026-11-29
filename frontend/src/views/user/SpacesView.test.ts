import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { session } from '../../state/session'
import SpacesView from './SpacesView.vue'
import type { PageResult } from '../../types/api'
import type { MyResourceItem } from '../../types/resource'

const { api } = vi.hoisted(() => ({
  api: { overview: vi.fn(), resources: vi.fn(), team: vi.fn(), create: vi.fn(), join: vi.fn() },
}))
vi.mock('../../api/spaces', () => ({ spaces: api }))

const team = { id: 3, name: '学习小组', role: 'MEMBER', accepted: false }
const empty: PageResult<MyResourceItem> = { records: [], pageNo: 1, pageSize: 10, total: 0, pages: 0 }

function signIn(userId: number) {
  session.setSession(`token-${userId}`, {
    userId, username: `student${userId}`, nickname: '学生', email: null, role: 1, status: 1,
  })
}

async function render(component: typeof SpacesView, teamId?: number) {
  const stub = { template: '<div />' }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/spaces', name: 'personal-space', component: stub },
      { path: '/spaces/teams/:teamId', name: 'team-space', component: stub },
      { path: '/spaces/resources/:resourceId', name: 'space-resource-detail', component: stub },
      { path: '/upload', name: 'upload', component: stub },
    ],
  })
  await router.push(teamId ? `/spaces/teams/${teamId}` : '/spaces')
  const wrapper = mount(component, { props: { teamId }, global: { plugins: [router] } })
  await flushPromises()
  return { wrapper, router }
}

describe('SpacesView', () => {
  beforeEach(() => {
    signIn(1)
    api.overview.mockResolvedValue({ teams: [], invitations: [team] })
    api.resources.mockResolvedValue(empty)
    api.team.mockResolvedValue({ ...team, accepted: true, members: [] })
  })
  afterEach(() => session.clearSession())

  it('个人空间保持查询范围，显式接受邀请后进入团队', async () => {
    api.join.mockResolvedValue(undefined)
    const { wrapper, router } = await render(SpacesView)
    expect(api.resources).toHaveBeenCalledWith({ teamId: undefined, keyword: undefined, pageNo: 1 }, expect.any(AbortSignal))
    expect(api.team).not.toHaveBeenCalled()
    const input = wrapper.get('input[aria-label="搜索空间资料"]')
    await input.setValue('  离散数学  ')
    await input.element.closest('form')?.dispatchEvent(new Event('submit', { cancelable: true }))
    await flushPromises()
    expect(api.resources).toHaveBeenLastCalledWith({ teamId: undefined, keyword: '离散数学', pageNo: 1 }, expect.any(AbortSignal))
    await wrapper.findAll('button').find(button => button.text() === '接受邀请')!.trigger('click')
    await flushPromises()
    expect(api.join).toHaveBeenCalledWith(3, expect.any(AbortSignal))
    expect(router.currentRoute.value.fullPath).toBe('/spaces/teams/3')
    wrapper.unmount()
  })

  it('切换账号时清空旧团队资料并拒绝迟到的响应', async () => {
    let previous!: (value: typeof empty) => void
    let oldSignal!: AbortSignal
    api.resources.mockImplementationOnce((_params, signal) => {
      oldSignal = signal
      return new Promise(resolve => { previous = resolve })
    })
    const { wrapper } = await render(SpacesView, 3)
    signIn(2)
    await flushPromises()
    previous({ ...empty, records: [{ resourceId: 7, revision: 0, title: '旧账号的团队秘密',
      courseName: '离散数学', status: 1, rejectReason: null, offlineReason: null, createdAt: '' }], total: 1, pages: 1 })
    await flushPromises()
    expect(oldSignal.aborted).toBe(true)
    expect(wrapper.text()).not.toContain('旧账号的团队秘密')
    wrapper.unmount()
  })

  it('成员页面不展示邀请和角色变更，退队失效时隐藏所有资料', async () => {
    api.overview.mockResolvedValue({ teams: [{ ...team, accepted: true }], invitations: [] })
    api.team.mockResolvedValue({ ...team, accepted: true, members: [{ userId: 1, username: 'student1', role: 'MEMBER', accepted: true }] })
    api.resources.mockResolvedValueOnce({ ...empty, records: [{ resourceId: 7, title: '离散习题', courseName: '数学' }], total: 1, pages: 1 })
    const { wrapper } = await render(SpacesView, 3)
    expect(wrapper.text()).toContain('离散习题')
    expect(wrapper.text()).toContain('退出团队')
    expect(wrapper.text()).not.toContain('邀请成员')
    expect(wrapper.text()).not.toContain('设为管理员')
    api.team.mockRejectedValueOnce(new Error('团队不存在'))
    await wrapper.get('.space-search').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).not.toContain('离散习题')
    expect(wrapper.text()).not.toContain('student1')
    expect(wrapper.get('[role="alert"]').text()).toBe('团队不存在')
    wrapper.unmount()
  })
})
