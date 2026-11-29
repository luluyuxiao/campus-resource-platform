export type ResourceVisibility = 'PUBLIC' | 'PRIVATE' | 'TEAM'

/** 公开资料详情接口已明确返回的字段；不包含文件存储路径和下载地址。 */
export interface ResourceDetail {
  resourceId: number
  revision: number
  title: string
  description: string | null
  categoryId: number
  categoryName: string
  courseName: string
  resourceType: number
  tags: string[]
  status: number
  downloadCount: number
  favoriteCount: number
  hotScore: number
  createdAt: string
  // 文档对该字段是否实时依据 Token 填充存在歧义，首版只按可空字段呈现。
  favorited: boolean | null
}

export interface ResourcePreviewTarget {
  resourceId: number
  revision: number
  title: string
  scope: 'public' | 'owner' | 'review'
}

export interface StructuredResourcePreview {
  format: string
  sections: { title: string; text: string }[]
  entries: { name: string; size: number | null; directory: boolean }[]
  truncated: boolean
  message: string | null
}

/** 已完成文件上传后，用 fileId 创建待审核资料的请求体。 */
export interface CreateResourceRequest {
  fileId: number
  fileName?: string
  title: string
  description?: string
  categoryId: number
  courseName: string
  resourceType: number
  tags?: string[]
  visibility?: ResourceVisibility
  teamId?: number
}

/** 创建资料成功后由后端返回的待审核结果。 */
export interface CreateResourceResult {
  resourceId: number
  fileId: number
  status: number
  statusName: string
  message: string
}

/** “我的上传”接口支持的筛选与分页参数。 */
export interface MyResourceQuery {
  status?: number
  pageNo?: number
  pageSize?: number
}

/** “我的上传”分页 records 中由接口文档明确的字段。 */
export interface MyResourceItem {
  resourceId: number
  revision: number
  title: string
  courseName: string
  status: number
  rejectReason: string | null
  offlineReason: string | null
  visibility?: ResourceVisibility
  teamId?: number | null
  createdAt: string
}

export interface UpdateResourceRequest extends CreateResourceRequest {
  revision: number
}

export interface MyResourceEdit extends Omit<UpdateResourceRequest, 'description' | 'tags'> {
  resourceId: number
  status: number
  description: string | null
  tags: string[]
}
