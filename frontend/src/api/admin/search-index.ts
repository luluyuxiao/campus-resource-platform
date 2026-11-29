import { request } from '../../utils/request'

export interface SearchIndexJob {
  resourceId: number
  revision: number
  currentRevision: number | null
  indexedRevision: number | null
  attempts: number
  state: 'READY' | 'WAITING' | 'BACKOFF' | 'INDEXED' | 'STALE'
  retryToken: string | null
  attemptedAt: string | null
  nextAttemptAt: string | null
  failureCode: string | null
  failedAt: string | null
  lastRetriedBy: number | null
  lastRetriedAt: string | null
}

export interface SearchIndexOverview {
  enabled: boolean
  backlog: { pending: number; ready: number; withFailures: number } | null
  elasticsearchProbe: { probeAt: string; probeFailureCode: string | null } | null
  jobs: SearchIndexJob[]
}

const path = '/admin/search-index/jobs'

export function getSearchIndexOverview(resourceId: number | undefined, signal: AbortSignal): Promise<SearchIndexOverview> {
  return request.get(path, { params: { resourceId }, signal })
}

export function retrySearchIndexJob(resourceId: number, revision: number, retryToken: string, signal: AbortSignal): Promise<void> {
  return request.post(`${path}/${resourceId}/retry`, { revision, retryToken }, { signal })
}
