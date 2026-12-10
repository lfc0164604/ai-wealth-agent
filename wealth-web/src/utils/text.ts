// 把回答文本拆成行块，供页面按标题、列表项、段落显示。只使用文本插值，不做 HTML 拼接。

export interface Segment {
  text: string
  bold: boolean
}

export interface Block {
  type: 'h' | 'li' | 'p'
  segments: Segment[]
}

function inline(text: string): Segment[] {
  // **加粗** 之间的内容显示为粗体
  return text.split('**').map((part, i) => ({ text: part, bold: i % 2 === 1 && part !== '' }))
}

export function blocks(text: string): Block[] {
  return (text ?? '')
    .split(/\r?\n/)
    .filter((line) => line.trim() !== '')
    .map((raw) => {
      const line = raw.trimEnd()
      const h = line.match(/^(#{1,6})\s+(.*)$/)
      if (h) return { type: 'h', segments: inline(h[2]) }
      const li = line.match(/^\s*(?:[-*•]|\d+[.、)])\s+(.*)$/)
      if (li) return { type: 'li', segments: inline(li[1]) }
      return { type: 'p', segments: inline(line) }
    })
}
