<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { claims, type ClaimActivity, type ClaimPage } from '../../api/claims'
import { ApiBusinessError } from '../../utils/request'
import { useSessionRequestScope } from '../../utils/session-request-scope'

const data = ref<ClaimPage | null>(null)
const beforeId = ref<number>()
const sending = ref<number | null>(null)
const loading = ref(false)
const error = ref('')
const claimError = ref<{ id: number; message: string } | null>(null)
const browserTime = ref(Date.now())
const timeDifference = ref(0)
const now = computed(() => browserTime.value + timeDifference.value)
let sequence = 0
let timer: ReturnType<typeof setTimeout> | undefined
let clock: ReturnType<typeof setInterval> | undefined
let checkAgainUntil = 0

function reset() {
  clearTimeout(timer)
  sequence++
  data.value = null
  beforeId.value = undefined
  sending.value = null
  loading.value = false
  error.value = ''
  claimError.value = null
  checkAgainUntil = 0
}
const begin = useSessionRequestScope(reset, () => { void load() })

function scheduleCheck() {
  clearTimeout(timer)
  if (data.value?.records.some(item => item.ticket?.status === 'PENDING') || checkAgainUntil > Date.now()) {
    timer = setTimeout(() => { void load(true) }, 2000)
  }
}

async function load(background = false) {
  const scope = begin()
  if (!scope) return
  clearTimeout(timer)
  const number = ++sequence
  const current = () => number === sequence && scope.isCurrent()
  if (!background) loading.value = true
  try {
    const result = await claims.list(beforeId.value, scope.signal)
    if (!current()) return
    timeDifference.value = result.serverTime - Date.now()
    browserTime.value = Date.now()
    data.value = result
    error.value = ''
    if (result.records.some(item => item.id === claimError.value?.id && item.ticket)) claimError.value = null
  } catch (failure) {
    if (current()) error.value = failure instanceof Error ? failure.message : '活动暂时无法加载'
  } finally {
    if (current()) {
      loading.value = false
      scheduleCheck()
    }
  }
}

function label(item: ClaimActivity) {
  if (item.ticket?.status === 'CLAIMED') return '已领取'
  if (item.ticket?.status === 'PENDING') return '已受理，处理中'
  if (now.value < item.startsAt) return '尚未开始'
  if (now.value >= item.endsAt) return '活动已结束'
  if (item.reserved >= item.total) return '名额已满'
  return '免费领取'
}

async function submit(item: ClaimActivity) {
  const scope = begin()
  if (!scope || sending.value !== null || label(item) !== '免费领取') return
  sending.value = item.id
  claimError.value = null
  try {
    const ticket = await claims.submit(item.id, scope.signal)
    if (!scope.isCurrent()) return
    const current = data.value?.records.find(record => record.id === item.id)
    if (current) current.ticket = ticket
  } catch (failure) {
    if (!scope.isCurrent()) return
    claimError.value = { id: item.id, message: failure instanceof Error ? failure.message : '领取未确认，请稍后重试' }
    if (failure instanceof ApiBusinessError && (failure.code === 50302 || failure.code === -1)) {
      checkAgainUntil = Date.now() + 20_000
    }
  } finally {
    if (scope.isCurrent()) {
      sending.value = null
      void load(true)
    }
  }
}

function openPage(id?: number) {
  beforeId.value = id
  data.value = null
  claimError.value = null
  checkAgainUntil = 0
  void load()
}

const dates = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Asia/Shanghai' })
onMounted(() => {
  clock = setInterval(() => { browserTime.value = Date.now() }, 1000)
  void load()
})
onBeforeUnmount(() => {
  clearTimeout(timer)
  clearInterval(clock)
})
</script>

<template>
  <section class="claims-view" aria-labelledby="claims-heading">
    <header class="claims-heading">
      <div>
        <h1 id="claims-heading">限量领取</h1>
        <p>校园资料礼包、活动名额与学习权益。每场活动每个账号限领一次。</p>
      </div>
      <button class="refresh" type="button" :disabled="loading" @click="load()">刷新</button>
    </header>

    <p v-if="error" class="claim-error" role="alert">{{ error }}</p>
    <p v-if="loading" role="status">正在加载活动…</p>
    <p v-else-if="data && !data.records.length" role="status">暂无活动</p>

    <ul v-if="data?.records.length" class="activity-grid">
      <li v-for="item in data.records" :key="item.id" class="ticket">
        <article>
          <div class="ticket-copy">
            <h2>{{ item.title }}</h2>
            <p>{{ item.description }}</p>
            <p class="period">北京时间 {{ dates.format(item.startsAt) }} 至 {{ dates.format(item.endsAt) }}</p>
          </div>
          <div class="inventory">
            <div class="inventory-summary">
              <span>总名额 {{ item.total }}</span>
              <strong>剩余 {{ item.total - item.reserved }}</strong>
            </div>
            <progress :value="item.reserved" :max="item.total" :aria-label="`${item.title}已占用名额`" />
            <div class="inventory-summary">
              <span>已领取 {{ item.claimed }}</span>
              <span v-if="item.reserved > item.claimed">处理中 {{ item.reserved - item.claimed }}</span>
            </div>
          </div>
          <button class="claim-button" type="button" :disabled="label(item) !== '免费领取' || sending !== null"
            @click="submit(item)">{{ sending === item.id ? '正在提交…' : label(item) }}</button>
          <p v-if="item.ticket" class="receipt" role="status">
            领取编号 <span>{{ item.ticket.requestId }}</span>
          </p>
          <p v-if="claimError?.id === item.id" class="claim-error" role="alert">{{ claimError.message }}</p>
        </article>
      </li>
    </ul>

    <nav v-if="beforeId || data?.nextBeforeId" class="claim-pagination" aria-label="活动分页">
      <button class="refresh" v-if="beforeId" type="button" :disabled="sending !== null" @click="openPage()">返回最新</button>
      <button class="refresh" v-if="data?.nextBeforeId" type="button" :disabled="sending !== null" @click="openPage(data.nextBeforeId)">查看更多</button>
    </nav>
  </section>
</template>

<style scoped>
.claims-view { width: min(1080px, 100%); color: #202733; margin-inline: auto; }
.claims-heading { display: flex; justify-content: space-between; gap: 1rem; align-items: flex-start; margin-bottom: 1.5rem; }
.claims-heading h1 { margin: 0; font-size: clamp(1.8rem, 4.5vw, 3.1rem); letter-spacing: -.045em; }
.claims-heading p { margin: .65rem 0 0; color: #525d6d; line-height: 1.65; }
.activity-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 315px), 1fr)); gap: 1rem; margin: 0; padding: 0; list-style: none; }
.ticket { border: 1px solid #e7e1d9; border-radius: 24px; overflow: hidden; background: #fffcf7; box-shadow: 0 9px 28px rgb(48 35 16 / 8%); }
.ticket article { display: flex; flex-direction: column; height: 100%; padding: clamp(16px, 3vw, 28px); }
.ticket-copy { flex: 1; }
.ticket h2 { margin: 0; font-size: 1.32rem; line-height: 1.3; overflow-wrap: anywhere; }
.ticket p { line-height: 1.55; white-space: pre-wrap; overflow-wrap: anywhere; }
.period, .inventory-summary, .receipt { font-size: .82rem; color: #514c45; }
.inventory { border-top: 1px dashed #d8cec2; padding-top: 1rem; margin-block: .5rem 1rem; }
.inventory-summary { display: flex; justify-content: space-between; gap: 8px; font-variant-numeric: tabular-nums; }
.inventory-summary strong { color: #23385c; }
progress { width: 100%; height: 10px; margin: .4rem 0; appearance: none; border: 0; border-radius: 9px; background: #e9e2d9; accent-color: #275b99; }
progress::-webkit-progress-bar { background: #e9e2d9; border-radius: 9px; }
progress::-webkit-progress-value { border-radius: 9px; background: #275b99; }
.claim-button, .refresh { min-height: 42px; border-radius: 22px; padding: 8px 16px; border: 1px solid transparent; font: inherit; cursor: pointer; }
.claim-button { background: #225f9e; color: #fff; font-weight: 650; }
.claim-button:hover:not(:disabled) { background: #174a84; }
.claim-button:disabled { background: #ede8e0; color: #494641; cursor: default; }
.refresh { background: #f4f7fa; border-color: #d4dde9; color: #27466c; }
.claims-view :is(button, a):focus-visible { outline: 2px solid #235d98; outline-offset: 3px; }
.claim-error { color: #9d2e39; }
.claim-pagination { display: flex; gap: 10px; justify-content: flex-end; margin-top: 1.25rem; }
.receipt { margin-bottom: 0; }
.receipt span { font-variant-numeric: tabular-nums; }
@media (prefers-reduced-motion: no-preference) { .claim-button:active:not(:disabled) { transform: scale(.98); } }
</style>
