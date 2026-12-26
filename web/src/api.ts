const API_BASE = '/api'

export interface AgentRunDerivedAttachment {
  fileName: string
  contentType: string
  modality: string
  objectKey: string
  source: string
  index: number
  timestampSeconds: number
}

export interface AgentRunAttachment {
  fileName: string
  contentType: string
  modality: string
  objectKey: string
  fileSize: number
  charCount: number
  truncated: boolean
  status: string
  errorMessage: string
  derivedAttachments: AgentRunDerivedAttachment[]
}

export interface AgentAttachmentSegmentResponse {
  id: number
  attachmentId: number
  runId: number
  conversationId: string
  segmentType: string
  title: string | null
  content: string
  charCount: number
  sortOrder: number
  pageNumber: number | null
  timestampStartSeconds: number | null
  timestampEndSeconds: number | null
  confidence: number | null
  metadataJson: string | null
  createdAt: string
  imported: boolean
  importedDocumentId: number | null
  importedDocumentVersionId: number | null
  importMode: string | null
  importedAt: string | null
}

export interface AgentRunAttachmentDetailResponse {
  id: number
  runId: number
  conversationId: string
  parentAttachmentId: number | null
  sourceType: string
  source: string | null
  fileName: string
  contentType: string
  modality: string
  objectKey: string
  fileSize: number
  status: string
  errorMessage: string | null
  sourceIndex: number | null
  timestampSeconds: number | null
  pageNumber: number | null
  metadataJson: string | null
  createdAt: string
  segments: AgentAttachmentSegmentResponse[]
}

export interface ImportAttachmentSegmentRequest {
  title?: string
  category?: string
  segmentIds?: number[]
  targetDocumentId?: number | null
}

export interface ImportAttachmentSegmentResponse {
  documentId: number
  versionId?: number | null
  title: string
  category: string
  importMode: string
}

export interface AgentChatResponse {
  conversationId: string
  answer: string
  steps: string[]
  citations: string[]
  attachments: AgentRunAttachment[]
  ticketSuggested: boolean
}

export interface AgentRunSubmitResponse {
  runId: number
  conversationId: string
  status: string
  sseToken: string
}

export interface AgentRunStatusResponse {
  runId: number
  conversationId: string
  status: string
  answer: string | null
  steps: string[]
  citations: string[]
  attachments: AgentRunAttachment[]
  ticketSuggested: boolean
  errorMessage: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
  updatedAt: string | null
}

export interface AgentRunAnswerDeltaEvent {
  runId: number
  conversationId: string
  delta: string
}

export interface AgentHumanInterruptEvent {
  runId?: number
  conversationId?: string
  conversation_id?: string
  approvalId: string
  interruptId?: string
  interrupt_id?: string
  actionType?: string
  action_type?: string
  toolCallId?: string
  tool_call_id?: string
  message?: string
  payload?: Record<string, unknown>
  ticketSnapshot?: {
    approvalId: string
    id: number
    title: string
    status: string
    assignee: string | null
    version: number
  }
  allowedDecisions?: string[]
  allowed_decisions?: string[]
}

export interface AgentRunHistoryItem {
  runId: number
  conversationId: string
  userMessage: string
  status: string
  answer: string | null
  steps: string[]
  citations: string[]
  attachments: AgentRunAttachment[]
  ticketSuggested: boolean
  errorMessage: string | null
  createdAt: string
  startedAt: string | null
  finishedAt: string | null
  updatedAt: string | null
}

export interface AgentConversation {
  conversationId: string
  title?: string | null
  status: string
  createdAt: string
  updatedAt: string
  lastActiveAt: string
}

export interface Ticket {
  id: number
  version: number
  title: string
  description: string
  priority: string
  status: string
  assignee?: string | null
  assigneeDisplayName?: string | null
  handlingDeptId: number | null
  handlingDeptName: string | null
  canChangeStatus: boolean
  canAssign: boolean
}

/** 后端已按当前工单过滤的可选处理人。 */
export interface TicketAssignee {
  id: number
  username: string
  displayName: string
  departmentName: string | null
}

/** 工单实际发生的业务变化，不包含被拦截的尝试。 */
export interface TicketEvent {
  id: number
  eventType: 'CREATED' | 'ASSIGNED' | 'REASSIGNED' | 'STATUS_CHANGED'
  actor: string
  actorDisplayName?: string | null
  source: 'WEB' | 'AGENT'
  fromValue: string | null
  toValue: string
  createdAt: string
}

/** 个人站内信中的一次有效指派或转派，已读时间为空表示未读。 */
export interface TicketNotification {
  eventId: number
  ticketId: number
  title: string
  eventType: 'ASSIGNED' | 'REASSIGNED'
  createdAt: string
  readAt: string | null
}

/** 当前账号创建工单时可选的有效负责部门。 */
export interface TicketDepartment {
  id: number
  name: string
}

export interface KnowledgeDocument {
  id: number
  title: string
  category: string
  activeVersionId?: number | null
  contentType: string
  status: string
  objectKey?: string
  fileName?: string
  fileSize?: number
  createdAt?: string | null
  updatedAt?: string | null
  deletedAt?: string | null
}

export interface KnowledgeDocumentVersion {
  id: number
  documentId: number
  versionNo: number
  contentType: string
  status: string
  objectKey?: string | null
  fileName?: string | null
  fileSize?: number | null
  indexError?: string | null
  createdAt?: string | null
  indexedAt?: string | null
}


export interface KnowledgeChunk {
  id: number
  documentId: number
  documentVersionId?: number | null
  chunkIndex: number
  chunkType: string
  sectionTitle?: string | null
  headingPath?: string | null
  sourceBlockType?: string | null
  sourceMetadataJson?: string | null
  content: string
  charCount: number
  startOffset?: number | null
  endOffset?: number | null
  prevChunkIndex?: number | null
  nextChunkIndex?: number | null
  embeddingStatus?: string | null
  vectorId?: string | null
  indexedAt?: string | null
  createdAt?: string | null
}

export interface KnowledgeDocumentDetail {
  document: KnowledgeDocument
  versions: KnowledgeDocumentVersion[]
}

export interface KnowledgeVersionChunksResponse {
  documentId: number
  versionId: number
  chunks: KnowledgeChunk[]
}

export type KnowledgeVersionDiffType = 'ADDED' | 'REMOVED' | 'CHANGED' | 'UNCHANGED'

export interface KnowledgeVersionDiffItem {
  changeType: KnowledgeVersionDiffType
  key: string
  baseChunkIndex?: number | null
  targetChunkIndex?: number | null
  chunkType?: string | null
  sectionTitle?: string | null
  headingPath?: string | null
  baseCharCount?: number | null
  targetCharCount?: number | null
  basePreview?: string | null
  targetPreview?: string | null
}

export interface KnowledgeVersionDiffResponse {
  documentId: number
  baseVersionId: number
  targetVersionId: number
  baseChunkCount: number
  targetChunkCount: number
  addedCount: number
  removedCount: number
  changedCount: number
  unchangedCount: number
  items: KnowledgeVersionDiffItem[]
}
export interface AuditLog {
  id: number
  actor: string
  actorDisplayName?: string | null
  actorUserId?: number | null
  source?: string | null
  runId?: number | null
  decision?: string | null
  result?: string | null
  action: string
  resourceType: string
  resourceId?: string
  description?: string
  createdAt: string
}

export interface CurrentUser {
  sessionId: string
  userId: number
  username: string
  displayName: string
  roleCode: string
}

/** 后端按当前会话查出的实时授权，不写入本地存储。 */
export interface UserAccess {
  userId: number
  displayName: string
  departmentId: number | null
  roles: string[]
  permissions: string[]
}

let authHeaders: Record<string, string> = {}
// 仅在本次登录、当前页面内保留结果未知的提交；不把工单正文写入浏览器存储。
const ticketRequestKeys = new Map<string, string>()

export class ApiError extends Error {
  status: number

  /** 保存后端错误状态码，便于前端按 401、409 等状态做精细化处理。 */
  constructor(message: string, status: number) {
    super(message)
    this.name = 'ApiError'
    this.status = status
  }
}

export function setCurrentSession(sessionId: string) {
  if (authHeaders['X-Session-Id'] !== sessionId) ticketRequestKeys.clear()
  authHeaders = {
    'X-Session-Id': sessionId
  }
}

export function clearCurrentSession() {
  authHeaders = {}
  ticketRequestKeys.clear()
}

async function request<T>(path: string, options?: RequestInit): Promise<T> {
  const isFormData = options?.body instanceof FormData
  const headers: Record<string, string> = {
    ...(!isFormData ? { 'Content-Type': 'application/json' } : {}),
    ...authHeaders,
    ...(options?.headers as Record<string, string> | undefined)
  }

  const response = await fetch(`${API_BASE}${path}`, {
    ...options,
    headers
  })

  const payload = await response.json().catch(() => null)

  if (!response.ok) {
    // 后台轮询可能在切换账号后才返回，旧会话的 401 不能让新账号退出。
    if (response.status === 401 && headers['X-Session-Id'] === authHeaders['X-Session-Id']
        && typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('workpilot:unauthorized'))
    }
    throw new ApiError(payload?.message || `Request failed: ${response.status}`, response.status)
  }

  return payload.data as T
}

export function chatWithAgent(conversationId: string, message: string): Promise<AgentChatResponse> {
  return request('/agent/chat', {
    method: 'POST',
    body: JSON.stringify({
      conversationId,
      message
    })
  })
}

/** 按工单 id 返回可接手的账号和部门。 */
export function listTicketAssignees(id: number): Promise<TicketAssignee[]> {
  return request(`/tickets/${id}/assignees`)
}

/** 按页面版本 version 将工单 id 指派给 assigneeId，返回最新工单。 */
export function assignTicket(id: number, assigneeId: number, version: number): Promise<Ticket> {
  return writeTicket(`/tickets/${id}/assignee`, { assigneeId, version })
}

/** 按工单 id 查询当前可见的历史，返回时间倒序的变更列表。 */
export function listTicketEvents(id: number): Promise<TicketEvent[]> {
  return request(`/tickets/${id}/events`)
}

/** 查询当前账号的可见未读数，无入参，返回数量。 */
export function getUnreadCount(): Promise<number> {
  return request('/notifications/unread-count')
}

/** 以 before 为上一页末尾事件编号，返回本页通知和下一页游标，首页不传。 */
export function listNotifications(before?: number): Promise<{ items: TicketNotification[]; nextBefore: number | null }> {
  return request(before == null ? '/notifications' : `/notifications?before=${before}`)
}

/** 将 eventId 对应的个人通知标为已读，返回本次变更条数。 */
export function readNotification(eventId: number): Promise<number> {
  return request(`/notifications/${eventId}/read`, { method: 'PATCH' })
}

/** 标记本人全部可见通知为已读，无入参，返回本次变更条数。 */
export function readAllNotifications(): Promise<number> {
  return request('/notifications/read-all', { method: 'PATCH' })
}

export function submitAgentRun(conversationId: string, message: string): Promise<AgentRunSubmitResponse> {
  return request('/agent/runs', {
    method: 'POST',
    body: JSON.stringify({
      conversationId,
      message
    })
  })
}


export function submitAgentRunWithAttachments(
  conversationId: string,
  message: string,
  files: File[]
): Promise<AgentRunSubmitResponse> {
  const formData = new FormData()
  formData.append('conversationId', conversationId)
  formData.append('message', message)
  files.forEach((file) => formData.append('files', file))
  return request('/agent/runs/with-attachments', {
    method: 'POST',
    body: formData
  })
}
export function getAgentRunStatus(runId: number): Promise<AgentRunStatusResponse> {
  return request(`/agent/runs/${runId}`)
}

/** 查询指定 Agent run 的持久化附件详情，包含资源元数据和处理文本片段。 */
export function listAgentRunAttachmentDetails(runId: number): Promise<AgentRunAttachmentDetailResponse[]> {
  return request(`/agent/runs/${runId}/attachments`)
}

/** 将指定 Agent run 的某个附件整体导入知识库。 */
export function importAgentAttachmentToKnowledge(
  runId: number,
  attachmentId: number,
  body: ImportAttachmentSegmentRequest
): Promise<ImportAttachmentSegmentResponse> {
  return request(`/agent/runs/${runId}/attachments/${attachmentId}/import-to-knowledge`, {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/** 将指定 Agent run 的附件文本片段手动导入知识库。 */
export function importAgentAttachmentSegmentToKnowledge(
  runId: number,
  segmentId: number,
  body: ImportAttachmentSegmentRequest
): Promise<ImportAttachmentSegmentResponse> {
  return request(`/agent/runs/${runId}/attachments/segments/${segmentId}/import-to-knowledge`, {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/** 将指定 Agent run 的多个附件文本片段合并导入为一篇知识文档。 */
export function importAgentAttachmentSegmentsToKnowledge(
  runId: number,
  body: ImportAttachmentSegmentRequest
): Promise<ImportAttachmentSegmentResponse> {
  return request(`/agent/runs/${runId}/attachments/segments/import-to-knowledge`, {
    method: 'POST',
    body: JSON.stringify(body)
  })
}

/** 下载指定 Agent run 下已通过后端权限校验的附件内容。 */
export async function downloadAgentRunAttachment(runId: number, objectKey: string): Promise<Blob> {
  const response = await fetch(`${API_BASE}/agent/runs/${runId}/attachments/content?objectKey=${encodeURIComponent(objectKey)}`, {
    headers: authHeaders
  })

  if (!response.ok) {
    if (response.status === 401 && typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('workpilot:unauthorized'))
    }
    throw new ApiError(`附件下载失败：${response.status}`, response.status)
  }

  return response.blob()
}


/** 解析并预览指定 Agent run 下的文档附件文本。 */
export async function previewAgentRunAttachmentText(runId: number, objectKey: string): Promise<string> {
  const response = await fetch(`${API_BASE}/agent/runs/${runId}/attachments/preview-text?objectKey=${encodeURIComponent(objectKey)}`, {
    headers: authHeaders
  })

  if (!response.ok) {
    if (response.status === 401 && typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('workpilot:unauthorized'))
    }
    throw new ApiError(`附件预览失败：${response.status}`, response.status)
  }

  return response.text()
}
export function resumeAgentRun(
  runId: number,
  resume: { type: string; approvalId: string; payload?: Record<string, unknown>; reason?: string }
): Promise<AgentRunSubmitResponse> {
  return request(`/agent/runs/${runId}/resume`, {
    method: 'POST',
    body: JSON.stringify(resume)
  })
}

export function agentRunEventsUrl(runId: number, token: string) {
  return `${API_BASE}/agent/runs/${runId}/events?token=${encodeURIComponent(token)}`
}

export function createAgentConversation(): Promise<AgentConversation> {
  return request('/agent/conversations', {
    method: 'POST'
  })
}

export function listAgentConversations(): Promise<AgentConversation[]> {
  return request('/agent/conversations')
}

export function listAgentConversationRuns(conversationId: string, limit = 50): Promise<AgentRunHistoryItem[]> {
  return request(`/agent/conversations/${encodeURIComponent(conversationId)}/runs?limit=${limit}`)
}

export function deleteAgentConversation(conversationId: string): Promise<{ deleted: boolean }> {
  return request(`/agent/conversations/${encodeURIComponent(conversationId)}`, {
    method: 'DELETE'
  })
}

export function login(username: string, password: string): Promise<CurrentUser> {
  return request('/auth/login', {
    method: 'POST',
    body: JSON.stringify({ username, password })
  })
}

/** 获取当前会话对应的全部角色和可用操作。 */
export function getUserAccess(): Promise<UserAccess> {
  return request('/auth/me')
}

/** 获取本人可见的工单及逐条状态修改权限。 */
export function listTickets(): Promise<Ticket[]> {
  return request('/tickets')
}

/** 查询有权提交工单的负责部门。 */
export function listTicketDepartments(): Promise<TicketDepartment[]> {
  return request('/tickets/departments')
}

/** 给 path 和参数 data 对应的一次提交分配请求号，网络异常后原样重试复用该号，返回工单写入结果。 */
async function writeTicket<T>(path: string, data: object): Promise<T> {
  const body = JSON.stringify(data)
  const signature = path + ':' + body
  const key = ticketRequestKeys.get(signature) ?? crypto.randomUUID()
  ticketRequestKeys.set(signature, key)
  try {
    const result = await request<T>(path, {
      method: path === '/tickets' ? 'POST' : 'PATCH',
      headers: { 'Idempotency-Key': key },
      body
    })
    if (ticketRequestKeys.get(signature) === key) ticketRequestKeys.delete(signature)
    return result
  } catch (err) {
    // 明确拒绝的请求已结束；断网、超时和服务异常时，后端可能已经提交事务。
    if (err instanceof ApiError && err.status < 500 && err.status !== 408 && ticketRequestKeys.get(signature) === key) {
      ticketRequestKeys.delete(signature)
    }
    throw err
  }
}

/** 创建工单，未选择部门时由后端确定默认负责部门。 */
export function createTicket(title: string, description: string, priority: string, handlingDeptId?: number | null): Promise<{ id: number }> {
  return writeTicket('/tickets', { title, description, priority, handlingDeptId })
}

/** 将工单 id 从页面版本 version 更新为目标状态 status，返回最新工单。 */
export function updateTicketStatus(id: number, status: string, version: number): Promise<Ticket> {
  return writeTicket(`/tickets/${id}/status`, { status, version })
}

export function listDocuments(): Promise<KnowledgeDocument[]> {
  return request('/knowledge/documents')
}

export function createDocument(title: string, category: string, contentType: string): Promise<{ id: number }> {
  return request('/knowledge/documents', {
    method: 'POST',
    body: JSON.stringify({ title, category, contentType })
  })
}

export function uploadDocument(title: string, category: string, file: File): Promise<{ id: number }> {
  const formData = new FormData()
  formData.append('title', title)
  formData.append('category', category)
  formData.append('file', file)

  return request('/knowledge/documents/upload', {
    method: 'POST',
    body: formData
  })
}

export function uploadDocumentVersion(documentId: number, file: File): Promise<{ versionId: number }> {
  const formData = new FormData()
  formData.append('file', file)

  return request(`/knowledge/documents/${documentId}/versions`, {
    method: 'POST',
    body: formData
  })
}


/** 查询已软删除的知识文档。 */
export function listDeletedDocuments(): Promise<KnowledgeDocument[]> {
  return request('/knowledge/documents/deleted')
}

/** 物理清理已软删除的知识文档。 */
export function purgeDocument(documentId: number): Promise<{ purged: boolean }> {
  return request(`/knowledge/documents/${documentId}/purge`, {
    method: 'POST'
  })
}

/** 物理清理已软删除的知识文档版本。 */
export function purgeDocumentVersion(documentId: number, versionId: number): Promise<{ purged: boolean }> {
  return request(`/knowledge/documents/${documentId}/versions/${versionId}/purge`, {
    method: 'POST'
  })
}
/** 停用知识文档，使其不再参与知识库检索。 */
export function deactivateDocument(documentId: number): Promise<{ deactivated: boolean }> {
  return request(`/knowledge/documents/${documentId}/deactivate`, {
    method: 'POST'
  })
}

/** 重新启用知识文档，使当前激活版本恢复参与检索。 */
export function activateDocument(documentId: number): Promise<{ activated: boolean }> {
  return request(`/knowledge/documents/${documentId}/activate`, {
    method: 'POST'
  })
}

/** 软删除知识文档，并隔离其全部历史版本和向量数据。 */
export function deleteDocument(documentId: number): Promise<{ deleted: boolean }> {
  return request(`/knowledge/documents/${documentId}`, {
    method: 'DELETE'
  })
}


/** 查询知识文档详情和版本历史。 */
export function getDocumentDetail(documentId: number): Promise<KnowledgeDocumentDetail> {
  return request(`/knowledge/documents/${documentId}/detail`)
}

/** 查询指定知识文档版本的切片列表。 */
export function listVersionChunks(documentId: number, versionId: number): Promise<KnowledgeVersionChunksResponse> {
  return request(`/knowledge/documents/${documentId}/versions/${versionId}/chunks`)
}

/** 对比同一知识文档的两个版本切片差异。 */
export function compareDocumentVersions(
  documentId: number,
  baseVersionId: number,
  targetVersionId: number
): Promise<KnowledgeVersionDiffResponse> {
  return request(`/knowledge/documents/${documentId}/versions/diff?baseVersionId=${baseVersionId}&targetVersionId=${targetVersionId}`)
}
/** 查询指定知识文档的版本历史。 */
export function listDocumentVersions(documentId: number): Promise<KnowledgeDocumentVersion[]> {
  return request(`/knowledge/documents/${documentId}/versions`)
}


/** 重试索引指定知识文档版本。 */
export function retryDocumentVersionIndex(documentId: number, versionId: number): Promise<{ retried: boolean }> {
  return request(`/knowledge/documents/${documentId}/versions/${versionId}/retry-index`, {
    method: 'POST'
  })
}
/** 将指定历史版本切换为当前激活版本。 */
export function activateDocumentVersion(documentId: number, versionId: number): Promise<{ activated: boolean }> {
  return request(`/knowledge/documents/${documentId}/versions/${versionId}/activate`, {
    method: 'POST'
  })
}

/** 软删除指定知识文档版本。 */
export function deleteDocumentVersion(documentId: number, versionId: number): Promise<{ deleted: boolean }> {
  return request(`/knowledge/documents/${documentId}/versions/${versionId}`, {
    method: 'DELETE'
  })
}

/** 查询最近 limit 条操作，可传运行编号 runId，返回对应的审计列表。 */
export function listAuditLogs(limit = 50, runId = ''): Promise<AuditLog[]> {
  const params = new URLSearchParams({ limit: String(limit) })
  if (runId) params.set('runId', runId)
  return request(`/audit/logs?${params}`)
}
