export function validateBrief(view, mines, date) {
  const { report, dates } = view
  if (!Array.isArray(dates) || dates.length > 30 || dates.some(s => !/^\d{4}-\d\d-\d\d$/.test(s))) throw new Error('简报日期异常')
  if (!report) return view
  const codes = new Set(mines.map(m => m.code))
  if (report.date !== (date || dates[0]) || !dates.includes(report.date) || report.points.some(p => !codes.has(p.mineCode))) throw new Error('简报范围异常')
  return view
}
export function briefText(r, mock) {
  return [r.date + ' 每日安全简报' + (mock ? '（演示）' : ''),
    `覆盖 ${r.mines} 矿` + (r.missing ? `，另有 ${r.missing} 矿缺数据，未计入汇总` : ''), r.overview,
    ...r.points.map((p, i) => `${i+1}. ${p.text}`), '今日关注', ...r.attention,
    r.ai ? 'AI 生成，仅供参考' : '按已收到的记录汇总', `发布时间 ${r.published}（北京时间）`].join('\n')
}
export async function copyBrief(r, mock) {
  const text = briefText(r, mock)
  try {
    await navigator.clipboard.writeText(text)
  } catch {
    // 内网 HTTP 下可能没有 Clipboard API。
    const el = document.createElement('textarea')
    el.value = text
    el.style.cssText = 'position:fixed;left:-5000px;top:0'
    const active = document.activeElement
    document.body.appendChild(el)
    try {
      el.select()
      if (!document.execCommand('copy')) throw new Error('复制失败')
    } finally { el.remove(); active?.focus() }
  }
}
