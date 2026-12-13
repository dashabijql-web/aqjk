export function validateBrief(view, mines, date) {
  const { report, dates, due } = view
  const day = s => typeof s === 'string' && /^\d{4}-\d\d-\d\d$/.test(s) && Number.isFinite(Date.parse(s)) && new Date(s).toISOString().startsWith(s)
  if (!day(due) || !Array.isArray(dates) || dates.length > 30 || dates.some((s,i) => !day(s) || s > due ||
      Date.parse(due) - Date.parse(s) >= 30 * 86400000 || i > 0 && s >= dates[i-1])) throw new Error('简报日期异常')
  if (!report && (date || dates.length)) throw new Error('简报正文缺失')
  if (!report) return view
  const codes = new Set(mines.map(m => m.code))
  if (report.date !== (date || dates[0]) || !dates.includes(report.date) || !Number.isInteger(report.mines) || report.mines < 1 ||
      !Number.isInteger(report.missing) || report.missing < 0 || report.mines + report.missing !== codes.size ||
      report.points.some(p => !codes.has(p.mineCode))) throw new Error('简报范围异常')
  return view
}
// 有些矿当天还没有可见的简报。允许查阅旧版，但要明确指出正在看历史。
export function briefNotice(view) {
  if (!view?.report || view.report.date === view.due) return ''
  if (view.dates.includes(view.due)) return '历史简报'
  return `${view.due.slice(5)} 简报暂不可用，当前为历史简报`
}
// 历史报告里的“今天”指发布日，复制到别处后也要能区分。
export function briefAttention(r, historical) {
  if (!historical) return r.attention
  return r.attention.map(s => s.replace(/^今天交接班时/, `${r.published.slice(0,10)} 交接班时`))
}
export function briefText(r, mock, notice = '') {
  return [r.date + ' 每日安全简报' + (mock ? '（演示）' : '') + (notice ? ` · ${notice}` : ''),
    `覆盖 ${r.mines} 矿` + (r.missing ? `，另有 ${r.missing} 矿缺数据，未计入汇总` : ''), r.overview,
    ...r.points.map((p, i) => `${i+1}. ${p.text}`), notice ? '当日关注' : '今日关注', ...briefAttention(r, notice),
    r.ai ? 'AI 生成，仅供参考' : '按已收到的记录汇总', '零记录可能与缺传有关，请结合上传情况核实。', `发布时间 ${r.published}（北京时间）`].join('\n')
}
export async function copyBrief(r, mock, notice) {
  const text = briefText(r, mock, notice)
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
