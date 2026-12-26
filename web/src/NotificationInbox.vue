<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { listNotifications, readAllNotifications, type TicketNotification } from './api'

const props = defineProps<{ unreadCount: number; busy: boolean }>()
const emit = defineEmits<{ open: [notice: TicketNotification]; refresh: [] }>()
const notices = ref<TicketNotification[]>([])
const nextBefore = ref<number | null>(null)
const browsingOlder = ref(false)
const updatesAvailable = ref(false)
const pending = ref(false)
const error = ref('')

/** 传入 before 时加载更早的通知，否则刷新首页；markAll 为真时先标记全部已读，无返回值。 */
async function loadInbox(before?: number, markAll = false) {
  if (pending.value) return
  pending.value = true
  error.value = ''
  try {
    if (markAll) await readAllNotifications()
    // 重新读取后端已核对权限和已读状态的结果，避免误标并发到达的新通知。
    const page = await listNotifications(before)
    notices.value = before == null ? page.items : [...notices.value, ...page.items]
    nextBefore.value = page.nextBefore
    browsingOlder.value = before != null
    if (before == null) updatesAvailable.value = false
  } catch (err) {
    error.value = err instanceof Error ? err.message : '站内信加载失败'
  } finally {
    pending.value = false
    if (markAll) emit('refresh')
  }
}

onMounted(() => loadInbox())
// 用户正在翻阅早期通知时，不因角标变化而把页面跳回顶部。
watch(() => props.unreadCount, () => {
  if (props.busy) return
  if (browsingOlder.value) updatesAvailable.value = true
  else void loadInbox()
})
</script>

<template>
  <section class="inbox-page" aria-label="工单通知" :aria-busy="pending">
    <header class="inbox-heading">
      <h2>工单通知 <small>{{ unreadCount }} 条未读</small></h2>
      <button v-if="unreadCount" class="text-button" :disabled="pending || busy"
              @click="loadInbox(undefined, true)">全部标为已读</button>
    </header>
    <button v-if="updatesAvailable" class="text-button older" :disabled="pending || busy"
            @click="loadInbox()">查看最新通知</button>
    <p v-if="error" role="alert" class="error">
      {{ error }} <button class="text-button" @click="loadInbox()">重试</button>
    </p>
    <p v-else-if="!notices.length" class="inbox-empty">{{ pending ? '加载中…' : '暂无工单通知' }}</p>
    <button v-for="notice in notices" :key="notice.eventId" class="notice"
            :class="{ unread: !notice.readAt }" :disabled="pending || busy" @click="emit('open', notice)">
      <span>
        <small>
          <span v-if="!notice.readAt" class="notice-state">未读</span>
          {{ notice.eventType === 'REASSIGNED' ? '工单转派给你' : '工单指派给你' }} · #{{ notice.ticketId }}
        </small>
        <strong>{{ notice.title }}</strong>
      </span>
      <time :datetime="notice.createdAt">{{ new Date(notice.createdAt).toLocaleString() }}</time>
    </button>
    <button v-if="nextBefore != null" class="text-button older" :disabled="pending || busy"
            @click="loadInbox(nextBefore)">加载更早的通知</button>
  </section>
</template>

<style scoped>
.inbox-heading,
.notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  border: 0;
  border-bottom: 1px solid #e2e8f0;
}

.inbox-heading {
  flex-wrap: wrap;
  padding: 8px 0 14px;
}

h2 {
  margin: 0;
  font-size: 18px;
}

small,
time,
.inbox-empty {
  color: #58677c;
  font-size: 14px;
  font-weight: 400;
}

h2 small {
  margin-left: 8px;
}

.notice {
  width: 100%;
  padding: 18px 12px;
  background: transparent;
  text-align: left;
  color: #334155;
  cursor: pointer;
}

.notice strong {
  display: block;
  margin-top: 5px;
  font-weight: 400;
  overflow-wrap: anywhere;
}

.notice-state {
  margin-right: 8px;
  color: #185abd;
}

.unread strong {
  color: #152337;
  font-weight: 650;
}

.notice:hover {
  background: #eef5ff;
}

time {
  flex-shrink: 0;
  font-size: 13px;
}

.older {
  display: block;
  margin: 20px auto;
}

@media (max-width: 640px) {
  .notice {
    flex-direction: column;
    align-items: flex-start;
    gap: 6px;
  }
}
</style>
