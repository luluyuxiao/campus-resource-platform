import { computed, onBeforeUnmount, watch } from 'vue'
import { session } from '../state/session'

export function useSessionRequestScope(clear: () => void, reload: () => void, admin = false) {
  const allowed = computed(() => {
    const user = session.currentUser.value
    return !session.logoutPending.value && session.isLoggedIn.value && user?.status === 1
      && (!admin || user.role === 2)
  })
  let controller = new AbortController()

  watch([session.generation, allowed], () => {
    controller.abort()
    controller = new AbortController()
    const signal = controller.signal
    clear()
    // 会话状态包含多个响应式字段，等同步更新结束再使用新账号加载。
    queueMicrotask(() => {
      if (!signal.aborted && allowed.value) reload()
    })
  }, { flush: 'sync' })
  onBeforeUnmount(() => controller.abort())

  return () => {
    const expected = session.snapshot()
    const signal = controller.signal
    if (!allowed.value) return null
    return {
      signal,
      isCurrent: () => session.matches(expected, false) && allowed.value && !signal.aborted,
    }
  }
}
