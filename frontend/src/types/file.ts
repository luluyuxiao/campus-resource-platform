export interface FileCheckQuery {
  fileMd5: string
  fileSize: number
}

/** 未命中秒传时 fileId 可能为 null 或字段缺省，按文档同时兼容。 */
export interface FileCheckResult {
  secondUpload: boolean
  fileId?: number | null
}

export interface FileUploadResult {
  fileId: number
  fileMd5: string
  originalName: string
  fileSize: number
  fileExt: string
  secondUpload: boolean
}

export type UploadProgressCallback = (percent: number) => void

export interface UploadSessionConfig {
  enabled: boolean
  partSize: number
  maxFileSize: number
}

export interface UploadSessionStart {
  fileName: string
  fileSize: number
  fileMd5: string
  partSha256: string[]
}

export const UploadState = { Open: 0, Completing: 1, Completed: 2, Cancelled: 3, Expired: 4 } as const

export interface UploadSession {
  sessionId: string
  state: typeof UploadState[keyof typeof UploadState]
  partSize: number
  partCount: number
  uploadedParts: number[]
  fileId: number | null
  expiresAt: string
}
