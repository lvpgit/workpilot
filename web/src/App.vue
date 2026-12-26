<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import NotificationInbox from './NotificationInbox.vue'
import {
  activateDocument,
  activateDocumentVersion,
  compareDocumentVersions,
  agentRunEventsUrl,
  assignTicket,
  createAgentConversation,
  createTicket,
  deleteAgentConversation,
  deactivateDocument,
  deleteDocument,
  deleteDocumentVersion,
  downloadAgentRunAttachment,
  previewAgentRunAttachmentText,
  getAgentRunStatus,
  getDocumentDetail,
  getUnreadCount,
  getUserAccess,
  importAgentAttachmentToKnowledge,
  importAgentAttachmentSegmentToKnowledge,
  importAgentAttachmentSegmentsToKnowledge,
  listAuditLogs,
  listAgentConversationRuns,
  listAgentRunAttachmentDetails,
  listAgentConversations,
  listDocuments,
  listDeletedDocuments,
  listDocumentVersions,
  listVersionChunks,
  listTicketAssignees,
  listTicketDepartments,
  listTicketEvents,
  listTickets,
  login,
  purgeDocument,
  purgeDocumentVersion,
  clearCurrentSession,
  readNotification,
  resumeAgentRun,
  retryDocumentVersionIndex,
  setCurrentSession,
  submitAgentRun,
  submitAgentRunWithAttachments,
  uploadDocument,
  uploadDocumentVersion,
  updateTicketStatus,
  ApiError,
  type AuditLog,
  type AgentConversation,
  type AgentRunAttachment,
  type AgentRunAttachmentDetailResponse,
  type AgentRunDerivedAttachment,
  type AgentAttachmentSegmentResponse,
  type AgentChatResponse,
  type AgentHumanInterruptEvent,
  type AgentRunAnswerDeltaEvent,
  type AgentRunHistoryItem,
  type AgentRunStatusResponse,
  type CurrentUser,
  type ImportAttachmentSegmentRequest,
  type KnowledgeChunk,
  type KnowledgeDocument,
  type KnowledgeVersionDiffResponse,
  type KnowledgeVersionDiffType,
  type KnowledgeDocumentVersion,
  type Ticket,
  type TicketAssignee,
  type TicketDepartment,
  type TicketEvent,
  type TicketNotification,
  type UserAccess
} from './api'

const CURRENT_USER_STORAGE_KEY = 'workpilot.currentUser'
const CONVERSATION_ID_STORAGE_KEY = 'workpilot.conversationId'

type View = 'workspace' | 'knowledge' | 'tickets' | 'inbox' | 'audit'
const activeView = ref<View>('workspace')
const unreadCount = ref(0)
let unreadTimer: number | undefined
let unreadRequest = 0
const currentUser = ref<CurrentUser | null>(null)
const access = ref<UserAccess | null>(null)
const conversationId = ref(localStorage.getItem(CONVERSATION_ID_STORAGE_KEY) || '')
const conversations = ref<AgentConversation[]>([])
const loginForm = ref({
  username: '',
  password: ''
})
const message = ref('')
const agentAttachmentFiles = ref<File[]>([])
const agentAttachmentInput = ref<HTMLInputElement | null>(null)
const agentResult = ref<AgentChatResponse | null>(null)
const agentRunHistory = ref<AgentRunHistoryItem[]>([])
const activeRunId = ref<number | null>(null)
const activeRunUserMessage = ref('')
const agentRunStatus = ref('')
const attachmentPreviewUrls = ref<Record<string, string>>({})
const attachmentTextPreview = ref<{ title: string; content: string } | null>(null)
const attachmentDetailCache = ref<Record<number, AgentRunAttachmentDetailResponse[]>>({})
const attachmentDetailPanel = ref<{
  runId: number
  selectedObjectKey: string
  attachments: AgentRunAttachmentDetailResponse[]
  loading: boolean
  error: string
} | null>(null)
const importingAttachmentSegmentIds = ref<Record<number, boolean>>({})
const importedAttachmentSegmentDocumentIds = ref<Record<number, number>>({})
const selectedAttachmentSegmentIds = ref<Record<number, boolean>>({})
type AttachmentImportMode = 'DOCUMENT' | 'VERSION'

const attachmentSegmentImportDialog = ref<{
  runId: number
  attachmentId: number | null
  attachmentFileName: string
  mode: AttachmentImportMode
  targetDocumentId: number | null
  title: string
  category: string
  segments: AgentAttachmentSegmentResponse[]
  submitting: boolean
  error: string
} | null>(null)
const pendingHumanApproval = ref<PendingHumanApproval | null>(null)
const createdAgentTicketId = ref<number | null>(null)
const createdHistoryTicketIds = ref<Record<number, number>>({})
const tickets = ref<Ticket[]>([])
const ticketDepartments = ref<TicketDepartment[]>([])
const ticketPanel = ref<{
  id: number
  mode: 'assign' | 'history'
  assignees: TicketAssignee[]
  events: TicketEvent[]
} | null>(null)
const nextAssigneeId = ref<number | null>(null)
const eventNames: Record<TicketEvent['eventType'], string> = {
  CREATED: '创建工单', ASSIGNED: '指派', REASSIGNED: '转派', STATUS_CHANGED: '状态变更'
}
const handlingDeptId = ref<number | null>(null)
const documents = ref<KnowledgeDocument[]>([])
const deletedDocuments = ref<KnowledgeDocument[]>([])
const auditLogs = ref<AuditLog[]>([])
const auditRunId = ref('')
const activeAuditRunId = ref('')
const auditSources: Record<string, string> = { WEB: '网页', AGENT: 'Agent', SYSTEM: '系统' }
const auditDecisions: Record<string, string> = { approve: '同意', edit: '编辑后同意', reject: '拒绝' }
const auditResults: Record<string, string> = {
  PENDING: '已提交', WAITING: '待审批', APPROVED: '已批准', CANCELLED: '已取消',
  SUCCESS: '成功', NO_CHANGE: '无变化', DENIED: '已拦截', FAILED: '失败',
  NOT_EXECUTED: '未执行', COMPLETED: '任务完成'
}
const ticketForm = ref({
  title: '',
  description: '',
  priority: 'MEDIUM'
})
const documentForm = ref({
  title: '',
  category: 'SRE',
  file: null as File | null
})
const documentFileInput = ref<HTMLInputElement | null>(null)
const selectedVersionDocument = ref<KnowledgeDocument | null>(null)
const selectedVersionPanelDocument = ref<KnowledgeDocument | null>(null)
const documentVersions = ref<KnowledgeDocumentVersion[]>([])
const selectedChunkVersionId = ref<number | null>(null)
const versionChunks = ref<KnowledgeChunk[]>([])
const diffBaseVersionId = ref<number | null>(null)
const diffTargetVersionId = ref<number | null>(null)
const versionDiff = ref<KnowledgeVersionDiffResponse | null>(null)
const documentVersionFile = ref<File | null>(null)
const documentVersionFileInput = ref<HTMLInputElement | null>(null)
const loading = ref(false)
const agentRunning = ref(false)
const error = ref('')
let agentRunEventSource: EventSource | null = null
let agentAnswerDeltaBuffer = ''
let agentAnswerRenderTimer: number | null = null
const AGENT_ANSWER_RENDER_INTERVAL_MS = 24
const AGENT_ANSWER_MIN_CHARS_PER_TICK = 1
const AGENT_ANSWER_MAX_CHARS_PER_TICK = 8


const visibleVersionDiffItems = computed(() => {
  return versionDiff.value?.items.filter((item) => item.changeType !== 'UNCHANGED') ?? []
})
const displayedAgentRunHistory = computed(() => {
  if (!activeRunId.value) return agentRunHistory.value
  return agentRunHistory.value.filter((run) => run.runId !== activeRunId.value)
})

const activeConversation = computed(() => {
  return conversations.value.find((conversation) => conversation.conversationId === conversationId.value) || null
})

const selectedAttachmentDetail = computed(() => {
  const panel = attachmentDetailPanel.value
  if (!panel) return null
  return panel.attachments.find((attachment) => attachment.objectKey === panel.selectedObjectKey)
    || panel.attachments[0]
    || null
})

const rootAttachmentDetails = computed(() => {
  return attachmentDetailPanel.value?.attachments.filter((attachment) => !attachment.parentAttachmentId) ?? []
})

const importableKnowledgeDocuments = computed(() => {
  return documents.value.filter((document) => document.status === 'ACTIVE' && !document.deletedAt)
})

type ParsedCitation = {
  raw: string
  kind: 'knowledge' | 'raw'
  documentId?: string
  documentTitle?: string
  fileName?: string
  chunkId?: string
  sectionTitle?: string
  headingPath?: string
  preview?: string
  score?: string
}

type DisplayCitation = {
  raw: string
  icon: string
  title: string
  description: string
  meta: string
}

type HumanApprovalDecision = 'approve' | 'reject' | 'edit'

type PendingHumanApproval = {
  runId: number | null
  approvalId: string
  conversationId: string
  interruptId: string
  actionType: string
  toolCallId: string
  message: string
  payload: Record<string, unknown>
  ticketSnapshot?: AgentHumanInterruptEvent['ticketSnapshot']
  allowedDecisions: HumanApprovalDecision[]
  editedPayloadText: string
  status: 'pending' | 'editing' | 'selected'
  selectedDecision: HumanApprovalDecision | null
  error: string
}

function readStoredCurrentUser(): CurrentUser | null {
  const raw = localStorage.getItem(CURRENT_USER_STORAGE_KEY)
  if (!raw) return null

  try {
    const user = JSON.parse(raw) as CurrentUser
    if (!user.sessionId || !user.username || !user.displayName) {
      localStorage.removeItem(CURRENT_USER_STORAGE_KEY)
      return null
    }
    return user
  } catch {
    localStorage.removeItem(CURRENT_USER_STORAGE_KEY)
    return null
  }
}

function persistCurrentUser(user: CurrentUser) {
  localStorage.setItem(CURRENT_USER_STORAGE_KEY, JSON.stringify(user))
}

function clearStoredCurrentUser() {
  localStorage.removeItem(CURRENT_USER_STORAGE_KEY)
}

function persistConversationId(id: string) {
  if (id) {
    localStorage.setItem(CONVERSATION_ID_STORAGE_KEY, id)
  } else {
    localStorage.removeItem(CONVERSATION_ID_STORAGE_KEY)
  }
}

function resetConversationState() {
  closeAgentRunEvents()
  resetAgentAnswerStream()
  conversationId.value = ''
  conversations.value = []
  persistConversationId('')
  agentResult.value = null
  agentRunHistory.value = []
  activeRunId.value = null
  activeRunUserMessage.value = ''
  agentRunStatus.value = ''
  clearAttachmentPreviewUrls()
  attachmentDetailCache.value = {}
  closeAttachmentDetailPanel()
  importingAttachmentSegmentIds.value = {}
  importedAttachmentSegmentDocumentIds.value = {}
  selectedAttachmentSegmentIds.value = {}
  attachmentSegmentImportDialog.value = null
  pendingHumanApproval.value = null
  createdAgentTicketId.value = null
  createdHistoryTicketIds.value = {}
}

/** 切换到空白聊天窗口；真正的后端会话会在发送第一条消息时创建。 */
function startNewConversation() {
  if (!canRunAgent() || agentRunning.value) return
  closeAgentRunEvents()
  resetAgentAnswerStream()
  conversationId.value = ''
  persistConversationId('')
  message.value = ''
  agentResult.value = null
  agentRunHistory.value = []
  activeRunId.value = null
  activeRunUserMessage.value = ''
  agentRunStatus.value = ''
  clearAttachmentPreviewUrls()
  attachmentTextPreview.value = null
  closeAttachmentDetailPanel()
  pendingHumanApproval.value = null
  createdAgentTicketId.value = null
  createdHistoryTicketIds.value = {}
  clearAgentAttachments()
}

async function setActiveConversation(id: string) {
  closeAgentRunEvents()
  resetAgentAnswerStream()
  conversationId.value = id
  persistConversationId(id)
  agentResult.value = null
  agentRunHistory.value = []
  activeRunId.value = null
  activeRunUserMessage.value = ''
  agentRunStatus.value = ''
  clearAttachmentPreviewUrls()
  closeAttachmentDetailPanel()
  pendingHumanApproval.value = null
  createdAgentTicketId.value = null
  createdHistoryTicketIds.value = {}
  await loadAgentRunHistory(id)
}

function onConversationChanged() {
  if (agentRunning.value) return
  safeRun(async () => {
    await setActiveConversation(conversationId.value)
  })
}

/** 从左侧会话栏切换当前会话，并加载对应历史消息。 */
function selectConversation(conversationIdToSelect: string) {
  if (agentRunning.value || conversationIdToSelect === conversationId.value) return
  safeRun(async () => {
    await setActiveConversation(conversationIdToSelect)
  })
}

async function selectFallbackConversation() {
  if (!canRunAgent()) {
    resetConversationState()
    return
  }

  const loadedConversations = await listAgentConversations()
  conversations.value = loadedConversations
  if (loadedConversations.length > 0) {
    await setActiveConversation(loadedConversations[0].conversationId)
    return
  }

  resetConversationState()
}

/** 加载已有会话列表；没有有效历史会话时保持空白聊天窗口，不主动创建新会话。 */
async function loadAvailableConversations() {
  if (!canRunAgent()) {
    resetConversationState()
    return
  }

  const loadedConversations = await listAgentConversations()
  conversations.value = loadedConversations

  const storedConversationId = localStorage.getItem(CONVERSATION_ID_STORAGE_KEY) || ''
  const selected = loadedConversations.find((item) => item.conversationId === conversationId.value)
    || loadedConversations.find((item) => item.conversationId === storedConversationId)

  if (selected) {
    await setActiveConversation(selected.conversationId)
    return
  }

  closeAgentRunEvents()
  resetAgentAnswerStream()
  conversationId.value = ''
  persistConversationId('')
  agentResult.value = null
  agentRunHistory.value = []
  activeRunId.value = null
  activeRunUserMessage.value = ''
  agentRunStatus.value = ''
  clearAttachmentPreviewUrls()
  attachmentTextPreview.value = null
  closeAttachmentDetailPanel()
  pendingHumanApproval.value = null
  createdAgentTicketId.value = null
  createdHistoryTicketIds.value = {}
}

function deleteCurrentConversation() {
  if (!canRunAgent() || !conversationId.value || agentRunning.value) return
  const deletingConversationId = conversationId.value
  safeRun(async () => {
    await deleteAgentConversation(deletingConversationId)
    await selectFallbackConversation()
  })
}

async function ensureActiveConversation() {
  if (!canRunAgent()) {
    resetConversationState()
    return
  }

  const loadedConversations = await listAgentConversations()
  conversations.value = loadedConversations

  const storedConversationId = localStorage.getItem(CONVERSATION_ID_STORAGE_KEY) || ''
  const selected = loadedConversations.find((item) => item.conversationId === conversationId.value)
    || loadedConversations.find((item) => item.conversationId === storedConversationId)

  if (selected) {
    await setActiveConversation(selected.conversationId)
    return
  }

  const created = await createAgentConversation()
  conversations.value = [created, ...loadedConversations]
  await setActiveConversation(created.conversationId)
}

async function safeRun(task: () => Promise<void>) {
  loading.value = true
  error.value = ''
  try {
    await task()
  } catch (err) {
    error.value = normalizeErrorMessage(err)
  } finally {
    loading.value = false
  }
}

/** 将后端错误转换成页面可读提示，特别处理同一会话并发运行的 409。 */
function normalizeErrorMessage(err: unknown) {
  if (err instanceof ApiError && err.status === 409) {
    return err.message || '当前会话正在处理中，请稍后再试'
  }
  return err instanceof Error ? err.message : 'Unknown error'
}

/** 登录及重新进入工单页时刷新权限，丢弃切换账号前发出的请求结果。 */
async function refreshAccess() {
  const session = currentUser.value?.sessionId
  if (!session) return false
  const data = await getUserAccess()
  if (currentUser.value?.sessionId !== session) return false
  access.value = data
  if (!canViewAudit()) auditLogs.value = []
  return true
}

/** 读取授权范围内的工单和创建选项，不让旧列表在权限变更后继续显示。 */
async function loadTicketPage() {
  ticketPanel.value = null
  tickets.value = []
  ticketDepartments.value = []
  if (!await refreshAccess()) return
  const session = currentUser.value?.sessionId
  const [rows, departments] = await Promise.all([
    canReadTickets() ? listTickets() : [],
    canCreateTicket() ? listTicketDepartments() : []
  ])
  if (currentUser.value?.sessionId !== session) return
  tickets.value = rows
  ticketDepartments.value = departments
  if (!departments.some(d => d.id === handlingDeptId.value)) {
    handlingDeptId.value = departments.find(d => d.id === access.value?.departmentId)?.id ?? null
  }
}

/** 统一处理工单写入，遇到权限变化或状态冲突时刷新列表，不重放写请求。 */
function runTicketWrite(write: () => Promise<void>) {
  if (loading.value) return
  safeRun(async () => {
    try {
      await write()
    } catch (err) {
      if (err instanceof ApiError && [403, 404, 409].includes(err.status)) {
        await loadTicketPage()
        if (err.status === 409) {
          error.value = '工单已变化，列表已刷新。请核对最新信息后重新操作。'
          return
        }
      }
      throw err
    }
    await loadTicketPage()
  })
}

/** 恢复当前账号权限后加载工作台，工单列表在进入工单页时再获取。 */
async function loadInitialData() {
  if (!await refreshAccess()) return
  void refreshUnreadCount()
  const [documentData, deletedDocumentData, conversationData] = await Promise.allSettled([
    listDocuments(),
    canCreateDocument() ? listDeletedDocuments() : [],
    loadAvailableConversations()
  ])
  if (documentData.status === 'fulfilled') documents.value = documentData.value
  if (deletedDocumentData.status === 'fulfilled') deletedDocuments.value = deletedDocumentData.value
  if (conversationData.status === 'rejected' && canRunAgent()) {
    throw conversationData.reason
  }
}

function submitLogin() {
  safeRun(async () => {
    currentUser.value = await login(loginForm.value.username.trim(), loginForm.value.password)
    setCurrentSession(currentUser.value.sessionId)
    persistCurrentUser(currentUser.value)
    await loadInitialData()
  })
}

function logout() {
  closeAgentRunEvents()
  resetAgentAnswerStream()
  clearCurrentSession()
  clearStoredCurrentUser()
  resetConversationState()
  currentUser.value = null
  access.value = null
  unreadCount.value = 0
  unreadRequest++
  ticketDepartments.value = []
  handlingDeptId.value = null
  ticketForm.value = { title: '', description: '', priority: 'MEDIUM' }
  tickets.value = []
  ticketPanel.value = null
  documents.value = []
  deletedDocuments.value = []
  auditLogs.value = []
  auditRunId.value = ''
  activeAuditRunId.value = ''
  activeView.value = 'workspace'
}

function hasRole(...roles: string[]) {
  return access.value?.roles.some(role => roles.includes(role)) ?? false
}

function canRunAgent() {
  return hasRole('ADMIN', 'OPERATOR')
}

/** 判断当前账号能否查询工单。 */
function canReadTickets() {
  return access.value?.permissions.includes('ticket:read') ?? false
}

/** 判断当前账号能否创建工单，不能根据角色名称推断。 */
function canCreateTicket() {
  return access.value?.permissions.includes('ticket:create') ?? false
}

/** 操作权限和该工单的数据范围必须同时满足。 */
function canUpdateTicket(ticket: Ticket) {
  return ticket.canChangeStatus && access.value?.permissions.includes('ticket:change_status')
}

function canCreateDocument() {
  return hasRole('ADMIN')
}

function canViewAudit() {
  return hasRole('ADMIN', 'VIEWER')
}

/** 在可见页面更新未读数，无入参和返回值；后台刷新不打断聊天或触发全局加载。 */
async function refreshUnreadCount() {
  if (document.hidden || !currentUser.value || !canReadTickets()) return
  // 只接收最新请求，避免已读操作或退出账号后又显示旧角标。
  const requestId = ++unreadRequest
  try {
    const count = await getUnreadCount()
    if (requestId === unreadRequest) unreadCount.value = count
  } catch {
    // 暂时断网时保留上次结果，等待下一轮；401 仍由统一请求入口处理。
  }
}

/** 打开通知 notice 对应的工单并定位到处理历史，无返回值。 */
async function openNotifiedTicket(notice: TicketNotification) {
  const session = currentUser.value?.sessionId
  if (!session || loading.value) return
  await safeRun(async () => {
    if (!notice.readAt) await readNotification(notice.eventId)
    if (session !== currentUser.value?.sessionId || activeView.value !== 'inbox') return
    void refreshUnreadCount()
    // 工单可能已被再次转派，只展示此刻仍有权查看的记录。
    await loadTicketPage()
    if (session !== currentUser.value?.sessionId || activeView.value !== 'inbox') return
    if (!tickets.value.some(ticket => ticket.id === notice.ticketId)) {
      throw new Error('这张工单已不存在或你已无权查看。')
    }
    activeView.value = 'tickets'
    await nextTick()
  })
  const ticket = tickets.value.find(row => row.id === notice.ticketId)
  if (session !== currentUser.value?.sessionId || activeView.value !== 'tickets' || !ticket) return
  toggleTicketPanel(ticket, 'history')
  document.getElementById(`ticket-${ticket.id}`)?.scrollIntoView({ block: 'center' })
}

function switchView(view: View) {
  if (view === 'audit' && !canViewAudit()) return
  activeView.value = view
  if (view === 'tickets') safeRun(loadTicketPage)
  if (view === 'inbox') void refreshUnreadCount()
  if (view === 'audit') refreshAuditLogs('')
}


/** 读取本轮 Agent 问答选择的附件文件。 */
function onAgentAttachmentsChanged(event: Event) {
  const input = event.target as HTMLInputElement
  agentAttachmentFiles.value = Array.from(input.files ?? [])
}

/** 清空本轮 Agent 附件选择，避免下一轮误带同一批文件。 */
function clearAgentAttachments() {
  agentAttachmentFiles.value = []
  if (agentAttachmentInput.value) {
    agentAttachmentInput.value.value = ''
  }
}
function runAgent() {
  if (!canRunAgent() || agentRunning.value) return
  safeRun(async () => {
    agentRunning.value = true
    try {
      if (!conversationId.value) {
        await ensureActiveConversation()
      }
      if (!conversationId.value) {
        throw new Error('请先创建 Agent 会话')
      }
      createdAgentTicketId.value = null
      pendingHumanApproval.value = null
      activeRunId.value = null
      activeRunUserMessage.value = message.value.trim()
      agentRunStatus.value = ''
      resetAgentAnswerStream()
      agentResult.value = createPendingAgentResult(conversationId.value)

      const currentAttachments = [...agentAttachmentFiles.value]
      const submitted = currentAttachments.length > 0
        ? await submitAgentRunWithAttachments(conversationId.value, message.value, currentAttachments)
        : await submitAgentRun(conversationId.value, message.value)
      if (currentAttachments.length > 0) {
        clearAgentAttachments()
      }
      message.value = ''
      activeRunId.value = submitted.runId
      agentRunStatus.value = submitted.status
      agentResult.value = createPendingAgentResult(submitted.conversationId)

      await waitForAgentRunEvents(submitted.runId, submitted.sseToken)
      await loadAgentRunHistory(submitted.conversationId)
      conversations.value = await listAgentConversations()
    } finally {
      closeAgentRunEvents()
      agentRunning.value = false
    }
  })
}

/** 关闭当前 Agent run 的 SSE 订阅，避免切换会话或退出后仍保留长连接。 */
function closeAgentRunEvents() {
  if (agentRunEventSource) {
    agentRunEventSource.close()
    agentRunEventSource = null
  }
}

/** 加载当前会话历史 run，供前端展示历史问答记录。 */
async function loadAgentRunHistory(targetConversationId = conversationId.value) {
  if (!canRunAgent() || !targetConversationId) {
    agentRunHistory.value = []
    return
  }
  agentRunHistory.value = await listAgentConversationRuns(targetConversationId)
  void preloadHistoryAttachmentPreviews(agentRunHistory.value)
}

/** 初始化运行中的 Agent 结果对象，右侧结果面板可以立即展示状态和步骤。 */
function createPendingAgentResult(currentConversationId: string): AgentChatResponse {
  return {
    conversationId: currentConversationId,
    answer: '',
    steps: [],
    citations: [],
    attachments: [],
    ticketSuggested: false
  }
}

/** 订阅后端 SSE 事件；连接异常时切换到状态查询兜底，直到 run 结束。 */
function waitForAgentRunEvents(runId: number, token: string): Promise<void> {
  return new Promise((resolve, reject) => {
    closeAgentRunEvents()
    const source = new EventSource(agentRunEventsUrl(runId, token))
    agentRunEventSource = source
    let settled = false

    const finish = (callback: () => void) => {
      if (settled) return
      settled = true
      source.close()
      if (agentRunEventSource === source) {
        agentRunEventSource = null
      }
      callback()
    }

    source.addEventListener('run_status', (event) => {
      const payload = parseSseData<{ status?: string }>(event)
      if (payload?.status) {
        agentRunStatus.value = payload.status
      }
    })

    source.addEventListener('run_started', (event) => {
      const payload = parseSseData<{ status?: string }>(event)
      agentRunStatus.value = payload?.status || 'RUNNING'
    })

    source.addEventListener('step', (event) => {
      const payload = parseSseData<{ message?: string }>(event)
      if (payload?.message && agentResult.value && !agentResult.value.steps.includes(payload.message)) {
        agentResult.value.steps = [...agentResult.value.steps, payload.message]
      }
    })

    source.addEventListener('answer_delta', (event) => {
      const payload = parseSseData<AgentRunAnswerDeltaEvent>(event)
      if (payload) {
        appendAgentAnswerDelta(payload)
      }
    })

    source.addEventListener('human_interrupt', (event) => {
      const payload = parseSseData<AgentHumanInterruptEvent>(event)
      if (payload) {
        applyHumanInterrupt(payload, runId)
        finish(resolve)
      }
    })

    source.addEventListener('completed', (event) => {
      const payload = parseSseData<AgentRunStatusResponse>(event)
      if (payload) {
        applyAgentRunStatus(payload)
      }
      finish(resolve)
    })

    source.addEventListener('failed', (event) => {
      const payload = parseSseData<AgentRunStatusResponse>(event)
      if (payload) {
        applyAgentRunStatus(payload)
      }
      finish(() => reject(new Error(payload?.errorMessage || 'Agent 运行失败')))
    })

    source.onerror = () => {
      finish(() => {
        waitForAgentRunByPolling(runId).then(resolve).catch(reject)
      })
    }
  })
}

/** 将后端推送的人工确认事件转换为页面状态，供确认、拒绝和编辑 UI 使用。 */
function applyHumanInterrupt(payload: AgentHumanInterruptEvent, fallbackRunId: number) {
  const normalizedPayload = normalizeHumanApprovalPayload(payload.payload)
  const approval: PendingHumanApproval = {
    runId: payload.runId ?? fallbackRunId,
    approvalId: payload.approvalId,
    conversationId: payload.conversationId || payload.conversation_id || conversationId.value,
    interruptId: payload.interruptId || payload.interrupt_id || '',
    actionType: payload.actionType || payload.action_type || 'human_action',
    toolCallId: payload.toolCallId || payload.tool_call_id || '',
    message: payload.message || '该操作需要人工确认',
    payload: normalizedPayload,
    ticketSnapshot: payload.ticketSnapshot,
    allowedDecisions: normalizeHumanApprovalDecisions(payload.allowedDecisions || payload.allowed_decisions),
    editedPayloadText: formatHumanApprovalPayload(normalizedPayload),
    status: 'pending',
    selectedDecision: null,
    error: ''
  }
  pendingHumanApproval.value = approval
  agentRunStatus.value = 'WAITING_FOR_HUMAN'
  if (!agentResult.value || agentResult.value.conversationId !== approval.conversationId) {
    agentResult.value = createPendingAgentResult(approval.conversationId)
  }
  appendAgentStep(`等待人工确认：${approval.message}`)
}

/** 将未知 payload 规范化为对象，避免编辑区遇到非对象数据时无法展示。 */
function normalizeHumanApprovalPayload(payload: unknown): Record<string, unknown> {
  if (payload && typeof payload === 'object' && !Array.isArray(payload)) {
    return payload as Record<string, unknown>
  }
  return { value: payload ?? null }
}

/** 规范化人工确认允许的决策集合，默认支持确认、拒绝和编辑。 */
function normalizeHumanApprovalDecisions(decisions?: string[]): HumanApprovalDecision[] {
  const allowed = new Set<HumanApprovalDecision>()
  for (const decision of decisions || []) {
    if (decision === 'approve' || decision === 'reject' || decision === 'edit') {
      allowed.add(decision)
    }
  }
  if (allowed.size === 0) {
    allowed.add('approve')
    allowed.add('reject')
    allowed.add('edit')
  }
  return [...allowed]
}

/** 将人工确认 payload 格式化为便于查看和编辑的 JSON 文本。 */
function formatHumanApprovalPayload(payload: Record<string, unknown>) {
  return JSON.stringify(payload, null, 2)
}

/** 追加一条 Agent 执行步骤，避免重复步骤撑满轨迹列表。 */
function appendAgentStep(step: string) {
  if (!agentResult.value || !step || agentResult.value.steps.includes(step)) return
  agentResult.value.steps = [...agentResult.value.steps, step]
}

/** 判断当前人工确认事件是否允许某个决策。 */
function canUseHumanApprovalDecision(decision: HumanApprovalDecision) {
  return Boolean(pendingHumanApproval.value?.allowedDecisions.includes(decision))
}

/** 进入人工确认编辑模式。 */
function startHumanApprovalEdit() {
  if (!pendingHumanApproval.value || !canUseHumanApprovalDecision('edit')) return
  pendingHumanApproval.value = {
    ...pendingHumanApproval.value,
    status: 'editing',
    error: ''
  }
}

/** 放弃编辑，回到待确认状态。 */
function cancelHumanApprovalEdit() {
  if (!pendingHumanApproval.value) return
  pendingHumanApproval.value = {
    ...pendingHumanApproval.value,
    editedPayloadText: formatHumanApprovalPayload(pendingHumanApproval.value.payload),
    status: 'pending',
    error: ''
  }
}

/** 提交人工确认选择，恢复后端 Agent run 并继续订阅后续 SSE 事件。 */
function chooseHumanApprovalDecision(decision: HumanApprovalDecision) {
  if (!pendingHumanApproval.value || !canUseHumanApprovalDecision(decision) || agentRunning.value) return

  let nextPayload = pendingHumanApproval.value.payload
  if (decision === 'edit') {
    try {
      const parsed = JSON.parse(pendingHumanApproval.value.editedPayloadText) as unknown
      nextPayload = normalizeHumanApprovalPayload(parsed)
    } catch {
      pendingHumanApproval.value = {
        ...pendingHumanApproval.value,
        error: '编辑内容必须是合法 JSON'
      }
      return
    }
  }

  const approval = pendingHumanApproval.value
  if (!approval.runId) {
    pendingHumanApproval.value = {
      ...approval,
      error: '缺少 runId，无法恢复执行'
    }
    return
  }

  pendingHumanApproval.value = {
    ...approval,
    payload: nextPayload,
    editedPayloadText: formatHumanApprovalPayload(nextPayload),
    status: 'selected',
    selectedDecision: decision,
    error: ''
  }
  appendAgentStep(`人工确认选择：${humanApprovalDecisionLabel(decision)}`)

  safeRun(async () => {
    agentRunning.value = true
    try {
      // 只回传卡片编号。版本由后端保管，不从编辑区获取。
      const resumePayload: Parameters<typeof resumeAgentRun>[1] = {
        type: decision,
        approvalId: approval.approvalId
      }
      if (decision === 'edit') {
        resumePayload.payload = nextPayload
      }
      if (decision === 'reject') {
        resumePayload.reason = '用户拒绝执行该操作'
      }

      const submitted = await resumeAgentRun(approval.runId!, resumePayload).catch((err: unknown) => {
        // 仅恢复提交未得到响应的卡片。后续 SSE 失败不能再次提交审批。
        if (pendingHumanApproval.value?.approvalId === approval.approvalId) {
          pendingHumanApproval.value = { ...approval, error: normalizeErrorMessage(err) }
        }
        throw err
      })
      activeRunId.value = submitted.runId
      agentRunStatus.value = submitted.status
      resetAgentAnswerStream()
      await waitForAgentRunEvents(submitted.runId, submitted.sseToken)
      await loadAgentRunHistory(submitted.conversationId)
      conversations.value = await listAgentConversations()
      if (activeView.value === 'tickets') await loadTicketPage()
    } finally {
      closeAgentRunEvents()
      agentRunning.value = false
    }
  })
}

/** 将人工确认决策转换为页面显示文案。 */
function humanApprovalDecisionLabel(decision: HumanApprovalDecision | null) {
  const labels: Record<HumanApprovalDecision, string> = {
    approve: '确认',
    reject: '拒绝',
    edit: '编辑后确认'
  }
  return decision ? labels[decision] : '-'
}

/** 将后端实时推送的回答增量追加到当前 Agent 结果中。 */
function appendAgentAnswerDelta(payload: AgentRunAnswerDeltaEvent) {
  if (!payload.delta) return
  if (!agentResult.value || agentResult.value.conversationId !== payload.conversationId) {
    resetAgentAnswerStream()
    agentResult.value = createPendingAgentResult(payload.conversationId)
  }
  agentAnswerDeltaBuffer += payload.delta
  startAgentAnswerRenderLoop()
}

/** 启动回答渲染循环，把后端不均匀到达的 chunk 平滑显示成连续输出。 */
function startAgentAnswerRenderLoop() {
  if (agentAnswerRenderTimer !== null) return
  agentAnswerRenderTimer = window.setInterval(renderBufferedAgentAnswer, AGENT_ANSWER_RENDER_INTERVAL_MS)
}

/** 从回答缓冲区取出少量字符追加到页面，缓冲越多时每帧吐出越多以避免明显滞后。 */
function renderBufferedAgentAnswer() {
  if (!agentResult.value || agentAnswerDeltaBuffer.length === 0) {
    stopAgentAnswerRenderLoop()
    return
  }

  const charsPerTick = Math.min(
    AGENT_ANSWER_MAX_CHARS_PER_TICK,
    Math.max(AGENT_ANSWER_MIN_CHARS_PER_TICK, Math.ceil(agentAnswerDeltaBuffer.length / 80))
  )
  const visibleText = agentAnswerDeltaBuffer.slice(0, charsPerTick)
  agentAnswerDeltaBuffer = agentAnswerDeltaBuffer.slice(charsPerTick)
  agentResult.value.answer += visibleText

  if (agentAnswerDeltaBuffer.length === 0) {
    stopAgentAnswerRenderLoop()
  }
}

/** 停止回答渲染定时器，用于流结束、切换会话或断线兜底。 */
function stopAgentAnswerRenderLoop() {
  if (agentAnswerRenderTimer === null) return
  window.clearInterval(agentAnswerRenderTimer)
  agentAnswerRenderTimer = null
}

/** 清空尚未显示的回答增量，避免新会话或最终状态覆盖后继续追加旧内容。 */
function resetAgentAnswerStream() {
  stopAgentAnswerRenderLoop()
  agentAnswerDeltaBuffer = ''
}

/** 将 SSE 文本事件解析为 JSON 对象；解析失败时返回 null。 */
function parseSseData<T>(event: Event): T | null {
  const messageEvent = event as MessageEvent<string>
  try {
    return JSON.parse(messageEvent.data) as T
  } catch {
    return null
  }
}

/** SSE 断线后的兜底查询：定时读取 run 状态，直到 COMPLETED 或 FAILED。 */
async function waitForAgentRunByPolling(runId: number) {
  while (true) {
    const status = await getAgentRunStatus(runId)
    applyAgentRunStatus(status)
    if (status.status === 'COMPLETED') {
      return
    }
    if (status.status === 'FAILED') {
      throw new Error(status.errorMessage || 'Agent 运行失败')
    }
    await sleep(1500)
  }
}

/** 将后端 run 状态响应应用到当前 Agent 结果面板。 */
function applyAgentRunStatus(status: AgentRunStatusResponse) {
  resetAgentAnswerStream()
  activeRunId.value = status.runId
  agentRunStatus.value = status.status
  if (status.status === 'COMPLETED' || status.status === 'FAILED') {
    pendingHumanApproval.value = null
  }
  agentResult.value = {
    conversationId: status.conversationId,
    answer: status.answer || '',
    steps: status.steps || [],
    citations: status.citations || [],
    attachments: status.attachments || [],
    ticketSuggested: status.ticketSuggested
  }
  void preloadAttachmentPreviews(status.runId, status.attachments || [])
}

/** 等待指定毫秒，用于 SSE 断线后的轮询兜底。 */
function sleep(milliseconds: number) {
  return new Promise((resolve) => window.setTimeout(resolve, milliseconds))
}

function submitTicket() {
  if (!canCreateTicket()) return
  runTicketWrite(async () => {
    await createTicket(ticketForm.value.title.trim(), ticketForm.value.description.trim(),
      ticketForm.value.priority, handlingDeptId.value)
    ticketForm.value = {
      title: '',
      description: '',
      priority: 'MEDIUM'
    }
  })
}

function submitDocument() {
  if (!canCreateDocument()) return
  safeRun(async () => {
    if (!documentForm.value.file) {
      throw new Error('请选择要上传的 .txt、.md、.pdf、.docx、.xlsx 或 .csv 文档')
    }
    await uploadDocument(documentForm.value.title.trim(), documentForm.value.category.trim(), documentForm.value.file)
    await refreshKnowledgeDocuments()
    documentForm.value = {
      title: '',
      category: 'SRE',
      file: null
    }
    if (documentFileInput.value) documentFileInput.value.value = ''
  })
}

function onDocumentFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0] ?? null
  documentForm.value.file = file
  if (file && !documentForm.value.title.trim()) {
    documentForm.value.title = file.name.replace(/\.[^.]+$/, '')
  }
}

function startDocumentVersionUpload(document: KnowledgeDocument) {
  if (!canUploadDocumentVersion(document)) return
  selectedVersionDocument.value = document
  documentVersionFile.value = null
  if (documentVersionFileInput.value) documentVersionFileInput.value.value = ''
}

function cancelDocumentVersionUpload() {
  selectedVersionDocument.value = null
  documentVersionFile.value = null
  if (documentVersionFileInput.value) documentVersionFileInput.value.value = ''
}

function onDocumentVersionFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  documentVersionFile.value = input.files?.[0] ?? null
}

function submitDocumentVersion() {
  if (!selectedVersionDocument.value || !canUploadDocumentVersion(selectedVersionDocument.value)) return
  const targetDocument = selectedVersionDocument.value
  const versionFile = documentVersionFile.value
  safeRun(async () => {
    if (!versionFile) {
      throw new Error('请选择要上传的新版本文件')
    }
    await uploadDocumentVersion(targetDocument.id, versionFile)
    await refreshKnowledgeDocuments()
    if (selectedVersionPanelDocument.value?.id === targetDocument.id) {
      await refreshDocumentVersions()
    }
    cancelDocumentVersionUpload()
  })
}

/** 刷新知识文档列表和已删除文档列表，并同步版本面板中正在查看的文档快照。 */
async function refreshKnowledgeDocuments() {
  const [activeDocuments, removedDocuments] = await Promise.all([listDocuments(), listDeletedDocuments()])
  documents.value = activeDocuments
  deletedDocuments.value = removedDocuments
  if (selectedVersionPanelDocument.value) {
    const refreshed = documents.value.find((document) => document.id === selectedVersionPanelDocument.value?.id)
    selectedVersionPanelDocument.value = refreshed ?? selectedVersionPanelDocument.value
  }
}

/** 打开指定知识文档的详情和版本历史面板。 */
function openDocumentVersions(document: KnowledgeDocument) {
  selectedVersionPanelDocument.value = document
  clearVersionInspection()
  clearVersionDiff()
  safeRun(refreshDocumentDetail)
}

/** 关闭知识文档详情和版本历史面板。 */
function closeDocumentVersions() {
  selectedVersionPanelDocument.value = null
  documentVersions.value = []
  clearVersionInspection()
  clearVersionDiff()
}

/** 重新加载当前版本面板中的文档详情和版本历史。 */
async function refreshDocumentDetail() {
  const document = selectedVersionPanelDocument.value
  if (!document) return
  const detail = await getDocumentDetail(document.id)
  selectedVersionPanelDocument.value = detail.document
  documentVersions.value = detail.versions
  initializeVersionDiffSelection()
}

/** 重新加载当前版本面板中的版本历史。 */
async function refreshDocumentVersions() {
  const document = selectedVersionPanelDocument.value
  if (!document) return
  documentVersions.value = await listDocumentVersions(document.id)

  initializeVersionDiffSelection()
}

/** 初始化版本对比选择项，默认使用当前版本和相邻历史版本。 */
function initializeVersionDiffSelection() {
  if (documentVersions.value.length < 2 || versionDiff.value) return
  const activeVersionId = selectedVersionPanelDocument.value?.activeVersionId
  const targetVersion = documentVersions.value.find((version) => version.id === activeVersionId) ?? documentVersions.value[0]
  const baseVersion = documentVersions.value.find((version) => version.id !== targetVersion.id) ?? null
  diffTargetVersionId.value = targetVersion.id
  diffBaseVersionId.value = baseVersion?.id ?? null
}

/** 清空当前查看的版本切片内容。 */
function clearVersionInspection() {
  selectedChunkVersionId.value = null
  versionChunks.value = []
}

/** 清空当前版本差异对比结果。 */
function clearVersionDiff() {
  diffBaseVersionId.value = null
  diffTargetVersionId.value = null
  versionDiff.value = null
}

/** 加载指定版本的切片列表，用于查看入库后的真实 chunk 内容。 */
function selectVersionChunks(version: KnowledgeDocumentVersion) {
  const document = selectedVersionPanelDocument.value
  if (!document) return
  safeRun(async () => {
    const response = await listVersionChunks(document.id, version.id)
    selectedChunkVersionId.value = response.versionId
    versionChunks.value = response.chunks
  })
}

/** 执行两个版本的切片差异对比。 */
function runVersionDiff() {
  const document = selectedVersionPanelDocument.value
  const baseVersionId = diffBaseVersionId.value
  const targetVersionId = diffTargetVersionId.value
  if (!document || !baseVersionId || !targetVersionId) return
  if (baseVersionId === targetVersionId) {
    error.value = '请选择两个不同版本进行对比'
    return
  }
  safeRun(async () => {
    versionDiff.value = await compareDocumentVersions(document.id, baseVersionId, targetVersionId)
  })
}

/** 根据版本 ID 返回页面展示用的版本名称。 */
function versionLabelById(versionId?: number | null) {
  if (!versionId) return '-'
  const version = documentVersions.value.find((item) => item.id === versionId)
  return version ? `v${version.versionNo}` : `#${versionId}`
}

/** 返回当前正在查看切片的版本名称。 */
function selectedChunkVersionLabel() {
  return versionLabelById(selectedChunkVersionId.value)
}

/** 将版本差异类型转换为页面展示文案。 */
function diffChangeLabel(changeType: KnowledgeVersionDiffType) {
  const labels: Record<KnowledgeVersionDiffType, string> = {
    ADDED: '新增',
    REMOVED: '删除',
    CHANGED: '变更',
    UNCHANGED: '未变'
  }
  return labels[changeType] ?? changeType
}

/** 将版本差异类型转换为样式类名。 */
function diffChangeClass(changeType: KnowledgeVersionDiffType) {
  return changeType.toLowerCase()
}


/** 物理清理已软删除的知识文档版本。 */
function purgeKnowledgeVersion(version: KnowledgeDocumentVersion) {
  if (!canPurgeDocumentVersion(version) || !selectedVersionPanelDocument.value) return
  const document = selectedVersionPanelDocument.value
  if (!window.confirm(`确认物理清理 v${version.versionNo}？该操作会删除版本记录、切片、向量和原文件，且不可恢复。`)) return

  safeRun(async () => {
    await purgeDocumentVersion(document.id, version.id)
    await refreshKnowledgeDocuments()
    await refreshDocumentVersions()
    clearVersionInspection()
    clearVersionDiff()
  })
}
/** 重试索引失败的知识文档版本。 */
function retryKnowledgeVersionIndex(version: KnowledgeDocumentVersion) {
  if (!canRetryDocumentVersionIndex(version) || !selectedVersionPanelDocument.value) return
  const document = selectedVersionPanelDocument.value
  if (!window.confirm(`确认重试索引 v${version.versionNo}？成功后该版本会成为当前激活版本。`)) return

  safeRun(async () => {
    await retryDocumentVersionIndex(document.id, version.id)
    await refreshKnowledgeDocuments()
    await refreshDocumentDetail()
  })
}
/** 将一个历史版本重新设为当前激活版本。 */
function activateKnowledgeVersion(version: KnowledgeDocumentVersion) {
  if (!canCreateDocument() || !selectedVersionPanelDocument.value) return
  const document = selectedVersionPanelDocument.value
  if (!window.confirm(`确认切换到 v${version.versionNo}？切换后该版本会参与后续知识库检索。`)) return

  safeRun(async () => {
    await activateDocumentVersion(document.id, version.id)
    await refreshKnowledgeDocuments()
    await refreshDocumentVersions()
  })
}

/** 软删除一个非当前激活版本，保留历史记录但禁止再次激活。 */
function deleteKnowledgeVersion(version: KnowledgeDocumentVersion) {
  if (!canCreateDocument() || !selectedVersionPanelDocument.value) return
  const document = selectedVersionPanelDocument.value
  if (!window.confirm(`确认删除 v${version.versionNo}？当前激活版本不能删除，删除后该版本不能再回滚激活。`)) return

  safeRun(async () => {
    await deleteDocumentVersion(document.id, version.id)
    await refreshDocumentVersions()
  })
}

/** 判断知识文档是否允许上传新版本。 */
function canUploadDocumentVersion(document: KnowledgeDocument) {
  return canCreateDocument() && document.status === 'ACTIVE'
}

/** 判断知识文档是否允许停用。 */
function canDeactivateKnowledgeDocument(document: KnowledgeDocument) {
  return canCreateDocument() && document.status === 'ACTIVE'
}

/** 判断知识文档是否允许重新启用。 */
function canActivateKnowledgeDocument(document: KnowledgeDocument) {
  return canCreateDocument() && document.status === 'INACTIVE'
}

/** 停用知识文档，使其不再参与知识库检索。 */
function deactivateKnowledgeDocument(document: KnowledgeDocument) {
  if (!canDeactivateKnowledgeDocument(document)) return
  if (!window.confirm(`确认停用「${document.title}」？停用后该文档不会参与知识库检索。`)) return

  safeRun(async () => {
    await deactivateDocument(document.id)
    await refreshKnowledgeDocuments()
    if (selectedVersionPanelDocument.value?.id === document.id) {
      await refreshDocumentVersions()
    }
  })
}

/** 重新启用知识文档，使当前激活版本恢复参与检索。 */
function activateKnowledgeDocument(document: KnowledgeDocument) {
  if (!canActivateKnowledgeDocument(document)) return
  if (!window.confirm(`确认启用「${document.title}」？启用后当前版本会恢复参与知识库检索。`)) return

  safeRun(async () => {
    await activateDocument(document.id)
    await refreshKnowledgeDocuments()
    if (selectedVersionPanelDocument.value?.id === document.id) {
      await refreshDocumentVersions()
    }
  })
}


/** 物理清理已软删除的知识文档。 */
function purgeKnowledgeDocument(document: KnowledgeDocument) {
  if (!canCreateDocument()) return
  if (!window.confirm(`确认物理清理「${document.title}」？该操作会删除主文档、全部版本、切片、向量和原文件，且不可恢复。`)) return

  safeRun(async () => {
    await purgeDocument(document.id)
    await refreshKnowledgeDocuments()
  })
}
/** 软删除知识文档，并让其全部历史版本不再可用。 */
function deleteKnowledgeDocument(document: KnowledgeDocument) {
  if (!canCreateDocument()) return
  if (!window.confirm(`确认删除「${document.title}」？删除后该文档会从列表移除，全部历史版本也不能再被激活。`)) return

  safeRun(async () => {
    await deleteDocument(document.id)
    await refreshKnowledgeDocuments()
    if (selectedVersionPanelDocument.value?.id === document.id) {
      closeDocumentVersions()
    }
    if (selectedVersionDocument.value?.id === document.id) {
      cancelDocumentVersionUpload()
    }
  })
}

/** 将知识文档状态转换为页面展示文案。 */
function documentStatusLabel(status: string) {
  const labels: Record<string, string> = {
    ACTIVE: '启用中',
    INACTIVE: '已停用',
    UPLOADED: '已上传',
    DRAFT: '草稿',
    INDEX_FAILED: '索引失败',
    DELETED: '已删除'
  }
  return labels[status] ?? status
}

/** 判断版本是否是当前文档的激活版本。 */
function isActiveDocumentVersion(version: KnowledgeDocumentVersion) {
  return selectedVersionPanelDocument.value?.activeVersionId === version.id
}



/** 判断版本是否允许物理清理。 */
function canPurgeDocumentVersion(version: KnowledgeDocumentVersion) {
  return canCreateDocument()
    && !isActiveDocumentVersion(version)
    && version.status === 'DELETED'
}
/** 判断版本是否允许重试索引。 */
function canRetryDocumentVersionIndex(version: KnowledgeDocumentVersion) {
  return canCreateDocument()
    && selectedVersionPanelDocument.value?.status !== 'INACTIVE'
    && version.status === 'INDEX_FAILED'
}

/** 判断版本是否可以被手动激活。 */
function canActivateDocumentVersion(version: KnowledgeDocumentVersion) {
  return canCreateDocument()
    && selectedVersionPanelDocument.value?.status === 'ACTIVE'
    && !isActiveDocumentVersion(version)
    && (version.status === 'INDEXED' || version.status === 'ARCHIVED')
}

/** 判断版本是否可以被软删除。 */
function canDeleteDocumentVersion(version: KnowledgeDocumentVersion) {
  return canCreateDocument()
    && selectedVersionPanelDocument.value?.status === 'ACTIVE'
    && !isActiveDocumentVersion(version)
    && version.status !== 'DELETED'
}

/** 将知识文档版本状态转换为页面展示文案。 */
function versionStatusLabel(status: string) {
  const labels: Record<string, string> = {
    DRAFT: '草稿',
    INDEXING: '索引中',
    INDEXED: '当前可用',
    ARCHIVED: '已归档',
    INDEX_FAILED: '索引失败',
    DELETED: '已删除'
  }
  return labels[status] ?? status
}

function nextTicketStatuses(status: string) {
  const transitions: Record<string, string[]> = {
    OPEN: ['IN_PROGRESS', 'CLOSED'],
    IN_PROGRESS: ['RESOLVED', 'OPEN'],
    RESOLVED: ['CLOSED', 'IN_PROGRESS'],
    CLOSED: []
  }
  return transitions[status] ?? []
}

function statusLabel(status: string) {
  const labels: Record<string, string> = {
    OPEN: '待处理',
    IN_PROGRESS: '处理中',
    RESOLVED: '已解决',
    CLOSED: '已关闭'
  }
  return labels[status] ?? status
}

function agentRunStatusLabel(status: string) {
  const labels: Record<string, string> = {
    PENDING: '排队中',
    RUNNING: '运行中',
    WAITING_FOR_HUMAN: '等待人工确认',
    COMPLETED: '已完成',
    FAILED: '失败'
  }
  return labels[status] ?? (status || '未开始')
}

/** 根据当前权限和工单状态判断 ticket 是否可指派，返回布尔值。 */
function canAssignTicket(ticket: Ticket) {
  return ticket.canAssign && access.value?.permissions.includes('ticket:assign')
}

/** 按 ticket 和 mode 展开指派表单或历史列表，同一入口再次点击收起，无返回值。 */
function toggleTicketPanel(ticket: Ticket, mode: 'assign' | 'history') {
  if (loading.value || (mode === 'assign' && !canAssignTicket(ticket))) return
  const current = ticketPanel.value
  ticketPanel.value = null
  nextAssigneeId.value = null
  if (current?.id === ticket.id && current.mode === mode) return

  safeRun(async () => {
    try {
      // 只请求本次需要的数据。刷新列表或切换账号后不使用旧行的请求结果。
      const assignees = mode === 'assign' ? await listTicketAssignees(ticket.id) : []
      const events = mode === 'history' ? await listTicketEvents(ticket.id) : []
      if (activeView.value === 'tickets' && tickets.value.includes(ticket)) {
        ticketPanel.value = { id: ticket.id, mode, assignees, events }
      }
    } catch (err) {
      if (err instanceof ApiError && [403, 404].includes(err.status)) await loadTicketPage()
      throw err
    }
  })
}

/** 提交 ticket 的指派选择，沿用工单写入后的刷新和错误处理，无返回值。 */
function submitAssignment(ticket: Ticket) {
  const id = nextAssigneeId.value
  if (loading.value || !canAssignTicket(ticket) || !id || ticketPanel.value?.id !== ticket.id) return
  runTicketWrite(async () => {
    await assignTicket(ticket.id, id, ticket.version)
  })
}

/** 将事件 event 的状态码或处理人快照转换为前后对照文字。 */
function ticketEventDetail(event: TicketEvent) {
  const status = event.eventType === 'CREATED' || event.eventType === 'STATUS_CHANGED'
  const after = status ? statusLabel(event.toValue) : event.toValue
  if (!event.fromValue) return after
  const before = status ? statusLabel(event.fromValue) : event.fromValue
  return `${before} → ${after}`
}

/** 按用户看到的工单 ticket 提交目标状态 status，冲突后只刷新，不自动重试。无返回值。 */
function changeTicketStatus(ticket: Ticket, status: string) {
  if (!canUpdateTicket(ticket)) return
  runTicketWrite(async () => {
    await updateTicketStatus(ticket.id, status, ticket.version)
  })
}

function buildAgentTicketTitle() {
  const normalized = message.value.trim().replace(/\s+/g, ' ')
  if (!normalized) return 'Agent 建议人工介入'
  return normalized.length > 32 ? `${normalized.slice(0, 32)}...` : normalized
}

function buildAgentTicketDescription(result: AgentChatResponse) {
  const steps = result.steps.length > 0 ? result.steps.map((step, index) => `${index + 1}. ${step}`).join('\n') : '无'
  const citations = result.citations.length > 0 ? result.citations.join('\n') : '无'
  const attachments = result.attachments.length > 0
    ? result.attachments.map(formatAttachmentDescription).join('\n')
    : '无'

  return [
    '来源：Agent 工作台',
    '',
    '用户问题：',
    message.value,
    '',
    'Agent 回答：',
    result.answer,
    '',
    '执行轨迹：',
    steps,
    '',
    '引用来源：',
    citations,
    '',
    '参考附件：',
    attachments
  ].join('\n')
}

/** 根据历史 run 构造工单标题。 */
function buildHistoryTicketTitle(run: AgentRunHistoryItem) {
  const normalized = run.userMessage.trim().replace(/\s+/g, ' ')
  if (!normalized) return '历史 Agent 建议人工介入'
  return normalized.length > 32 ? `${normalized.slice(0, 32)}...` : normalized
}

/** 根据历史 run 构造工单描述，保留当时的回答、步骤和引用。 */
function buildHistoryTicketDescription(run: AgentRunHistoryItem) {
  const steps = run.steps.length > 0 ? run.steps.map((step, index) => `${index + 1}. ${step}`).join('\n') : '无'
  const citations = run.citations.length > 0 ? run.citations.join('\n') : '无'
  const attachments = run.attachments.length > 0
    ? run.attachments.map(formatAttachmentDescription).join('\n')
    : '无'

  return [
    '来源：Agent 历史记录',
    `Run ID：${run.runId}`,
    `会话 ID：${run.conversationId}`,
    '',
    '用户问题：',
    run.userMessage,
    '',
    'Agent 回答：',
    run.answer || run.errorMessage || '无',
    '',
    '执行轨迹：',
    steps,
    '',
    '引用来源：',
    citations,
    '',
    '参考附件：',
    attachments
  ].join('\n')
}

function parseCitation(citation: string): ParsedCitation {
  const matched = citation.match(/^knowledge:\/\/document\/([^/]+)\/chunk\/([^?\s]+)(?:\?([^\s]+))?(?:\s+score=([^\s]+))?$/)
  if (!matched) {
    return {
      raw: citation,
      kind: 'raw'
    }
  }

  const params = new URLSearchParams(matched[3] ?? '')
  return {
    raw: citation,
    kind: 'knowledge',
    documentId: matched[1],
    chunkId: matched[2],
    documentTitle: params.get('title') || undefined,
    fileName: params.get('fileName') || undefined,
    sectionTitle: params.get('sectionTitle') || undefined,
    headingPath: params.get('headingPath') || undefined,
    preview: params.get('preview') || undefined,
    score: params.get('score') || matched[4]
  }
}

function citationSectionLabel(citation: ParsedCitation) {
  return citation.headingPath || citation.sectionTitle || ''
}

function displayCitation(citation: string): DisplayCitation {
  const parsed = parseCitation(citation)
  if (parsed.kind === 'knowledge') {
    const title = parsed.documentTitle || parsed.fileName || '知识库来源'
    const location = citationSectionLabel(parsed)
    const description = location || parsed.fileName || `文档 #${parsed.documentId}`
    return {
      raw: parsed.raw,
      icon: 'K',
      title,
      description,
      meta: '知识库'
    }
  }

  return {
    raw: citation,
    icon: 'S',
    title: '外部来源',
    description: citation,
    meta: '来源'
  }
}

function citationDisplayItems(citations: string[]) {
  return citations.map(displayCitation)
}

function createTicketFromAgent() {
  if (!agentResult.value) return
  if (agentRunStatus.value && agentRunStatus.value !== 'COMPLETED') return
  if (!canCreateTicket()) return

  runTicketWrite(async () => {
    const created = await createTicket(buildAgentTicketTitle(), buildAgentTicketDescription(agentResult.value!), 'HIGH')
    createdAgentTicketId.value = created.id
    activeView.value = 'tickets'
  })
}

function createTicketFromHistory(run: AgentRunHistoryItem) {
  if (!canCreateTicket() || createdHistoryTicketIds.value[run.runId]) return

  runTicketWrite(async () => {
    const created = await createTicket(buildHistoryTicketTitle(run), buildHistoryTicketDescription(run), 'HIGH')
    createdHistoryTicketIds.value = {
      ...createdHistoryTicketIds.value,
      [run.runId]: created.id
    }
    activeView.value = 'tickets'
  })
}

/** 按运行编号 runId 刷新审计列表，留空查询所有来源，无返回值。 */
function refreshAuditLogs(runId = auditRunId.value.trim()) {
  auditRunId.value = runId
  activeAuditRunId.value = runId
  auditLogs.value = []
  const session = currentUser.value?.sessionId
  safeRun(async () => {
    // 切换账号或筛选条件后，丢弃前一次返回的记录。
    if (!await refreshAccess() || !canViewAudit()) return
    const records = await listAuditLogs(100, runId)
    if (currentUser.value?.sessionId === session && activeAuditRunId.value === runId) {
      auditLogs.value = records
    }
  })
}

function pageTitle() {
  const titles = {
    workspace: 'Agent 工作台',
    knowledge: '知识库管理',
    tickets: '工单流转',
    inbox: '站内信',
    audit: '审计日志'
  }
  return titles[activeView.value]
}

function formatDateTime(value: string) {
  return new Date(value).toLocaleString()
}

function formatFileSize(value?: number | null) {
  if (!value) return '-'
  if (value < 1024) return `${value} B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`
  return `${(value / 1024 / 1024).toFixed(1)} MB`
}

/** 判断本地待上传文件的模态，用于上传前附件列表展示。 */
function selectedFileModalityLabel(file: File) {
  const type = file.type.toLowerCase()
  const name = file.name.toLowerCase()
  if (type.startsWith('image/') || /\.(png|jpe?g|webp)$/.test(name)) return '图片'
  if (type.startsWith('audio/') || /\.(mp3|wav|m4a)$/.test(name)) return '音频'
  if (type.startsWith('video/') || /\.(mp4|webm|mov|avi)$/.test(name)) return '视频'
  if (type.startsWith('text/') || /\.(txt|md|csv)$/.test(name)) return '文本'
  return '文档'
}

type AttachmentModalityLike = {
  modality?: string | null
}

type AttachmentStatusLike = AttachmentModalityLike & {
  status?: string | null
  errorMessage?: string | null
}

type DownloadableAttachment = AttachmentModalityLike & {
  fileName?: string | null
  contentType?: string | null
  objectKey?: string | null
}

/** 将后端附件模态转换为前端展示文案。 */
function attachmentModalityLabel(attachment: AttachmentModalityLike) {
  const modality = (attachment.modality || '').toLowerCase()
  const labels: Record<string, string> = {
    image: '图片',
    text: '文本',
    document: '文档',
    audio: '音频',
    video: '视频'
  }
  return labels[modality] || '附件'
}

/** 将附件处理状态转换为前端展示文案。 */
function attachmentStatusLabel(attachment: AttachmentStatusLike) {
  const status = (attachment.status || '').toLowerCase()
  if (attachment.errorMessage) return `处理失败：${attachment.errorMessage}`
  const labels: Record<string, string> = {
    parsed: '已解析',
    truncated: '已截断',
    image_ready: '图片直传',
    image_ocr_ready: '图片文字已识别',
    image_ocr_empty: '未识别出文字',
    image_ocr_failed: 'OCR 失败',
    audio_ready: '音频已接收',
    audio_transcribed: '音频已转写',
    audio_transcript_empty: '未识别到语音',
    audio_transcript_failed: 'ASR 失败',
    video_ready: '视频已接收',
    video_audio_transcribed: '视频音频已转写',
    video_audio_empty: '视频未识别到语音',
    video_audio_failed: '视频音频处理失败',
    parse_failed: '解析失败',
    unavailable: '不可用',
    unknown: '已接收'
  }
  return labels[status] || labels.unknown
}

/** 返回附件状态样式类名，突出截断或失败状态。 */
function attachmentStatusClass(attachment: AttachmentStatusLike) {
  const status = (attachment.status || '').toLowerCase()
  if (attachment.errorMessage || status.includes('failed') || status === 'unavailable') return 'is-error'
  if (status === 'truncated' || status === 'image_ocr_empty' || status === 'audio_transcript_empty' || status === 'video_audio_empty') return 'is-warning'
  if (status === 'image_ready' || status === 'image_ocr_ready') return 'is-image'
  if (status === 'audio_ready' || status === 'audio_transcribed' || status === 'video_ready' || status === 'video_audio_transcribed') return 'is-ok'
  return 'is-ok'
}

/** 构造附件元数据展示文本，供结果面板、历史记录和工单描述复用。 */
function formatAttachmentDescription(attachment: AgentRunAttachment) {
  const parts = [
    attachment.fileName,
    formatFileSize(attachment.fileSize),
    attachmentModalityLabel(attachment),
    attachmentStatusLabel(attachment)
  ]
  const derivedCount = attachment.derivedAttachments?.length || 0
  if (derivedCount > 0) {
    parts.push(`派生资源 ${derivedCount}`)
  }
  if (attachment.truncated && !parts.includes('已截断')) {
    parts.push('已截断')
  }
  return parts.filter(Boolean).join(' · ')
}

/** 判断附件是否有可下载的对象存储 key。 */
function canDownloadAttachment(attachment: DownloadableAttachment) {
  return Boolean(attachment.objectKey)
}

/** 读取附件文件名的小写扩展名，用于补齐不可靠 MIME 类型。 */
function attachmentExtension(attachment: DownloadableAttachment) {
  const fileName = (attachment.fileName || '').toLowerCase()
  const dotIndex = fileName.lastIndexOf('.')
  return dotIndex >= 0 ? fileName.slice(dotIndex) : ''
}

/** 判断附件是否是 PDF，兼容 MIME 和文件名后缀。 */
function isPdfAttachment(attachment: DownloadableAttachment) {
  const contentType = (attachment.contentType || '').toLowerCase()
  return contentType === 'application/pdf' || attachmentExtension(attachment) === '.pdf'
}

/** 判断附件是否是浏览器不能原生渲染、但后端可解析成文本的 Office 文档。 */
function canTextPreviewAttachment(attachment: DownloadableAttachment) {
  const contentType = (attachment.contentType || '').toLowerCase()
  const extension = attachmentExtension(attachment)
  return extension === '.docx'
    || contentType === 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
}

/** 判断附件是否适合直接交给浏览器预览；不适合时仍可下载。 */
function canPreviewAttachment(attachment: DownloadableAttachment) {
  const contentType = (attachment.contentType || '').toLowerCase()
  const extension = attachmentExtension(attachment)
  return contentType.startsWith('image/')
    || contentType.startsWith('audio/')
    || contentType.startsWith('video/')
    || contentType.startsWith('text/')
    || ['.txt', '.md', '.csv'].includes(extension)
    || isPdfAttachment(attachment)
}

/** 判断附件是否是图片资源，兼容 MIME、模态和文件名后缀三种来源。 */
function isImageAttachment(attachment: DownloadableAttachment) {
  const contentType = (attachment.contentType || '').toLowerCase()
  const modality = (attachment.modality || '').toLowerCase()
  const fileName = (attachment.fileName || '').toLowerCase()
  return contentType.startsWith('image/')
    || modality === 'image'
    || /\.(png|jpe?g|webp|gif|bmp|svg)$/i.test(fileName)
}

/** 判断附件是否适合在消息气泡里直接内嵌展示。 */
function canInlinePreviewAttachment(attachment: DownloadableAttachment) {
  return Boolean(attachment.objectKey) && isImageAttachment(attachment)
}

/** 生成附件预览缓存 key，避免不同 run 的同名附件互相覆盖。 */
function attachmentPreviewKey(runId: number | null, attachment: DownloadableAttachment) {
  return runId && attachment.objectKey ? `${runId}:${attachment.objectKey}` : ''
}

/** 读取已经加载到浏览器内存中的附件预览地址。 */
function attachmentPreviewUrl(runId: number | null, attachment: DownloadableAttachment) {
  const key = attachmentPreviewKey(runId, attachment)
  return key ? attachmentPreviewUrls.value[key] || '' : ''
}

/** 预加载单个图片附件，供聊天历史直接展示原图。 */
async function preloadAttachmentPreview(runId: number | null, attachment: DownloadableAttachment) {
  const key = attachmentPreviewKey(runId, attachment)
  if (!key || attachmentPreviewUrls.value[key] || !canInlinePreviewAttachment(attachment)) return
  const objectKey = attachment.objectKey
  if (!objectKey) return
  try {
    const blob = await downloadAgentRunAttachment(runId!, objectKey)
    attachmentPreviewUrls.value = {
      ...attachmentPreviewUrls.value,
      [key]: URL.createObjectURL(blob)
    }
  } catch {
    // 图片预览失败不影响附件下载和聊天历史展示。
  }
}

/** 预加载一个 run 下适合内嵌展示的原始附件和派生图片。 */
async function preloadAttachmentPreviews(runId: number | null, attachments: AgentRunAttachment[]) {
  await Promise.all(attachments.flatMap((attachment) => [
    preloadAttachmentPreview(runId, attachment),
    ...(attachment.derivedAttachments || []).map((derived) => preloadAttachmentPreview(runId, derived))
  ]))
}

/** 预加载历史消息中的图片附件预览。 */
async function preloadHistoryAttachmentPreviews(runs: AgentRunHistoryItem[]) {
  await Promise.all(runs.map((run) => preloadAttachmentPreviews(run.runId, run.attachments || [])))
}

/** 释放浏览器内存中的附件预览 URL。 */
function clearAttachmentPreviewUrls() {
  Object.values(attachmentPreviewUrls.value).forEach((url) => URL.revokeObjectURL(url))
  attachmentPreviewUrls.value = {}
}
/** 根据附件类型修正 Blob MIME，避免 PDF 等文件因 UNKNOWN 类型被浏览器下载。 */
function normalizePreviewBlob(blob: Blob, attachment: DownloadableAttachment) {
  if (isPdfAttachment(attachment) && blob.type !== 'application/pdf') {
    return new Blob([blob], { type: 'application/pdf' })
  }
  return blob
}

/** 关闭文档文本预览弹层。 */
function closeAttachmentTextPreview() {
  attachmentTextPreview.value = null
}

/** 关闭附件处理详情弹层。 */
function closeAttachmentDetailPanel() {
  attachmentDetailPanel.value = null
  attachmentSegmentImportDialog.value = null
  selectedAttachmentSegmentIds.value = {}
}

/** 打开指定 run 的附件处理详情弹层；首次打开时从后端加载并缓存详情。 */
async function openAttachmentDetailPanel(runId: number | null, attachment: DownloadableAttachment) {
  if (!runId) return
  attachmentDetailPanel.value = {
    runId,
    selectedObjectKey: attachment.objectKey || '',
    attachments: attachmentDetailCache.value[runId] || [],
    loading: true,
    error: ''
  }

  try {
    const details = attachmentDetailCache.value[runId] || await listAgentRunAttachmentDetails(runId)
    attachmentDetailCache.value = {
      ...attachmentDetailCache.value,
      [runId]: details
    }
    attachmentDetailPanel.value = {
      runId,
      selectedObjectKey: attachment.objectKey || details[0]?.objectKey || '',
      attachments: details,
      loading: false,
      error: ''
    }
    void preloadDetailAttachmentPreviews(runId, details)
  } catch (detailError) {
    attachmentDetailPanel.value = {
      runId,
      selectedObjectKey: attachment.objectKey || '',
      attachments: attachmentDetailCache.value[runId] || [],
      loading: false,
      error: detailError instanceof Error ? detailError.message : '附件详情加载失败'
    }
  }
}

/** 切换附件详情弹层中当前查看的资源。 */
function selectAttachmentDetail(attachment: AgentRunAttachmentDetailResponse) {
  if (!attachmentDetailPanel.value) return
  attachmentDetailPanel.value = {
    ...attachmentDetailPanel.value,
    selectedObjectKey: attachment.objectKey
  }
}

/** 查询某个原始附件下的派生资源，例如 PDF 页面图或视频关键帧。 */
function derivedAttachmentDetails(parentAttachmentId: number) {
  return attachmentDetailPanel.value?.attachments.filter((attachment) => attachment.parentAttachmentId === parentAttachmentId) ?? []
}

/** 预加载详情弹层中可直接展示的图片资源。 */
async function preloadDetailAttachmentPreviews(runId: number, attachments: AgentRunAttachmentDetailResponse[]) {
  await Promise.all(attachments.map((attachment) => preloadAttachmentPreview(runId, attachment)))
}

/** 将持久化附件资源来源转换为前端展示文案。 */
function attachmentDetailSourceLabel(attachment: AgentRunAttachmentDetailResponse) {
  const source = (attachment.source || '').toLowerCase()
  if (attachment.sourceType === 'ORIGINAL') return '原始附件'
  if (source === 'video_frame') return `视频帧 ${attachment.sourceIndex ?? '-'}${attachment.timestampSeconds == null ? '' : ` · ${attachment.timestampSeconds.toFixed(1)}s`}`
  if (source === 'pdf_page_vision') return `PDF 页面图 ${attachment.sourceIndex ?? '-'}`
  return source || '派生资源'
}

/** 将附件文本片段类型转换为前端展示文案。 */
function attachmentSegmentTypeLabel(type: string) {
  const labels: Record<string, string> = {
    parsed_text: '文档解析文本',
    ocr_text: 'OCR 识别文本',
    asr_transcript: 'ASR 转写文本',
    vision_summary: '视觉摘要'
  }
  return labels[type] || type || '处理文本'
}

/** 拼接附件文本片段的页码、时间戳和置信度等定位信息。 */
function attachmentSegmentMeta(segment: { pageNumber?: number | null; timestampStartSeconds?: number | null; timestampEndSeconds?: number | null; confidence?: number | null }) {
  const parts: string[] = []
  if (segment.pageNumber != null) parts.push(`第 ${segment.pageNumber} 页`)
  if (segment.timestampStartSeconds != null || segment.timestampEndSeconds != null) {
    parts.push(`${segment.timestampStartSeconds ?? 0}s - ${segment.timestampEndSeconds ?? '-'}s`)
  }
  if (segment.confidence != null) parts.push(`置信度 ${segment.confidence.toFixed(2)}`)
  return parts.join(' · ')
}

/** 判断附件文本片段是否已经导入或正在导入，避免重复操作。 */
function isAttachmentSegmentImportLocked(segment: AgentAttachmentSegmentResponse) {
  return Boolean(importingAttachmentSegmentIds.value[segment.id])
    || Boolean(segment.imported)
    || Boolean(importedAttachmentSegmentDocumentIds.value[segment.id])
}

/** 返回附件文本片段已导入的知识文档 ID，优先使用后端持久化关系。 */
function importedAttachmentSegmentDocumentId(segment: AgentAttachmentSegmentResponse) {
  return segment.importedDocumentId || importedAttachmentSegmentDocumentIds.value[segment.id] || null
}

/** 返回附件文本片段已导入的展示文案。 */
function importedAttachmentSegmentLabel(segment: AgentAttachmentSegmentResponse) {
  const documentId = importedAttachmentSegmentDocumentId(segment)
  const versionId = segment.importedDocumentVersionId
  if (documentId && versionId) return `已导入 #${documentId} / v${versionId}`
  if (documentId) return `已导入 #${documentId}`
  return '已导入'
}

/** 切换附件文本片段的批量导入选择状态。 */
function toggleAttachmentSegmentSelection(segment: AgentAttachmentSegmentResponse) {
  if (isAttachmentSegmentImportLocked(segment)) return
  selectedAttachmentSegmentIds.value = {
    ...selectedAttachmentSegmentIds.value,
    [segment.id]: !selectedAttachmentSegmentIds.value[segment.id]
  }
}

/** 返回当前附件详情中已选择且可导入的文本片段。 */
function selectedSegmentsForAttachment(attachment: AgentRunAttachmentDetailResponse) {
  return attachment.segments.filter((segment) => selectedAttachmentSegmentIds.value[segment.id] && !isAttachmentSegmentImportLocked(segment))
}

/** 返回当前附件下所有未被锁定的可导入文本片段。 */
function importableSegmentsForAttachment(attachment: AgentRunAttachmentDetailResponse) {
  return attachment.segments.filter((segment) => !isAttachmentSegmentImportLocked(segment))
}

/** 判断当前附件是否适合整体导入，避免部分片段已导入时重复导入。 */
function canImportWholeAttachment(attachment: AgentRunAttachmentDetailResponse) {
  return canCreateDocument()
    && attachment.segments.length > 0
    && importableSegmentsForAttachment(attachment).length === attachment.segments.length
}

/** 根据导入范围生成默认知识文档标题。 */
function defaultAttachmentImportTitle(attachment: AgentRunAttachmentDetailResponse, segments: AgentAttachmentSegmentResponse[]) {
  if (segments.length === 1) {
    return `附件片段：${attachment.fileName} / ${attachmentSegmentTypeLabel(segments[0].segmentType)}`
  }
  return `附件片段合集：${attachment.fileName} 等 ${segments.length} 段`
}

/** 根据完整附件生成默认知识文档标题。 */
function defaultWholeAttachmentImportTitle(attachment: AgentRunAttachmentDetailResponse) {
  return `附件：${attachment.fileName}`
}

/** 返回附件片段追加新版本时默认选中的知识文档 ID。 */
function defaultAttachmentImportTargetDocumentId() {
  return importableKnowledgeDocuments.value[0]?.id ?? null
}

/** 打开附件文本片段导入确认表单，允许用户编辑标题和分类。 */
function openAttachmentSegmentImportDialog(
  runId: number,
  attachment: AgentRunAttachmentDetailResponse,
  segments: AgentAttachmentSegmentResponse[]
) {
  const importableSegments = segments.filter((segment) => !isAttachmentSegmentImportLocked(segment))
  if (!canCreateDocument() || importableSegments.length === 0) return
  attachmentSegmentImportDialog.value = {
    runId,
    attachmentId: null,
    attachmentFileName: attachment.fileName,
    mode: 'DOCUMENT',
    targetDocumentId: null,
    title: defaultAttachmentImportTitle(attachment, importableSegments),
    category: 'Agent附件',
    segments: importableSegments,
    submitting: false,
    error: ''
  }
}

/** 打开附件整体导入确认表单，默认导入该附件下所有文本片段。 */
function openWholeAttachmentImportDialog(runId: number, attachment: AgentRunAttachmentDetailResponse) {
  const segments = importableSegmentsForAttachment(attachment)
  if (!canImportWholeAttachment(attachment) || segments.length === 0) return
  attachmentSegmentImportDialog.value = {
    runId,
    attachmentId: attachment.id,
    attachmentFileName: attachment.fileName,
    mode: 'DOCUMENT',
    targetDocumentId: null,
    title: defaultWholeAttachmentImportTitle(attachment),
    category: 'Agent附件',
    segments,
    submitting: false,
    error: ''
  }
}

/** 关闭附件文本片段导入确认表单。 */
function closeAttachmentSegmentImportDialog() {
  attachmentSegmentImportDialog.value = null
}

/** 切换附件片段导入模式，并在追加版本模式下预选一个可用知识文档。 */
function setAttachmentSegmentImportMode(mode: AttachmentImportMode) {
  const dialog = attachmentSegmentImportDialog.value
  if (!dialog || dialog.submitting) return
  attachmentSegmentImportDialog.value = {
    ...dialog,
    mode,
    targetDocumentId: mode === 'VERSION'
      ? dialog.targetDocumentId || defaultAttachmentImportTargetDocumentId()
      : null
  }
}

/** 判断当前附件片段导入表单是否满足提交条件。 */
function canSubmitAttachmentSegmentImportDialog() {
  const dialog = attachmentSegmentImportDialog.value
  if (!dialog || dialog.submitting || dialog.segments.length === 0) return false
  if (dialog.mode === 'VERSION') {
    return Boolean(dialog.targetDocumentId)
  }
  return Boolean(dialog.title.trim() && dialog.category.trim())
}

/** 构造附件片段导入知识库的请求体。 */
function buildAttachmentSegmentImportRequest(segmentIds: number[]): ImportAttachmentSegmentRequest {
  const dialog = attachmentSegmentImportDialog.value
  if (!dialog) return {}
  return {
    title: dialog.title,
    category: dialog.category,
    segmentIds,
    targetDocumentId: dialog.mode === 'VERSION' ? dialog.targetDocumentId : null
  }
}

/** 提交附件文本片段导入请求，并记录导入后的知识文档 ID。 */
async function submitAttachmentSegmentImportDialog() {
  const dialog = attachmentSegmentImportDialog.value
  if (!dialog || !canSubmitAttachmentSegmentImportDialog()) return
  const segmentIds = dialog.segments.map((segment) => segment.id)
  importingAttachmentSegmentIds.value = {
    ...importingAttachmentSegmentIds.value,
    ...Object.fromEntries(segmentIds.map((segmentId) => [segmentId, true]))
  }
  error.value = ''
  attachmentSegmentImportDialog.value = {
    ...dialog,
    submitting: true,
    error: ''
  }
  try {
    const response = dialog.attachmentId != null
      ? await importAgentAttachmentToKnowledge(dialog.runId, dialog.attachmentId, buildAttachmentSegmentImportRequest(segmentIds))
      : segmentIds.length === 1
        ? await importAgentAttachmentSegmentToKnowledge(dialog.runId, segmentIds[0], buildAttachmentSegmentImportRequest(segmentIds))
        : await importAgentAttachmentSegmentsToKnowledge(dialog.runId, buildAttachmentSegmentImportRequest(segmentIds))
    importedAttachmentSegmentDocumentIds.value = {
      ...importedAttachmentSegmentDocumentIds.value,
      ...Object.fromEntries(segmentIds.map((segmentId) => [segmentId, response.documentId]))
    }
    selectedAttachmentSegmentIds.value = {
      ...selectedAttachmentSegmentIds.value,
      ...Object.fromEntries(segmentIds.map((segmentId) => [segmentId, false]))
    }
    documents.value = await listDocuments()
    if (attachmentDetailPanel.value) {
      const details = await listAgentRunAttachmentDetails(dialog.runId)
      attachmentDetailCache.value = {
        ...attachmentDetailCache.value,
        [dialog.runId]: details
      }
      attachmentDetailPanel.value = {
        ...attachmentDetailPanel.value,
        attachments: details
      }
    }
    attachmentSegmentImportDialog.value = null
  } catch (importError) {
    const message = importError instanceof Error ? importError.message : '附件片段导入知识库失败'
    error.value = message
    if (attachmentSegmentImportDialog.value) {
      attachmentSegmentImportDialog.value = {
        ...attachmentSegmentImportDialog.value,
        submitting: false,
        error: message
      }
    }
  } finally {
    importingAttachmentSegmentIds.value = {
      ...importingAttachmentSegmentIds.value,
      ...Object.fromEntries(segmentIds.map((segmentId) => [segmentId, false]))
    }
  }
}

/** 打开或下载历史 run 附件，使用 fetch 保留 X-Session-Id 鉴权头。 */
async function openRunAttachment(runId: number | null, attachment: DownloadableAttachment, forceDownload = false) {
  if (!runId || !attachment.objectKey) return
  try {
    if (!forceDownload && canTextPreviewAttachment(attachment)) {
      const content = await previewAgentRunAttachmentText(runId, attachment.objectKey)
      attachmentTextPreview.value = {
        title: attachment.fileName || '文档预览',
        content: content || '文档未解析出可预览文本。'
      }
      return
    }

    const blob = normalizePreviewBlob(await downloadAgentRunAttachment(runId, attachment.objectKey), attachment)
    const blobUrl = URL.createObjectURL(blob)
    const shouldDownload = forceDownload || !canPreviewAttachment(attachment)
    if (shouldDownload) {
      const link = document.createElement('a')
      link.href = blobUrl
      link.download = attachment.fileName || 'attachment'
      document.body.appendChild(link)
      link.click()
      link.remove()
      window.setTimeout(() => URL.revokeObjectURL(blobUrl), 1000)
      return
    }
    window.open(blobUrl, '_blank', 'noopener,noreferrer')
    window.setTimeout(() => URL.revokeObjectURL(blobUrl), 60_000)
  } catch (downloadError) {
    error.value = downloadError instanceof Error ? downloadError.message : '附件预览失败'
  }
}

/** 派生附件来源展示文案。 */
function derivedAttachmentSourceLabel(attachment: AgentRunDerivedAttachment) {
  const source = (attachment.source || '').toLowerCase()
  if (source === 'video_frame') return `视频帧 ${attachment.index} · ${attachment.timestampSeconds.toFixed(1)}s`
  if (source === 'pdf_page_vision') return `PDF 页面 ${attachment.index}`
  return source || '派生资源'
}

function conversationLabel(conversation: AgentConversation) {
  return conversation.title || conversation.conversationId.replace(/^conversation-/, '').slice(0, 8)
}

function handleUnauthorized() {
  logout()
  error.value = '登录已过期，请重新登录'
}

onMounted(() => {
  window.addEventListener('workpilot:unauthorized', handleUnauthorized)
  document.addEventListener('visibilitychange', refreshUnreadCount)
  unreadTimer = window.setInterval(refreshUnreadCount, 20000)

  const storedUser = readStoredCurrentUser()
  if (!storedUser) return

  currentUser.value = storedUser
  setCurrentSession(storedUser.sessionId)
  safeRun(loadInitialData)
})

onUnmounted(() => {
  window.removeEventListener('workpilot:unauthorized', handleUnauthorized)
  document.removeEventListener('visibilitychange', refreshUnreadCount)
  window.clearInterval(unreadTimer)
  clearAttachmentPreviewUrls()
})
</script>

<template>
  <main v-if="!currentUser" class="login-page">
    <form class="login-panel" @submit.prevent="submitLogin">
      <div class="brand login-brand">
        <span class="brand-mark">W</span>
        <div>
          <strong>WorkPilot</strong>
          <small>Enterprise Agent</small>
        </div>
      </div>

      <h1>登录控制台</h1>
      <p>使用初始化用户进入系统。</p>

      <p v-if="error" class="error">{{ error }}</p>

      <label for="login-username">登录账号</label>
      <input id="login-username" v-model="loginForm.username" autocomplete="username" required />

      <label for="login-password">密码</label>
      <input id="login-password" v-model="loginForm.password" autocomplete="current-password" required type="password" />

      <button class="primary" :disabled="loading" type="submit">{{ loading ? '登录中' : '登录' }}</button>

      <div class="login-users">
        <span>admin / admin123</span>
        <span>operator / operator123</span>
        <span>viewer / viewer123</span>
      </div>
    </form>
  </main>

  <main v-else class="app-shell">
    <aside class="sidebar">
      <div class="brand">
        <span class="brand-mark">W</span>
        <div>
          <strong>WorkPilot</strong>
          <small>Enterprise Agent</small>
        </div>
      </div>

      <nav class="nav">
        <button :class="{ active: activeView === 'workspace' }" @click="activeView = 'workspace'">工作台</button>
        <button :class="{ active: activeView === 'knowledge' }" @click="switchView('knowledge')">知识库</button>
        <button :class="{ active: activeView === 'tickets' }" @click="switchView('tickets')">工单</button>
        <button v-if="canReadTickets()" class="inbox-link" :class="{ active: activeView === 'inbox' }"
                @click="switchView('inbox')">
          站内信
          <span v-if="unreadCount" class="unread-count" :aria-label="`${unreadCount} 条未读`">
            {{ unreadCount > 99 ? '99+' : unreadCount }}
          </span>
        </button>
        <button v-if="canViewAudit()" :class="{ active: activeView === 'audit' }" @click="switchView('audit')">审计日志</button>
      </nav>
      <div v-if="activeView === 'workspace'" class="conversation-rail">
        <div class="conversation-rail-header">
          <span>最近</span>
          <button class="new-chat-button" :disabled="loading || agentRunning || !canRunAgent()" type="button" @click="startNewConversation">新对话</button>
        </div>
        <div v-if="conversations.length > 0" class="conversation-rail-list">
          <button
            v-for="conversation in conversations"
            :key="conversation.conversationId"
            class="conversation-rail-item"
            :class="{ active: conversation.conversationId === conversationId }"
            :disabled="agentRunning"
            type="button"
            @click="selectConversation(conversation.conversationId)"
          >
            <span>{{ conversationLabel(conversation) }}</span>
            <small>{{ formatDateTime(conversation.lastActiveAt || conversation.updatedAt || conversation.createdAt) }}</small>
          </button>
        </div>
        <p v-else class="sidebar-empty">暂无历史会话</p>
      </div>
    </aside>

    <section class="content" :class="{ 'chat-content': activeView === 'workspace' }">
      <header class="topbar">
        <div>
          <h1>{{ pageTitle() }}</h1>
          <p>把问答、工具调用、工单和知识沉淀接进同一个企业流程。</p>
        </div>
        <div class="user-strip">
          <span class="status-dot">{{ loading ? '处理中' : '就绪' }}</span>
          <div class="current-user">
            <strong :title="currentUser.username">{{ access?.displayName || currentUser.displayName || currentUser.username }}</strong>
            <span>{{ access?.roles.join(' / ') }}</span>
          </div>
          <button class="text-button" type="button" @click="logout">退出</button>
        </div>
      </header>

      <p v-if="error" class="error">{{ error }}</p>

      <section v-if="activeView === 'workspace'" class="chat-workspace">
        <header class="chat-header">
          <div>
            <h2>{{ activeConversation ? conversationLabel(activeConversation) : '新对话' }}</h2>
            <span>{{ conversationId || '会话将在首次提问时创建' }}</span>
          </div>
          <button
            class="text-button danger"
            :disabled="loading || agentRunning || !canRunAgent() || !conversationId"
            type="button"
            @click="deleteCurrentConversation"
          >
            删除会话
          </button>
        </header>

        <div class="chat-thread">
          <div v-if="displayedAgentRunHistory.length === 0 && !agentResult" class="chat-empty-state">
            <h2>准备好了，随时开始</h2>
            <p>发送问题、上传附件，Agent 会把回答、引用和执行过程沉淀在当前会话里。</p>
          </div>

          <article v-for="run in displayedAgentRunHistory" :key="run.runId" class="chat-turn">
            <div class="chat-message-row user">
              <div class="chat-message-bubble user">
                <div v-if="run.attachments.length > 0" class="message-attachment-list">
                  <article
                    v-for="attachment in run.attachments"
                    :key="`${run.runId}-${attachment.objectKey || attachment.fileName}`"
                    class="message-attachment-card"
                    :class="{ 'is-clickable': canDownloadAttachment(attachment) }"
                    :role="canDownloadAttachment(attachment) ? 'button' : undefined"
                    :tabindex="canDownloadAttachment(attachment) ? 0 : -1"
                    @click="openRunAttachment(run.runId, attachment)"
                    @keydown.enter.prevent="openRunAttachment(run.runId, attachment)"
                  >
                    <img
                      v-if="attachmentPreviewUrl(run.runId, attachment)"
                      class="message-attachment-image"
                      :src="attachmentPreviewUrl(run.runId, attachment)"
                      :alt="attachment.fileName"
                    />
                    <div v-else class="message-attachment-file">
                      <span class="attachment-icon">{{ attachmentModalityLabel(attachment).slice(0, 1) }}</span>
                      <div>
                        <strong>{{ attachment.fileName }}</strong>
                        <small>{{ formatFileSize(attachment.fileSize) }} · {{ attachmentModalityLabel(attachment) }} · {{ attachmentStatusLabel(attachment) }}</small>
                      </div>
                    </div>
                    <div v-if="attachment.derivedAttachments?.length" class="derived-attachment-list compact">
                      <button
                        v-for="derived in attachment.derivedAttachments"
                        :key="`${attachment.objectKey}-${derived.objectKey}`"
                        class="derived-attachment-chip"
                        type="button"
                        @click.stop="openRunAttachment(run.runId, derived)"
                      >
                        {{ derivedAttachmentSourceLabel(derived) }}
                      </button>
                    </div>
                    <button
                      class="message-attachment-detail-button"
                      type="button"
                      @click.stop="openAttachmentDetailPanel(run.runId, attachment)"
                    >
                      处理详情
                    </button>
                  </article>
                </div>
                <p>{{ run.userMessage }}</p>
              </div>
            </div>

            <div class="chat-message-row assistant">
              <div class="chat-message-bubble assistant">
                <div class="chat-run-meta">
                  <span class="status-badge">{{ agentRunStatusLabel(run.status) }}</span>
                  <span>#{{ run.runId }}</span>
                  <span>{{ formatDateTime(run.createdAt) }}</span>
                </div>
                <p>{{ run.answer || run.errorMessage || '暂无回答' }}</p>
                <div v-if="run.ticketSuggested && run.status === 'COMPLETED'" class="history-actions inline">
                  <button
                    class="secondary"
                    :disabled="loading || agentRunning || !canCreateTicket() || Boolean(createdHistoryTicketIds[run.runId])"
                    type="button"
                    @click="createTicketFromHistory(run)"
                  >
                    {{ createdHistoryTicketIds[run.runId] ? `已创建工单 #${createdHistoryTicketIds[run.runId]}` : '创建工单' }}
                  </button>
                </div>
                <details v-if="run.steps.length > 0" class="history-details">
                  <summary>执行步骤 {{ run.steps.length }}</summary>
                  <ol class="steps history-steps">
                    <li v-for="step in run.steps" :key="`${run.runId}-${step}`">{{ step }}</li>
                  </ol>
                </details>
                <details v-if="run.citations.length > 0" class="history-details">
                  <summary>引用来源 {{ run.citations.length }}</summary>
                  <div class="citation-list history-citation-list">
                    <article v-for="source in citationDisplayItems(run.citations)" :key="`${run.runId}-${source.raw}`" class="citation-card history-citation-card">
                      <div class="citation-main">
                        <span class="citation-icon">{{ source.icon }}</span>
                        <div>
                          <strong>{{ source.title }}</strong>
                          <span>{{ source.description }}</span>
                        </div>
                      </div>
                      <span class="citation-meta">{{ source.meta }}</span>
                    </article>
                  </div>
                </details>
              </div>
            </div>
          </article>

          <article v-if="agentResult && activeRunId" class="chat-turn active-run">
            <div class="chat-message-row user">
              <div class="chat-message-bubble user">
                <div v-if="agentResult.attachments.length > 0" class="message-attachment-list">
                  <article
                    v-for="attachment in agentResult.attachments"
                    :key="`${activeRunId}-${attachment.objectKey || attachment.fileName}`"
                    class="message-attachment-card"
                    :class="{ 'is-clickable': canDownloadAttachment(attachment) }"
                    :role="canDownloadAttachment(attachment) ? 'button' : undefined"
                    :tabindex="canDownloadAttachment(attachment) ? 0 : -1"
                    @click="openRunAttachment(activeRunId, attachment)"
                    @keydown.enter.prevent="openRunAttachment(activeRunId, attachment)"
                  >
                    <img
                      v-if="attachmentPreviewUrl(activeRunId, attachment)"
                      class="message-attachment-image"
                      :src="attachmentPreviewUrl(activeRunId, attachment)"
                      :alt="attachment.fileName"
                    />
                    <div v-else class="message-attachment-file">
                      <span class="attachment-icon">{{ attachmentModalityLabel(attachment).slice(0, 1) }}</span>
                      <div>
                        <strong>{{ attachment.fileName }}</strong>
                        <small>{{ formatFileSize(attachment.fileSize) }} · {{ attachmentModalityLabel(attachment) }} · {{ attachmentStatusLabel(attachment) }}</small>
                      </div>
                    </div>
                    <button
                      class="message-attachment-detail-button"
                      type="button"
                      @click.stop="openAttachmentDetailPanel(activeRunId, attachment)"
                    >
                      处理详情
                    </button>
                  </article>
                </div>
                <p>{{ activeRunUserMessage || '刚刚发送的问题' }}</p>
              </div>
            </div>
            <div class="chat-message-row assistant">
              <div class="chat-message-bubble assistant">
                <div class="chat-run-meta">
                  <span class="status-badge">{{ agentRunStatusLabel(agentRunStatus) }}</span>
                  <span>#{{ activeRunId }}</span>
                </div>
                <p class="answer" :class="{ 'streaming-answer': agentRunning && agentResult.answer }">
                  {{ agentResult.answer || (agentRunning ? '正在思考...' : '暂无回答') }}
                </p>
                <section
                  v-if="pendingHumanApproval && pendingHumanApproval.conversationId === agentResult.conversationId"
                  class="human-approval-card"
                >
                  <div class="human-approval-header">
                    <div>
                      <span class="status-badge human-approval-badge">人工确认</span>
                      <h3>{{ pendingHumanApproval.message }}</h3>
                    </div>
                    <span class="human-approval-action">{{ pendingHumanApproval.actionType }}</span>
                  </div>
                  <div v-if="pendingHumanApproval.ticketSnapshot" class="ticket-approval-summary">
                    <strong>#{{ pendingHumanApproval.ticketSnapshot.id }} {{ pendingHumanApproval.ticketSnapshot.title }}</strong>
                    <span>当前状态：{{ statusLabel(pendingHumanApproval.ticketSnapshot.status) }}</span>
                    <span>处理人：{{ pendingHumanApproval.ticketSnapshot.assignee || '未指派' }}</span>
                    <span>版本：{{ pendingHumanApproval.ticketSnapshot.version }}</span>
                  </div>
                  <div v-else class="human-approval-meta">
                    <span>Run #{{ pendingHumanApproval.runId || '-' }}</span>
                    <span v-if="pendingHumanApproval.toolCallId">Tool Call：{{ pendingHumanApproval.toolCallId }}</span>
                    <span v-if="pendingHumanApproval.interruptId">Interrupt：{{ pendingHumanApproval.interruptId }}</span>
                  </div>
                  <textarea
                    v-if="pendingHumanApproval.status === 'editing'"
                    v-model="pendingHumanApproval.editedPayloadText"
                    class="human-approval-editor"
                    rows="8"
                  />
                  <strong v-else-if="pendingHumanApproval.ticketSnapshot">
                    目标状态：{{ statusLabel(String(pendingHumanApproval.payload.status)) }}
                  </strong>
                  <pre v-else class="human-approval-payload">{{ formatHumanApprovalPayload(pendingHumanApproval.payload) }}</pre>
                  <p v-if="pendingHumanApproval.error" class="human-approval-error">{{ pendingHumanApproval.error }}</p>
                  <div v-if="pendingHumanApproval.status === 'selected'" class="human-approval-selected">
                    <strong>{{ humanApprovalDecisionLabel(pendingHumanApproval.selectedDecision) }}</strong>
                    <span>{{ agentRunning ? '正在恢复执行...' : '已提交人工确认。' }}</span>
                  </div>
                  <div v-else-if="pendingHumanApproval.status === 'editing'" class="human-approval-actions">
                    <button
                      class="primary"
                      :disabled="agentRunning || !canUseHumanApprovalDecision('edit')"
                      type="button"
                      @click="chooseHumanApprovalDecision('edit')"
                    >
                      编辑后确认
                    </button>
                    <button class="text-button" :disabled="agentRunning" type="button" @click="cancelHumanApprovalEdit">取消编辑</button>
                  </div>
                  <div v-else class="human-approval-actions">
                    <button
                      v-if="canUseHumanApprovalDecision('approve')"
                      class="primary"
                      :disabled="agentRunning"
                      type="button"
                      @click="chooseHumanApprovalDecision('approve')"
                    >
                      确认
                    </button>
                    <button
                      v-if="canUseHumanApprovalDecision('edit')"
                      class="secondary"
                      :disabled="agentRunning"
                      type="button"
                      @click="startHumanApprovalEdit"
                    >
                      编辑
                    </button>
                    <button
                      v-if="canUseHumanApprovalDecision('reject')"
                      class="text-button danger"
                      :disabled="agentRunning"
                      type="button"
                      @click="chooseHumanApprovalDecision('reject')"
                    >
                      拒绝
                    </button>
                  </div>
                </section>
                <div v-if="agentResult.ticketSuggested && agentRunStatus === 'COMPLETED'" class="agent-action">
                  <button
                    class="primary"
                    :disabled="loading || agentRunning || createdAgentTicketId !== null || !canCreateTicket()"
                    @click="createTicketFromAgent"
                  >
                    {{ createdAgentTicketId ? `已创建工单 #${createdAgentTicketId}` : '创建工单' }}
                  </button>
                </div>
                <details v-if="agentResult.steps.length > 0" class="history-details">
                  <summary>执行轨迹 {{ agentResult.steps.length }}</summary>
                  <ol class="steps history-steps">
                    <li v-for="step in agentResult.steps" :key="step">{{ step }}</li>
                  </ol>
                </details>
                <details v-if="agentResult.citations.length > 0" class="history-details">
                  <summary>引用来源 {{ agentResult.citations.length }}</summary>
                  <div class="citation-list history-citation-list">
                    <article v-for="source in citationDisplayItems(agentResult.citations)" :key="source.raw" class="citation-card history-citation-card">
                      <div class="citation-main">
                        <span class="citation-icon">{{ source.icon }}</span>
                        <div>
                          <strong>{{ source.title }}</strong>
                          <span>{{ source.description }}</span>
                        </div>
                      </div>
                      <span class="citation-meta">{{ source.meta }}</span>
                    </article>
                  </div>
                </details>
              </div>
            </div>
          </article>
        </div>

        <form class="chat-composer" @submit.prevent="runAgent">
          <div v-if="agentAttachmentFiles.length > 0" class="composer-attachments">
            <span class="attachment-chip" v-for="file in agentAttachmentFiles" :key="`${file.name}-${file.size}-${file.lastModified}`">
              <strong>{{ file.name }}</strong>
              <small>{{ formatFileSize(file.size) }} · {{ selectedFileModalityLabel(file) }} · 待上传</small>
            </span>
            <button class="text-button" type="button" :disabled="loading || agentRunning" @click="clearAgentAttachments">清空</button>
          </div>
          <div class="composer-box">
            <label class="composer-attach-button" for="agent-attachments">+</label>
            <input
              id="agent-attachments"
              ref="agentAttachmentInput"
              type="file"
              multiple
              accept=".txt,.md,.pdf,.docx,.xlsx,.csv,.png,.jpg,.jpeg,.webp,.mp3,.wav,.m4a,.mp4,.webm,.mov,.avi,image/png,image/jpeg,image/webp,audio/mpeg,audio/wav,audio/mp4,video/mp4,video/webm,video/quicktime,video/x-msvideo"
              :disabled="loading || agentRunning || !canRunAgent()"
              @change="onAgentAttachmentsChanged"
            />
            <textarea id="agent-message" v-model="message" rows="1" placeholder="有问题，尽管问" :disabled="loading || agentRunning || !canRunAgent()" />
            <button class="composer-send-button" :disabled="loading || agentRunning || !canRunAgent()" type="submit">
              {{ agentRunning ? '运行中' : '发送' }}
            </button>
          </div>
          <p v-if="!canRunAgent()" class="permission-note">当前角色只能查看数据，不能运行 Agent。</p>
        </form>
      </section>
      <section v-if="activeView === 'knowledge'" class="page-grid">
        <form v-if="canCreateDocument()" class="panel form-panel" @submit.prevent="submitDocument">
          <h2>上传知识文档</h2>
          <label for="document-title">标题</label>
          <input id="document-title" v-model="documentForm.title" required placeholder="例如：支付系统排障手册" />

          <label for="document-category">分类</label>
          <input id="document-category" v-model="documentForm.category" required placeholder="例如：SRE" />

          <label for="document-file">文件</label>
          <input
            id="document-file"
            ref="documentFileInput"
            accept=".txt,.md,.pdf,.docx,.xlsx,.csv,text/plain,text/markdown,text/csv,application/pdf,application/vnd.openxmlformats-officedocument.wordprocessingml.document,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            required
            type="file"
            @change="onDocumentFileChange"
          />
          <p class="permission-note">当前支持 .txt / .md / .pdf / .docx / .xlsx / .csv，最大 5 MB。上传后会保存原文件并解析文本。</p>

          <button class="primary" :disabled="loading" type="submit">上传并解析</button>
        </form>
        <section v-else class="panel">
          <h2>知识库权限</h2>
          <p class="permission-note">当前角色可以查看知识文档，不能创建新文档。</p>
        </section>
        <section class="panel">
          <div class="section-title">
            <h2>知识文档</h2>
          </div>
          <form
            v-if="selectedVersionDocument && canCreateDocument()"
            class="version-upload-panel"
            @submit.prevent="submitDocumentVersion"
          >
            <div class="version-upload-heading">
              <div>
                <strong>上传新版本</strong>
                <span>{{ selectedVersionDocument.title }} / 文档 #{{ selectedVersionDocument.id }}</span>
              </div>
              <button class="text-button" :disabled="loading" type="button" @click="cancelDocumentVersionUpload">取消</button>
            </div>
            <div class="version-upload-controls">
              <input
                ref="documentVersionFileInput"
                accept=".txt,.md,.pdf,.docx,.xlsx,.csv,text/plain,text/markdown,text/csv,application/pdf,application/vnd.openxmlformats-officedocument.wordprocessingml.document,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                required
                type="file"
                @change="onDocumentVersionFileChange"
              />
              <button class="primary" :disabled="loading" type="submit">上传为新版本</button>
            </div>
            <p class="permission-note">新版本索引成功后会自动成为当前激活版本，旧版本会保留但不再参与检索。</p>
          </form>
          <section v-if="selectedVersionPanelDocument" class="version-list-panel">
            <div class="version-list-header">
              <div>
                <strong>文档详情</strong>
                <span>{{ selectedVersionPanelDocument.title }} / 文档 #{{ selectedVersionPanelDocument.id }}</span>
              </div>
              <div class="table-actions">
                <button class="text-button" :disabled="loading" type="button" @click="refreshDocumentDetail">刷新</button>
                <button class="text-button" :disabled="loading" type="button" @click="closeDocumentVersions">关闭</button>
              </div>
            </div>
            <div class="document-detail-grid">
              <div>
                <span>分类</span>
                <strong>{{ selectedVersionPanelDocument.category }}</strong>
              </div>
              <div>
                <span>状态</span>
                <strong>{{ documentStatusLabel(selectedVersionPanelDocument.status) }}</strong>
              </div>
              <div>
                <span>当前版本</span>
                <strong>{{ versionLabelById(selectedVersionPanelDocument.activeVersionId) }}</strong>
              </div>
              <div>
                <span>文件</span>
                <strong>{{ selectedVersionPanelDocument.fileName || '-' }}</strong>
              </div>
              <div>
                <span>大小</span>
                <strong>{{ formatFileSize(selectedVersionPanelDocument.fileSize) }}</strong>
              </div>
              <div>
                <span>版本数</span>
                <strong>{{ documentVersions.length }}</strong>
              </div>
            </div>
            <div class="version-table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>版本</th>
                    <th>状态</th>
                    <th>文件</th>
                    <th>大小</th>
                    <th>创建时间</th>
                    <th>索引时间</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="version in documentVersions" :key="version.id">
                    <td>
                      v{{ version.versionNo }}
                      <span v-if="isActiveDocumentVersion(version)" class="active-version-tag">当前</span>
                    </td>
                    <td><span class="status-badge">{{ versionStatusLabel(version.status) }}</span></td>
                    <td>{{ version.fileName || '-' }}</td>
                    <td>{{ formatFileSize(version.fileSize) }}</td>
                    <td>{{ version.createdAt ? formatDateTime(version.createdAt) : '-' }}</td>
                    <td>{{ version.indexedAt ? formatDateTime(version.indexedAt) : '-' }}</td>
                    <td>
                      <div class="table-actions">
                        <button
                          class="text-button"
                          :disabled="loading"
                          type="button"
                          @click="selectVersionChunks(version)"
                        >
                          查看片段
                        </button>
                        <button
                          v-if="canRetryDocumentVersionIndex(version)"
                          class="text-button"
                          :disabled="loading"
                          type="button"
                          @click="retryKnowledgeVersionIndex(version)"
                        >
                          重试索引
                        </button>
                        <button
                          v-if="canActivateDocumentVersion(version)"
                          class="text-button"
                          :disabled="loading"
                          type="button"
                          @click="activateKnowledgeVersion(version)"
                        >
                          设为当前版本
                        </button>
                        <button
                          v-if="canPurgeDocumentVersion(version)"
                          class="text-button danger"
                          :disabled="loading"
                          type="button"
                          @click="purgeKnowledgeVersion(version)"
                        >
                          物理清理
                        </button>                        <button
                          v-if="canDeleteDocumentVersion(version)"
                          class="text-button danger"
                          :disabled="loading"
                          type="button"
                          @click="deleteKnowledgeVersion(version)"
                        >
                          删除
                        </button>
                      </div>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <p v-if="documentVersions.length === 0" class="empty">暂无版本记录。</p>
            <p v-for="version in documentVersions.filter((item) => item.indexError)" :key="`version-error-${version.id}`" class="version-error">
              v{{ version.versionNo }} 索引错误：{{ version.indexError }}
            </p>
            <section v-if="documentVersions.length >= 2" class="version-tools-panel">
              <div class="version-tool-heading">
                <strong>版本差异对比</strong>
                <span>按版本切片对齐，查看新增、删除和变更的片段摘要。</span>
              </div>
              <div class="diff-controls">
                <label>
                  <span>基准版本</span>
                  <select v-model.number="diffBaseVersionId">
                    <option v-for="version in documentVersions" :key="`base-${version.id}`" :value="version.id">
                      v{{ version.versionNo }} / {{ versionStatusLabel(version.status) }}
                    </option>
                  </select>
                </label>
                <label>
                  <span>目标版本</span>
                  <select v-model.number="diffTargetVersionId">
                    <option v-for="version in documentVersions" :key="`target-${version.id}`" :value="version.id">
                      v{{ version.versionNo }} / {{ versionStatusLabel(version.status) }}
                    </option>
                  </select>
                </label>
                <button class="primary" :disabled="loading || !diffBaseVersionId || !diffTargetVersionId" type="button" @click="runVersionDiff">
                  对比版本
                </button>
              </div>
              <div v-if="versionDiff" class="diff-result">
                <div class="diff-summary">
                  <span class="diff-stat added">新增 {{ versionDiff.addedCount }}</span>
                  <span class="diff-stat removed">删除 {{ versionDiff.removedCount }}</span>
                  <span class="diff-stat changed">变更 {{ versionDiff.changedCount }}</span>
                  <span class="diff-stat unchanged">未变 {{ versionDiff.unchangedCount }}</span>
                  <span class="muted">{{ versionLabelById(versionDiff.baseVersionId) }}：{{ versionDiff.baseChunkCount }} 个片段 / {{ versionLabelById(versionDiff.targetVersionId) }}：{{ versionDiff.targetChunkCount }} 个片段</span>
                </div>
                <p v-if="visibleVersionDiffItems.length === 0" class="empty">两个版本片段未发现内容差异。</p>
                <div v-else class="diff-list">
                  <article
                    v-for="item in visibleVersionDiffItems"
                    :key="item.key"
                    class="diff-card"
                    :class="diffChangeClass(item.changeType)"
                  >
                    <div class="diff-card-header">
                      <span class="diff-tag">{{ diffChangeLabel(item.changeType) }}</span>
                      <strong>{{ item.headingPath || item.sectionTitle || item.chunkType || '片段' }}</strong>
                      <span class="muted">#{{ item.baseChunkIndex ?? '-' }} -> #{{ item.targetChunkIndex ?? '-' }}</span>
                    </div>
                    <div class="diff-preview-grid">
                      <div>
                        <span>基准</span>
                        <p>{{ item.basePreview || '-' }}</p>
                      </div>
                      <div>
                        <span>目标</span>
                        <p>{{ item.targetPreview || '-' }}</p>
                      </div>
                    </div>
                  </article>
                </div>
              </div>
            </section>
            <section v-if="selectedChunkVersionId" class="chunk-panel">
              <div class="version-tool-heading">
                <strong>{{ selectedChunkVersionLabel() }} 切片内容</strong>
                <span>共 {{ versionChunks.length }} 个片段，展示的是当前版本实际写入知识库的 chunk。</span>
              </div>
              <div class="chunk-list">
                <article v-for="chunk in versionChunks" :key="chunk.id" class="chunk-card">
                  <div class="chunk-card-header">
                    <strong>#{{ chunk.chunkIndex }} {{ chunk.headingPath || chunk.sectionTitle || chunk.chunkType }}</strong>
                    <span>{{ chunk.charCount }} 字 / {{ chunk.embeddingStatus || '-' }}</span>
                  </div>
                  <div class="chunk-meta">
                    <span>类型：{{ chunk.chunkType }}</span>
                    <span>来源：{{ chunk.sourceBlockType || '-' }}</span>
                    <span v-if="chunk.sourceMetadataJson">定位：{{ chunk.sourceMetadataJson }}</span>
                    <span>向量：{{ chunk.vectorId || '-' }}</span>
                    <span>索引：{{ chunk.indexedAt ? formatDateTime(chunk.indexedAt) : '-' }}</span>
                  </div>
                  <details>
                    <summary>查看内容</summary>
                    <p>{{ chunk.content }}</p>
                  </details>
                </article>
              </div>
            </section>
          </section>
          <table>
            <thead>
              <tr>
                <th>ID</th>
                <th>标题</th>
                <th>分类</th>
                <th>当前版本</th>
                <th>类型</th>
                <th>状态</th>
                <th>文件</th>
                <th>大小</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="doc in documents" :key="doc.id">
                <td>{{ doc.id }}</td>
                <td>{{ doc.title }}</td>
                <td>{{ doc.category }}</td>
                <td>{{ doc.activeVersionId ? `#${doc.activeVersionId}` : '-' }}</td>
                <td>{{ doc.contentType }}</td>
                <td><span class="status-badge">{{ documentStatusLabel(doc.status) }}</span></td>
                <td>{{ doc.fileName || '-' }}</td>
                <td>{{ formatFileSize(doc.fileSize) }}</td>
                <td>
                  <div class="table-actions">
                    <button
                      class="text-button"
                      :disabled="loading"
                      type="button"
                      @click="openDocumentVersions(doc)"
                    >
                      详情 / 版本
                    </button>
                    <button
                      v-if="canDeactivateKnowledgeDocument(doc)"
                      class="text-button"
                      :disabled="loading"
                      type="button"
                      @click="deactivateKnowledgeDocument(doc)"
                    >
                      停用
                    </button>
                    <button
                      v-if="canActivateKnowledgeDocument(doc)"
                      class="text-button"
                      :disabled="loading"
                      type="button"
                      @click="activateKnowledgeDocument(doc)"
                    >
                      启用
                    </button>
                    <button
                      v-if="canCreateDocument()"
                      class="text-button danger"
                      :disabled="loading"
                      type="button"
                      @click="deleteKnowledgeDocument(doc)"
                    >
                      删除
                    </button>
                    <button
                      v-if="canUploadDocumentVersion(doc)"
                      class="text-button"
                      :disabled="loading"
                      type="button"
                      @click="startDocumentVersionUpload(doc)"
                    >
                      上传新版本
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <section v-if="deletedDocuments.length > 0" class="deleted-documents-panel">
            <div class="version-list-header">
              <div>
                <strong>已删除文档</strong>
                <span>软删除后的文档不会参与检索，可在这里执行不可恢复的物理清理。</span>
              </div>
            </div>
            <div class="version-table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>ID</th>
                    <th>标题</th>
                    <th>分类</th>
                    <th>文件</th>
                    <th>大小</th>
                    <th>删除时间</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="doc in deletedDocuments" :key="`deleted-${doc.id}`">
                    <td>{{ doc.id }}</td>
                    <td>{{ doc.title }}</td>
                    <td>{{ doc.category }}</td>
                    <td>{{ doc.fileName || '-' }}</td>
                    <td>{{ formatFileSize(doc.fileSize) }}</td>
                    <td>{{ doc.deletedAt ? formatDateTime(doc.deletedAt) : '-' }}</td>
                    <td>
                      <button
                        v-if="canCreateDocument()"
                        class="text-button danger"
                        :disabled="loading"
                        type="button"
                        @click="purgeKnowledgeDocument(doc)"
                      >
                        物理清理
                      </button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>
        </section>
      </section>

      <NotificationInbox v-if="activeView === 'inbox' && canReadTickets()" :unread-count="unreadCount"
                         :busy="loading" @open="openNotifiedTicket" @refresh="refreshUnreadCount" />

      <section v-if="activeView === 'tickets'" class="ticket-page" :class="{ 'page-grid': canCreateTicket() && canReadTickets() }">
        <form v-if="canCreateTicket()" class="panel form-panel" @submit.prevent="submitTicket">
          <h2>新增工单</h2>
          <label for="ticket-title">标题</label>
          <input id="ticket-title" v-model="ticketForm.title" required placeholder="例如：支付失败率升高" />

          <label for="ticket-description">描述</label>
          <textarea
            id="ticket-description"
            v-model="ticketForm.description"
            required
            rows="6"
            placeholder="补充问题背景、影响范围和已知线索"
          />

          <label for="ticket-priority">优先级</label>
          <select id="ticket-priority" v-model="ticketForm.priority">
            <option value="LOW">低</option>
            <option value="MEDIUM">中</option>
            <option value="HIGH">高</option>
            <option value="URGENT">紧急</option>
          </select>

          <template v-if="ticketDepartments.length">
            <label for="ticket-department">负责部门</label>
            <select id="ticket-department" v-model="handlingDeptId">
              <option v-if="!access?.departmentId" :value="null">暂不分配</option>
              <option v-for="department in ticketDepartments" :key="department.id" :value="department.id">
                {{ department.name }}
              </option>
            </select>
          </template>
          <button class="primary" :disabled="loading" type="submit">创建工单</button>
        </form>
        <p v-if="!canReadTickets() && !canCreateTicket()" class="permission-note">当前账号暂无工单权限。</p>

        <section v-if="canReadTickets()" class="panel version-table-wrap ticket-list">
          <div class="section-title">
            <h2>工单列表</h2>
          </div>
          <table class="tickets-table">
            <thead>
              <tr>
                <th>工单</th>
                <th>优先级</th>
                <th>状态</th>
                <th>处理人 / 负责部门</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="!tickets.length">
                <td colspan="5" class="muted">{{ loading ? '加载中…' : '暂无可见工单' }}</td>
              </tr>
              <template v-for="ticket in tickets" :key="ticket.id">
                <tr :id="`ticket-${ticket.id}`" :class="{ 'ticket-expanded': ticketPanel?.id === ticket.id }">
                  <td>{{ ticket.title }}<small>#{{ ticket.id }}</small></td>
                  <td>{{ ticket.priority }}</td>
                  <td><span class="status-badge">{{ statusLabel(ticket.status) }}</span></td>
                  <td :title="ticket.assignee || undefined">
                    {{ ticket.assigneeDisplayName || ticket.assignee || '未指派' }}
                    <small>{{ ticket.handlingDeptName || '无负责部门' }}</small>
                  </td>
                  <td>
                    <div class="table-actions">
                      <button v-if="canAssignTicket(ticket)" class="text-button" :disabled="loading"
                              :aria-expanded="ticketPanel?.id === ticket.id && ticketPanel.mode === 'assign'"
                              @click="toggleTicketPanel(ticket, 'assign')">
                        {{ ticket.assignee ? '转派' : '指派' }}
                      </button>
                      <template v-if="canUpdateTicket(ticket)">
                        <button v-for="status in nextTicketStatuses(ticket.status)" :key="status"
                                class="text-button" :disabled="loading" @click="changeTicketStatus(ticket, status)">
                          {{ statusLabel(status) }}
                        </button>
                      </template>
                      <button class="text-button" :disabled="loading"
                              :aria-expanded="ticketPanel?.id === ticket.id && ticketPanel.mode === 'history'"
                              @click="toggleTicketPanel(ticket, 'history')">处理历史</button>
                    </div>
                  </td>
                </tr>
                <tr v-if="ticketPanel?.id === ticket.id" class="ticket-expanded">
                  <td colspan="5">
                    <template v-if="ticketPanel.mode === 'assign'">
                      <form v-if="ticketPanel.assignees.length" class="ticket-assignment"
                            @submit.prevent="submitAssignment(ticket)">
                        <label :for="`assign-${ticket.id}`">新处理人</label>
                        <select :id="`assign-${ticket.id}`" v-model="nextAssigneeId" required :disabled="loading">
                          <option :value="null" disabled>选择处理人及负责部门</option>
                          <option v-for="person in ticketPanel.assignees" :key="person.id" :value="person.id">
                            {{ person.displayName }} ({{ person.username }}) · {{ person.departmentName || '无负责部门' }}
                          </option>
                        </select>
                        <button class="primary" :disabled="loading || !nextAssigneeId">
                          {{ ticket.assignee ? '确认转派' : '确认指派' }}
                        </button>
                        <button type="button" class="secondary" :disabled="loading" @click="ticketPanel = null">取消</button>
                      </form>
                      <span v-else>当前没有可接手的处理人</span>
                    </template>
                    <ol v-else-if="ticketPanel.events.length" class="ticket-history">
                      <li v-for="event in ticketPanel.events" :key="event.id">
                        <strong>{{ eventNames[event.eventType] }}</strong>
                        <span>{{ ticketEventDetail(event) }}</span>
                        <small>
                          {{ event.actorDisplayName || event.actor }}
                          <span v-if="event.actorDisplayName && event.actorDisplayName !== event.actor">({{ event.actor }})</span>
                          · {{ event.source === 'AGENT' ? 'Agent 代办' : '网页' }} · {{ formatDateTime(event.createdAt) }}
                        </small>
                      </li>
                    </ol>
                    <span v-else>暂无处理记录</span>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </section>
      </section>

      <div v-if="attachmentTextPreview" class="attachment-preview-overlay" @click.self="closeAttachmentTextPreview">
        <section class="attachment-preview-dialog" role="dialog" aria-modal="true" aria-label="附件预览">
          <header class="attachment-preview-header">
            <div>
              <strong>{{ attachmentTextPreview.title }}</strong>
              <span>文本预览</span>
            </div>
            <button class="text-button" type="button" @click="closeAttachmentTextPreview">关闭</button>
          </header>
          <pre class="attachment-preview-content">{{ attachmentTextPreview.content }}</pre>
        </section>
      </div>
      <div v-if="attachmentDetailPanel" class="attachment-preview-overlay" @click.self="closeAttachmentDetailPanel">
        <section class="attachment-detail-dialog" role="dialog" aria-modal="true" aria-label="附件处理详情">
          <header class="attachment-preview-header">
            <div>
              <strong>附件处理详情</strong>
              <span>Run #{{ attachmentDetailPanel.runId }}</span>
            </div>
            <button class="text-button" type="button" @click="closeAttachmentDetailPanel">关闭</button>
          </header>

          <div v-if="attachmentDetailPanel.loading" class="attachment-detail-state">正在加载附件详情...</div>
          <div v-else-if="attachmentDetailPanel.error" class="attachment-detail-state error">{{ attachmentDetailPanel.error }}</div>
          <div v-else-if="attachmentDetailPanel.attachments.length === 0" class="attachment-detail-state">暂无持久化附件详情。</div>
          <div v-else class="attachment-detail-body">
            <aside class="attachment-detail-nav">
              <button
                v-for="attachment in rootAttachmentDetails"
                :key="attachment.id"
                class="attachment-detail-nav-item"
                :class="{ active: selectedAttachmentDetail?.id === attachment.id }"
                type="button"
                @click="selectAttachmentDetail(attachment)"
              >
                <strong>{{ attachment.fileName }}</strong>
                <span>{{ attachmentDetailSourceLabel(attachment) }} · {{ formatFileSize(attachment.fileSize) }}</span>
              </button>
              <div
                v-for="attachment in rootAttachmentDetails"
                :key="`derived-${attachment.id}`"
                class="attachment-detail-derived-group"
              >
                <button
                  v-for="derived in derivedAttachmentDetails(attachment.id)"
                  :key="derived.id"
                  class="attachment-detail-derived-item"
                  :class="{ active: selectedAttachmentDetail?.id === derived.id }"
                  type="button"
                  @click="selectAttachmentDetail(derived)"
                >
                  {{ attachmentDetailSourceLabel(derived) }}
                </button>
              </div>
            </aside>

            <section v-if="selectedAttachmentDetail" class="attachment-detail-main">
              <img
                v-if="attachmentPreviewUrl(attachmentDetailPanel.runId, selectedAttachmentDetail)"
                class="attachment-detail-image"
                :src="attachmentPreviewUrl(attachmentDetailPanel.runId, selectedAttachmentDetail)"
                :alt="selectedAttachmentDetail.fileName"
              />
              <div class="attachment-detail-heading">
                <div>
                  <strong>{{ selectedAttachmentDetail.fileName }}</strong>
                  <span>{{ attachmentDetailSourceLabel(selectedAttachmentDetail) }}</span>
                </div>
                <div class="attachment-detail-heading-actions">
                  <button
                    v-if="canImportWholeAttachment(selectedAttachmentDetail)"
                    class="text-button"
                    type="button"
                    @click="openWholeAttachmentImportDialog(attachmentDetailPanel.runId, selectedAttachmentDetail)"
                  >
                    导入整个附件
                  </button>
                  <button
                    class="text-button"
                    type="button"
                    @click="openRunAttachment(attachmentDetailPanel.runId, selectedAttachmentDetail)"
                  >
                    打开附件
                  </button>
                </div>
              </div>
              <div class="attachment-detail-meta-grid">
                <div>
                  <span>类型</span>
                  <strong>{{ attachmentModalityLabel(selectedAttachmentDetail) }} / {{ selectedAttachmentDetail.contentType }}</strong>
                </div>
                <div>
                  <span>大小</span>
                  <strong>{{ formatFileSize(selectedAttachmentDetail.fileSize) }}</strong>
                </div>
                <div>
                  <span>状态</span>
                  <strong>{{ attachmentStatusLabel(selectedAttachmentDetail) }}</strong>
                </div>
                <div>
                  <span>存储 Key</span>
                  <strong>{{ selectedAttachmentDetail.objectKey }}</strong>
                </div>
              </div>
              <section class="attachment-segment-panel">
                <div class="version-tool-heading">
                  <div>
                    <strong>处理文本片段</strong>
                    <span>展示后端持久化的文档解析、OCR 或 ASR 结果。</span>
                  </div>
                  <button
                    v-if="canCreateDocument() && selectedSegmentsForAttachment(selectedAttachmentDetail).length > 0"
                    class="text-button"
                    type="button"
                    @click="openAttachmentSegmentImportDialog(attachmentDetailPanel.runId, selectedAttachmentDetail, selectedSegmentsForAttachment(selectedAttachmentDetail))"
                  >
                    导入选中 {{ selectedSegmentsForAttachment(selectedAttachmentDetail).length }}
                  </button>
                </div>
                <p v-if="selectedAttachmentDetail.segments.length === 0" class="empty">该资源暂无文本片段。</p>
                <article
                  v-for="segment in selectedAttachmentDetail.segments"
                  :key="segment.id"
                  class="attachment-segment-card"
                >
                  <div class="attachment-segment-header">
                    <div>
                      <strong>{{ attachmentSegmentTypeLabel(segment.segmentType) }}</strong>
                      <span>{{ segment.charCount }} 字</span>
                    </div>
                    <div v-if="canCreateDocument()" class="attachment-segment-actions">
                      <label class="attachment-segment-select">
                        <input
                          type="checkbox"
                          :checked="Boolean(selectedAttachmentSegmentIds[segment.id])"
                          :disabled="isAttachmentSegmentImportLocked(segment)"
                          @change="toggleAttachmentSegmentSelection(segment)"
                        />
                        <span>选中</span>
                      </label>
                      <button
                        class="text-button"
                        type="button"
                        :disabled="isAttachmentSegmentImportLocked(segment)"
                        @click="openAttachmentSegmentImportDialog(attachmentDetailPanel.runId, selectedAttachmentDetail, [segment])"
                      >
                        <template v-if="importedAttachmentSegmentDocumentId(segment)">
                          {{ importedAttachmentSegmentLabel(segment) }}
                        </template>
                        <template v-else-if="importingAttachmentSegmentIds[segment.id]">
                          导入中
                        </template>
                        <template v-else>
                          导入此片段
                        </template>
                      </button>
                    </div>
                  </div>
                  <span v-if="attachmentSegmentMeta(segment)" class="attachment-segment-meta">
                    {{ attachmentSegmentMeta(segment) }}
                  </span>
                  <pre>{{ segment.content }}</pre>
                </article>
              </section>
            </section>
          </div>
        </section>
      </div>
      <div v-if="attachmentSegmentImportDialog" class="attachment-preview-overlay import-dialog-overlay" @click.self="closeAttachmentSegmentImportDialog">
        <form class="attachment-import-dialog" role="dialog" aria-modal="true" aria-label="导入知识库确认" @submit.prevent="submitAttachmentSegmentImportDialog">
          <header class="attachment-preview-header">
            <div>
              <strong>导入知识库</strong>
              <span>{{ attachmentSegmentImportDialog.attachmentFileName }} / {{ attachmentSegmentImportDialog.segments.length }} 个片段</span>
            </div>
            <button class="text-button" type="button" :disabled="attachmentSegmentImportDialog.submitting" @click="closeAttachmentSegmentImportDialog">关闭</button>
          </header>
          <div class="attachment-import-body">
            <div class="attachment-import-mode" aria-label="导入方式">
              <button
                type="button"
                :class="{ active: attachmentSegmentImportDialog.mode === 'DOCUMENT' }"
                :disabled="attachmentSegmentImportDialog.submitting"
                @click="setAttachmentSegmentImportMode('DOCUMENT')"
              >
                创建新文档
              </button>
              <button
                type="button"
                :class="{ active: attachmentSegmentImportDialog.mode === 'VERSION' }"
                :disabled="attachmentSegmentImportDialog.submitting"
                @click="setAttachmentSegmentImportMode('VERSION')"
              >
                追加为新版本
              </button>
            </div>
            <label v-if="attachmentSegmentImportDialog.mode === 'DOCUMENT'">
              <span>知识文档标题</span>
              <input v-model.trim="attachmentSegmentImportDialog.title" required />
            </label>
            <label v-if="attachmentSegmentImportDialog.mode === 'DOCUMENT'">
              <span>分类</span>
              <input v-model.trim="attachmentSegmentImportDialog.category" required />
            </label>
            <label v-if="attachmentSegmentImportDialog.mode === 'VERSION'">
              <span>目标知识文档</span>
              <select v-model="attachmentSegmentImportDialog.targetDocumentId" required>
                <option :value="null" disabled>请选择知识文档</option>
                <option
                  v-for="document in importableKnowledgeDocuments"
                  :key="document.id"
                  :value="document.id"
                >
                  #{{ document.id }} {{ document.title }} / {{ document.category }}
                </option>
              </select>
            </label>
            <p v-if="attachmentSegmentImportDialog.mode === 'VERSION' && importableKnowledgeDocuments.length === 0" class="attachment-import-hint">
              暂无可追加的启用知识文档。
            </p>
            <div class="attachment-import-segments">
              <strong>导入范围</strong>
              <span
                v-for="segment in attachmentSegmentImportDialog.segments"
                :key="segment.id"
              >
                #{{ segment.id }} {{ attachmentSegmentTypeLabel(segment.segmentType) }} · {{ segment.charCount }} 字
              </span>
            </div>
            <p v-if="attachmentSegmentImportDialog.error" class="human-approval-error">{{ attachmentSegmentImportDialog.error }}</p>
          </div>
          <footer class="attachment-import-actions">
            <button class="text-button" type="button" :disabled="attachmentSegmentImportDialog.submitting" @click="closeAttachmentSegmentImportDialog">取消</button>
            <button
              class="primary"
              type="submit"
              :disabled="!canSubmitAttachmentSegmentImportDialog()"
            >
              {{ attachmentSegmentImportDialog.submitting ? '导入中' : '确认导入' }}
            </button>
          </footer>
        </form>
      </div>
      <section v-if="activeView === 'audit' && canViewAudit()" class="panel">
        <div class="section-title">
          <h2>{{ activeAuditRunId ? `运行 #${activeAuditRunId}` : '最近操作' }}</h2>
          <form class="table-actions audit-filter" @submit.prevent="refreshAuditLogs()">
            <input v-model.trim="auditRunId" type="search" inputmode="numeric" pattern="[1-9][0-9]{0,18}"
                   aria-label="运行 ID" placeholder="运行 ID" title="输入正整数运行 ID" />
            <button type="submit" class="secondary" :disabled="loading">
              {{ auditRunId === activeAuditRunId ? '刷新' : '查询' }}
            </button>
            <button v-if="activeAuditRunId" type="button" class="secondary" :disabled="loading"
                    @click="refreshAuditLogs('')">查看全部</button>
          </form>
        </div>
        <div class="version-table-wrap">
          <table class="audit-table">
            <thead>
              <tr>
                <th>时间</th>
                <th>操作人</th>
                <th>来源</th>
                <th>操作</th>
                <th>资源</th>
                <th>人工决定</th>
                <th>结果</th>
                <th>说明</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="log in auditLogs" :key="log.id">
                <td>{{ formatDateTime(log.createdAt) }}<small>记录 #{{ log.id }}</small></td>
                <td>
                  {{ log.actorDisplayName || log.actor }}
                  <small v-if="log.actorUserId">
                    <template v-if="log.actorDisplayName && log.actorDisplayName !== log.actor">{{ log.actor }} · </template>
                    用户 #{{ log.actorUserId }}
                  </small>
                </td>
                <td>
                  {{ log.source ? auditSources[log.source] || log.source : '-' }}
                  <button v-if="log.runId" class="audit-run" :disabled="loading"
                          :title="`查看运行 #${log.runId} 的记录`" @click="refreshAuditLogs(String(log.runId))">
                    #{{ log.runId }}
                  </button>
                </td>
                <td>{{ log.action }}</td>
                <td>{{ log.resourceType }}<span v-if="log.resourceId"> #{{ log.resourceId }}</span></td>
                <td>{{ log.decision ? auditDecisions[log.decision] || log.decision : '-' }}</td>
                <td :data-result="log.result">{{ log.result ? auditResults[log.result] || log.result : '-' }}</td>
                <td>{{ log.description || '-' }}</td>
              </tr>
              <tr v-if="!auditLogs.length">
                <td colspan="8">{{ loading ? '查询中' : '暂无审计记录' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </section>
  </main>
</template>
