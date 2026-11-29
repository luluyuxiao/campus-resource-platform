import type { FileCheckQuery, FileCheckResult, FileUploadResult, UploadProgressCallback, UploadSession, UploadSessionConfig, UploadSessionStart } from '../types/file'
import { request } from '../utils/request'

/** 用前端分片计算的 MD5 和文件大小预检是否可秒传。 */
export function checkFileDuplicate(params: FileCheckQuery, signal?: AbortSignal): Promise<FileCheckResult> {
  return request.get<FileCheckResult>('/files/check', { params, signal })
}

/** 上传物理文件；资料元数据仍由后续的创建资料接口单独提交。 */
export function uploadFile(file: File, onProgress?: UploadProgressCallback, signal?: AbortSignal): Promise<FileUploadResult> {
  const formData = new FormData()
  formData.append('file', file)

  return request.post<FileUploadResult, FormData>('/files', formData, {
    signal,
    onUploadProgress: (event) => {
      if (event.total) {
        onProgress?.(Math.round((event.loaded / event.total) * 100))
      }
    },
  })
}

const sessionsPath = '/files/upload-sessions'

export function getUploadSessionConfig(signal: AbortSignal): Promise<UploadSessionConfig> {
  return request.get(`${sessionsPath}/config`, { signal })
}

export function startUploadSession(data: UploadSessionStart, signal: AbortSignal): Promise<UploadSession> {
  return request.post(`${sessionsPath}`, data, { signal })
}

export function getUploadSession(id: string, signal: AbortSignal): Promise<UploadSession> {
  return request.get(`${sessionsPath}/${id}`, { signal })
}

export function uploadSessionPart(id: string, index: number, part: Blob, hash: string,
                                  signal: AbortSignal, onBytes: (bytes: number) => void): Promise<void> {
  return request.put(`${sessionsPath}/${id}/parts/${index}`, part, {
    signal,
    headers: { 'Content-Type': 'application/octet-stream', 'X-Part-SHA256': hash },
    onUploadProgress: (event) => onBytes(event.loaded),
  })
}

export function completeUploadSession(id: string, signal: AbortSignal): Promise<FileUploadResult> {
  return request.post(`${sessionsPath}/${id}/complete`, undefined, { signal, timeout: 60_000 })
}

export function cancelUploadSession(id: string, signal?: AbortSignal): Promise<void> {
  return request.delete(`${sessionsPath}/${id}`, { signal })
}
