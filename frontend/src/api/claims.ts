import { request } from '../utils/request'

export interface ClaimTicket {
  requestId: string
  status: 'PENDING' | 'CLAIMED'
  requestedAt: number
}

export interface ClaimActivity {
  id: number
  title: string
  description: string
  total: number
  reserved: number
  claimed: number
  startsAt: number
  endsAt: number
  ticket: ClaimTicket | null
}

export interface ClaimPage { records: ClaimActivity[]; nextBeforeId: number | null; serverTime: number }
export interface ClaimJob { requestId: string; attempts: number; nextAttemptAt: string; lastFailure: string | null }
export type PublishClaimActivity = Pick<ClaimActivity, 'title' | 'description' | 'total' | 'startsAt' | 'endsAt'>

const publicPath = '/claims/activities'
const adminPath = '/admin/claims/activities'

export const claims = {
  list: (beforeId: number | undefined, signal: AbortSignal) =>
    request.get<ClaimPage>(publicPath, { params: { beforeId }, signal }),
  submit: (id: number, signal: AbortSignal) =>
    request.post<ClaimTicket>(`${publicPath}/${id}/claims`, undefined, { signal }),
  adminList: (beforeId: number | undefined, signal: AbortSignal) =>
    request.get<ClaimPage>(adminPath, { params: { beforeId }, signal }),
  publish: (data: PublishClaimActivity, signal: AbortSignal) =>
    request.post<ClaimActivity, PublishClaimActivity>(adminPath, data, { signal }),
  jobs: (id: number, signal: AbortSignal) => request.get<ClaimJob[]>(`${adminPath}/${id}/jobs`, { signal }),
  retry: (id: number, signal: AbortSignal) => request.post<number>(`${adminPath}/${id}/retry`, undefined, { signal }),
}
