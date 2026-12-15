import { parseTime as tick, stamp } from './format'

export { tick, stamp }
export const HOUR = 3600000
export const ranges = [[1, '1 小时'], [6, '6 小时'], [24, '24 小时'], [168, '7 天'], [720, '30 天']]
export function period(hours, now, alarm) {
  const end = tick(now)
  if (hours) return [stamp(end - hours * HOUR), now]
  const from = tick(alarm.firstStart || alarm.start) - HOUR / 2
  if (alarm.missingEnd && !alarm.ongoing) return [stamp(from), stamp(tick(alarm.start) + HOUR / 2)]
  const requested = alarm.end ? tick(alarm.end) + HOUR / 2 : Math.max(end, tick(alarm.start) + 1000)
  const to = Math.min(end, requested)
  return [stamp(from), stamp(Math.max(to, tick(alarm.start) + 1000))]
}
export function rangeError(from, to) {
  const span = tick(to) - tick(from)
  return !Number.isFinite(span) || span <= 0 ? '请检查起止时间' : span > 720 * HOUR ? '时段超过 30 天，请缩短后查询' : ''
}
export const unitKey = p => p.unit || `无单位 · ${p.type}`
// 四点同矿共用一个查询池。每批最多两个，给同库其他页面留出默认第三个名额。
export async function loadHistoryPoints(points, cached, signal, fetchPoint) {
  const results = []
  for (let i = 0; i < points.length; i += 2) {
    signal.throwIfAborted()
    const pair = await Promise.all(points.slice(i,i+2).map((p,j) =>
      cached.find(v => v.point.code === p.code) || fetchPoint(p,i+j)))
    results.push(...pair)
  }
  return results
}
export function canAdd(points, point) {
  if (points.some(p => p.code === point.code)) return '已添加'
  if (points.length >= 4) return '最多 4 个测点'
  const units = new Set([...points, point].filter(p => p.analog).map(unitKey))
  return units.size > 2 ? '最多两种单位' : ''
}
// 整段有报警或触及任一阈值时保留全景。隐藏标校只影响绘图，不改变报警结论。
export function canZoomHistory(view) {
  if (!view?.point.analog || !(view.point.alarmMax > 0) || view.events.some(e => e.level === 'ALARM')) return false
  const { alarmMax, alarmMin, cutoffMax } = view.point
  let hasReading = false
  for (const r of view.series.rows) {
    if (r.missing || r.value == null) continue
    if (r.value >= alarmMax / 2 || (alarmMin > 0 && (r.min ?? r.value) <= alarmMin) || (cutoffMax > 0 && r.value >= cutoffMax)) return false
    hasReading = true
  }
  return hasReading
}
export function downsample(rows, from, to, masked) {
  if (rows.length <= 2000) return null
  const start = tick(from), span = tick(to) - start
  const buckets = new Map()
  rows.forEach((r, i) => {
    if (r.missing || r.value == null) return
    const t = tick(r.time)
    if (masked?.(t)) return
    const key = Math.min(799, Math.floor((t - start) * 800 / span))
    const pair = buckets.get(key) || [i, i]
    if ((r.min ?? r.value) < (rows[pair[0]].min ?? rows[pair[0]].value)) pair[0] = i
    if (r.value >= rows[pair[1]].value) pair[1] = i
    buckets.set(key, pair)
  })
  return [...buckets.values()].flatMap(([a, b]) => a === b ? [a] : [Math.min(a, b), Math.max(a, b)])
}
// 在完整明细中查找矿报期间的原始读数，不能用抽稀结果或五分钟统计判断采样空白。
export function unsampledAlarms(view) {
  const { rows, mode } = view.series
  if (mode !== 'RAW') return []
  return view.events.filter(e => {
    if (e.level !== 'ALARM' || e.source !== 'MINE' || e.ongoing || !e.end || e.end < e.start ||
        e.start < view.from || e.end >= view.to) return false
    let lo = 0, hi = rows.length
    while (lo < hi) {
      const mid = Math.floor((lo + hi) / 2)
      if (rows[mid].time < e.start) lo = mid + 1
      else hi = mid
    }
    for (let i = lo; i < rows.length && rows[i].time <= e.end; i++) {
      if (!rows[i].missing && rows[i].value != null) return false
    }
    return true
  })
}
// 开关跳变压缩后，一条记录本身可能横跨多次故障。只切绘图线段，不改原始读数和导出。
export function historyPlot(src, spans, hideCal, from, to, gaps = []) {
  const blocks = spans.filter(e => e.level === 'FAULT' || (hideCal && e.type === '007'))
  for (const e of gaps) blocks.push({ a:tick(e.start), b:tick(e.end) })
  // 没有 007 矿报也可能只有标校状态位。先记下断口，再选每个时间段的可见极值。
  if (hideCal && src.plot) for (const r of src.rows) {
    if (r.calibration) blocks.push({ a:tick(r.time), b:tick(r.until || r.time) })
  }
  blocks.sort((a,b) => a.a - b.a)
  const masks = []
  for (const e of blocks) {
    const last = masks.at(-1)
    if (last && e.a <= last.b) last.b = Math.max(last.b, e.b)
    else masks.push({ a:e.a, b:e.b })
  }
  let plot = src.plot
  if (plot && masks.length && from && to) {
    let i = 0
    plot = downsample(src.rows, from, to, t => {
      while (i < masks.length && masks[i].b < t) i++
      return masks[i]?.a <= t
    })
  }
  const rows = plot ? plot.map(i => src.rows[i]) : src.rows
  const data = []
  const push = (t, row) => data.push({ value: [t, row?.value ?? null], row })
  let prior, maskIndex = 0
  for (const r of rows) {
    const start = tick(r.time), end = r.until ? tick(r.until) : start
    const prev = prior ? tick(prior.until || prior.time) : start
    while (maskIndex < masks.length && masks[maskIndex].b < prev) maskIndex++
    if (prior && (prior.segment !== r.segment || masks[maskIndex]?.a <= start)) push((prev + start) / 2)
    prior = r
    if (r.missing || (hideCal && r.calibration)) {
      push(start)
      continue
    }
    // 时间精度为秒，故障的起止两端均屏蔽。边界仅表示状态延续，不能当作新采样。
    let visible = start
    for (let i = maskIndex; i < masks.length && masks[i].a <= end; i++) {
      const { a, b } = masks[i]
      if (b < visible) continue
      if (a > visible) {
        push(visible, r)
        if (a - 1000 > visible) push(a - 1000, r)
      }
      push(Math.max(start, a))
      visible = b + 1000
    }
    if (visible <= end) {
      push(visible, r)
      if (end > visible) push(end, r)
    }
  }
  return data
}

// 曲线上色带：相邻 30 秒内的同一组事件合并，短时结束事件保留持续秒数。
// 这只改变展示，不改事件明细和报警起止时间。
export function mergeHistorySpans(spans, maxGap = 30_000) {
  const input = spans.filter(e => Number.isFinite(e.a) && Number.isFinite(e.b))
    .map(e => ({ ...e, b: Math.max(e.a, e.b), names: e.name ? [e.name] : [], counts: e.name ? { [e.name]: 1 } : {} }))
    .sort((a,b) => a.a - b.a || (a.level === 'FAULT') - (b.level === 'FAULT') || a.b - b.b)
  const out = []
  for (const item of input) {
    const last = out.at(-1)
    if (!last || item.a > last.b + maxGap) { out.push({ ...item }); continue }
    const names = [...new Set([...last.names, ...item.names])]
    last.b = Math.max(last.b, item.b)
    last.end = last.b
    last.names = names
    for (const name of item.names) last.counts[name] = (last.counts[name] || 0) + 1
    last.name = names.length === 1 ? `${names[0]}${last.counts[names[0]] > 1 ? ` ×${last.counts[names[0]]}` : ''}` : names.map(name => `${name}${last.counts[name] > 1 ? ` ×${last.counts[name]}` : ''}`).join(' · ')
    last.level = last.level === 'ALARM' || item.level !== 'FAULT' ? last.level : item.level
    last.shortSeconds = Math.round((last.b - last.a) / 1000)
  }
  return out.map(e => ({ ...e, shortSeconds: e.shortSeconds ?? Math.round((e.b - e.a) / 1000) }))
}

export function historySymbols(data) {
  if (data.length < 75) return { showSymbol: true, symbol: 'circle' }
  const single = (_, i) => data[i].value[1] != null && data[i-1]?.value[1] == null && data[i+1]?.value[1] == null
  if (!data.some(single)) return { showSymbol: false }
  return { showSymbol: true, symbol: (value, params) => single(value, params.dataIndex) ? 'circle' : 'none' }
}

const readingStatus = (r, events = []) => {
  if (r.conflict) return '同刻数值冲突'
  if (r.missing) return '读数不可用'
  if (r.calibration || (Number(r.status) & 4)) return '标校'
  const status = Number(r.status)
  if (!Number.isFinite(status)) return '—'
  const flags = []
  if (status & 1 || r.over) flags.push('超限')
  const at = tick(r.time)
  const inPowerCut = Number.isFinite(at) && events.some(e => e.type === '002' && tick(e.start) <= at && at <= tick(e.end || e.start))
  if (status & 2 || r.powerOff || inPowerCut) flags.push('断电')
  if (status & 128 || r.fault) flags.push('故障')
  return flags.length ? flags.join(' · ') : status === 0 ? '正常' : '故障'
}
export const statusText = (r, events = []) => (r.carried ? '延续 · ' : '') + readingStatus(r, events)
export function csvCell(v) {
  let s = String(v ?? '')
  if (typeof v === 'string' && /^\s*[=+@-]/.test(s)) s = "'" + s
  return `"${s.replaceAll('"', '""')}"`
}
export function downloadCsv(view) {
  const { point: p, mineCode, series } = view
  const records = [['矿井编码', '测点编码', '位置', '单位', '来源', '时间（北京时间）', '保持至', '读数 / 最大值', '平均值', '最小值', '开关状态', '读数状态', '校正前的统计时段起点（北京时间）'],
    ...series.rows.map(r => [mineCode, p.code, p.address, p.unit, { RAW: '原始', SWITCH: '开关跳变', STATS: '5 分钟统计' }[series.mode], r.time, r.until, r.value, r.avg, r.min, r.text, statusText(r), r.reportedTime])]
  const text = records.map(row => row.map(csvCell).join(',')).join('\r\n')
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob(['\uFEFF', text], { type: 'text/csv;charset=utf-8' }))
  a.download = `${p.name}-${p.code}-${view.from.slice(0, 10)}.csv`
  a.click()
  setTimeout(() => URL.revokeObjectURL(a.href), 1000)
}

// 只用内存补点。报警状态与开关数值含义不同，不由开关显示文字反推 0 / 1。
export function appendLive(view, point, from, to) {
  const rows = view.series.rows.filter(r => (r.until || r.time) >= from)
  if (rows[0]?.until && rows[0].time < from) rows[0] = { ...rows[0], time:from, carried:true }
  const last = rows.at(-1)
  const time = point?.valueTime
  if (time && time >= from && time <= to && (!last || (last.until || last.time) < time)) {
    const gap = last && tick(time) - tick(last.until || last.time) > 900000
    const segment = (last?.segment || 0) + (gap || last?.missing ? 1 : 0)
    const value = point.analog ? point.value : point.switchValue
    const missing = !!point.unavailable || value == null
    if (!point.analog && last && !gap && !last.missing && !missing && last.value === value && last.status === point.status) {
      rows[rows.length - 1] = { ...last, until: time }
    } else {
      rows.push({ time, until: point.analog ? null : time, text: point.text, status: point.status,
        value, missing, calibration: point.calibrationWindow, segment })
    }
  }
  const plot = view.point.analog ? downsample(rows, from, to) : null
  return { ...view, from, to, series: { ...view.series, rows, plot } }
}

// B.2 开关量状态位：曲线刻度固定为 0 / 1 / 2，文字只按国家字典解释。
const SWITCH_STATES = {
  '1001': ['停', '开'], '1002': ['关', '开'], '1003': ['无风', '有风'], '1004': ['停', '开'],
  '1005': ['关', '开'], '1006': ['逆风', '顺风'], '1007': ['空仓', '满仓'], '1008': ['无烟雾', '有烟雾'],
  '1009': ['断电', '复电'], '1010': ['停', '开'], '1011': ['无电', '有电'], '1012': ['无报警', '报警'],
  '1013': ['停止', '开启'], '1014': ['断开', '合并'], '1015': ['关', '开'],
  '4001': ['故障', '正常'], '4002': ['无电', '交流供电', '直流供电'],
}
export const switchStates = type => SWITCH_STATES[type] || ['0', '1', '2']

// 初查年表可能比采集快照新。保留已确认的结束时间，迟到的矿报接替原平台事件。
export function updateEvents(view, snapshot, from, to) {
  const rows = snapshot.historyEvents?.[view.point.code]
  if (view.mineCode !== snapshot.mineCode || !Array.isArray(rows)) return view.events
  const events = new Map(view.events.map(e => [e.id, e]))
  for (const e of rows) {
    if (e.start >= to) continue
    if (e.mergedFrom) events.delete(e.mergedFrom)
    const old = events.get(e.id)
    if (old?.end && !e.end) continue
    events.set(e.id, { ...e, peak:e.peak ?? old?.peak, report:e.report ?? old?.report })
  }
  const active = new Set(rows.filter(e => e.ongoing).map(e => e.id))
  return [...events.values()].map(e => e.ongoing && !active.has(e.id) ? { ...e, ongoing:false } : e)
    .filter(e => e.start < to && (e.end || (e.ongoing ? to : e.start)) >= from)
    .sort((a,b) => b.start.localeCompare(a.start))
}

// 从最近一段往前查，每次最多 24 小时，始终取原始读数。后端时段左闭右开。
export function reviewSegments(row) {
  return Math.ceil((tick(row.observed) - tick(row.start) + HOUR) / (24 * HOUR))
}
export function reviewPeriod(row, offset = 0) {
  const end = tick(row.observed) + HOUR / 2 - offset * 24 * HOUR
  return [stamp(Math.max(tick(row.start) - HOUR / 2, end - 24 * HOUR)), stamp(end)]
}
