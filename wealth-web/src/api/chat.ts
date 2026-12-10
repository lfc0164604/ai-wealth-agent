import { get, post } from './request'
import type { ChatResult, Customer } from '../types'

export interface ChatRequest {
  sessionId: string
  question: string
  customerId?: string
}

export interface StreamHandlers {
  /** 收到一段增量文本 */
  onDelta: (text: string) => void
  /** 收到完整结果 */
  onAnswer: (result: ChatResult) => void
  /** 服务端返回错误事件 */
  onError: (message: string) => void
}

/**
 * 流式问答。接口以 SSE 返回，事件顺序为若干 delta，最后是 answer 或 error。
 * 事件以空行分隔，每个事件包含 event 行和 data（JSON）行。
 */
export async function streamChat(req: ChatRequest, handlers: StreamHandlers, signal?: AbortSignal): Promise<void> {
  const res = await fetch('/api/chat/stream', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
    body: JSON.stringify(req),
    signal,
  })
  if (!res.ok || !res.body) {
    let message = `请求失败（HTTP ${res.status}）`
    try {
      const body = await res.json()
      if (typeof body.message === 'string') message = body.message
    } catch {
      // 响应不是 JSON 时保留默认提示
    }
    handlers.onError(message)
    return
  }

  const reader = res.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  try {
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      // 只处理已经收完整的块；块之间用空行分隔
      const blocks = buffer.split(/\r?\n\r?\n/)
      buffer = blocks.pop() ?? ''
      for (const block of blocks) dispatch(block, handlers)
    }
    if (buffer.trim()) dispatch(buffer, handlers)
  } finally {
    reader.releaseLock()
  }
}

function dispatch(block: string, handlers: StreamHandlers) {
  let event = 'message'
  const data: string[] = []
  for (const line of block.split(/\r?\n/)) {
    if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('data:')) data.push(line.slice(5).trim())
  }
  if (data.length === 0) return
  let payload: Record<string, unknown>
  try {
    payload = JSON.parse(data.join('\n'))
  } catch {
    return
  }
  if (event === 'delta') handlers.onDelta(String(payload.text ?? ''))
  else if (event === 'answer') handlers.onAnswer(payload as unknown as ChatResult)
  else if (event === 'error') handlers.onError(String(payload.message ?? '服务返回错误'))
}

/** 当前可服务的客户清单 */
export function listCustomers(): Promise<Customer[]> {
  return get<Customer[]>('/api/customers')
}
