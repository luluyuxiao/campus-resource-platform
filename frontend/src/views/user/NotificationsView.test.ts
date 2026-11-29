import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { getNotifications, markNotificationRead, type AuditNotification } from '../../api/notifications'
import { session } from '../../state/session'
import NotificationsView from './NotificationsView.vue'

vi.mock('../../api/notifications', async (importOriginal) => ({
  ...await importOriginal<typeof import('../../api/notifications')>(),
  getNotifications: vi.fn(),
  markNotificationRead: vi.fn(),
}))

const rejection: AuditNotification = {
  id: 17, resourceId: 9, resourceRevision: 2, resourceTitle: '操作系统笔记', actionType: 2,
  auditReason: '请补充资料来源', createdAt: '2026-11-29T08:00:00', readAt: null,
}

function mountView() {
  return mount(NotificationsView, { global: { plugins: [ElementPlus], stubs: { RouterLink: true } } })
}

function signIn(userId: number) {
  session.setSession(`fixture-${userId}`, {
    userId, username: `fixture-${userId}`, nickname: '通知验收', email: null, role: 1, status: 1,
  })
}

beforeEach(() => signIn(1))
afterEach(() => {
  vi.clearAllMocks()
  session.clearSession()
})

describe('NotificationsView', () => {
  it('展示拒绝原因并在后端确认后更新已读', async () => {
    vi.mocked(getNotifications).mockResolvedValue({ enabled: true, messages: [{ ...rejection }] })
    vi.mocked(markNotificationRead).mockResolvedValue(undefined)
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('操作系统笔记')
    expect(wrapper.text()).toContain('请补充资料来源')
    expect(wrapper.text()).toContain('未读')
    await wrapper.findAll('button').find((button) => button.text() === '标为已读')!.trigger('click')
    await flushPromises()
    expect(markNotificationRead).toHaveBeenCalledWith(17, expect.any(AbortSignal))
    expect(wrapper.text()).not.toContain('未读')
    wrapper.unmount()
  })

  it('加载下一页时沿用上一页最后一条通知的游标', async () => {
    const messages = Array.from({ length: 20 }, (_, index) => ({ ...rejection, id: 49 - index }))
    vi.mocked(getNotifications).mockResolvedValueOnce({ enabled: true, messages })
      .mockResolvedValueOnce({ enabled: true, messages: [{ ...rejection, id: 29, resourceTitle: '新增页资料' }] })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.findAll('button').find((button) => button.text() === '加载更多')!.trigger('click')
    await flushPromises()
    expect(getNotifications).toHaveBeenNthCalledWith(2, 30, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('新增页资料')
    wrapper.unmount()
  })

  it('换账号后清除旧通知并忽略旧账号迟到的响应', async () => {
    let complete!: (value: { enabled: boolean; messages: AuditNotification[] }) => void
    vi.mocked(getNotifications).mockResolvedValueOnce({ enabled: true, messages: [{ ...rejection }] })
      .mockReturnValueOnce(new Promise((resolve) => { complete = resolve }))
      .mockResolvedValueOnce({ enabled: true, messages: [] })
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('请补充资料来源')
    await wrapper.findAll('button').find((button) => button.text() === '刷新')!.trigger('click')
    const oldSignal = vi.mocked(getNotifications).mock.calls[1]![1]
    signIn(2)
    await flushPromises()
    expect(oldSignal.aborted).toBe(true)
    expect(wrapper.text()).not.toContain('请补充资料来源')
    complete({ enabled: true, messages: [{ ...rejection }] })
    await flushPromises()
    expect(wrapper.text()).toContain('暂无审核通知')
    expect(wrapper.text()).not.toContain('操作系统笔记')
    wrapper.unmount()
  })
})
