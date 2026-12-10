<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getRun, listRuns } from '../../api/runs'
import type { RunDetail, RunRow } from '../../types'
import { formatTime } from '../../utils/labels'
import TraceDetail from '../../components/trace/TraceDetail.vue'

const route = useRoute()
const router = useRouter()

const rows = ref<RunRow[]>([])
const rowsError = ref('')
const detail = ref<RunDetail | null>(null)
const detailError = ref('')

async function loadRows() {
  try {
    rows.value = (await listRuns(300)).runs
    rowsError.value = ''
  } catch {
    rowsError.value = '执行记录加载失败'
  }
}

// 选中一条记录后，地址栏同步为该调用链的地址，可直接收藏或转发
function select(traceId: string) {
  void router.replace({ path: `/console/sessions/${encodeURIComponent(traceId)}` })
}

async function loadDetail(traceId: string) {
  detail.value = null
  detailError.value = ''
  try {
    detail.value = await getRun(traceId)
  } catch {
    detailError.value = '调用链明细加载失败'
  }
}

watch(
  () => [route.params.traceId, rows.value.length],
  () => {
    const id = typeof route.params.traceId === 'string' ? route.params.traceId : ''
    if (id) void loadDetail(id)
    else if (rows.value.length > 0) select(rows.value[0].trace_id)
  },
  { immediate: true },
)

onMounted(loadRows)
</script>

<template>
  <div class="page-head">观测核查台<small>每次问答的完整处理过程，可回放调用链</small></div>
  <div class="observe">
    <div class="list">
      <div v-if="rowsError" class="empty">{{ rowsError }}</div>
      <div v-else-if="rows.length === 0" class="empty">暂无执行记录</div>
      <button
        v-for="r in rows"
        :key="r.trace_id"
        class="item"
        :class="{ active: detail?.trace_id === r.trace_id }"
        @click="select(r.trace_id)"
      >
        <div class="q">{{ r.question }}</div>
        <div class="meta">
          <span>{{ formatTime(r.created_at) }}</span>
          <span class="tag">{{ r.intent_code }}</span>
          <span>{{ r.tool_calls }} 次工具调用 · {{ r.total_ms }} 毫秒</span>
        </div>
      </button>
    </div>
    <div class="pane">
      <div v-if="detailError" class="empty">{{ detailError }}</div>
      <div v-else-if="!detail" class="empty">正在加载…</div>
      <TraceDetail v-else :detail="detail" />
    </div>
  </div>
</template>

<style scoped>
.observe {
  flex: 1;
  min-height: 0;
  display: flex;
}

.list {
  width: 300px;
  flex: none;
  overflow-y: auto;
  border-right: 1px solid var(--line);
  background: #fff;
}

.item {
  display: block;
  width: 100%;
  text-align: left;
  padding: 10px 14px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: #fff;
}

.item:hover {
  background: #f5f8fc;
}

.item.active {
  background: #e7f0fd;
}

.q {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12px;
  color: var(--ink-2);
  margin-top: 4px;
}

.pane {
  flex: 1;
  min-width: 0;
  background: #fff;
  overflow-y: auto;
}
</style>
