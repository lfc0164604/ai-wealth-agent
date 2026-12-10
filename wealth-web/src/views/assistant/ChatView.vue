<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ENTRIES, type EntryKey } from '../../router'
import { streamChat } from '../../api/chat'
import { getRun, listRuns } from '../../api/runs'
import { loadRecent, newSessionId } from '../../stores/app'
import type { ChatResult } from '../../types'
import MessageItem from '../../components/chat/MessageItem.vue'
import CustomerPicker from '../../components/chat/CustomerPicker.vue'

interface Message {
  role: 'user' | 'assistant'
  text: string
  meta?: ChatResult | null
  error?: string
}

const route = useRoute()
const router = useRouter()

const entry = ref<EntryKey>('auto')
const sessionId = ref('')
const customerId = ref('')
const messages = ref<Message[]>([])
const input = ref('')
const streaming = ref(false)
const historyLoading = ref(false)
const historyError = ref('')
const listEl = ref<HTMLElement | null>(null)
let controller: AbortController | null = null

const examples = (key: EntryKey) => ENTRIES.find((e) => e.key === key)?.examples ?? []

function startSession(key: EntryKey) {
  entry.value = key
  sessionId.value = newSessionId()
  messages.value = []
  historyError.value = ''
}

function scrollToBottom() {
  void nextTick(() => {
    if (listEl.value) listEl.value.scrollTop = listEl.value.scrollHeight
  })
}

// 恢复某个历史会话：执行记录列表里没有回答正文，逐条取调用链明细
async function openSession(id: string) {
  entry.value = 'auto'
  sessionId.value = id
  messages.value = []
  historyLoading.value = true
  historyError.value = ''
  try {
    const { runs } = await listRuns(50, id)
    const detail = await Promise.all(runs.map((r) => getRun(r.trace_id)))
    const restored: Message[] = []
    // 列表按时间倒序，恢复时按提问先后排列
    for (const d of detail.reverse()) {
      restored.push({ role: 'user', text: d.question })
      restored.push({ role: 'assistant', text: d.answer, meta: d })
    }
    messages.value = restored
  } catch {
    historyError.value = '历史对话加载失败，请稍后重试'
  } finally {
    historyLoading.value = false
    scrollToBottom()
  }
}

// 左侧的入口和最近对话都通过路由参数进入这里
watch(
  () => route.fullPath,
  () => {
    if (route.path !== '/') return
    const session = typeof route.query.session === 'string' ? route.query.session : ''
    if (session) {
      if (session !== sessionId.value) void openSession(session)
      return
    }
    const key = (typeof route.query.entry === 'string' ? route.query.entry : 'auto') as EntryKey
    if (key !== entry.value || sessionId.value === '' || route.query.t) {
      startSession(ENTRIES.some((e) => e.key === key) ? key : 'auto')
    }
  },
  { immediate: true },
)

async function send(text?: string) {
  const question = (text ?? input.value).trim()
  if (!question || streaming.value) return
  input.value = ''
  messages.value.push({ role: 'user', text: question })
  const reply = reactive<Message>({ role: 'assistant', text: '', meta: null, error: '' })
  messages.value.push(reply)
  streaming.value = true
  controller = new AbortController()
  scrollToBottom()
  try {
    await streamChat(
      { sessionId: sessionId.value, question, customerId: customerId.value || undefined },
      {
        onDelta: (t) => {
          reply.text += t
          scrollToBottom()
        },
        onAnswer: (result) => {
          reply.text = result.answer
          reply.meta = result
        },
        onError: (message) => {
          reply.error = message
        },
      },
      controller.signal,
    )
    // 流正常结束却没有收到 answer 事件，说明连接中途断开
    if (!reply.meta && !reply.error) reply.error = '连接中断，未收到完整回答，请重新提问'
  } catch (e) {
    if ((e as Error).name !== 'AbortError') reply.error = '网络异常，请稍后重试'
  } finally {
    streaming.value = false
    controller = null
    scrollToBottom()
    void loadRecent()
  }
}

function stop() {
  controller?.abort()
}

function openTrace(traceId: string) {
  router.push({ path: `/console/sessions/${encodeURIComponent(traceId)}` })
}

onMounted(scrollToBottom)
onBeforeUnmount(() => controller?.abort())

function onKeydown(e: KeyboardEvent) {
  // 回车发送，Shift+回车换行
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    void send()
  }
}
</script>

<template>
  <div class="page-head">
    {{ ENTRIES.find((e) => e.key === entry)?.label }}
    <small>由投顾提问，智能体经 MCP 工具取数后作答</small>
  </div>
  <div class="chat">
    <div ref="listEl" class="thread">
      <div v-if="historyLoading" class="empty">正在加载历史对话…</div>
      <div v-else-if="historyError" class="empty">{{ historyError }}</div>
      <template v-else-if="messages.length === 0">
        <div class="welcome">
          <div class="hello">您好，我是财富管理智能助手</div>
          <div class="muted">可以问我产品信息、客户的持仓与配置建议，也可以了解市场和行业观点。</div>
          <div class="examples">
            <button v-for="q in examples(entry)" :key="q" class="example" @click="send(q)">{{ q }}</button>
          </div>
        </div>
      </template>
      <template v-else>
        <MessageItem
          v-for="(m, i) in messages"
          :key="i"
          :role="m.role"
          :text="m.text"
          :meta="m.meta"
          :error="m.error"
          @open-trace="openTrace"
        />
      </template>
    </div>

    <div class="composer">
      <div class="composer-top">
        <CustomerPicker v-model="customerId" />
        <span class="muted hint">已选客户时，问题里不必再写客户编号</span>
      </div>
      <div class="composer-row">
        <textarea
          v-model="input"
          rows="3"
          placeholder="请输入问题，回车发送，Shift+回车换行"
          :disabled="streaming"
          @keydown="onKeydown"
        ></textarea>
        <div class="composer-actions">
          <button v-if="streaming" class="btn" @click="stop">停止</button>
          <button v-else class="btn primary" :disabled="input.trim() === ''" @click="send()">发送</button>
        </div>
      </div>
      <div class="disclaimer muted">回答由智能体依据测试数据生成，仅供参考，不构成投资建议。</div>
    </div>
  </div>
</template>

<style scoped>
.chat {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.thread {
  flex: 1;
  overflow-y: auto;
  padding: 20px 24px;
}

.welcome {
  padding: 60px 10px;
  text-align: center;
}

.hello {
  font-size: 20px;
  font-weight: 600;
  margin-bottom: 6px;
}

.examples {
  margin-top: 22px;
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px;
}

.example {
  border: 1px solid var(--line);
  background: #fff;
  border-radius: 16px;
  padding: 6px 14px;
}

.example:hover {
  border-color: var(--blue);
  color: var(--blue);
}

.composer {
  border-top: 1px solid var(--line);
  background: #fff;
  padding: 10px 24px 8px;
}

.composer-top {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
}

.hint {
  font-size: 12px;
}

.composer-row {
  display: flex;
  align-items: flex-end;
  gap: 10px;
}

textarea {
  flex: 1;
  resize: none;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 6px;
  font-family: inherit;
  font-size: 14px;
  line-height: 1.6;
}

textarea:focus {
  outline: none;
  border-color: var(--blue);
}

.composer-actions {
  display: flex;
  gap: 8px;
}

.disclaimer {
  font-size: 12px;
  margin-top: 6px;
  text-align: center;
}
</style>
