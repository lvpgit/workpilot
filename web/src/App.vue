<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  chatWithAgent,
  createDocument,
  createTicket,
  listAuditLogs,
  listDocuments,
  listTickets,
  updateTicketStatus,
  type AuditLog,
  type AgentChatResponse,
  type KnowledgeDocument,
  type Ticket
} from './api'

const activeView = ref<'workspace' | 'knowledge' | 'tickets' | 'audit'>('workspace')
const message = ref('线上订单支付失败率升高，帮我查一下可能原因')
const agentResult = ref<AgentChatResponse | null>(null)
const createdAgentTicketId = ref<number | null>(null)
const tickets = ref<Ticket[]>([])
const documents = ref<KnowledgeDocument[]>([])
const auditLogs = ref<AuditLog[]>([])
const ticketForm = ref({
  title: '',
  description: '',
  priority: 'MEDIUM'
})
const documentForm = ref({
  title: '',
  category: 'SRE',
  contentType: 'MARKDOWN'
})
const loading = ref(false)
const error = ref('')

async function safeRun(task: () => Promise<void>) {
  loading.value = true
  error.value = ''
  try {
    await task()
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Unknown error'
  } finally {
    loading.value = false
  }
}

function runAgent() {
  safeRun(async () => {
    createdAgentTicketId.value = null
    agentResult.value = await chatWithAgent(message.value)
    auditLogs.value = await listAuditLogs()
  })
}

function submitTicket() {
  safeRun(async () => {
    await createTicket(ticketForm.value.title.trim(), ticketForm.value.description.trim(), ticketForm.value.priority)
    tickets.value = await listTickets()
    auditLogs.value = await listAuditLogs()
    ticketForm.value = {
      title: '',
      description: '',
      priority: 'MEDIUM'
    }
  })
}

function submitDocument() {
  safeRun(async () => {
    await createDocument(
      documentForm.value.title.trim(),
      documentForm.value.category.trim(),
      documentForm.value.contentType
    )
    documents.value = await listDocuments()
    auditLogs.value = await listAuditLogs()
    documentForm.value = {
      title: '',
      category: 'SRE',
      contentType: 'MARKDOWN'
    }
  })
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

function changeTicketStatus(ticket: Ticket, status: string) {
  safeRun(async () => {
    await updateTicketStatus(ticket.id, status)
    tickets.value = await listTickets()
    auditLogs.value = await listAuditLogs()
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
    citations
  ].join('\n')
}

function createTicketFromAgent() {
  if (!agentResult.value) return

  safeRun(async () => {
    const created = await createTicket(buildAgentTicketTitle(), buildAgentTicketDescription(agentResult.value!), 'HIGH')
    createdAgentTicketId.value = created.id
    tickets.value = await listTickets()
    auditLogs.value = await listAuditLogs()
    activeView.value = 'tickets'
  })
}

function refreshAuditLogs() {
  safeRun(async () => {
    auditLogs.value = await listAuditLogs()
  })
}

function pageTitle() {
  const titles = {
    workspace: 'Agent 工作台',
    knowledge: '知识库管理',
    tickets: '工单流转',
    audit: '审计日志'
  }
  return titles[activeView.value]
}

function formatDateTime(value: string) {
  return new Date(value).toLocaleString()
}

onMounted(() => {
  safeRun(async () => {
    const [ticketData, documentData, auditData] = await Promise.allSettled([
      listTickets(),
      listDocuments(),
      listAuditLogs()
    ])
    if (ticketData.status === 'fulfilled') tickets.value = ticketData.value
    if (documentData.status === 'fulfilled') documents.value = documentData.value
    if (auditData.status === 'fulfilled') auditLogs.value = auditData.value
  })
})
</script>

<template>
  <main class="app-shell">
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
        <button :class="{ active: activeView === 'knowledge' }" @click="activeView = 'knowledge'">知识库</button>
        <button :class="{ active: activeView === 'tickets' }" @click="activeView = 'tickets'">工单</button>
        <button :class="{ active: activeView === 'audit' }" @click="activeView = 'audit'">审计日志</button>
      </nav>
    </aside>

    <section class="content">
      <header class="topbar">
        <div>
          <h1>{{ pageTitle() }}</h1>
          <p>把问答、工具调用、工单和知识沉淀接进同一个企业流程。</p>
        </div>
        <span class="status-dot">{{ loading ? '处理中' : '就绪' }}</span>
      </header>

      <p v-if="error" class="error">{{ error }}</p>

      <section v-if="activeView === 'workspace'" class="workspace-grid">
        <div class="panel agent-panel">
          <label for="agent-message">用户问题</label>
          <textarea id="agent-message" v-model="message" rows="7" />
          <button class="primary" :disabled="loading" @click="runAgent">运行 Agent</button>
        </div>

        <div class="panel">
          <h2>执行结果</h2>
          <template v-if="agentResult">
            <p class="answer">{{ agentResult.answer }}</p>
            <div class="meta-grid">
              <div>
                <span>建议创建工单</span>
                <strong>{{ agentResult.ticketSuggested ? '是' : '否' }}</strong>
              </div>
              <div>
                <span>会话 ID</span>
                <strong>{{ agentResult.conversationId }}</strong>
              </div>
            </div>
            <div v-if="agentResult.ticketSuggested" class="agent-action">
              <button class="primary" :disabled="loading || createdAgentTicketId !== null" @click="createTicketFromAgent">
                {{ createdAgentTicketId ? `已创建工单 #${createdAgentTicketId}` : '创建工单' }}
              </button>
            </div>
            <h3>执行轨迹</h3>
            <ol class="steps">
              <li v-for="step in agentResult.steps" :key="step">{{ step }}</li>
            </ol>
            <h3>引用来源</h3>
            <ul class="source-list">
              <li v-for="citation in agentResult.citations" :key="citation">{{ citation }}</li>
            </ul>
          </template>
          <p v-else class="empty">等待第一次 Agent 运行。</p>
        </div>
      </section>

      <section v-if="activeView === 'knowledge'" class="page-grid">
        <form class="panel form-panel" @submit.prevent="submitDocument">
          <h2>新增知识文档</h2>
          <label for="document-title">标题</label>
          <input id="document-title" v-model="documentForm.title" required placeholder="例如：支付系统排障手册" />

          <label for="document-category">分类</label>
          <input id="document-category" v-model="documentForm.category" required placeholder="例如：SRE" />

          <label for="document-content-type">内容类型</label>
          <select id="document-content-type" v-model="documentForm.contentType">
            <option value="MARKDOWN">Markdown</option>
            <option value="PDF">PDF</option>
            <option value="DOCX">Word</option>
            <option value="TEXT">Text</option>
          </select>

          <button class="primary" :disabled="loading" type="submit">创建文档</button>
        </form>

        <section class="panel">
          <div class="section-title">
            <h2>知识文档</h2>
          </div>
          <table>
            <thead>
              <tr>
                <th>ID</th>
                <th>标题</th>
                <th>分类</th>
                <th>类型</th>
                <th>状态</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="doc in documents" :key="doc.id">
                <td>{{ doc.id }}</td>
                <td>{{ doc.title }}</td>
                <td>{{ doc.category }}</td>
                <td>{{ doc.contentType }}</td>
                <td>{{ doc.status }}</td>
              </tr>
            </tbody>
          </table>
        </section>
      </section>

      <section v-if="activeView === 'tickets'" class="page-grid">
        <form class="panel form-panel" @submit.prevent="submitTicket">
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

          <button class="primary" :disabled="loading" type="submit">创建工单</button>
        </form>

        <section class="panel">
          <div class="section-title">
            <h2>工单列表</h2>
          </div>
          <table>
            <thead>
              <tr>
                <th>ID</th>
                <th>标题</th>
                <th>优先级</th>
                <th>状态</th>
                <th>处理人</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="ticket in tickets" :key="ticket.id">
                <td>{{ ticket.id }}</td>
                <td>{{ ticket.title }}</td>
                <td>{{ ticket.priority }}</td>
                <td>
                  <span class="status-badge">{{ statusLabel(ticket.status) }}</span>
                </td>
                <td>{{ ticket.assignee || '-' }}</td>
                <td>
                  <div class="table-actions">
                    <button
                      v-for="status in nextTicketStatuses(ticket.status)"
                      :key="status"
                      class="text-button"
                      :disabled="loading"
                      @click="changeTicketStatus(ticket, status)"
                    >
                      {{ statusLabel(status) }}
                    </button>
                    <span v-if="nextTicketStatuses(ticket.status).length === 0" class="muted">无</span>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </section>
      </section>

      <section v-if="activeView === 'audit'" class="panel">
        <div class="section-title">
          <h2>最近操作</h2>
          <button class="secondary" :disabled="loading" @click="refreshAuditLogs">刷新</button>
        </div>
        <table>
          <thead>
            <tr>
              <th>ID</th>
              <th>时间</th>
              <th>操作者</th>
              <th>动作</th>
              <th>资源</th>
              <th>描述</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="log in auditLogs" :key="log.id">
              <td>{{ log.id }}</td>
              <td>{{ formatDateTime(log.createdAt) }}</td>
              <td>{{ log.actor }}</td>
              <td>{{ log.action }}</td>
              <td>{{ log.resourceType }} #{{ log.resourceId || '-' }}</td>
              <td>{{ log.description || '-' }}</td>
            </tr>
          </tbody>
        </table>
      </section>
    </section>
  </main>
</template>
