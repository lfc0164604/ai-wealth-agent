// 与智能体服务接口对应的数据类型

export interface ToolCall {
  agent: string
  callId: string
  tool: string
  startMs: number
  endMs: number
  state: string
}

export interface ModelCall {
  agent: string
  startMs: number
  endMs: number
  inputTokens: number | null
  outputTokens: number | null
}

export interface SkillLoad {
  agent: string
  atMs: number
  state: string
}

export interface Trace {
  trace_id: string
  started_at: string
  agents: string[]
  skills_loaded: SkillLoad[]
  model_calls: ModelCall[]
  model_time_ms: number
  input_tokens: number
  output_tokens: number
  tool_calls: ToolCall[]
  tool_names: string[]
  derived_facts: { expr: string; value: number }[]
  first_token_ms: number
  total_ms: number
}

/** 一次问答的结果，/api/chat 与 /api/chat/stream 的 answer 事件都返回这个结构 */
export interface ChatResult {
  trace_id: string
  session_id: string
  question: string
  answer: string
  intent_code: string
  intent_primary: string
  agent: string
  confidence: number
  path: string
  status: string
  guardrail: string
  citations: string[]
  tool_names: string[]
  ungrounded_numbers: unknown[]
  trace: Trace
}

/** 执行记录列表中的一行 */
export interface RunRow {
  trace_id: string
  session_id: string
  question: string
  intent_code: string
  intent_primary: string
  confidence: number
  route_target: string
  path: string
  execution_status: string
  guardrail: string
  first_token_ms: number
  total_ms: number
  model_calls: number
  tool_calls: number
  created_at: string
}

/** 调用链明细：在 ChatResult 的基础上多出执行记录相关的字段 */
export interface RunDetail extends ChatResult {
  intent_candidates: Record<string, number>
  intent_matched: string[]
  /** 意图由谁最终判定：rule 为规则打分，llm 为规则把握不准时由大模型判定 */
  route_decided_by?: string
  products_mentioned: string[]
  execution_status: string
  route_target: string
  skills_loaded: number
  agents: string
}

export interface IntentRule {
  code: string
  primary: string
  agent: string
  priority: number
  desc: string
  pattern: string[]
  strong?: string[]
}

export interface IntentMatrix {
  version: string
  note: string
  rules: IntentRule[]
}

export interface SkillsInfo {
  skill_dir: string
  skills: string[]
  mode: string
  agents: string[]
}

export interface Customer {
  customerId: string
  name: string
  riskLevel: string
  riskProfile: string
}
