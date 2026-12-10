import { get } from './request'
import type { IntentMatrix, RunDetail, RunRow, SkillsInfo } from '../types'

/** 执行记录列表，按时间倒序；带 sessionId 时只返回该会话的记录 */
export function listRuns(limit = 50, sessionId?: string): Promise<{ runs: RunRow[]; mode: string }> {
  const q = new URLSearchParams({ limit: String(limit) })
  if (sessionId) q.set('sessionId', sessionId)
  return get(`/api/runs?${q.toString()}`)
}

/** 调用链明细 */
export function getRun(traceId: string): Promise<RunDetail> {
  return get(`/api/runs/${encodeURIComponent(traceId)}`)
}

export function getIntents(): Promise<IntentMatrix> {
  return get<IntentMatrix>('/api/intents')
}

export function getSkills(): Promise<SkillsInfo> {
  return get<SkillsInfo>('/api/skills')
}

export function getHealth(): Promise<{ status: string; mode: string }> {
  return get('/api/healthz')
}
