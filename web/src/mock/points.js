// 只用于演示；数量来自同一轮首页，位置、分站和读数均为模拟，不参与首页统计。
const samples = {
  ch4: ['0001', '%CH4', 1, 0.16], co: ['0004', 'ppm', 24, 3], o2: ['0012', '%', null, 20.8],
  temp: ['0003', '℃', 30, 22], fanLocal: ['1001'], fanMain: ['1010'], onoff: ['1004'],
  wind: ['0002', 'm/s', 6, 2.1], smoke: ['1008'], door: ['1002'], dust: ['0014', 'mg/m³', 4, 1.2],
}
const areas = ['采区回风巷', '工作面上隅角', '运输顺槽', '轨道上山', '进风巷', '回风联络巷', '掘进工作面']
export function mockPoints(mine, data) {
  const offline = mine.status === 'offline'
  const points = []
  function add(key, name, n) {
    const [type, unit, alarmMax, base] = samples[key]
    const analog = !!unit
    const i = points.length
    const online = !offline && i < mine.sensorsOnline
    const code = `${mine.code}01${analog ? 'MN' : 'KG'}${type}${String(i + 1).padStart(4, '0')}`
    const station = `S${String(i % mine.stations + 1).padStart(2, '0')}`
    const address = `${Math.floor(n / areas.length) + 1}号${areas[n % areas.length]}${name}`
    const value = analog && online ? +(base * (key === 'o2' ? 1 : (0.6 + (i * 7 % 13) / 20))).toFixed(2) : null
    points.push({ code, name, station, type, address, kind: data.sensorKinds.some(k => k.key === key) ? key : null,
      online, analog, unit, alarmMax, status: 0, switchValue: !analog && online ? 1 : null, alarmMin: key === 'o2' ? 18.5 : null, alarmText: key === 'smoke' ? '有烟雾' : key === 'door' ? '开' : '停',
      valueTime: online ? data.updateTime : null, value, text: !analog && online ? (key === 'smoke' ? '无烟雾' : key === 'door' ? '关' : '开') : null,
      unavailable: offline ? '矿井离线' : online ? null : '未收数据' })
  }
  for (const k of data.sensorKinds) {
    const total = k.mines.find(m => m.code === mine.code)?.total ?? 0
    for (let i = 0; i < total; i++) add(k.key, k.name, i)
  }
  for (let i = 0; points.length < mine.sensors; i++) {
    add(['wind', 'smoke', 'door', 'dust'][i % 4], ['风速', '烟雾', '风门', '粉尘'][i % 4], Math.floor(i / 4))
  }
  for (const a of data.alarms.filter(a => a.mineCode === mine.code && a.ongoing && a.level !== 'info' && !offline)) {
    const p = points.find(p => p.type === a.sensorType && !p.level)
    if (!p) continue
    Object.assign(p, { address: a.address, level: a.level, event: a.typeName, unavailable: a.readingLost ? '读数中断' : p.unavailable,
      value: typeof a.value === 'number' ? a.value : null, text: typeof a.value === 'string' ? a.value : null })
  }
  const stations = Array.from({ length: mine.stations || 0 }, (_, i) => ({
    code: `S${String(i + 1).padStart(2, '0')}`, address: areas[i % areas.length], time: offline ? null : data.updateTime,
    note: offline ? '矿井离线' : null, communication: offline ? null : '通讯正常', power: offline ? null : '交流供电',
  }))
  return { mineCode: mine.code, offline, stations, points: mine.sensors == null ? null : points, updateTime: data.updateTime }
}
