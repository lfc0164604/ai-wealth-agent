// 专家智能体与技能一一配对，名称相同；页面显示时换成中文名称
export const AGENT_LABEL: Record<string, string> = {
  'product-insight': '产品洞察',
  'allocation-advisor': '资产配置',
  'knowledge-consult': '财富投研',
  general: '通用接待',
  product: '产品洞察',
  allocation: '资产配置',
  research: '财富投研',
}

export function formatTime(iso: string): string {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}
