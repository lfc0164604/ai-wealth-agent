<script setup lang="ts">
import { computed } from 'vue'
import type { RunDetail } from '../../types'
import { AGENT_LABEL, formatTime } from '../../utils/labels'
import { blocks } from '../../utils/text'

const props = defineProps<{ detail: RunDetail }>()

// 把工具调用按先后排成一条时间线，并算出每一步占总耗时的比例
const timeline = computed(() => {
  const d = props.detail
  const total = Math.max(1, d.trace.total_ms)
  return d.trace.tool_calls
    .map((c) => ({
      ...c,
      duration: Math.max(0, c.endMs - c.startMs),
      left: `${(Math.min(100, Math.max(0, c.startMs / total)) * 100).toFixed(1)}%`,
      width: `${Math.max(1, Math.min(100, ((c.endMs - c.startMs) / total) * 100)).toFixed(1)}%`,
    }))
    .sort((a, b) => a.startMs - b.startMs)
})

const candidates = computed(() => Object.entries(props.detail.intent_candidates ?? {}).sort((a, b) => b[1] - a[1]))

function statusLabel(status: string): string {
  if (status === 'ANSWER') return '已作答'
  if (status === 'CLARIFY') return '需要补充信息'
  if (status === 'ERROR') return '查询失败'
  return status
}
</script>

<template>
  <div class="trace">
    <!-- 概要条 -->
    <div class="summary">
      <div class="cell">
        <div class="k">意图识别</div>
        <div class="v">{{ props.detail.intent_code }}</div>
      </div>
      <div class="cell">
        <div class="k">任务规划</div>
        <div class="v">{{ AGENT_LABEL[props.detail.agent] ?? props.detail.agent }} · {{ props.detail.path }}</div>
      </div>
      <div class="cell">
        <div class="k">工具调用</div>
        <div class="v">{{ props.detail.trace.tool_calls.length }} 次</div>
      </div>
      <div class="cell">
        <div class="k">执行状态</div>
        <div class="v">{{ statusLabel(props.detail.execution_status) }}</div>
      </div>
      <div class="cell">
        <div class="k">输出</div>
        <div class="v">{{ props.detail.answer.length }} 字 · {{ props.detail.trace.total_ms }} 毫秒</div>
      </div>
    </div>

    <section>
      <h4>问答内容</h4>
      <div class="qa"><span class="tag">提问</span>{{ props.detail.question }}</div>
      <div class="qa"><span class="tag blue">回答</span></div>
      <div class="answer">
        <div v-for="(b, i) in blocks(props.detail.answer)" :key="i" class="line" :class="b.type">
          <template v-for="(seg, j) in b.segments" :key="j">
            <strong v-if="seg.bold">{{ seg.text }}</strong>
            <template v-else>{{ seg.text }}</template>
          </template>
        </div>
      </div>
      <div class="muted small">调用链编号 {{ props.detail.trace_id }} · {{ formatTime(props.detail.trace.started_at) }}</div>
    </section>

    <section v-if="candidates.length > 0">
      <h4>意图识别</h4>
      <table class="grid">
        <thead>
          <tr><th>意图</th><th>得分</th></tr>
        </thead>
        <tbody>
          <tr v-for="[code, score] in candidates" :key="code">
            <td :class="{ hit: code === props.detail.intent_code }">{{ code }}</td>
            <td>{{ score }}</td>
          </tr>
        </tbody>
      </table>
      <div v-if="props.detail.route_decided_by === 'llm'" class="muted small">
        规则得分偏低或前两名接近，本次意图由大模型判定，上表为规则原本的得分。
      </div>
      <div v-if="props.detail.intent_matched.length > 0" class="muted small">
        命中规则：
        <span v-for="p in props.detail.intent_matched" :key="p" class="code">{{ p }}</span>
      </div>
    </section>

    <section>
      <h4>技能加载</h4>
      <div v-if="props.detail.trace.skills_loaded.length === 0" class="muted">本次未加载技能（规则基线通道直接执行固定取数计划）</div>
      <div v-else>
        <div v-for="(s, i) in props.detail.trace.skills_loaded" :key="i">
          <span class="tag blue">{{ s.agent }}</span>{{ AGENT_LABEL[s.agent] ?? s.agent }} · {{ s.state }}
        </div>
      </div>
    </section>

    <section>
      <h4>工具调用</h4>
      <div v-if="timeline.length === 0" class="muted">本次未调用工具</div>
      <div v-else class="timeline">
        <div v-for="c in timeline" :key="c.callId" class="row">
          <span class="tool">{{ c.tool }}</span>
          <span class="bar"><span class="fill" :style="{ left: c.left, width: c.width }"></span></span>
          <span class="ms">{{ c.duration }} 毫秒</span>
          <span class="tag" :class="c.state.toLowerCase() === 'success' || c.state === 'done' ? 'green' : 'red'">{{ c.state }}</span>
        </div>
      </div>
    </section>

    <section>
      <h4>模型调用</h4>
      <div v-if="props.detail.trace.model_calls.length === 0" class="muted">本次未调用模型</div>
      <table v-else class="grid">
        <thead>
          <tr><th>智能体</th><th>耗时</th><th>输入 token</th><th>输出 token</th></tr>
        </thead>
        <tbody>
          <tr v-for="(m, i) in props.detail.trace.model_calls" :key="i">
            <td>{{ AGENT_LABEL[m.agent] ?? m.agent }}</td>
            <td>{{ m.endMs - m.startMs }} 毫秒</td>
            <td>{{ m.inputTokens ?? '—' }}</td>
            <td>{{ m.outputTokens ?? '—' }}</td>
          </tr>
        </tbody>
      </table>
    </section>

    <section>
      <h4>输出护栏与派生值</h4>
      <div class="muted small">
        执行路径 {{ props.detail.path }}；输出护栏处理：{{ props.detail.guardrail || '无' }}；
        缺少数据依据的数字：{{ props.detail.ungrounded_numbers.length }} 个
      </div>
      <div v-if="props.detail.trace.derived_facts.length > 0" class="muted small">
        登记的派生值计算式：
        <span v-for="d in props.detail.trace.derived_facts" :key="d.expr" class="code">{{ d.expr }} = {{ d.value }}</span>
      </div>
    </section>
  </div>
</template>

<style scoped>
.trace {
  padding: 16px 20px;
  overflow-y: auto;
}

.summary {
  /* 窗口较窄时汇总格自动换行，不会被挤到可视区外 */
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 1px;
  background: var(--line);
  border: 1px solid var(--line);
  border-radius: 6px;
  overflow: hidden;
  margin-bottom: 16px;
}

.cell {
  background: #f7f9fc;
  padding: 8px 12px;
}

.k {
  font-size: 12px;
  color: var(--ink-2);
}

.v {
  font-weight: 600;
}

section {
  margin-bottom: 16px;
}

h4 {
  margin: 0 0 6px;
  font-size: 14px;
}

.qa {
  margin-bottom: 6px;
}

.answer {
  padding-left: 6px;
}

.line.h {
  font-weight: 600;
  margin-top: 4px;
}

.line.li {
  padding-left: 14px;
}

.small {
  font-size: 12px;
}

.hit {
  font-weight: 600;
  color: var(--blue);
}

.timeline .row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 4px;
}

.tool {
  width: 160px;
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
}

.bar {
  flex: 1;
  height: 10px;
  background: #eef1f5;
  border-radius: 5px;
  position: relative;
}

.fill {
  position: absolute;
  top: 0;
  bottom: 0;
  background: var(--blue);
  border-radius: 5px;
}

.ms {
  width: 80px;
  text-align: right;
  font-size: 12px;
  color: var(--ink-2);
}
</style>
