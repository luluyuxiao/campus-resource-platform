import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { removeFavorite } from '../../api/favorites'
import { getMyFavorites } from '../../api/users'
import { session } from '../../state/session'
import MyFavoritesView from './MyFavoritesView.vue'

vi.mock('../../api/favorites', () => ({ removeFavorite: vi.fn() }))
vi.mock('../../api/users', () => ({ getMyFavorites: vi.fn() }))

describe('MyFavoritesView', () => {
  beforeEach(() => {
    session.setSession('favorite-view-token', {
      userId: 10001,
      username: '20260001',
      nickname: '张三',
      email: null,
      role: 1,
      status: 1,
    })
    vi.mocked(getMyFavorites).mockResolvedValue({
      records: [{
        resourceId: 20001,
        title: '数据结构期末复习提纲',
        courseName: '数据结构',
        downloadCount: 128,
        favoriteCount: 35,
        createdAt: '2026-07-02T10:00:00',
        favoriteAt: '2026-07-02T13:00:00',
      }],
      pageNo: 1,
      pageSize: 10,
      total: 1,
      pages: 1,
    })
    vi.mocked(removeFavorite).mockResolvedValue({ resourceId: 20001, favorited: false, duplicateIgnored: false, favoriteCount: 34, hotScoreDelta: 0 })
  })

  afterEach(() => {
    session.clearSession()
  })

  it('应展示收藏资料，并可取消收藏后重新读取列表', async () => {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/me/favorites', name: 'my-favorites', component: MyFavoritesView },
        { path: '/resources/:resourceId', name: 'resource-detail', component: { template: '<div>详情</div>' } },
        { path: '/login', name: 'login', component: { template: '<div>登录</div>' } },
      ],
    })
    await router.push('/me/favorites')
    await router.isReady()

    const wrapper = mount(MyFavoritesView, { global: { plugins: [ElementPlus, router] } })
    await flushPromises()

    expect(getMyFavorites).toHaveBeenCalledWith({ pageNo: 1, pageSize: 10 }, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('数据结构期末复习提纲')
    await wrapper.get('[data-test="remove-favorite-20001"]').trigger('click')
    await flushPromises()
    expect(removeFavorite).toHaveBeenCalledWith(20001, expect.any(AbortSignal))
    expect(getMyFavorites).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('迟到的旧账号收藏列表不会进新账号页面', async () => {
    type Page = Awaited<ReturnType<typeof getMyFavorites>>
    let reply!: (page: Page) => void
    let oldSignal: AbortSignal | undefined
    const empty = { records: [], pageNo: 1, pageSize: 10, total: 0, pages: 0 }
    vi.mocked(getMyFavorites).mockImplementationOnce((_params, signal) => {
      oldSignal = signal
      return new Promise(resolve => { reply = resolve })
    }).mockResolvedValue(empty)
    const router = createRouter({ history: createMemoryHistory(), routes: [
      { path: '/me/favorites', name: 'my-favorites', component: MyFavoritesView },
      { path: '/resources/:resourceId', name: 'resource-detail', component: { template: '<div />' } },
      { path: '/login', name: 'login', component: { template: '<div />' } },
    ] })
    await router.push('/me/favorites')
    const wrapper = mount(MyFavoritesView, { global: { plugins: [ElementPlus, router] } })
    await flushPromises()
    session.setSession('other', { userId: 22, username: 'other', nickname: '另一账号', email: null, role: 1, status: 1 })
    await flushPromises()
    reply({ ...empty, total: 1, pages: 1, records: [{
      resourceId: 99, title: '私有旧收藏', visibility: 'PRIVATE', courseName: '资料', downloadCount: 0,
      favoriteCount: 1, createdAt: '', favoriteAt: '',
    }] })
    await flushPromises()
    expect(oldSignal?.aborted).toBe(true)
    expect(wrapper.text()).not.toContain('私有旧收藏')
    wrapper.unmount()
  })
})
