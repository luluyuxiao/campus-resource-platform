import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ClaimActivity, ClaimPage, ClaimTicket } from '../../api/claims'
import { session } from '../../state/session'
import ClaimActivitiesView from './ClaimActivitiesView.vue'

const { api } = vi.hoisted(() => ({ api: { list: vi.fn(), submit: vi.fn() } }))
vi.mock('../../api/claims', () => ({ claims: api }))

const now = Date.now()
const activity: ClaimActivity = {
  id: 12, title: '计算机考研复习资料礼包', description: '到学习中心领取。', total: 100, reserved: 85, claimed: 85,
  startsAt: now - 100_000, endsAt: now + 300_000, ticket: null,
}
const pending: ClaimTicket = { status: 'PENDING', requestId: 'claim-test-receipt', requestedAt: now }
function page(row: ClaimActivity = activity): ClaimPage {
  return { records: [{ ...row }], nextBeforeId: null, serverTime: now }
}
function login(id: number) {
  session.setSession(`test-${id}`, { userId: id, username: 'student', nickname: '学员', email: null, role: 1, status: 1 })
}

describe('ClaimActivitiesView', () => {
  beforeEach(() => {
    login(11)
    api.list.mockReset().mockResolvedValue(page())
    api.submit.mockReset()
  })
  afterEach(() => {
    vi.useRealTimers()
    session.clearSession()
  })

  it('先显示已受理，再轮询展示最终领取成功与稳定编号', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval'] })
    api.submit.mockResolvedValue(pending)
    api.list.mockResolvedValueOnce(page())
      .mockResolvedValueOnce(page({ ...activity, reserved: 86, ticket: pending }))
      .mockResolvedValueOnce(page({ ...activity, reserved: 86, claimed: 86, ticket: { ...pending, status: 'CLAIMED' } }))
    const wrapper = mount(ClaimActivitiesView)
    await flushPromises()
    expect(wrapper.text()).toContain('剩余 15')
    expect(wrapper.text()).toContain('已领取 85')
    await wrapper.get('.claim-button').trigger('click')
    await flushPromises()
    expect(api.submit).toHaveBeenCalledWith(12, expect.any(AbortSignal))
    expect(wrapper.get('.claim-button').text()).toBe('已受理，处理中')
    expect(wrapper.text()).toContain(pending.requestId)

    await vi.advanceTimersByTimeAsync(2000)
    await flushPromises()
    expect(wrapper.get('.claim-button').text()).toBe('已领取')
    expect(wrapper.text()).toContain('已领取 86')
    wrapper.unmount()
  })

  it('活动售罄时按钮禁用并不发起领取', async () => {
    api.list.mockResolvedValue(page({ ...activity, reserved: 100, claimed: 99 }))
    const wrapper = mount(ClaimActivitiesView)
    await flushPromises()
    expect(wrapper.get('.claim-button').attributes('disabled')).toBeDefined()
    expect(wrapper.get('.claim-button').text()).toBe('名额已满')
    expect(api.submit).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('切换账号后拒绝旧账号迟到的领取回执', async () => {
    let reply!: (value: ClaimTicket) => void
    let signal: AbortSignal | undefined
    api.submit.mockImplementation((_id, current) => {
      signal = current
      return new Promise(resolve => { reply = resolve })
    })
    const wrapper = mount(ClaimActivitiesView)
    await flushPromises()
    await wrapper.get('.claim-button').trigger('click')
    login(22)
    await flushPromises()
    reply(pending)
    await flushPromises()
    expect(signal?.aborted).toBe(true)
    expect(wrapper.text()).not.toContain(pending.requestId)
    wrapper.unmount()
  })
})
