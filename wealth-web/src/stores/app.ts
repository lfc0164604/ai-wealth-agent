import { reactive } from 'vue'
import { getHealth, listRuns } from '../api/runs'
import type { RunRow } from '../types'

/** 侧边栏里的一条最近对话 */
export interface RecentSession {
  sessionId: string
  /** 该会话最早的一个问题，用作标题 */
  title: string
  /** 最后一次提问时间 */
  at: string
  turns: number
}

export const app = reactive({
  health: { status: '', mode: '' },
  recent: [] as RecentSession[],
})

export function modeLabel(mode: string): string {
  if (mode === 'llm') return '大模型通道'
  if (mode === 'offline') return '规则基线通道'
  return '未连接'
}

export async function refreshHealth(): Promise<void> {
  try {
    app.health = await getHealth()
  } catch {
    app.health = { status: '', mode: '' }
  }
}

/** 把执行记录按会话归并，得到最近对话列表 */
export async function loadRecent(): Promise<void> {
  try {
    const { runs } = await listRuns(200)
    const map = new Map<string, RecentSession>()
    for (const r of runs as RunRow[]) {
      const s = map.get(r.session_id)
      if (s) {
        s.turns += 1
        // 列表按时间倒序，先遇到的是较新的记录
        if (r.created_at > s.at) s.at = r.created_at
      } else {
        map.set(r.session_id, { sessionId: r.session_id, title: r.question, at: r.created_at, turns: 1 })
      }
    }
    app.recent = [...map.values()].sort((a, b) => (a.at < b.at ? 1 : -1))
  } catch {
    app.recent = []
  }
}

export function newSessionId(): string {
  return 'web-' + Date.now().toString(36) + Math.random().toString(36).slice(2, 8)
}
