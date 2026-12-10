<script setup lang="ts">
import type { ChatResult } from '../../types'
import { AGENT_LABEL } from '../../utils/labels'
import { blocks } from '../../utils/text'

const props = defineProps<{
  role: 'user' | 'assistant'
  text: string
  meta?: ChatResult | null
  error?: string
}>()

const emit = defineEmits<{ (e: 'open-trace', traceId: string): void }>()

// 输入护栏拦下的问答，回答是合规话术而不是业务答复
function isRefusal(meta?: ChatResult | null): boolean {
  return !!meta && meta.path === 'input_guard'
}

function statusLabel(status: string): { text: string; cls: string } {
  if (status === 'ANSWER') return { text: '已作答', cls: 'green' }
  if (status === 'CLARIFY') return { text: '需要补充信息', cls: 'amber' }
  if (status === 'ERROR') return { text: '查询失败', cls: 'red' }
  return { text: status, cls: '' }
}
</script>

<template>
  <div class="msg" :class="props.role">
    <div class="bubble">
      <div v-if="props.role === 'user'" class="who">投顾</div>
      <div v-else class="who">助手</div>

      <div v-if="isRefusal(props.meta)" class="refusal">
        <div class="refusal-title">合规提示</div>
        <div class="text">
          <div v-for="(b, i) in blocks(props.text)" :key="i" class="line" :class="b.type">
            <template v-for="(seg, j) in b.segments" :key="j">
              <strong v-if="seg.bold">{{ seg.text }}</strong>
              <template v-else>{{ seg.text }}</template>
            </template>
          </div>
        </div>
      </div>
      <div v-else class="text" :class="{ streaming: props.role === 'assistant' && !props.meta && !props.error }">
        <div v-if="!props.text && props.role === 'assistant'" class="muted">{{ props.error ? '' : '正在思考…' }}</div>
        <div v-for="(b, i) in blocks(props.text)" :key="i" class="line" :class="b.type">
          <template v-for="(seg, j) in b.segments" :key="j">
            <strong v-if="seg.bold">{{ seg.text }}</strong>
            <template v-else>{{ seg.text }}</template>
          </template>
        </div>
      </div>

      <div v-if="props.error" class="error">{{ props.error }}</div>

      <div v-if="props.meta" class="meta">
        <span class="tag blue">{{ props.meta.intent_code }}</span>
        <span class="tag">{{ AGENT_LABEL[props.meta.agent] ?? props.meta.agent }}</span>
        <span class="tag" :class="statusLabel(props.meta.status).cls">{{ statusLabel(props.meta.status).text }}</span>
        <span v-if="props.meta.guardrail" class="tag red">输出护栏已处理</span>
        <span class="tool-count">调用工具 {{ props.meta.tool_names.length }} 次 · 耗时 {{ props.meta.trace.total_ms }} 毫秒</span>
        <a href="javascript:void(0)" class="trace-link" @click="emit('open-trace', props.meta.trace_id)">查看调用链</a>
      </div>
    </div>
  </div>
</template>

<style scoped>
.msg {
  display: flex;
  margin: 0 0 18px;
}

.msg.user {
  justify-content: flex-end;
}

.bubble {
  max-width: 78%;
  padding: 10px 14px;
  border-radius: 8px;
  background: #fff;
  border: 1px solid var(--line);
}

.msg.user .bubble {
  background: #e7f0fd;
  border-color: #cfe0fb;
}

.who {
  font-size: 12px;
  color: var(--ink-2);
  margin-bottom: 2px;
}

.text {
  white-space: pre-wrap;
  word-break: break-word;
}

.text.streaming::after {
  content: '▍';
  color: var(--blue);
}

.line.h {
  font-weight: 600;
  margin-top: 6px;
}

.line.li {
  padding-left: 14px;
  position: relative;
}

.line.li::before {
  content: '·';
  position: absolute;
  left: 4px;
  font-weight: 700;
}

.refusal {
  border-left: 3px solid var(--red);
  padding-left: 10px;
}

.refusal-title {
  color: var(--red);
  font-weight: 600;
}

.error {
  color: var(--red);
}

.meta {
  margin-top: 8px;
  padding-top: 6px;
  border-top: 1px dashed var(--line);
  font-size: 12px;
  color: var(--ink-2);
}

.tool-count {
  margin-right: 8px;
}

.trace-link {
  color: var(--blue);
}
</style>
