import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { session } from '../state/session'
import SearchView from './SearchView.vue'

const { getCategories, searchResources, getResourcePreview, getSearchSuggestions } = vi.hoisted(() => ({
  getCategories: vi.fn(),
  searchResources: vi.fn(),
  getResourcePreview: vi.fn(),
  getSearchSuggestions: vi.fn(),
}))

vi.mock('../api/categories', () => ({ getCategories }))
vi.mock('../api/search', () => ({ searchResources, getSearchSuggestions }))
vi.mock('../api/resources', () => ({ getResourcePreview }))

async function mountSearch(path = '/search?keyword=数据结构') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/search', name: 'search', component: SearchView },
      { path: '/login', name: 'login', component: { template: '<div>登录</div>' } },
    ],
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(SearchView, { global: { plugins: [ElementPlus, router] } })
  await flushPromises()
  return { wrapper, router }
}

describe('SearchView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    session.clearSession()
    getSearchSuggestions.mockResolvedValue([])
    getCategories.mockResolvedValue([{ categoryId: 10, parentId: 0, categoryName: '计算机基础', description: null, sortOrder: 1 }])
    searchResources.mockImplementation(async ({ pageNo }) => {
      const resource = {
        resourceId: 20001,
        revision: 0,
        title: '数据结构期末复习提纲',
        description: '重点知识',
        courseName: '数据结构',
        resourceType: 2,
        tags: ['复习'],
        downloadCount: 128,
        favoriteCount: 35,
        hotScore: 745,
        createdAt: '2026-07-02 10:00:00',
      }
      return {
        records: [{ ...resource, resourceId: 20002, revision: 6, title: '另一份复习资料' }, resource],
        pageNo,
        pageSize: 10,
        total: 22,
        pages: 3,
      }
    })
  })

  it('应从 URL 回填关键词并查询公开资料', async () => {
    const { wrapper } = await mountSearch()

    expect(getCategories).toHaveBeenCalledWith({ parentId: 0 })
    expect(searchResources).toHaveBeenCalledWith({
      keyword: '数据结构',
      sortBy: 'relevance',
      order: 'desc',
      pageNo: 1,
      pageSize: 10,
    })
    expect(wrapper.text()).toContain('数据结构期末复习提纲')
    expect(wrapper.text()).toContain('已审核通过资料')
    wrapper.unmount()
  })

  it('将正文高亮渲染为文本和 mark 元素', async () => {
    const result = await vi.mocked(searchResources)({ keyword: '数据结构' })
    result.records[0]!.highlights = [{
      field: 'body',
      parts: [
        { text: '<img src=x onerror=alert(1)>', matched: false },
        { text: '数据结构', matched: true },
      ],
    }]
    vi.mocked(searchResources).mockResolvedValueOnce(result)
    const { wrapper } = await mountSearch()
    expect(wrapper.get('mark').text()).toBe('数据结构')
    expect(wrapper.text()).toContain('<img src=x onerror=alert(1)>')
    expect(wrapper.find('img[src="x"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('在当前结果页直接预览搜索响应中的版本', async () => {
    session.setSession('search-token', { userId: 7, username: 'reader', nickname: '读者', email: null, role: 1, status: 1 })
    getResourcePreview.mockResolvedValue({ blob: new Blob(['搜索预览正文']), contentType: 'text/plain' })
    const { wrapper, router } = await mountSearch()
    const searchPage = router.currentRoute.value.fullPath

    await wrapper.get('[data-test="search-preview-20001"]').trigger('click')
    await flushPromises()

    expect(getResourcePreview).toHaveBeenCalledWith({
      resourceId: 20001, revision: 0, title: '数据结构期末复习提纲', scope: 'public',
    }, expect.any(AbortSignal))
    expect(document.body.querySelector('.resource-preview__text')?.textContent).toBe('搜索预览正文')
    expect(router.currentRoute.value.fullPath).toBe(searchPage)

    const signal = getResourcePreview.mock.lastCall?.[1] as AbortSignal
    await router.push('/search?keyword=离散数学')
    await flushPromises()
    expect(signal.aborted).toBe(true)
    expect(document.body.querySelector('.resource-preview__text')).toBeNull()
    wrapper.unmount()
  })

  it('访客登录后可恢复结果的筛选、排序和页码', async () => {
    const { wrapper, router } = await mountSearch('/search?keyword=数据结构&categoryId=10&courseName=Algorithms&resourceType=2&tag=review&sortBy=hotScore&order=asc&pageNo=2')
    await wrapper.get('input[placeholder="标题、课程、标签或文档正文"]').setValue('未提交关键词')
    const previewButton = wrapper.get('[data-test="search-preview-20001"]')
    expect(previewButton.text()).toBe('登录后预览')
    await previewButton.trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.name).toBe('login')
    expect(getResourcePreview).not.toHaveBeenCalled()
    const redirect = router.currentRoute.value.query.redirect
    expect(typeof redirect).toBe('string')
    wrapper.unmount()

    const returned = await mountSearch(redirect as string)
    expect(searchResources).toHaveBeenLastCalledWith({
      keyword: '数据结构', categoryId: 10, courseName: 'Algorithms', resourceType: 2, tag: 'review',
      sortBy: 'hotScore', order: 'asc', pageNo: 2, pageSize: 10,
    })
    returned.wrapper.unmount()
  })

  it('忽略不受支持的资料类型和会溢出的页码', async () => {
    const { wrapper } = await mountSearch('/search?resourceType=7&pageNo=214748366')
    expect(searchResources).toHaveBeenLastCalledWith(expect.objectContaining({ resourceType: undefined, pageNo: 1 }))
    wrapper.unmount()
  })
})
