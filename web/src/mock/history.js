import { tick, stamp, HOUR, downsample } from '../utils/history'

export function mockHistory(mine, point, from, to, alarm, review) {
  const p = { ...point }
  const start = tick(from), end = tick(to)
  const stable = review?.rule === 'STABLE' && review.sensorCode === point.code
  const stats = p.analog && end - start > 24 * HOUR
  const rows = []
  const events = []
  const step = p.analog ? stats ? 300000 : 60000 : Math.max(60000, Math.ceil((end - start) / 12))
  const base = Math.abs(p.value || (p.alarmMax || 1) * .12)
  const phase = Number(p.code.slice(-2)) || 3
  const mark = (f, len, type, name, level) => events.push({ type, name, level, start: stamp(start + (end - start) * f), end: stamp(start + (end - start) * (f + len)), source: 'MINE' })
  if (p.analog && p.alarmMax > 0) {
    p.cutoffMax = +(p.alarmMax * 1.5).toFixed(3)
    if (!stable) mark(.31, .034, '007', '标校', 'INFO')
  }
  if (!stable) mark(.705, .032, '004', '断线', 'FAULT')
  if (alarm) events.push({ ...alarm, level: alarm.level.toUpperCase(), name: alarm.typeName, peak: alarm.value })
  for (let t = start, i = 0; t < end; t += step, i++) {
    const f = (t - start) / (end - start)
    if (!stable && f >= .705 && f < .737) continue
    const calibration = !stable && !!p.alarmMax && f >= .31 && f < .344
    const wave = Math.sin(phase + 28 * f) * .22 + Math.sin(16 * f) * .16 + Math.sin(i * .4) * .04 + Math.sin(i * 1.312) * .025
    const elevated = alarm && t >= tick(alarm.start) && (!alarm.end || t <= tick(alarm.end))
    const held = stable && t >= tick(review.start) && t <= tick(review.observed)
    const v = held ? review.stableValue : calibration ? p.alarmMax * 1.07 : (alarm && !elevated ? (p.alarmMax || 1) * .16 : base) * (1 + wave)
    const value = p.analog ? +v.toFixed(3) : i % 2
    rows.push({ time: stamp(t), value, min: stats ? held ? v : +(v * .76).toFixed(3) : null, avg: stats ? held ? v : +(v * .88).toFixed(3) : null,
      status: stats ? null : calibration ? 4 : 0, calibration, segment: !stable && f >= .737 ? 1 : 0,
      text: p.analog ? null : value ? '开' : '停', until: p.analog ? null : stamp(Math.min(end - 1000, t + step - 1000)) })
  }
  return { point: p, mineCode: mine.code, from, to, events, alarmsLoaded: true, missingDates: [], recoverMax: p.alarmMax ? +(p.alarmMax * .8).toFixed(3) : null,
    series: { mode: stats ? 'STATS' : p.analog ? 'RAW' : 'SWITCH', rows, plot: downsample(rows, from, to), conflicts: 0 } }
}
