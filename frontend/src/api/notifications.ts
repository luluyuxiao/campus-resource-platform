import { request } from '../utils/request'

export interface AuditNotification {
  id: number
  resourceId: number
  resourceRevision: number
  resourceTitle: string
  actionType: 1 | 2 | 3
  auditReason: string | null
  createdAt: string
  readAt: string | null
}

export interface NotificationInbox {
  enabled: boolean
  messages: AuditNotification[]
}

export interface NotificationDeliveryFailure {
  id: number
  attempts: number
  lastError: string
  createdAt: string
}

export const notificationPageSize = 20
const inboxPath = '/users/me/notifications'
const deadLetterPath = '/admin/notifications/dead-letters'

export function getNotifications(beforeId: number | undefined, signal: AbortSignal): Promise<NotificationInbox> {
  return request.get(inboxPath, { params: { beforeId, limit: notificationPageSize }, signal })
}

export function markNotificationRead(id: number, signal: AbortSignal): Promise<void> {
  return request.put(`${inboxPath}/${id}/read`, undefined, { signal })
}

export function getNotificationFailures(beforeId: number | undefined, signal: AbortSignal): Promise<NotificationDeliveryFailure[]> {
  return request.get(deadLetterPath, { params: { beforeId, limit: notificationPageSize }, signal })
}

export function replayNotification(id: number, signal: AbortSignal): Promise<void> {
  return request.post(`${deadLetterPath}/${id}/replay`, undefined, { signal })
}
