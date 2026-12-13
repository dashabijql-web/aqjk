import { tick, stamp, HOUR, downsample } from '../utils/history'

export function mockHistory(mine, point, from, to, alarm, review, snapshotTime) {
  const p = { ...point }
  const start = tick(from), end = tick(to)
  const until = snapshotTime ? Math.min(end, tick(snapshotTime) + 1000) : end
  const trial = review?.rule === 'GAS_TRIAL' && review.sensorCode === point.code
  const stable = review?.rule === 'STABLE' && review.sensorCode === point.code
  const fan = review?.rule === 'FAN_GAS' && review.sensorCode === point.code
  const samePoint = review?.sensorCode === point.code && point.analog
  const gap = samePoint && review.rule === 'POINT_GAP'
  const repeated = samePoint && ['OVERS', 'BREAKS'].includes(review.rule)
  const comparison = stable || trial || fan || gap || repeated
  const stats = p.analog && end - start > 24 * HOUR
  const rows = []
  const events = []
  const step = p.analog ? stats ? 300000 : 60000 : Math.max(60000, Math.ceil((end - start) / 12))
  const base = Math.abs(p.value || (p.alarmMax || 1) * .12)
  const phase = Number(p.code.slice(-2)) || 3
  // 复核线索的起止对应一小时内的首次和末次起报。切换查询范围时仍用这一组时刻。
  const episodes = []
  if (repeated) {
    const first = tick(review.start), last = tick(review.observed)
    const fault = review.rule === 'BREAKS'
    for (let i = 0; i < review.magnitude; i++) {
      const a = first + Math.round((last - first) * i / (review.magnitude - 1) / 60000) * 60000
      const b = a + 120000
      if (a >= until || b <= start) continue
      const peak = fault ? null : +(p.alarmMax * 1.12).toFixed(3)
      episodes.push({ a, b, peak })
      const ongoing = snapshotTime ? b > tick(snapshotTime) : false
      events.unshift({ type: fault ? '004' : '001', name: fault ? '断线' : '超限', level: fault ? 'FAULT' : 'ALARM',
        start: stamp(a), end: ongoing ? null : stamp(b), ongoing, peak, source: 'MINE' })
    }
  }
  const mark = (f, len, type, name, level) => {
    const time = start + (end - start) * f, finish = time + (end - start) * len
    if (time < until) events.push({ type, name, level, start: stamp(time), end: finish < until ? stamp(finish) : null,
      ongoing: finish >= until, source: 'MINE' })
  }
  if (p.analog && p.alarmMax > 0) {
    p.cutoffMax = +(p.alarmMax * 1.5).toFixed(3)
    if (!comparison) mark(.31, .034, '007', '标校', 'INFO')
  }
  if (!comparison) mark(.705, .032, '004', '断线', 'FAULT')
  if (alarm && tick(alarm.start) < until && (alarm.ongoing || tick(alarm.end || alarm.start) >= start)) {
    events.push({ ...alarm, estimated: alarm.durationEstimated, level: alarm.level.toUpperCase(), name: alarm.typeName, peak: alarm.value })
  }
  let segment = 0
  for (let t = start, i = 0; t < until; t += step, i++) {
    const episode = episodes.find(e => t >= e.a && t < e.b)
    if ((gap && t > tick(review.start) && t <= tick(review.observed)) || (episode && episode.peak == null)) {
      segment = 1 + (rows.at(-1)?.segment ?? 0)
      continue
    }
    const f = (t - start) / (end - start)
    if (!comparison && f >= .705 && f < .737) continue
    const calibration = !comparison && !!p.alarmMax && f >= .31 && f < .344
    const wave = Math.sin(phase + 28 * f) * .22 + Math.sin(16 * f) * .16 + Math.sin(i * .4) * .04 + Math.sin(i * 1.312) * .025
    const elevated = alarm && !alarm.missingEnd && !alarm.durationEstimated && t >= tick(alarm.start) && (!alarm.end || t <= tick(alarm.end))
    const held = stable && t >= tick(review.start) && t <= tick(review.observed)
    let v = held ? review.stableValue : calibration ? p.alarmMax * 1.07 : (alarm && !elevated ? (p.alarmMax || 1) * .16 : base) * (1 + wave)
    if (episode) v = episode.peak
    if (fan) {
      const offset = t - tick(review.start)
      if (offset >= -300000 && offset < 300000) v = offset < 0 ? review.before : review.after
    }
    if (trial) {
      const offset = t - tick(review.time)
      if (offset < 0) v = review.before
      else if (review.kind === 'A') v = review.value
      else if (review.kind === 'C') v = offset < HOUR ? review.value : review.after
      else if (offset < 60000) v = review.value
      else v = offset < 300000 ? (5 * review.average - review.value) / 4 : review.after
    }
    const value = p.analog ? +v.toFixed(3) : i % 2
    rows.push({ time: stamp(t), value, min: stats ? held ? v : +(v * .76).toFixed(3) : null, avg: stats ? held ? v : +(v * .88).toFixed(3) : null,
      status: stats ? null : calibration ? 4 : 0, calibration, segment: !comparison && f >= .737 ? 1 : segment,
      text: p.analog ? null : value ? '开' : '停', until: p.analog ? null : stamp(Math.min(until - 1000, t + step - 1000)) })
  }
  return { point: p, mineCode: mine.code, from, to, events, alarmsLoaded: true, missingDates: [], recoverMax: p.alarmMax ? +(p.alarmMax * .8).toFixed(3) : null,
    series: { mode: stats ? 'STATS' : p.analog ? 'RAW' : 'SWITCH', rows, plot: downsample(rows, from, to), conflicts: 0 } }
}
