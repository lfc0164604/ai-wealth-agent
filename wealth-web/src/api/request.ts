// 接口请求的基础封装：统一处理错误信息

export class ApiError extends Error {
  status: number
  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

async function toError(res: Response): Promise<ApiError> {
  let message = `请求失败（HTTP ${res.status}）`
  try {
    const body = await res.json()
    if (typeof body.message === 'string') message = body.message
    else if (typeof body.error === 'string') message = body.error
  } catch {
    // 响应不是 JSON 时保留默认提示
  }
  return new ApiError(res.status, message)
}

export async function get<T>(path: string): Promise<T> {
  const res = await fetch(path)
  if (!res.ok) throw await toError(res)
  return (await res.json()) as T
}

export async function post<T>(path: string, body: unknown): Promise<T> {
  const res = await fetch(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
    body: JSON.stringify(body),
  })
  if (!res.ok) throw await toError(res)
  return (await res.json()) as T
}
