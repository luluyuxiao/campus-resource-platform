import type { PageResult } from '../types/api'
import type { MyResourceItem, ResourceDetail } from '../types/resource'
import { request } from '../utils/request'

export type SpaceRole = 'OWNER' | 'ADMIN' | 'MEMBER'
export interface TeamSummary { id: number; name: string; role: SpaceRole; accepted: boolean }
export interface SpaceMember { userId: number; username: string; role: SpaceRole; accepted: boolean }
export interface SpacesOverview { teams: TeamSummary[]; invitations: TeamSummary[] }
export interface TeamDetail { id: number; name: string; role: SpaceRole; members: SpaceMember[] }

const team = (id: number) => `/spaces/teams/${id}`
export const spaces = {
  overview: (signal?: AbortSignal) => request.get<SpacesOverview>('/spaces', { signal }),
  create: (name: string, signal: AbortSignal) => request.post<TeamSummary>('/spaces/teams', { name }, { signal }),
  team: (id: number, signal: AbortSignal) => request.get<TeamDetail>(team(id), { signal }),
  invite: (id: number, username: string, signal: AbortSignal) => request.post<void>(`${team(id)}/invitations`, { username }, { signal }),
  join: (id: number, signal: AbortSignal) => request.post<void>(`${team(id)}/join`, undefined, { signal }),
  leave: (id: number, signal: AbortSignal) => request.delete<void>(`${team(id)}/membership`, { signal }),
  role: (id: number, member: number, role: SpaceRole, signal: AbortSignal) =>
    request.put<void>(`${team(id)}/members/${member}/role`, { role }, { signal }),
  remove: (id: number, member: number, signal: AbortSignal) =>
    request.delete<void>(`${team(id)}/members/${member}`, { signal }),
  resources: (params: { teamId?: number; keyword?: string; pageNo: number }, signal: AbortSignal) =>
    request.get<PageResult<MyResourceItem>>('/spaces/resources', { params, signal }),
  resource: (id: number, signal: AbortSignal) => request.get<ResourceDetail>(`/spaces/resources/${id}`, { signal }),
}
