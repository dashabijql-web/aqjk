import { HOUR, tick, stamp } from './history'

export const levels = { ALARM: '报警', FAULT: '故障', INFO: '标校', WARN: '预警', OTHER: '其他' }
export const states = { live: '进行中', done: '已恢复', missing: '缺结束时间', stat: '统计补检' }
export const names = r => [...new Set(r.items.map(i => i.name))]
export const reports = (r, key) => [...new Set(r.items.map(i => i.report?.[key]).filter(Boolean))].join(' / ')
export const statOnly = r => !!r.items?.length && r.items.every(item => item.estimated)
export function periodStart(value, hourly) {
  const text = String(value || '').replace('T', ' ')
  return tick(hourly ? `${text.slice(0, 13)}:00:00` : `${text.slice(0, 10)} 00:00:00`)
}
export const seconds = r => r.end && !r.missingEnd && !r.ongoing && !r.items?.some(item => item.estimated) ? (tick(r.end) - tick(r.start)) / 1000 : null
export const state = r => [r.ongoing && '进行中', r.missingEnd && '缺结束时间', r.end && (statOnly(r) ? '统计补检' : '已恢复')].filter(Boolean).join(' · ')
export function duration(s) {
  if (s == null || s < 0) return '—'
  if (s < 60) return `${s} 秒`
  if (s < 3600) return `${Math.floor(s / 60)}分${s % 60}秒`
  return `${Math.floor(s / 3600)}时${Math.floor(s / 60) % 60}分`
}
export function rowDuration(r, now) {
  if (r.missingEnd) return '—（缺结束时间）'
  if (statOnly(r)) return r.start === r.end ? '<1分' : '时长未知'
  if (r.items.some(a => a.estimated)) return '含统计时刻'
  return duration(r.ongoing ? Math.max(0, (tick(now)-tick(r.start))/1000) : seconds(r))
}
export function prepare(data, view) {
  const mines = new Map(data.mines.map(m => [m.code, m]))
  return view.rows.filter(r => mines.has(r.mineCode)).map(r => {
    const mine = mines.get(r.mineCode)
    const reason = reports(r, 'reason'), handle = reports(r, 'handle')
    return { ...r, mine: mine.name, region: mine.region, reason, handle, types: names(r),
      search: [r.address, r.sensorCode, reason, handle].join(' ').toLowerCase() }
  }).sort((a,b) => Number(!!b.ongoing) - Number(!!a.ongoing) || (a.ongoing && Number(!!b.gasOver) - Number(!!a.gasOver)) ||
    b.start.localeCompare(a.start) || a.sensorCode.localeCompare(b.sensorCode))
}
export function selectRows(rows, f) {
  const q = f.q.trim().toLowerCase()
  return rows.filter(r => (!f.area || r.region === f.area || r.mineCode === f.area) && (!f.sensor || r.sensorName === f.sensor) &&
    (!f.fanOnly || r.fanPair) &&
    (!f.type || r.types.includes(f.type)) && (!q || r.search.includes(q)) && (!r.carried || f.state === 'live') &&
    (!f.state || (f.state === 'live' ? r.ongoing : f.state === 'done' ? !!r.end && !statOnly(r) : f.state === 'stat' ? statOnly(r) : r.missingEnd)))
}
export function summary(rows, detail) {
  const lengths = detail.map(seconds).filter(s => s != null && s >= 0)
  return { alarm: rows.filter(r => !r.carried && r.level === 'ALARM').length, fault: rows.filter(r => !r.carried && r.level === 'FAULT').length,
    live: detail.filter(r => r.ongoing).length,
    average: lengths.length ? Math.round(lengths.reduce((a,b) => a+b,0) / lengths.length) : null }
}
export function analyze(rows, detail, mines, from, to) {
  const step = tick(to) - tick(from) <= 48 * HOUR ? HOUR : 24 * HOUR
  const base = tick(from.slice(0, step === HOUR ? 13 : 10) + (step === HOUR ? ':00:00' : ' 00:00:00'))
  const trend = Array.from({ length: Math.ceil((tick(to) - base) / step) }, (_,i) => ({
    label: stamp(base + i * step).slice(5,step === HOUR ? 16 : 10), alarm:0, fault:0 }))
  const mix = new Map(mines.map(m => [m.code, { name:m.name, gas:0, sw:0, fault:0, other:0 }]))
  const points = new Map(), pairs = new Map()
  for (const r of rows) {
    const m = mix.get(r.mineCode)
    if (r.carried || !m || !['ALARM','FAULT'].includes(r.level)) continue
    const bin = trend[Math.floor((tick(r.start) - base) / step)]
    if (bin) bin[r.level === 'FAULT' ? 'fault' : 'alarm']++
    m[r.level === 'FAULT' ? 'fault' : r.gasOver ? 'gas' : r.switchPoint ? 'sw' : 'other']++
  }
  for (const r of detail) {
    if (r.carried) continue
    const key = `${r.mineCode}:${r.sensorCode}`
    if (!points.has(key)) points.set(key,{ row:r, count:0 })
    const entry = points.get(key)
    if (r.start > entry.row.start) entry.row = r
    entry.count++
    for (const type of r.types) {
      const name = `${type} × ${r.sensorName}`
      if (!pairs.has(name)) pairs.set(name,{ name, count:0, row:r })
      pairs.get(name).count++
    }
  }
  const rank = map => [...map.values()].sort((a,b) => b.count - a.count).slice(0,10)
  return { trend, hourly: step === HOUR, mix:[...mix.values()], points:rank(points), pairs:rank(pairs),
    carried: detail.filter(r => r.carried).length }
}
