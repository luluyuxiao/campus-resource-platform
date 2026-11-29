import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { getSearchIndexOverview, retrySearchIndexJob, type SearchIndexOverview } from '../../api/admin/search-index'
import { session } from '../../state/session'
import SearchIndexOperationsView from './SearchIndexOperationsView.vue'

vi.mock('../../api/admin/search-index', () => ({
  getSearchIndexOverview: vi.fn(),
  retrySearchIndexJob: vi.fn(),
}))

const retryToken = 'e861ebaa-b7b4-4a11-b205-e28c4d54d55b'
const failed: SearchIndexOverview = {
  enabled: true,
  backlog: { pending: 2, ready: 1, withFailures: 1 },
  elasticsearchProbe: { probeAt: '2026-11-29T12:00:00', probeFailureCode: null },
  jobs: [{
    resourceId: 27, revision: 4, currentRevision: 4, indexedRevision: 3, attempts: 2, state: 'BACKOFF',
    retryToken, attemptedAt: '2026-11-29T11:58:00', nextAttemptAt: '2026-11-29T12:01:00',
    failureCode: 'RABBITMQ_PUBLISH_FAILED', failedAt: '2026-11-29T11:58:02',
    lastRetriedBy: null, lastRetriedAt: null,
  }],
}

function signIn(role: 1 | 2) {
  session.setSession('fixture-token', { userId: 8, username: 'ops-fixture', nickname: '运维验收', email: null, role, status: 1 })
}

function mountOperations() {
  return mount(SearchIndexOperationsView, { global: { plugins: [ElementPlus] } })
}

beforeEach(() => {
  signIn(2)
  vi.mocked(getSearchIndexOverview).mockResolvedValue(failed)
})
afterEach(() => {
  vi.resetAllMocks()
  session.clearSession()
})

describe('SearchIndexOperationsView', () => {
  it('展示失败分类并提交当前版本和令牌，然后刷新任务', async () => {
    vi.mocked(retrySearchIndexJob).mockResolvedValue(undefined)
    vi.mocked(getSearchIndexOverview).mockResolvedValueOnce(failed)
      .mockResolvedValueOnce({ ...failed, jobs: [], backlog: { pending: 0, ready: 0, withFailures: 0 } })
    const wrapper = mountOperations()
    await flushPromises()
    expect(wrapper.text()).toContain('未完成')
    expect(wrapper.text()).toContain('等待重试')
    expect(wrapper.text()).toContain('RabbitMQ 投递未确认')
    await wrapper.findAll('button').find((button) => button.text() === '立即重试')!.trigger('click')
    await flushPromises()
    expect(retrySearchIndexJob).toHaveBeenCalledWith(27, 4, retryToken, expect.any(AbortSignal))
    expect(getSearchIndexOverview).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('已重新排队')
    wrapper.unmount()
  })

  it('按资料 ID 查询并在任务已变化时显示冲突', async () => {
    vi.mocked(retrySearchIndexJob).mockRejectedValue(new Error('任务状态已变化，请刷新后查看'))
    const wrapper = mountOperations()
    await flushPromises()
    await wrapper.get('input[aria-label="资料 ID"]').setValue('27')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(getSearchIndexOverview).toHaveBeenLastCalledWith(27, expect.any(AbortSignal))
    await wrapper.findAll('button').find((button) => button.text() === '立即重试')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('任务状态已变化')
    wrapper.unmount()
  })

  it('换为普通用户时清除后台数据并拒绝旧响应', async () => {
    let settle!: (value: SearchIndexOverview) => void
    vi.mocked(getSearchIndexOverview).mockReturnValueOnce(new Promise((resolve) => { settle = resolve }))
    const wrapper = mountOperations()
    const signal = vi.mocked(getSearchIndexOverview).mock.calls[0]![1]
    signIn(1)
    settle(failed)
    await flushPromises()
    expect(signal.aborted).toBe(true)
    expect(wrapper.text()).not.toContain('RabbitMQ 投递未确认')
    expect(wrapper.text()).not.toContain('立即重试')
    wrapper.unmount()
  })

  it('全局统计失败后仍可按资料 ID 查看任务', async () => {
    vi.mocked(getSearchIndexOverview).mockRejectedValueOnce(new Error('统计暂不可用'))
      .mockResolvedValueOnce({ ...failed, backlog: null })
    const wrapper = mountOperations()
    await flushPromises()
    expect(wrapper.text()).toContain('统计暂不可用')
    await wrapper.get('input[aria-label="资料 ID"]').setValue('27')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(getSearchIndexOverview).toHaveBeenLastCalledWith(27, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('RabbitMQ 投递未确认')
    expect(wrapper.find('[aria-label="索引积压"]').exists()).toBe(false)
    wrapper.unmount()
  })
})
