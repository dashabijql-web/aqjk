const labels = { ch4: '甲烷', co: '一氧化碳', o2: '氧气', temp: '温度', fanLocal: '局部通风机', fanMain: '主通风机', onoff: '设备开停' }
const groupOf = p => p.kind || `type:${p.type || '?'}`
const rank = p => p.level === 'alarm' ? 0 : p.level ? 1 : p.unavailable ? 2 : p.calibrationWindow ? 3 : 4

export function pointGroups(points) {
  const groups = new Map()
  for (const p of points) {
    const key = groupOf(p)
    if (!groups.has(key)) groups.set(key, { key, kind: p.kind, name: labels[key] || `${p.name} ${p.type || ''}`, count: 0 })
    groups.get(key).count++
  }
  const order = Object.keys(labels)
  const idx = g => g.kind ? order.indexOf(g.kind) : order.length
  return [...groups.values()].sort((a, b) => idx(a) - idx(b) || a.key.localeCompare(b.key))
}

export function pointRows(points, kind, status, input, station = '') {
  const q = input.trim().toLowerCase()
  return points.filter(p => (!kind || groupOf(p) === kind) && (!station || station === p.station)
    && (!status || (status === 'event' ? p.level : status === 'missing' ? p.unavailable : p.calibrationWindow))
    && (!q || [p.code, p.address, p.name, p.type, p.station].some(v => v?.toLowerCase().includes(q))))
    .sort((a, b) => {
      const byStatus = rank(a) - rank(b)
      if (byStatus) return byStatus
      if (groupOf(a) === groupOf(b)) {
        const av = a.analog && Number.isFinite(Number(a.value)) ? Number(a.value) : null
        const bv = b.analog && Number.isFinite(Number(b.value)) ? Number(b.value) : null
        if (av != null && bv != null && av !== bv) return bv - av
        if (av != null && bv == null) return -1
        if (av == null && bv != null) return 1
      }
      // 模拟量优先于同一状态下的开关量，便于先找到有浓度读数的测点。
      if (Boolean(a.analog) !== Boolean(b.analog)) return a.analog ? -1 : 1
      return a.code.localeCompare(b.code) || String(a.address || '').localeCompare(String(b.address || ''))
    })
}

export function pointLimit(p) {
  if (!p.analog) return p.alarmText || '—'
  return [p.alarmMin > 0 && `↓ ${p.alarmMin}`, p.alarmMax > 0 && `↑ ${p.alarmMax}`].filter(Boolean).join('  ') || '—'
}

export function stationLevel(s) {
  if (s.note) return 'unknown'
  if (['通讯中断', '故障'].includes(s.communication) || ['电源故障', '直流供电'].includes(s.power)) return 'warn'
  return s.communication === '通讯正常' && s.power === '交流供电' ? 'good' : 'unknown'
}
