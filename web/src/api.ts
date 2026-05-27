const API_BASE = '/api'

export interface AgentChatResponse {
  conversationId: string
  answer: string
  steps: string[]
  citations: string[]
  ticketSuggested: boolean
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
  contentType: string
  status: string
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

export function setCurrentSession(sessionId: string) {
  authHeaders = {
    'X-Session-Id': sessionId
  }
}

export function clearCurrentSession() {
  authHeaders = {}
}

async function request<T>(path: string, options?: RequestInit): Promise<T> {
  const response = await fetch(`${API_BASE}${path}`, {
    headers: { 'Content-Type': 'application/json', ...authHeaders, ...options?.headers },
    ...options
  })

  const payload = await response.json().catch(() => null)

  if (!response.ok) {
    if (response.status === 401 && typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('workpilot:unauthorized'))
    }
    throw new Error(payload?.message || `Request failed: ${response.status}`)
  }

  return payload.data as T
}

export function chatWithAgent(message: string): Promise<AgentChatResponse> {
  return request('/agent/chat', {
    method: 'POST',
    body: JSON.stringify({
      conversationId: 'demo-conversation',
      message
    })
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

export function listAuditLogs(limit = 50): Promise<AuditLog[]> {
  return request(`/audit/logs?limit=${limit}`)
}
