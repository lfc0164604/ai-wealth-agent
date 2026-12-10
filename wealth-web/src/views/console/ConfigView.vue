<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { getIntents, getSkills } from '../../api/runs'
import type { IntentMatrix, SkillsInfo } from '../../types'
import { AGENT_LABEL } from '../../utils/labels'
import { modeLabel } from '../../stores/app'

const matrix = ref<IntentMatrix | null>(null)
const skills = ref<SkillsInfo | null>(null)
const error = ref('')
const expanded = ref<string>('')

// 红线意图命中即拦截，其余意图按得分排序；分开展示更便于核对
const redLines = computed(() => (matrix.value?.rules ?? []).filter((r) => r.code.startsWith('RED_LINE')))
const intents = computed(() => (matrix.value?.rules ?? []).filter((r) => !r.code.startsWith('RED_LINE')));

onMounted(async () => {
  try {
    const [m, s] = await Promise.all([getIntents(), getSkills()])
    matrix.value = m
    skills.value = s
  } catch {
    error.value = '配置加载失败，请确认智能体服务已启动'
  }
})

function toggle(code: string) {
  expanded.value = expanded.value === code ? '' : code
}
</script>

<template>
  <div class="page-head">意图与技能<small>当前生效的意图矩阵与技能清单</small></div>
  <div class="config">
    <div v-if="error" class="empty">{{ error }}</div>
    <template v-else-if="matrix && skills">
      <section>
        <h4>技能清单</h4>
        <div class="muted small">技能目录 {{ skills.skill_dir }} · 当前通道 {{ modeLabel(skills.mode) }}</div>
        <div class="cards">
          <div v-for="name in skills.skills" :key="name" class="card">
            <div class="card-title">{{ name }}</div>
            <div class="muted small">使用专家：{{ AGENT_LABEL[name] ?? '通用接待' }}</div>
          </div>
        </div>
      </section>

      <section>
        <h4>红线意图（命中即拦截，不进入专家）</h4>
        <table class="grid">
          <thead>
            <tr><th>优先级</th><th>意图</th><th>说明</th><th>规则数</th></tr>
          </thead>
          <tbody>
            <tr v-for="r in redLines" :key="r.code">
              <td>{{ r.priority }}</td>
              <td class="code">{{ r.code }}</td>
              <td>{{ r.desc }}</td>
              <td>{{ r.pattern.length + (r.strong?.length ?? 0) }}</td>
            </tr>
          </tbody>
        </table>
      </section>

      <section>
        <h4>业务意图（点击展开识别规则）</h4>
        <table class="grid">
          <thead>
            <tr><th>优先级</th><th>意图</th><th>说明</th><th>专家</th><th>规则数</th></tr>
          </thead>
          <tbody>
            <template v-for="r in intents" :key="r.code">
              <tr class="clickable" @click="toggle(r.code)">
                <td>{{ r.priority }}</td>
                <td class="code">{{ r.code }}</td>
                <td>{{ r.desc }}</td>
                <td>{{ AGENT_LABEL[r.agent] ?? r.agent }}</td>
                <td>{{ r.pattern.length + (r.strong?.length ?? 0) }}</td>
              </tr>
              <tr v-if="expanded === r.code">
                <td colspan="5" class="rules">
                  <div v-for="p in r.pattern" :key="p" class="code">{{ p }}</div>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </section>
      <p class="muted small">{{ matrix.note }}</p>
    </template>
    <div v-else class="empty">正在加载…</div>
  </div>
</template>

<style scoped>
.config {
  flex: 1;
  overflow-y: auto;
  padding: 16px 24px;
}

section {
  margin-bottom: 20px;
}

h4 {
  margin: 0 0 6px;
  font-size: 14px;
}

.small {
  font-size: 12px;
}

.cards {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 8px;
}

.card {
  border: 1px solid var(--line);
  border-radius: 8px;
  background: #fff;
  padding: 12px 16px;
  min-width: 220px;
}

.card-title {
  font-weight: 600;
  margin-bottom: 4px;
}

.clickable {
  cursor: pointer;
}

.clickable:hover {
  background: #f5f8fc;
}

.rules {
  background: #f7f9fc;
}
</style>
