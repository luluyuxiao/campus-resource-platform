import type { CreateResourceRequest, CreateResourceResult, MyResourceEdit, ResourceDetail, ResourcePreviewTarget, UpdateResourceRequest } from '../types/resource'
import { authenticatedRequest, request } from '../utils/request'
import { getDownloadFileName } from '../utils/file-download'

const previewPaths = { public: '/resources', owner: '/users/me/resources', review: '/admin/resources' }

/** 获取公开资料详情；后端仅允许读取 APPROVED 资料。 */
export function getResourceDetail(resourceId: number): Promise<ResourceDetail> {
  return request.get<ResourceDetail>(`/resources/${resourceId}`)
}

/** 将已上传文件转为待审核资料；请求层会自动携带当前会话 Token。 */
export function createResource(data: CreateResourceRequest): Promise<CreateResourceResult> {
  return request.post<CreateResourceResult, CreateResourceRequest>('/resources', data)
}

export function getMyResourceForEdit(resourceId: number): Promise<MyResourceEdit> {
  return request.get(`/users/me/resources/${resourceId}`)
}

export function updateMyResource(resourceId: number, data: UpdateResourceRequest): Promise<MyResourceEdit> {
  return request.put(`/users/me/resources/${resourceId}`, data)
}

export function deleteMyResource(resourceId: number, revision: number): Promise<void> {
  return request.delete(`/users/me/resources/${resourceId}`, { params: { revision } })
}

export async function getResourcePreview(target: ResourcePreviewTarget, signal: AbortSignal) {
  const response = await authenticatedRequest<Blob>({
    method: 'GET',
    url: `${previewPaths[target.scope]}/${target.resourceId}/preview`,
    params: { revision: target.revision },
    responseType: 'blob',
    signal,
  })
  const headers = Object.fromEntries(Object.entries(response.headers).map(([name, value]) => [name.toLowerCase(), value]))
  const type = headers['content-type']
  const format = headers['x-preview-format']
  return {
    blob: response.data,
    contentType: typeof type === 'string' ? type.split(';', 1)[0]?.trim().toLowerCase() : undefined,
    format: typeof format === 'string' ? format : undefined,
    truncated: headers['x-preview-truncated'] === 'true',
  }
}

export async function getRestrictedOriginal(target: ResourcePreviewTarget, signal: AbortSignal) {
  const action = target.scope === 'review' ? 'review-file' : 'original-file'
  const { data, headers } = await authenticatedRequest<Blob>({
    method: 'GET',
    url: `${previewPaths[target.scope]}/${target.resourceId}/${action}`,
    params: { revision: target.revision },
    responseType: 'blob',
    signal,
  })
  const disposition = headers['content-disposition']
  return { blob: data, fileName: getDownloadFileName(typeof disposition === 'string' ? disposition : undefined) }
}
