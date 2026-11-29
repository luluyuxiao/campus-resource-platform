import ElementPlus from 'element-plus'
import { mount } from '@vue/test-utils'
import { defineComponent, ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { getSearchSuggestions } from '../api/search'
import SearchKeywordInput from './SearchKeywordInput.vue'

vi.mock('../api/search', () => ({ getSearchSuggestions: vi.fn() }))

function mountInput() {
  const keyword = ref('')
  const submit = vi.fn(() => keyword.value)
  const host = defineComponent({
    components: { SearchKeywordInput },
    setup: () => ({ keyword, submit }),
    template: '<form @submit.prevent="submit"><SearchKeywordInput v-model="keyword" placeholder="搜索资料" @submit="submit" /></form>',
  })
  const wrapper = mount(host, { global: { plugins: [ElementPlus] }, attachTo: document.body })
  return { wrapper, keyword, submit, input: wrapper.get('input') }
}

beforeEach(() => vi.useFakeTimers())
afterEach(() => {
  vi.useRealTimers()
  vi.resetAllMocks()
  document.body.replaceChildren()
})

describe('SearchKeywordInput', () => {
  it('使用方向键与 Enter 只提交一次已选建议', async () => {
    vi.mocked(getSearchSuggestions).mockResolvedValue(['测试课程', '测试笔记'])
    const { input, keyword, submit, wrapper } = mountInput()
    await input.setValue('测试')
    await vi.advanceTimersByTimeAsync(239)
    expect(getSearchSuggestions).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)

    expect(input.attributes('role')).toBe('combobox')
    expect(input.attributes('aria-expanded')).toBe('true')
    await input.trigger('keydown', { key: 'ArrowDown' })
    expect(input.attributes('aria-activedescendant')).toBe(wrapper.get('[aria-selected="true"]').attributes('id'))
    await input.trigger('keydown', { key: 'Enter' })
    await input.trigger('keydown', { key: 'Enter', repeat: true })

    expect(keyword.value).toBe('测试课程')
    expect(submit.mock.results.map(({ value }) => value)).toEqual(['测试课程'])
    expect(wrapper.find('[role="listbox"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('输入变化立即隐藏旧选项，迟到响应不能填回', async () => {
    let settle!: (values: string[]) => void
    vi.mocked(getSearchSuggestions).mockResolvedValueOnce(['甲乙公开课程'])
      .mockReturnValueOnce(new Promise((resolve) => { settle = resolve }))
      .mockResolvedValueOnce(['最新公开课程'])
    const { input, wrapper } = mountInput()
    await input.setValue('甲乙')
    await vi.advanceTimersByTimeAsync(240)
    expect(wrapper.get('[role="option"]').text()).toBe('甲乙公开课程')
    await input.setValue('更新')
    expect(wrapper.find('[role="listbox"]').exists()).toBe(false)
    await vi.advanceTimersByTimeAsync(240)
    const previous = vi.mocked(getSearchSuggestions).mock.calls[1]![1]
    await input.setValue('最新')
    expect(previous.aborted).toBe(true)
    await vi.advanceTimersByTimeAsync(240)
    settle(['过期的建议'])
    await vi.advanceTimersByTimeAsync(0)
    expect(wrapper.get('[role="option"]').text()).toBe('最新公开课程')
    await input.trigger('blur')
    expect(wrapper.find('[role="listbox"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('输入法组词期间不提交，建议失败后仍能提交自由关键词', async () => {
    vi.mocked(getSearchSuggestions).mockRejectedValue(new Error('offline'))
    const { input, submit, wrapper } = mountInput()
    await input.trigger('compositionstart')
    await input.setValue('资料')
    await input.trigger('keydown', { key: 'Enter', isComposing: true })
    await vi.advanceTimersByTimeAsync(300)
    expect(submit).not.toHaveBeenCalled()
    expect(getSearchSuggestions).not.toHaveBeenCalled()

    await input.trigger('compositionend')
    await input.setValue('资料')
    await vi.advanceTimersByTimeAsync(240)
    expect(getSearchSuggestions).toHaveBeenCalledWith('资料', expect.any(AbortSignal))
    expect(wrapper.find('[role="listbox"]').exists()).toBe(false)
    await input.trigger('keydown', { key: 'Enter' })
    expect(submit.mock.results.map(({ value }) => value)).toEqual(['资料'])
    wrapper.unmount()
  })
})
