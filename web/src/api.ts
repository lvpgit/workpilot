const API_BASE = '/api'

export interface AgentChatResponse {
  conversationId: string
  answer: string
  steps: string[]
  citations: string[]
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
  interruptId?: string
  interrupt_id?: string
  actionType?: string
  action_type?: string
  toolCallId?: string
  tool_call_id?: string
  message?: string
  payload?: Record<string, unknown>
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
  title: string
  description: string
  priority: string
  status: string
  assignee?: string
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
}

export interface AuditLog {
  id: number
  actor: string
  action: string
  resourceType: string
  resourceId?: string
  description?: string
  createdAt: string
}

export interface CurrentUser {
  sessionId: string
  username: string
  displayName: string
  roleCode: string
}

let authHeaders: Record<string, string> = {}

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
  authHeaders = {
    'X-Session-Id': sessionId
  }
}

export function clearCurrentSession() {
  authHeaders = {}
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
    if (response.status === 401 && typeof window !== 'undefined') {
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

export function submitAgentRun(conversationId: string, message: string): Promise<AgentRunSubmitResponse> {
  return request('/agent/runs', {
    method: 'POST',
    body: JSON.stringify({
      conversationId,
      message
    })
  })
}

export function getAgentRunStatus(runId: number): Promise<AgentRunStatusResponse> {
  return request(`/agent/runs/${runId}`)
}

export function resumeAgentRun(
  runId: number,
  resume: { type: string; payload?: Record<string, unknown>; reason?: string }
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

export function listTickets(): Promise<Ticket[]> {
  return request('/tickets')
}

export function createTicket(title: string, description: string, priority: string): Promise<{ id: number }> {
  return request('/tickets', {
    method: 'POST',
    body: JSON.stringify({ title, description, priority })
  })
}

export function updateTicketStatus(id: number, status: string): Promise<Ticket> {
  return request(`/tickets/${id}/status`, {
    method: 'PATCH',
    body: JSON.stringify({ status })
  })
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

export function listAuditLogs(limit = 50): Promise<AuditLog[]> {
  return request(`/audit/logs?limit=${limit}`)
}
