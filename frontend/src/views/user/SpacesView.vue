<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { spaces, type SpaceMember, type SpaceRole, type SpacesOverview, type TeamDetail } from '../../api/spaces'
import { session } from '../../state/session'
import type { PageResult } from '../../types/api'
import type { MyResourceItem } from '../../types/resource'
import { useSessionRequestScope } from '../../utils/session-request-scope'

const props = defineProps<{ teamId?: number }>()
const router = useRouter()
const overview = ref<SpacesOverview>({ teams: [], invitations: [] })
const activeTeam = ref<TeamDetail | null>(null)
const documents = ref<PageResult<MyResourceItem> | null>(null)
const draftKeyword = ref('')
const keyword = ref('')
const pageNo = ref(1)
const newName = ref('')
const invitee = ref('')
const teamsError = ref('')
const contentError = ref('')
const actionError = ref('')
const notice = ref('')
const loading = ref(false)
const busy = ref(false)
let latest = 0
let latestOverview = 0
const actor = computed(() => session.currentUser.value?.userId)
const roleNames: Record<SpaceRole, string> = { OWNER: '所有者', ADMIN: '管理员', MEMBER: '成员' }
const canInvite = computed(() => activeTeam.value?.role === 'OWNER' || activeTeam.value?.role === 'ADMIN')
const errorText = (error: unknown) => error instanceof Error ? error.message : '操作未完成，请重试'

function clear() {
  ++latest
  ++latestOverview
  overview.value = { teams: [], invitations: [] }
  activeTeam.value = null
  documents.value = null
  draftKeyword.value = keyword.value = ''
  newName.value = invitee.value = ''
  teamsError.value = contentError.value = actionError.value = notice.value = ''
  pageNo.value = 1
  busy.value = loading.value = false
}
const begin = useSessionRequestScope(clear, () => { void reload() })

async function loadOverview() {
  const scope = begin()
  if (!scope) return
  const id = ++latestOverview
  const isCurrent = () => id === latestOverview && scope.isCurrent()
  teamsError.value = ''
  try {
    const result = await spaces.overview(scope.signal)
    if (isCurrent()) overview.value = result
  } catch (error) {
    if (isCurrent()) teamsError.value = errorText(error)
  }
}

async function loadContent() {
  const scope = begin()
  if (!scope) return
  const id = ++latest
  const isCurrent = () => id === latest && scope.isCurrent()
  loading.value = true
  contentError.value = ''
  documents.value = null
  activeTeam.value = null
  try {
    const [result, detail] = await Promise.all([
      spaces.resources({ teamId: props.teamId, keyword: keyword.value || undefined, pageNo: pageNo.value }, scope.signal),
      props.teamId === undefined ? null : spaces.team(props.teamId, scope.signal),
    ])
    if (isCurrent()) {
      activeTeam.value = detail
      documents.value = result
    }
  } catch (error) {
    if (isCurrent()) contentError.value = errorText(error)
  } finally {
    if (isCurrent()) loading.value = false
  }
}

async function reload() {
  await Promise.all([loadOverview(), loadContent()])
}

function search() {
  keyword.value = draftKeyword.value.trim()
  pageNo.value = 1
  void loadContent()
}

function page(number: number) {
  pageNo.value = number
  void loadContent()
}

async function act<T>(operation: (signal: AbortSignal) => Promise<T>, message: string,
                      after?: (value: T) => void | Promise<void>) {
  const scope = begin()
  if (!scope || busy.value) return
  busy.value = true
  actionError.value = notice.value = ''
  try {
    const result = await operation(scope.signal)
    if (!scope.isCurrent()) return
    notice.value = message
    if (after) await after(result)
    if (scope.isCurrent()) await reload()
  } catch (error) {
    if (!scope.isCurrent()) return
    actionError.value = errorText(error)
    await reload()
  } finally {
    if (scope.isCurrent()) busy.value = false
  }
}

function createTeam() {
  const name = newName.value.trim()
  if (name) void act(signal => spaces.create(name, signal), '团队已创建', async team => {
    newName.value = ''
    await router.push({ name: 'team-space', params: { teamId: team.id } })
  })
}

function invite() {
  const teamId = props.teamId
  const username = invitee.value.trim()
  if (teamId !== undefined && username) {
    void act(signal => spaces.invite(teamId, username, signal), '邀请已发送', () => { invitee.value = '' })
  }
}

async function confirm(message: string) {
  try {
    await ElMessageBox.confirm(message, '确认操作', { type: 'warning', confirmButtonText: '确认', cancelButtonText: '取消' })
    return true
  } catch {
    return false
  }
}

function accept(teamId: number) {
  void act(signal => spaces.join(teamId, signal), '已加入团队', async () => {
    await router.push({ name: 'team-space', params: { teamId } })
  })
}

function decline(teamId: number) {
  void act(signal => spaces.leave(teamId, signal), '已拒绝邀请')
}

async function leave() {
  const teamId = props.teamId
  const scope = begin()
  if (teamId === undefined || !scope || !await confirm('退出后将失去团队资料访问权限。') || !scope.isCurrent()) return
  void act(signal => spaces.leave(teamId, signal), '已退出团队', async () => {
    activeTeam.value = null
    documents.value = null
    await router.replace({ name: 'personal-space' })
  })
}

function canRemove(item: SpaceMember) {
  const current = activeTeam.value?.role
  return item.userId !== actor.value && item.role !== 'OWNER'
    && (current === 'OWNER' || (current === 'ADMIN' && item.role === 'MEMBER'))
}

async function remove(item: SpaceMember) {
  const teamId = props.teamId
  const scope = begin()
  const question = item.accepted ? '确定移除此成员？' : '确定撤回此邀请？'
  if (teamId === undefined || !scope || !await confirm(question) || !scope.isCurrent()) return
  void act(signal => spaces.remove(teamId, item.userId, signal), item.accepted ? '成员已移除' : '邀请已撤回')
}

async function setRole(item: SpaceMember, role: SpaceRole) {
  const teamId = props.teamId
  const scope = begin()
  if (teamId === undefined || !scope) return
  if (role === 'OWNER' && !await confirm('确定转让团队所有权？转让后你的角色为管理员。')) return
  if (scope.isCurrent()) void act(signal => spaces.role(teamId, item.userId, role, signal), '角色已更新')
}

function restorePage(event: PageTransitionEvent) {
  if (event.persisted) revalidate()
}
function revalidate() {
  if (document.visibilityState === 'visible' && !busy.value) void reload()
}

onMounted(() => {
  void reload()
  window.addEventListener('focus', revalidate)
  window.addEventListener('pageshow', restorePage)
})
onBeforeUnmount(() => {
  window.removeEventListener('focus', revalidate)
  window.removeEventListener('pageshow', restorePage)
})
</script>

<template>
  <section class="space-layout">
    <aside class="space-sidebar" aria-label="我的空间">
      <h1>我的空间</h1>
      <RouterLink class="space-link" :to="{ name: 'personal-space' }">个人私有空间</RouterLink>
      <h2>我的团队</h2>
      <RouterLink v-for="team in overview.teams" :key="team.id" class="space-link"
        :to="{ name: 'team-space', params: { teamId: team.id } }">
        <span>{{ team.name }}</span><small>{{ roleNames[team.role] }}</small>
      </RouterLink>
      <p v-if="!overview.teams.length && !teamsError" class="space-muted">加入或创建团队以共享资料。</p>
      <form class="space-form" @submit.prevent="createTeam">
        <input v-model="newName" aria-label="团队名称" maxlength="100" placeholder="团队名称" required>
        <button class="space-button" :disabled="busy">创建团队</button>
      </form>
      <section v-if="overview.invitations.length" class="space-invitations" aria-label="待处理邀请">
        <h2>待处理邀请</h2>
        <div v-for="item in overview.invitations" :key="item.id" class="space-invitation">
          <strong>{{ item.name }}</strong>
          <button class="space-button" type="button" :disabled="busy" @click="accept(item.id)">接受邀请</button>
          <button class="space-button" type="button" :disabled="busy" @click="decline(item.id)">拒绝</button>
        </div>
      </section>
      <p v-if="teamsError" role="alert" class="space-error">{{ teamsError }}</p>
    </aside>

    <div class="space-content">
      <section class="space-panel" :aria-busy="loading">
        <header class="space-header">
          <div>
            <h2>{{ teamId === undefined ? '个人私有空间' : activeTeam?.name ?? '团队空间' }}</h2>
            <p v-if="teamId === undefined" class="space-muted">只有你可以查看这些资料。</p>
            <p v-else-if="activeTeam" class="space-muted">{{ roleNames[activeTeam.role] }} · 团队成员可查看</p>
          </div>
          <RouterLink v-if="teamId === undefined || activeTeam" class="space-button space-button--primary"
            :to="{ name: 'upload', query: teamId === undefined ? { visibility: 'PRIVATE' } : { visibility: 'TEAM', teamId } }">
            上传到此空间
          </RouterLink>
        </header>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="actionError" role="alert" class="space-error">{{ actionError }}</p>
        <p v-if="contentError" role="alert" class="space-error">{{ contentError }}</p>
        <template v-else>
          <form class="space-form space-search" @submit.prevent="search">
            <input v-model="draftKeyword" aria-label="搜索空间资料" maxlength="100" placeholder="搜索空间内的资料">
            <button class="space-button">搜索</button>
          </form>
          <p v-if="loading" role="status" class="space-muted">正在加载资料…</p>
          <p v-else-if="documents && !documents.records.length" class="space-muted">{{ keyword ? '未找到匹配的资料' : '空间暂无资料' }}</p>
          <ul v-else-if="documents" class="space-documents">
            <li v-for="item in documents.records" :key="item.resourceId">
              <RouterLink :to="{ name: 'space-resource-detail', params: { resourceId: item.resourceId } }">
                <strong>{{ item.title }}</strong><span>{{ item.courseName }}</span>
              </RouterLink>
            </li>
          </ul>
          <div v-if="documents && documents.pages > 1" class="space-pagination" aria-label="空间资料分页">
            <button class="space-button" :disabled="pageNo <= 1" @click="page(pageNo - 1)">上一页</button>
            <span>{{ pageNo }} / {{ documents.pages }}</span>
            <button class="space-button" :disabled="pageNo >= documents.pages" @click="page(pageNo + 1)">下一页</button>
          </div>
        </template>
      </section>

      <section v-if="activeTeam" class="space-panel" aria-label="团队成员">
        <header class="space-header">
          <h2>团队成员</h2>
          <button v-if="activeTeam.role !== 'OWNER'" class="space-button" type="button" :disabled="busy" @click="leave">退出团队</button>
        </header>
        <form v-if="canInvite" class="space-form" @submit.prevent="invite">
          <input v-model="invitee" aria-label="受邀者用户名" maxlength="50" placeholder="受邀者用户名" required>
          <button class="space-button" :disabled="busy">邀请成员</button>
        </form>
        <ul class="space-members">
          <li v-for="item in activeTeam.members" :key="item.userId">
            <div><strong>{{ item.username }}</strong><small>{{ item.accepted ? roleNames[item.role] : '待接受' }}</small></div>
            <div class="space-member-actions">
              <template v-if="item.accepted && activeTeam.role === 'OWNER' && item.userId !== actor">
                <button class="space-button" type="button" :disabled="busy"
                  @click="setRole(item, item.role === 'ADMIN' ? 'MEMBER' : 'ADMIN')">
                  {{ item.role === 'ADMIN' ? '设为成员' : '设为管理员' }}
                </button>
                <button class="space-button" type="button" :disabled="busy" @click="setRole(item, 'OWNER')">转让所有权</button>
              </template>
              <button v-if="canRemove(item)" class="space-button" type="button" :disabled="busy" @click="remove(item)">
                {{ item.accepted ? '移除' : '撤回邀请' }}
              </button>
            </div>
          </li>
        </ul>
      </section>
    </div>
  </section>
</template>

<style scoped>
.space-layout { display: grid; grid-template-columns: minmax(210px, 270px) minmax(0, 1fr); gap: 20px; width: min(1120px, 100%); color: #202733; }
.space-sidebar, .space-panel { min-width: 0; padding: clamp(16px, 3vw, 28px); border: 1px solid #e0e8f1; border-radius: 24px; background: #fcfdff; box-shadow: 0 12px 34px rgb(27 57 96 / 7%); }
.space-sidebar { align-self: start; }
.space-content { display: grid; align-content: start; gap: 16px; min-width: 0; }
.space-sidebar h1 { margin: 0 0 16px; font-size: 1.35rem; }
.space-sidebar h2 { margin: 22px 0 8px; font-size: 0.9rem; color: #42546b; }
.space-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 14px; flex-wrap: wrap; margin-bottom: 14px; }
.space-header h2 { margin: 0; overflow-wrap: anywhere; font-size: clamp(1.2rem, 3vw, 1.85rem); }
.space-muted { color: #516078; margin: 8px 0 12px; font-size: 0.9rem; }
.space-link { display: flex; justify-content: space-between; gap: 8px; padding: 10px 12px; margin-block: 3px; border-radius: 12px; color: #21588e; text-decoration: none; overflow-wrap: anywhere; }
.space-link:hover, .space-link.router-link-exact-active { background: #eaf2fd; color: #1b4d87; }
.space-link small { flex: none; }
.space-form, .space-invitation, .space-member-actions, .space-pagination { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.space-form input { flex: 1 1 120px; width: 100%; min-width: 0; border: 1px solid #cdd9e9; border-radius: 11px; background: #fff; color: inherit; min-height: 39px; padding: 8px 11px; font: inherit; }
.space-search { max-width: 540px; }
.space-button { display: inline-flex; align-items: center; min-height: 39px; border: 1px solid #d3e0ef; border-radius: 20px; padding: 7px 13px; background: #f1f6fc; color: #204a79; text-decoration: none; font: inherit; font-size: 0.875rem; cursor: pointer; }
.space-button:hover:not(:disabled) { background: #e4eefc; }
.space-button:disabled { opacity: 0.5; cursor: default; }
.space-button--primary { color: white; background: #2262ac; border-color: #2262ac; }
.space-button--primary:hover:not(:disabled) { background: #19528f; }
.space-layout :is(button, a, input):focus-visible { outline: 2px solid #1b65ad; outline-offset: 3px; }
.space-documents, .space-members { list-style: none; padding: 0; margin-block: 12px 0; }
.space-members li, .space-documents li { padding-block: 12px; border-top: 1px solid #e5ecf5; }
.space-members li, .space-documents a { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; overflow-wrap: anywhere; }
.space-documents a { color: #21588e; text-decoration: none; }
.space-documents a:hover strong { text-decoration: underline; }
.space-members small, .space-documents span { color: #516078; font-size: 0.85rem; }
.space-members small { margin-inline-start: 8px; }
.space-invitation { margin-bottom: 8px; }
.space-invitation strong { flex: 1 0 100%; overflow-wrap: anywhere; }
.space-pagination { justify-content: flex-end; margin-top: 12px; }
.space-error { color: #9a2a34; }
@media (max-width: 760px) { .space-layout { grid-template-columns: 1fr; gap: 12px; } }
@media (prefers-reduced-motion: no-preference) { .space-button:active:not(:disabled) { transform: scale(.98); } }
</style>
