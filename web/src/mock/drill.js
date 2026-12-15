import { MINES } from '../config/mines'

/**
 * 下钻查询与智能模块（D/B/C/F/F0/E）的高保真离线演示数据。
 * 严格遵循徐矿集团 11 矿真实编码、工作面命名、阈值与现场特征（玉华 0044 激光甲烷、新安炮烟 CO、郭家河/新安/张双楼统计不可靠标记等），
 * 且确保返回结构与 Spring Boot 真实后端 DTO 字段 100% 同构。
 */

const UNRELIABLE_STAT_MINES = new Set(['610301006605', '620823009201', '620823009203'])
const YUHUA_MINE = '141026014453'

function pad(n) { return String(n).padStart(2, '0') }
export function fmtDt(d) {
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}
function fmtDate(d) {
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}
function parseDt(str) {
  if (!str) return new Date()
  return new Date(str.replace(' ', 'T'))
}

// 确定性伪随机，保证切换视图与刷新时同一测点数据稳定一致
function hashStr(s) {
  let h = 2166136261
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i)
    h = Math.imul(h, 16777619)
  }
  return (h >>> 0) / 4294967295
}
function seededRand(seed) {
  let x = (Math.floor(seed * 1e9) || 1234567) >>> 0
  return () => {
    x ^= x << 13
    x ^= x >>> 17
    x ^= x << 5
    return (x >>> 0) / 4294967296
  }
}

const FACES_BY_MINE = {
  '652201028630': ['42205采面回风', '42205上隅角', '+170西翼回风大巷', '170东主运皮带机尾', '42205注氮管路处', '主斜井井口'],
  '652923021494': ['72104轨道联络巷', '72103掘进面回风', '21采区下8煤石门', '52111掘进工作面', '下组煤变电所', '中央水泵房'],
  '652923021507': ['110503采面回风T1', '110503采面回风T2', '110503进风巷T3', '110407掘进面迎头', '西翼总回风巷', '主井井口'],
  '654226009814': ['A4301采面回风巷', 'A3里段中部皮带机尾', 'A4302掘进面迎头', '北翼采区变电所', '二水平总回风', '地面抽风机房'],
  '654226019550': ['2103综采面上隅角', '2103回风顺槽', '东翼轨道上山', '主扇风机房', '中央变电所', '胶带机头硐室'],
  '610301006605': ['1312综放面上隅角', '1312回风顺槽300m', '二盘区东翼放水巷', '1305掘进面迎头', '二盘区变电所', '西翼回风大巷'],
  '620823009201': ['一采区轨道上山回风', '3203回撤工作面', '800m总回风巷', '2207运输顺槽', '一采区变电所', '副井井底车场'],
  '620823009202': ['2513材料道回风', '2513采面上隅角', '二采区变电所', '二区段石门绕道', '1#主通风机房', '中央皮带大巷'],
  '620823009203': ['24采区回风1', '21采区回风大巷', '24采区绞车房', '74104掘进工作面', '西翼胶带机头', '中央水仓'],
  '110201801000': ['九煤中央变电所进风', '9104综采面回风', '9106掘进面迎头', '主运大巷皮带机尾', '地面抽风机房', '东翼总回风'],
  '141026014453': ['2403拆除(Y型)回风T1', '2407切眼掘进面', '1412辅助进风巷', '1411安装工作面', '2404回风巷口', '主水仓泵房'],
}

const SENSOR_BLUEPRINTS = [
  { type: '0001', name: '甲烷', analog: true, unit: '%CH4', alarmMax: 1.0, disAlarmMax: 0.8, cutoffMax: 1.5, recoverMax: 1.0, base: 0.14, span: 0.16 },
  { type: '0043', name: '甲烷', analog: true, unit: '%CH4', alarmMax: 0.8, disAlarmMax: 0.65, cutoffMax: 1.2, recoverMax: 0.8, base: 0.09, span: 0.12 },
  { type: '0004', name: '一氧化碳', analog: true, unit: 'ppm', alarmMax: 24, disAlarmMax: 20, cutoffMax: null, recoverMax: null, base: 2, span: 6 },
  { type: '0012', name: '氧气', analog: true, unit: '%', alarmMax: null, alarmMin: 18.5, disAlarmMin: 19.0, base: 20.6, span: 0.4 },
  { type: '0002', name: '风速', analog: true, unit: 'm/s', alarmMax: 8.0, alarmMin: 0.25, disAlarmMin: 0.35, base: 2.4, span: 1.4 },
  { type: '0003', name: '温度', analog: true, unit: '℃', alarmMax: 30.0, alarmMin: null, base: 21.5, span: 3.5 },
  { type: '1001', name: '局部通风机', analog: false, unit: '', states: ['停', '开'] },
  { type: '1010', name: '主要通风机', analog: false, unit: '', states: ['停', '开'] },
  { type: '1002', name: '风门', analog: false, unit: '', states: ['关', '开'] },
  { type: '1003', name: '风筒', analog: false, unit: '', states: ['无风', '有风'] },
  { type: '1004', name: '设备开停', analog: false, unit: '', states: ['停', '开'] },
  { type: '1005', name: '烟雾', analog: false, unit: '', states: ['无烟', '有烟'] },
  { type: '4002', name: '电源状态', analog: false, unit: '', states: ['故障', '交流', '直流'] },
]

const REPORT_TEMPLATES = [
  { reason: '放炮后炮烟扩散至回风流', handle: '加强局部通风稀释，现场瓦检员复核后恢复正常', people: '张值班' },
  { reason: '掘进面主备局扇倒机试验', handle: '倒机切换完成，备用风机运行正常', people: '李工' },
  { reason: '井下检修挪移风筒传感器', handle: '检修完毕复装校验，信号稳定', people: '宋广旭' },
  { reason: '皮带巷防爆柴油车短时经过尾气波动', handle: '通知车队限速错峰通行，持续监测已回落', people: '王调度' },
  { reason: '上级变电所短暂倒闸切换直流备电', handle: '市电恢复，分站切换回交流供电', people: '黄雅婧' },
  { reason: '采面割煤期间上隅角瓦斯短时涌出', handle: '加大上隅角抽采负压并挂设导风帘', people: '刘通防' },
]

function reportForSensor(sensorType, seq) {
  if (sensorType === '0004') return REPORT_TEMPLATES[0]
  if (sensorType === '0001' || sensorType === '0043' || sensorType === '0044') return REPORT_TEMPLATES[5]
  if (sensorType === '1001' || sensorType === '1010') return REPORT_TEMPLATES[1]
  if (sensorType === '1003' || sensorType === '1002') return REPORT_TEMPLATES[2]
  if (sensorType === '4002') return REPORT_TEMPLATES[4]
  return REPORT_TEMPLATES[seq % REPORT_TEMPLATES.length]
}

function buildStationsForMine(mine, rand, now) {
  const faces = FACES_BY_MINE[mine.code] || ['一采区变电所', '二采区回风巷', '中央水泵房', '主运大巷']
  const count = 8 + Math.floor(rand() * 7)
  const list = []
  for (let i = 1; i <= count; i++) {
    const code = `${mine.code}${String(i).padStart(5, '0')}`
    const loc = faces[(i - 1) % faces.length]
    const roll = rand()
    const commStatus = roll < 0.05 ? '1' : '0'
    const powerStatus = commStatus === '1' ? '0' : (roll < 0.14 ? '2' : '1')
    const commName = commStatus === '0' ? '通讯正常' : '通讯中断'
    const powerName = powerStatus === '1' ? '交流供电' : powerStatus === '2' ? '直流备电' : '电源故障'
    const state = commStatus !== '0' || powerStatus === '0' ? 'down' : (powerStatus === '2' ? 'warn' : 'ok')
    list.push({
      code,
      address: `${loc} ${i}#分站`,
      commStatus,
      commName,
      powerStatus,
      powerName,
      state,
      sensorCount: 0,
      onlineCount: 0,
      alarmCount: 0,
      valueTime: fmtDt(new Date(now.getTime() - Math.floor(rand() * 25) * 1000)),
    })
  }
  return list
}

function generateMineCatalog(mine, screenData) {
  const now = parseDt(screenData?.updateTime)
  const rand = seededRand(hashStr(mine.code))
  const faces = FACES_BY_MINE[mine.code] || ['一采区回风', '二采区进风', '主运大巷', '中央变电所']
  const stations = buildStationsForMine(mine, rand, now)
  const screenMine = screenData?.mines?.find((m) => m.code === mine.code)
  const liveAlarms = (screenData?.alarms || []).filter((a) => a.mineCode === mine.code && a.ongoing)

  const points = []
  let seq = 1

  // 先把首页正在进行的报警测点同步进来，保证大屏与单矿页 100% 对数一致
  const usedCodes = new Set()
  for (const a of liveAlarms) {
    const st = stations[(seq - 1) % stations.length]
    const sCode = a.sensorCode || `${mine.code}01${typeof a.value === 'number' ? 'MN' : 'KG'}${a.sensorType || '0004'}${String(seq).padStart(2, '0')}`
    usedCodes.add(sCode)
    const analog = typeof a.value === 'number'
    const isFault = a.level === 'fault'
    const sType = a.sensorType || (analog ? '0004' : '1001')
    const rep = reportForSensor(sType, seq)
    const ongoingAlarm = {
      key: a.id || `${sCode}|${a.type}|${a.start}`,
      sensor: sCode,
      sensorType: a.sensorType || (analog ? '0004' : '1001'),
      sensorTypeName: a.sensorName || (analog ? '一氧化碳' : '局部通风机'),
      address: a.address,
      type: a.type || '001',
      typeName: a.typeName || '超限',
      level: isFault ? 'FAULT' : 'ALARM',
      start: a.start,
      end: null,
      ended: false,
      durationSeconds: Math.max(60, Math.round((now - parseDt(a.start)) / 1000)),
      value: typeof a.value === 'number' ? a.value : null,
      alarmValue: a.alarmValue || (analog ? 24 : null),
      unit: a.unit || (analog ? 'ppm' : ''),
      low: !!a.low,
      source: a.source || 'MINE',
      unreported: !!a.unreported,
      repeatCount: a.repeatCount || 1,
      estimated: !!a.durationEstimated,
      readingLost: !!a.readingLost,
      recoveredSince: a.recoveredSince || null,
      closeReason: null,
      companions: a.companions || [],
      report: a.unreported ? null : { reason: rep.reason, handle: rep.handle, addTime: fmtDt(new Date(now.getTime() - 120000)), addPeople: rep.people },
    }
    points.push({
      code: sCode,
      station: st.code,
      type: ongoingAlarm.sensorType,
      typeName: ongoingAlarm.sensorTypeName,
      analog,
      address: a.address,
      unit: ongoingAlarm.unit,
      value: analog ? a.value : null,
      other: analog ? null : '0',
      stateText: analog ? null : (typeof a.value === 'string' ? a.value : '停'),
      valueTime: fmtDt(new Date(now.getTime() - 12000)),
      online: !isFault,
      statusBits: isFault ? 128 : 1,
      statusState: isFault ? 'fault' : 'alarm',
      statusLabel: ongoingAlarm.typeName,
      calibrating: false,
      faulty: isFault,
      alarming: !isFault,
      alarmType: ongoingAlarm.type,
      alarmTypeName: ongoingAlarm.typeName,
      alarmMax: ongoingAlarm.alarmValue,
      alarmMin: a.low ? ongoingAlarm.alarmValue : null,
      disAlarmMax: ongoingAlarm.alarmValue ? Number((ongoingAlarm.alarmValue * 0.85).toFixed(2)) : null,
      cutoffMax: ongoingAlarm.sensorType === '0001' ? 1.5 : null,
      recoverMax: ongoingAlarm.sensorType === '0001' ? 1.0 : null,
      ongoingAlarm,
    })
    st.sensorCount++
    if (!isFault) st.onlineCount++
    if (!isFault) {
      st.alarmCount++
      if (st.state === 'ok') st.state = 'warn'
    }
    seq++
  }

  // 生成全矿典型测点矩阵（每矿约 46 个高密度代表性测点，覆盖 13 种类型）
  for (let i = 0; i < 46; i++) {
    const bp = SENSOR_BLUEPRINTS[i % SENSOR_BLUEPRINTS.length]
    const actualType = (mine.code === YUHUA_MINE && bp.type === '0043') ? '0044' : bp.type
    const st = stations[i % stations.length]
    const face = faces[(i + Math.floor(i / SENSOR_BLUEPRINTS.length)) % faces.length]
    const code = `${mine.code}01${bp.analog ? 'MN' : 'KG'}${actualType}${String(seq++).padStart(2, '0')}`
    if (usedCodes.has(code)) continue

    const roll = rand()
    const calibrating = bp.analog && (actualType === '0001' || actualType === '0004') && roll < 0.045
    const faulty = !calibrating && (st.state === 'down' || roll > 0.965)
    const offline = !faulty && !calibrating && roll > 0.945
    const online = !faulty && !offline

    let val = null
    let other = null
    let stateText = null
    if (bp.analog) {
      if (calibrating) val = actualType === '0004' ? 420 : 1.96
      else if (faulty) val = 0
      else if (actualType === '0004') val = rand() < 0.72 ? 0 : Number((1 + rand() * 5).toFixed(0))
      else val = Number((bp.base + (rand() - 0.35) * bp.span).toFixed(actualType === '0001' || actualType === '0043' || actualType === '0044' ? 2 : 1))
      if (val < 0) val = 0
    } else {
      other = actualType === '4002' ? (st.powerStatus === '2' ? '2' : '1') : (actualType === '1002' || actualType === '1005' ? '0' : '1')
      stateText = bp.states[Number(other)] ?? '正常'
    }

    const statusState = faulty ? 'fault' : offline ? 'offline' : calibrating ? 'calibrate' : 'normal'
    const statusLabel = faulty ? '传感器故障' : offline ? '无近期数据' : calibrating ? '标校中' : '正常'
    const valueTime = offline
      ? fmtDt(new Date(now.getTime() - (45 + Math.floor(rand() * 90)) * 60000))
      : fmtDt(new Date(now.getTime() - Math.floor(rand() * 40) * 1000))

    points.push({
      code,
      station: st.code,
      type: actualType,
      typeName: bp.name,
      analog: bp.analog,
      address: `${face}${bp.name}${Math.floor(i / SENSOR_BLUEPRINTS.length) + 1}#`,
      unit: bp.unit,
      value: val,
      other,
      stateText,
      valueTime,
      online,
      statusBits: faulty ? 128 : calibrating ? 4 : 0,
      statusState,
      statusLabel,
      calibrating,
      faulty,
      alarming: false,
      alarmType: null,
      alarmTypeName: null,
      alarmMax: bp.alarmMax ?? null,
      alarmMin: bp.alarmMin ?? null,
      disAlarmMax: bp.disAlarmMax ?? null,
      cutoffMax: bp.cutoffMax ?? null,
      recoverMax: bp.recoverMax ?? null,
      ongoingAlarm: null,
    })
    st.sensorCount++
    if (online) st.onlineCount++
  }

  // 分组统计
  const grpMap = new Map()
  for (const p of points) {
    let g = grpMap.get(p.type)
    if (!g) {
      g = { type: p.type, name: p.typeName, analog: p.analog, total: 0, online: 0, alarming: 0, faulty: 0 }
      grpMap.set(p.type, g)
    }
    g.total++
    if (p.online) g.online++
    if (p.alarming) g.alarming++
    if (p.faulty) g.faulty++
  }

  // 近期已结束报警（带矿上原因/处置）
  const recentEnded = []
  for (let i = 0; i < 12; i++) {
    const pt = points[(i * 3 + 2) % points.length]
    const rep = reportForSensor(pt.type, i)
    const endDt = new Date(now.getTime() - (25 + i * 72 + Math.floor(rand() * 30)) * 60000)
    const dur = 95 + Math.floor(rand() * 820)
    const startDt = new Date(endDt.getTime() - dur * 1000)
    const isFault = i % 4 === 3
    const isLow = pt.alarmMin > 0 && !pt.alarmMax
    const mockVal = pt.analog
      ? (isLow
        ? Number((pt.alarmMin - 0.3 - rand() * 0.6).toFixed(1))
        : Number(((pt.alarmMax || 1) * (1.05 + rand() * 0.28)).toFixed(pt.type === '0004' ? 0 : 2)))
      : null
    recentEnded.push({
      key: `${pt.code}|${isFault ? '004' : '001'}|${fmtDt(startDt)}`,
      sensor: pt.code,
      sensorType: pt.type,
      sensorTypeName: pt.typeName,
      address: pt.address,
      type: isFault ? '004' : '001',
      typeName: isFault ? '断线' : (isLow ? '低限' : '超限'),
      level: isFault ? 'FAULT' : 'ALARM',
      start: fmtDt(startDt),
      end: fmtDt(endDt),
      ended: true,
      durationSeconds: dur,
      value: mockVal,
      alarmValue: isLow ? pt.alarmMin : pt.alarmMax,
      unit: pt.unit,
      low: isLow,
      source: i === 5 ? 'REALTIME' : 'MINE',
      unreported: i === 5,
      repeatCount: i === 1 ? 3 : 1,
      estimated: false,
      readingLost: false,
      recoveredSince: null,
      closeReason: null,
      companions: i === 0 ? ['002'] : [],
      report: i === 5 ? null : { reason: rep.reason, handle: rep.handle, addTime: fmtDt(new Date(endDt.getTime() + 180000)), addPeople: rep.people },
    })
  }

  const ongoing = points.filter((p) => p.ongoingAlarm).map((p) => p.ongoingAlarm)
  const ch4Trend = screenMine?.ch4Trend || Array.from({ length: 24 }, (_, h) => Number((0.08 + Math.sin((h + hashStr(mine.code) * 6) / 3.8) * 0.06 + rand() * 0.05).toFixed(2)))
  const coTrend = screenMine?.coTrend || Array.from({ length: 24 }, (_, h) => (mine.code === '620823009201' && (h === 21 || h === 22) ? 36 + Math.floor(rand() * 20) : Math.floor(rand() * 4)))
  const sensorsTotal = screenMine?.sensors ?? points.length * 6
  const sensorsOnline = screenMine?.sensorsOnline ?? Math.round(sensorsTotal * 0.992)

  return {
    mine: {
      code: mine.code,
      name: mine.name,
      fullName: mine.fullName,
      region: mine.region,
      db: mine.db,
      offline: screenMine?.status === 'offline',
      realtimeLoaded: true,
      alarmsLoaded: true,
      dataTime: fmtDt(now),
      lastSeen: screenMine?.lastTime || fmtDt(new Date(now.getTime() - 18000)),
      lastUpload: screenMine?.lastTime || fmtDt(new Date(now.getTime() - 18000)),
      sensorsTotal,
      sensorsOnline,
      stationsTotal: stations.length,
      stationsAbnormal: stations.filter((s) => s.state !== 'ok').length,
      ongoingAlarms: ongoing.filter((a) => a.level === 'ALARM').length,
      ongoingFaults: ongoing.filter((a) => a.level === 'FAULT').length,
      ch4At: screenMine?.ch4At || { value: Math.max(...ch4Trend.filter((x) => x != null), 0.14), alarm: 1.0, address: points.find((p) => p.type === '0001')?.address || '', sensor: points.find((p) => p.type === '0001')?.code },
      coAt: screenMine?.coAt || { value: Math.max(...coTrend.filter((x) => x != null), 0), alarm: 24, address: points.find((p) => p.type === '0004')?.address || '', sensor: points.find((p) => p.type === '0004')?.code },
      ch4Trend,
      coTrend,
      ch4TrendPeaks: ch4Trend.map((v, i) => {
        if (v == null) return null
        const ch4Pts = points.filter((p) => p.type === '0001')
        const pt = ch4Pts[i % Math.max(1, ch4Pts.length)]
        return pt ? { value: v, sensor: pt.code, address: pt.address, time: fmtDt(new Date(now.getTime() - (ch4Trend.length - 1 - i) * 3600000)) } : null
      }),
      coTrendPeaks: coTrend.map((v, i) => {
        if (v == null) return null
        const coPts = points.filter((p) => p.type === '0004')
        const pt = coPts[i % Math.max(1, coPts.length)]
        return pt ? { value: v, sensor: pt.code, address: pt.address, time: fmtDt(new Date(now.getTime() - (coTrend.length - 1 - i) * 3600000)) } : null
      }),
      kinds: [
        { kind: 'CH4', total: 68, online: 68 },
        { kind: 'CO', total: 42, online: 41 },
        { kind: 'O2', total: 18, online: 18 },
        { kind: 'TEMP', total: 24, online: 24 },
        { kind: 'LOCAL_FAN', total: 16, online: 16 },
        { kind: 'MAIN_FAN', total: 4, online: 4 },
        { kind: 'DOOR', total: 22, online: 22 },
      ],
    },
    stations,
    typeGroups: [...grpMap.values()],
    points,
    ongoing,
    recentEnded,
  }
}

export function getMockMinePoints(mineCode, screenData) {
  const mine = MINES.find((m) => m.code === mineCode) || MINES[0]
  return generateMineCatalog(mine, screenData)
}

export function getMockSensorHistory(params, screenData) {
  const sensorCode = params.sensor || '62082300920101MN000401'
  const mineCode = sensorCode.slice(0, 12)
  const mine = MINES.find((m) => m.code === mineCode) || MINES[0]
  const catalog = generateMineCatalog(mine, screenData)
  const pt = catalog.points.find((p) => p.code === sensorCode) || catalog.points[0]

  const now = parseDt(screenData?.updateTime)
  const to = params.to ? parseDt(params.to) : now
  const from = params.from ? parseDt(params.from) : new Date(to.getTime() - 24 * 3600000)
  const spanHours = Math.max(0.5, (to - from) / 3600000)
  const useRaw = !pt.analog || spanHours <= 24.5
  const mode = !pt.analog ? 'switch' : (useRaw ? 'raw' : 'stat5m')
  const rand = seededRand(hashStr(sensorCode + mode))

  const isCh4 = pt.type === '0001' || pt.type === '0011' || pt.type === '0043' || pt.type === '0044'
  const isCo = pt.type === '0004'
  const limit = pt.alarmMax || (isCh4 ? 1.0 : isCo ? 24 : 8.0)
  const cutoff = pt.cutoffMax || (isCh4 ? 1.5 : null)
  const recover = pt.recoverMax || (isCh4 ? 1.0 : null)

  const points = []
  const bands = []
  let maxVal = null
  let minVal = null
  let maxTime = null
  let minTime = null
  let sum = 0
  let cnt = 0

  if (!pt.analog) {
    // 开关量阶梯曲线（只返回跳变点 + 首尾）
    const steps = 16
    const stepMs = (to - from) / steps
    let cur = 1
    for (let i = 0; i <= steps; i++) {
      const t = new Date(from.getTime() + i * stepMs)
      if (i === 5 || i === 11) cur = 0
      else if (i === 7 || i === 12) cur = 1
      points.push({ t: fmtDt(t), v: cur, raw: String(cur), status: cur === 0 ? 1 : 0, gapAfter: false, shifted: false, origSlot: null })
      if (i === 5) {
        const endT = new Date(from.getTime() + 7 * stepMs)
        bands.push({
          key: `${sensorCode}|001|${fmtDt(t)}`, kind: 'alarm', type: '001', typeName: '超限',
          start: fmtDt(t), end: fmtDt(endT), ended: true, durationSeconds: Math.round((endT - t) / 1000),
          peakValue: null, alarmValue: null, unit: '', low: false, source: 'MINE', unreported: false,
          report: { reason: '主备风机例行切换试验', handle: '备机切换平稳，已恢复运行', addTime: fmtDt(new Date(endT.getTime() + 180000)), addPeople: '李工' },
        })
      }
    }
  } else if (useRaw) {
    // 24h 内原始分钟曲线：含真实波动、一次标校尖峰（可被「隐藏标校尖峰」开关滤除）、一次短时断线断弧、一次超限/临近峰
    const totalPts = Math.min(360, Math.max(60, Math.round(spanHours * 18)))
    const stepMs = (to - from) / totalPts
    const calIdx = Math.floor(totalPts * 0.34)
    const gapIdx = Math.floor(totalPts * 0.62)
    const peakIdx = Math.floor(totalPts * 0.79)
    const base = isCh4 ? 0.14 : isCo ? 2.0 : (pt.value || 2.2)
    const amp = isCh4 ? 0.06 : isCo ? 2.5 : 0.6
    const hasAlarmPeak = pt.alarming || isCo || isCh4

    for (let i = 0; i <= totalPts; i++) {
      const t = new Date(from.getTime() + i * stepMs)
      const ts = fmtDt(t)
      // 模拟断线/静默断弧（连续 5 点无数据）
      if (i > gapIdx && i < gapIdx + 5) continue
      const isCal = (isCh4 || isCo) && i >= calIdx && i <= calIdx + 3
      const isPeak = hasAlarmPeak && i >= peakIdx && i <= peakIdx + 6
      let v
      let status = 0
      if (isCal) {
        status = 4
        v = isCh4 ? 1.98 : 460
      } else if (isPeak) {
        const bell = Math.sin(((i - peakIdx) / 6) * Math.PI)
        const peakTarget = pt.alarming ? Math.max(limit * 1.28, pt.value || limit * 1.2) : (isCo ? limit * 1.35 : limit * 0.38)
        v = base + bell * (peakTarget - base) + (rand() - 0.5) * amp * 0.25
        if (v >= limit) status = 1
      } else {
        v = base + Math.sin(i / 14) * amp + (rand() - 0.5) * amp * 0.65
      }
      v = Math.max(0, Number(v.toFixed(isCh4 ? 2 : isCo ? 1 : 2)))
      const gapAfter = i === gapIdx
      points.push({ t: ts, v, max: null, avg: null, min: null, raw: String(v), status, gapAfter, shifted: false, origSlot: null })
      if (status !== 4) {
        if (maxVal == null || v > maxVal) { maxVal = v; maxTime = ts }
        if (minVal == null || v < minVal) { minVal = v; minTime = ts }
        sum += v
        cnt++
      }
    }

    if (isCh4 || isCo) {
      const cStart = new Date(from.getTime() + calIdx * stepMs)
      const cEnd = new Date(from.getTime() + (calIdx + 3) * stepMs)
      bands.push({
        key: `${sensorCode}|007|${fmtDt(cStart)}`, kind: 'calibrate', type: '007', typeName: '标校',
        start: fmtDt(cStart), end: fmtDt(cEnd), ended: true, durationSeconds: Math.round((cEnd - cStart) / 1000),
        peakValue: isCh4 ? 1.98 : 460, alarmValue: limit, unit: pt.unit, low: false, source: 'MINE', unreported: false,
        report: { reason: '每 15 天例行通标准气调校', handle: '调校误差合格，恢复正常监测', addTime: fmtDt(new Date(cEnd.getTime() + 120000)), addPeople: '王校验' },
      })
    }
    const gStart = new Date(from.getTime() + gapIdx * stepMs)
    const gEnd = new Date(from.getTime() + (gapIdx + 5) * stepMs)
    bands.push({
      key: `${sensorCode}|004|${fmtDt(gStart)}`, kind: 'fault', type: '004', typeName: '断线',
      start: fmtDt(gStart), end: fmtDt(gEnd), ended: true, durationSeconds: Math.round((gEnd - gStart) / 1000),
      peakValue: null, alarmValue: limit, unit: pt.unit, low: false, source: 'MINE', unreported: false,
      report: { reason: '分站接口松动短暂断讯', handle: '电工紧固航空插头后恢复', addTime: fmtDt(new Date(gEnd.getTime() + 240000)), addPeople: '赵电工' },
    })
    if (maxVal != null && maxVal >= limit) {
      const aStart = new Date(from.getTime() + (peakIdx + 1) * stepMs)
      const aEnd = new Date(from.getTime() + (peakIdx + 5) * stepMs)
      bands.push({
        key: `${sensorCode}|001|${fmtDt(aStart)}`, kind: 'alarm', type: '001', typeName: '超限',
        start: fmtDt(aStart), end: fmtDt(aEnd), ended: true, durationSeconds: Math.round((aEnd - aStart) / 1000),
        peakValue: maxVal, alarmValue: limit, unit: pt.unit, low: false, source: 'MINE', unreported: false,
        report: { reason: isCo ? '掘进面放炮炮烟涌入回风流' : '割煤期局部瓦斯涌出波动', handle: '加强局部通风稀释，已回落至安全范围', addTime: fmtDt(new Date(aEnd.getTime() + 180000)), addPeople: '张值班' },
      })
    }
  } else {
    // 7d / 30d 5 分钟统计包络模式（max / avg / min）
    const slots = Math.min(280, Math.max(96, Math.round(spanHours * 1.4)))
    const stepMs = (to - from) / slots
    const isYuhua = mine.code === YUHUA_MINE
    const base = isCh4 ? 0.14 : isCo ? 2.2 : (pt.value || 2.1)
    const amp = isCh4 ? 0.08 : isCo ? 3.5 : 0.7
    for (let i = 0; i <= slots; i++) {
      const t = new Date(from.getTime() + i * stepMs)
      const avg = Math.max(0, Number((base + Math.sin(i / 11) * amp * 0.6 + (rand() - 0.45) * amp * 0.4).toFixed(2)))
      const spike = i === Math.floor(slots * 0.48) ? (isCh4 ? 0.34 : isCo ? 26 : 1.8) : 0
      const max = Number((avg + amp * 0.35 + spike).toFixed(2))
      const min = Math.max(0, Number((avg - amp * 0.25).toFixed(2)))
      const ts = fmtDt(t)
      points.push({
        t: ts, v: max, max, avg, min, raw: null, status: 0, gapAfter: false,
        shifted: isYuhua,
        origSlot: isYuhua ? fmtDt(new Date(t.getTime() + 5 * 60000)) : null,
      })
      if (maxVal == null || max > maxVal) { maxVal = max; maxTime = ts }
      if (minVal == null || min < minVal) { minVal = min; minTime = ts }
      sum += avg
      cnt++
    }
  }

  return {
    sensor: {
      code: pt.code,
      mine: mine.code,
      mineName: mine.name,
      region: mine.region,
      station: pt.station,
      type: pt.type,
      typeName: pt.typeName,
      analog: pt.analog,
      address: pt.address,
      unit: pt.unit,
      alarmMax: limit,
      alarmMin: pt.alarmMin,
      disAlarmMax: pt.disAlarmMax,
      cutoffMax: cutoff,
      recoverMax: recover,
      currentValue: pt.value,
      currentOther: pt.other,
      currentStateText: pt.stateText,
      currentTime: pt.valueTime,
      currentStatus: pt.statusBits,
    },
    mode,
    from: fmtDt(from),
    to: fmtDt(to),
    points,
    bands,
    summary: {
      maxValue: maxVal,
      maxTime,
      minValue: minVal,
      minTime,
      avgValue: cnt ? Number((sum / cnt).toFixed(2)) : null,
      rawCount: useRaw ? points.length * 4 : points.length,
      returnedCount: points.length,
      downsampled: useRaw && spanHours >= 12,
      statShifted: !useRaw && mine.code === YUHUA_MINE,
      statUnreliable: !useRaw && UNRELIABLE_STAT_MINES.has(mine.code),
    },
  }
}

export function getMockAlarms(params, screenData) {
  const now = parseDt(screenData?.updateTime)
  const to = params.to ? parseDt(params.to) : now
  const from = params.from ? parseDt(params.from) : new Date(to.getTime() - 24 * 3600000)
  const rawMode = String(params.raw) === 'true'
  const spanHours = Math.max(1, (to - from) / 3600000)
  const rand = seededRand(424242)

  // 生成全集团 90 天内丰富的报警明细（先包含首页实时进行中）
  const pool = []
  for (const a of (screenData?.alarms || [])) {
    if (!a.ongoing) continue
    const mine = MINES.find((m) => m.code === a.mineCode) || MINES[0]
    pool.push({
      key: a.id,
      mine: mine.code,
      mineName: mine.name,
      region: mine.region,
      sensor: a.sensorCode || `${mine.code}01MN${a.sensorType || '0004'}01`,
      sensorType: a.sensorType || '0004',
      sensorTypeName: a.sensorName || '一氧化碳',
      address: a.address,
      type: a.type || '001',
      typeName: a.typeName || '超限',
      companions: a.companions || [],
      level: a.level === 'fault' ? 'FAULT' : 'ALARM',
      start: a.start,
      end: null,
      firstStart: a.firstStart || a.start,
      ended: false,
      ongoing: true,
      carried: parseDt(a.start) < from,
      missingEnd: false,
      durationSeconds: Math.max(60, Math.round((now - parseDt(a.start)) / 1000)),
      value: typeof a.value === 'number' ? a.value : null,
      alarmValue: a.alarmValue || null,
      unit: a.unit || '',
      low: !!a.low,
      source: a.source || 'MINE',
      unreported: !!a.unreported,
      repeatCount: a.repeatCount || 1,
      estimated: !!a.durationEstimated,
      report: a.unreported ? null : (() => {
        const rep = reportForSensor(a.sensorType || '0004', 0)
        return { reason: rep.reason, handle: rep.handle, addTime: fmtDt(new Date(now.getTime() - 120000)), addPeople: rep.people }
      })(),
    })
  }

  const targetCount = Math.min(260, Math.max(72, Math.round(spanHours * 2.8)))
  const types = [
    { type: '001', name: '超限', level: 'ALARM', sType: '1001', sName: '局部通风机', unit: '', analog: false },
    { type: '001', name: '超限', level: 'ALARM', sType: '1003', sName: '风筒', unit: '', analog: false },
    { type: '001', name: '超限', level: 'ALARM', sType: '0004', sName: '一氧化碳', unit: 'ppm', analog: true, lim: 24 },
    { type: '002', name: '断电', level: 'ALARM', sType: '1001', sName: '局部通风机', unit: '', analog: false },
    { type: '003', name: '馈电异常', level: 'ALARM', sType: '1004', sName: '设备开停', unit: '', analog: false },
    { type: '001', name: '超限', level: 'ALARM', sType: '0002', sName: '风速', unit: 'm/s', analog: true, lim: 0.25, low: true },
    { type: '004', name: '断线', level: 'FAULT', sType: '1005', sName: '烟雾', unit: '', analog: false },
    { type: '004', name: '断线', level: 'FAULT', sType: '0001', sName: '甲烷', unit: '%CH4', analog: true, lim: 1.0 },
    { type: '006', name: '基站不通', level: 'FAULT', sType: '4002', sName: '电源状态', unit: '', analog: false },
    { type: '007', name: '标校', level: 'CALIBRATE', sType: '0001', sName: '甲烷', unit: '%CH4', analog: true, lim: 1.0 },
    { type: '007', name: '标校', level: 'CALIBRATE', sType: '0004', sName: '一氧化碳', unit: 'ppm', analog: true, lim: 24 },
  ]

  for (let i = 0; i < targetCount; i++) {
    const mine = MINES[Math.floor(rand() * MINES.length)]
    const tMeta = types[Math.floor(rand() * types.length)]
    const faces = FACES_BY_MINE[mine.code] || ['一采区回风']
    const addr = faces[i % faces.length] + tMeta.sName
    const stMs = from.getTime() + Math.floor(rand() * (to.getTime() - from.getTime() - 120000))
    const startDt = new Date(stMs)
    const missingEnd = i % 29 === 7 && tMeta.level === 'ALARM'
    const dur = 45 + Math.floor(rand() * 980)
    const endDt = missingEnd ? null : new Date(stMs + dur * 1000)
    const rep = REPORT_TEMPLATES[i % REPORT_TEMPLATES.length]
    const sensorCode = `${mine.code}01${tMeta.analog ? 'MN' : 'KG'}${tMeta.sType}${String((i % 9) + 1).padStart(2, '0')}`
    const derived = i % 17 === 4 && tMeta.level === 'ALARM' && tMeta.analog
    const repeatCount = rawMode ? 1 : (i % 7 === 0 ? 2 + (i % 4) : 1)

    pool.push({
      key: `${sensorCode}|${tMeta.type}|${fmtDt(startDt)}|${i}`,
      mine: mine.code,
      mineName: mine.name,
      region: mine.region,
      sensor: sensorCode,
      sensorType: tMeta.sType,
      sensorTypeName: tMeta.sName,
      address: addr,
      type: tMeta.type,
      typeName: tMeta.name,
      companions: i % 9 === 0 && tMeta.type === '001' ? ['002'] : [],
      level: tMeta.level,
      start: fmtDt(startDt),
      end: endDt ? fmtDt(endDt) : null,
      firstStart: fmtDt(startDt),
      ended: !missingEnd,
      ongoing: false,
      carried: false,
      missingEnd,
      durationSeconds: missingEnd ? null : dur,
      value: tMeta.analog
        ? (tMeta.level === 'CALIBRATE' ? (tMeta.sType === '0004' ? 480 : 2.02) : (tMeta.low ? 0.14 : Number(((tMeta.lim || 24) * (1.1 + rand() * 0.8)).toFixed(tMeta.sType === '0004' ? 0 : 2))))
        : null,
      alarmValue: tMeta.lim || null,
      unit: tMeta.unit,
      low: !!tMeta.low,
      source: derived ? 'REALTIME' : 'MINE',
      unreported: derived,
      repeatCount,
      estimated: false,
      report: derived || missingEnd ? null : { reason: rep.reason, handle: rep.handle, addTime: fmtDt(new Date(endDt.getTime() + 180000)), addPeople: rep.people },
    })
  }

  // 先按片区 / 矿范围裁剪
  const scoped = pool.filter((r) => {
    if (params.mine && r.mine !== params.mine) return false
    if (params.region && r.region !== params.region) return false
    return true
  })

  // 汇总与 2×2 分析
  let alarmCount = 0
  let alarmRawCount = 0
  let ongoingCount = 0
  let faultCount = 0
  let calibrateCount = 0
  let unclosedCount = 0
  let durSum = 0
  let durCnt = 0
  const hourly = spanHours <= 48
  const bucketMap = new Map()
  const mineMap = new Map(MINES.map((m) => [m.code, { mine: m.code, mineName: m.name, region: m.region, alarmCount: 0, faultCount: 0, calibrateCount: 0 }]))
  const catMap = new Map()
  const sensorMap = new Map()

  const bCount = hourly ? Math.min(48, Math.max(12, Math.ceil(spanHours))) : Math.min(30, Math.max(7, Math.ceil(spanHours / 24)))
  for (let i = bCount - 1; i >= 0; i--) {
    const dt = new Date(to.getTime() - i * (hourly ? 3600000 : 86400000))
    const label = hourly ? `${pad(dt.getMonth() + 1)}-${pad(dt.getDate())} ${pad(dt.getHours())}:00` : `${pad(dt.getMonth() + 1)}-${pad(dt.getDate())}`
    bucketMap.set(label, { label, alarmCount: 0, faultCount: 0 })
  }

  for (const r of scoped) {
    if (r.ongoing) ongoingCount++
    if (r.missingEnd) unclosedCount++
    if (r.carried) continue
    const d = parseDt(r.start)
    const bLabel = hourly ? `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:00` : `${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
    const b = bucketMap.get(bLabel)
    const mb = mineMap.get(r.mine)
    if (r.level === 'ALARM') {
      alarmCount++
      alarmRawCount += r.repeatCount
      if (mb) mb.alarmCount++
      if (b) b.alarmCount++
      if (r.ended && !r.missingEnd && r.durationSeconds != null) { durSum += r.durationSeconds; durCnt++ }
      const ck = `${r.type}|${r.sensorTypeName}`
      const c = catMap.get(ck) || { label: `${r.typeName} · ${r.sensorTypeName}`, alarmType: r.type, sensorTypeName: r.sensorTypeName, count: 0 }
      c.count++
      catMap.set(ck, c)
      const s = sensorMap.get(r.sensor) || { mine: r.mine, mineName: r.mineName, sensor: r.sensor, address: r.address, sensorTypeName: r.sensorTypeName, alarmCount: 0, faultCount: 0, lastStart: r.start }
      s.alarmCount++
      if (r.start > s.lastStart) s.lastStart = r.start
      sensorMap.set(r.sensor, s)
    } else if (r.level === 'FAULT') {
      faultCount++
      if (mb) mb.faultCount++
      if (b) b.faultCount++
      const s = sensorMap.get(r.sensor) || { mine: r.mine, mineName: r.mineName, sensor: r.sensor, address: r.address, sensorTypeName: r.sensorTypeName, alarmCount: 0, faultCount: 0, lastStart: r.start }
      s.faultCount++
      sensorMap.set(r.sensor, s)
    } else if (r.level === 'CALIBRATE') {
      calibrateCount++
      if (mb) mb.calibrateCount++
    }
  }

  // 列表筛选
  const lv = (params.level || 'alarm').toLowerCase()
  const st = (params.status || 'all').toLowerCase()
  const kw = (params.keyword || '').trim().toLowerCase()
  const filtered = scoped.filter((r) => {
    if (lv !== 'all' && r.level.toLowerCase() !== lv) return false
    if (params.alarmType && r.type !== params.alarmType && !r.companions.includes(params.alarmType)) return false
    if (params.sensorType && params.sensorType !== 'all') {
      const sf = params.sensorType.toLowerCase()
      if (sf === 'ch4' && r.sensorTypeName !== '甲烷') return false
      if (sf === 'co' && r.sensorTypeName !== '一氧化碳') return false
      if (sf !== 'ch4' && sf !== 'co' && r.sensorType !== params.sensorType) return false
    }
    if (st === 'ongoing' && !r.ongoing) return false
    if (st === 'ended' && !r.ended) return false
    if (st === 'unclosed' && !r.missingEnd) return false
    if (kw) {
      const hay = `${r.mineName} ${r.address} ${r.sensor} ${r.typeName} ${r.sensorTypeName} ${r.report?.reason || ''} ${r.report?.handle || ''}`.toLowerCase()
      if (!hay.includes(kw)) return false
    }
    return true
  })

  filtered.sort((a, b) => {
    if (a.ongoing !== b.ongoing) return a.ongoing ? -1 : 1
    return a.start < b.start ? 1 : -1
  })

  const page = Math.max(1, Number(params.page || 1))
  const pageSize = Math.min(10000, Math.max(1, Number(params.pageSize || 50)))
  const items = filtered.slice((page - 1) * pageSize, page * pageSize)

  return {
    summary: {
      alarmCount,
      alarmRawCount,
      ongoingCount,
      faultCount,
      calibrateCount,
      unclosedCount,
      avgDurationSeconds: durCnt ? Math.round(durSum / durCnt) : null,
      mergeGapSeconds: rawMode ? 0 : 180,
      rawMode,
      from: fmtDt(from),
      to: fmtDt(to),
      fromCache: spanHours <= 48,
    },
    items,
    total: filtered.length,
    page,
    pageSize,
    analytics: {
      granularity: hourly ? 'hour' : 'day',
      trend: [...bucketMap.values()],
      byMine: [...mineMap.values()].filter((m) => (!params.mine || m.mine === params.mine) && (!params.region || m.region === params.region))
        .sort((a, b) => (b.alarmCount + b.faultCount) - (a.alarmCount + a.faultCount)),
      byCategory: [...catMap.values()].sort((a, b) => b.count - a.count).slice(0, 10),
      topSensors: [...sensorMap.values()].sort((a, b) => (b.alarmCount * 10 + b.faultCount) - (a.alarmCount * 10 + a.faultCount)).slice(0, 10),
    },
  }
}

export function getMockMineAnomalies(mineCode, screenData) {
  const mine = MINES.find((m) => m.code === mineCode) || MINES[0]
  const cat = generateMineCatalog(mine, screenData)
  const now = parseDt(screenData?.updateTime)
  const p0 = cat.points.find((p) => p.type === '0004') || cat.points[0]
  const p1 = cat.points.find((p) => p.type === '0001') || cat.points[1]
  const p2 = cat.points.find((p) => p.type === '1004') || cat.points[2]

  const items = [
    {
      id: 101, uid: `REPEATED_OVER|${p2.code}`, mine: mine.code, mineName: mine.name, region: mine.region,
      sensor: p2.code, address: p2.address, rule: 'REPEATED_OVER', ruleName: '反复越限', severity: 'HIGH',
      title: '24 小时反复越限 19 次',
      detail: `${p2.address}近 24 小时累计触发越限/断电 19 次，建议现场核查开关量触点与保护整定值`,
      metricValue: 19, metricUnit: '次', occurredAt: fmtDt(new Date(now.getTime() - 28 * 60000)),
    },
    {
      id: 102, uid: `FREQUENT_BREAK|${p0.code}`, mine: mine.code, mineName: mine.name, region: mine.region,
      sensor: p0.code, address: p0.address, rule: 'FREQUENT_BREAK', ruleName: '频繁断线', severity: 'MEDIUM',
      title: '24 小时频繁断线 8 次',
      detail: `${p0.address}近 24 小时累计断线 8 次，建议检查分站端口与航空插头接触状态`,
      metricValue: 8, metricUnit: '次', occurredAt: fmtDt(new Date(now.getTime() - 74 * 60000)),
    },
    {
      id: 103, uid: `DEAD_VALUE|${p1.code}`, mine: mine.code, mineName: mine.name, region: mine.region,
      sensor: p1.code, address: p1.address, rule: 'DEAD_VALUE', ruleName: '读数死数', severity: 'MEDIUM',
      title: '读数恒定 0.18%CH4 超过 145 分钟',
      detail: `${p1.address}在持续上报期间（累计 142 次刷新）读数恒定在 0.18%CH4 达 145 分钟，疑似元件卡死`,
      metricValue: 145, metricUnit: '分钟', occurredAt: fmtDt(new Date(now.getTime() - 12 * 60000)),
    },
  ]
  return { total: items.length, highCount: 1, mediumCount: 2, items }
}

export function getMockAllAnomalies(params, screenData) {
  const targetMines = params?.mine ? MINES.filter((m) => m.code === params.mine) : MINES.slice(0, 5)
  const items = targetMines.flatMap((m) => getMockMineAnomalies(m.code, screenData).items)
  return { total: items.length, highCount: items.filter((i) => i.severity === 'HIGH').length, mediumCount: items.filter((i) => i.severity === 'MEDIUM').length, items }
}

export function getMockMineMutations(mineCode, screenData) {
  const mine = MINES.find((m) => m.code === mineCode) || MINES[0]
  const cat = generateMineCatalog(mine, screenData)
  const now = parseDt(screenData?.updateTime)
  const ch4 = cat.points.find((p) => p.type === '0001' || p.type === '0043' || p.type === '0044') || cat.points[0]
  const co = cat.points.find((p) => p.type === '0004') || cat.points[1]
  const unreliable = UNRELIABLE_STAT_MINES.has(mine.code)

  const items = [
    {
      id: 201, uid: `B|${co.code}|1`, mine: mine.code, mineName: mine.name, sensor: co.code, sensorType: '0004',
      address: co.address, gasKind: 'CO', type: 'B_SPIKE', typeName: '5分钟尖峰',
      eventTime: fmtDt(new Date(now.getTime() - 4.2 * 3600000)),
      baselineVal: 0.5, peakVal: 14.0, deltaVal: 13.5, alarmLimit: co.alarmMax || 24,
      statUnreliable: unreliable,
      detail: `5 分钟内最大值 14.00ppm，较前后时段均值 0.50ppm 高出 +13.50ppm（未达报警值 ${co.alarmMax || 24}ppm）`,
    },
    {
      id: 203, uid: `A|${ch4.code}|3`, mine: mine.code, mineName: mine.name, sensor: ch4.code, sensorType: ch4.type,
      address: ch4.address, gasKind: 'CH4', type: 'A_JUMP', typeName: '读数突升',
      eventTime: fmtDt(new Date(now.getTime() - 18.2 * 3600000)),
      baselineVal: 0.13, peakVal: 0.37, deltaVal: 0.24, alarmLimit: ch4.alarmMax || 1.0,
      statUnreliable: false,
      detail: '60 秒内读数由 0.13%CH4 突升至 0.37%CH4（升幅 +0.24%CH4，未达报警值 1.00%CH4）',
    },
  ]
  return { trialOnly: true, ruleVersion: 'F0-v2-ab', mineStatUnreliable: unreliable, total: items.length, items }
}

function buildMockBriefForOffset(daysAgo, screenData) {
  const now = parseDt(screenData?.updateTime)
  const d = new Date(now.getTime() - daysAgo * 86400000)
  const dateStr = fmtDate(d)
  const alarmTotal = 112 + ((daysAgo * 17) % 42)
  const alarmPrev = 118 + ((daysAgo * 11) % 30)
  const faultTotal = 94 + ((daysAgo * 13) % 35)
  const coCnt = daysAgo % 3 === 0 ? 3 : 2
  const coPeak = 165 + (daysAgo % 5) * 18
  const headline = `${dateStr}安全简报：CO超限${coCnt}次，报警${alarmTotal}次`
  const diff = alarmTotal - alarmPrev
  const diffText = diff === 0 ? '与前日持平' : (diff > 0 ? `较前日增加${diff}次` : `较前日减少${Math.abs(diff)}次`)
  const overview = `${dateStr}全集团累计报警${alarmTotal}次（${diffText}，7日均值124次），设备故障${faultTotal}次；井下甲烷超限0次、CO超限${coCnt}次。`
  const findings = [
    {
      mine: '620823009201', mineName: '新安', sensor: '62082300920101MN000401',
      title: '新安一氧化碳超限',
      detail: `新安一采区轨道上山回风CO超限${coCnt}次，峰值${coPeak}ppm，持续约12分钟，矿报原因：放炮炮烟扩散`,
      severity: 'HIGH', jumpTarget: 'history',
    },
    {
      mine: '654226009814', mineName: '赛尔六矿', sensor: '65422600981401KG100401',
      title: '赛尔六矿高频馈电越限',
      detail: '赛尔六矿昨日报警28次（前日19次），主要集中在A4301采面回风巷馈电测点，建议现场核查开关触点',
      severity: 'HIGH', jumpTarget: 'mine',
    },
    {
      mine: '652923021507', mineName: '夏阔坦', sensor: '65292302150701MN000101',
      title: '夏阔坦甲烷测点频繁断线',
      detail: '夏阔坦110503采面进风巷T3甲烷近24小时累计断线18次，建议排查分站接线与电源模块',
      severity: 'MEDIUM', jumpTarget: 'history',
    },
    {
      mine: '141026014453', mineName: '玉华', sensor: '14102601445301MN004401',
      title: '玉华风门及风筒报警提示',
      detail: '玉华昨日累计报警16次、故障14次，2407切眼掘进面风筒开关量触发频次较前日偏高',
      severity: 'MEDIUM', jumpTarget: 'mine',
    },
  ]
  const watchItems = [
    { mine: '620823009201', mineName: '新安', sensor: '62082300920101MN000401', text: '重点跟踪新安一采区晚班放炮后CO稀释时长与回落趋势' },
    { mine: '620823009203', mineName: '张双楼', sensor: '62082300920301MN000401', text: '核查张双楼24采区回风1一氧化碳测点近期高频断线原因' },
  ]
  const dataNote = '三库数据采集正常，已自动合并短时反复报警并过滤单台风机正常切换。'
  const attribution = '按已收记录汇总'
  const plainText = [
    `【${headline}】`,
    overview,
    '',
    '重点事项：',
    ...findings.map((f, idx) => `${idx + 1}. ${f.detail}`),
    '',
    '今日关注：',
    ...watchItems.map((w) => `· ${w.text}`),
    '',
    dataNote,
    `（${attribution}）`,
  ].join('\n')

  return {
    index: { reportDate: dateStr, headline, aiGenerated: false, alarmTotal, faultTotal, gasOverTotal: coCnt, hasMissingData: false },
    content: { reportDate: dateStr, headline, overview, findings, watchItems, dataNote, plainText, aiGenerated: false, attribution, modelName: null, missingMines: [] },
  }
}

export function getMockBriefs(screenData) {
  const days = Array.from({ length: 14 }, (_, i) => buildMockBriefForOffset(i + 1, screenData))
  return { dates: days.map((x) => x.index), latest: days[0].content }
}

export function getMockBriefByDate(date, screenData) {
  const now = parseDt(screenData?.updateTime)
  const target = new Date(`${date}T12:00:00`)
  const diffDays = Math.max(1, Math.min(30, Math.round((now - target) / 86400000)))
  return buildMockBriefForOffset(diffDays, screenData).content
}

export function getMockFanDualStop(params = {}, screenData) {
  const now = parseDt(screenData?.updateTime)
  const days = Math.max(1, Math.min(90, Number(params.days) || 7))
  const kind = (params.kind || 'all').toUpperCase()
  const groupsAll = [
    {
      groupId: '652923019551|LOCAL|72103材料道',
      mine: '652923019551', mineName: '天山俄矿', region: 'xj', kind: 'LOCAL', kindName: '局部通风机',
      displayName: '72103材料道', status: 'normal', statusLabel: '正常运行', statusReason: '2 台运行 · 2 台待命',
      primarySensor: '65292301955101KG1001018D01', runningCount: 2, realCount: 4, mineOffline: false,
      activeSince: null, activeSeconds: null,
      members: [
        { code: '65292301955101KG1001018D01', address: '72103材料道主局扇一级', state: 'running', stateText: '开', warning: false, valueTime: fmtDt(now) },
        { code: '65292301955101KG1001018D02', address: '72103材料道主局扇二级', state: 'running', stateText: '开', warning: false, valueTime: fmtDt(now) },
        { code: '65292301955101KG1001018D03', address: '72103材料道备局扇一级', state: 'stopped', stateText: '停', warning: false, valueTime: fmtDt(now) },
        { code: '65292301955101KG1001018D04', address: '72103材料道备局扇二级', state: 'stopped', stateText: '停', warning: false, valueTime: fmtDt(now) },
      ],
    },
    {
      groupId: '652923021507|LOCAL|110505材料巷掘进面',
      mine: '652923021507', mineName: '夏阔坦', region: 'xj', kind: 'LOCAL', kindName: '局部通风机',
      displayName: '110505材料巷掘进面', status: 'backup_running', statusLabel: '备机顶班', statusReason: '备机正常运行中，已自动过滤单机切换报警',
      primarySensor: '65292302150701KG1001033Z01', runningCount: 2, realCount: 4, mineOffline: false,
      activeSince: fmtDt(new Date(now.getTime() - 420000)), activeSeconds: 420,
      members: [
        { code: '65292302150701KG1001033Z01', address: '110505材料巷掘进面局部工作一级', state: 'stopped', stateText: '停', warning: true, valueTime: fmtDt(now) },
        { code: '65292302150701KG1001033Z02', address: '110505材料巷掘进面局部工作二级', state: 'stopped', stateText: '停', warning: true, valueTime: fmtDt(now) },
        { code: '65292302150701KG1001033Z03', address: '110505材料巷掘进面局部备用一级', state: 'running', stateText: '开', warning: false, valueTime: fmtDt(now) },
        { code: '65292302150701KG1001033Z04', address: '110505材料巷掘进面局部备用二级', state: 'running', stateText: '开', warning: false, valueTime: fmtDt(now) },
      ],
    },
    {
      groupId: '620823009202|MAIN|主通风机',
      mine: '620823009202', mineName: '百贯沟', region: 'sg', kind: 'MAIN', kindName: '主通风机',
      displayName: '主通风机', status: 'normal', statusLabel: '正常运行', statusReason: '2 台运行 · 2 台待命',
      primarySensor: '62082300920201KG1010A02TX07', runningCount: 2, realCount: 4, mineOffline: false,
      activeSince: null, activeSeconds: null,
      members: [
        { code: '62082300920201KG1010A02TX07', address: '主通风机1#风机1#电机', state: 'stopped', stateText: '停', warning: false, valueTime: fmtDt(now) },
        { code: '62082300920201KG1010A02TX01', address: '主通风机1#风机2#电机', state: 'stopped', stateText: '停', warning: false, valueTime: fmtDt(now) },
        { code: '62082300920201KG1010A02TX05', address: '主通风机2#风机1#电机', state: 'running', stateText: '开', warning: false, valueTime: fmtDt(now) },
        { code: '62082300920201KG1010A02TX06', address: '主通风机2#风机2#电机', state: 'running', stateText: '开', warning: false, valueTime: fmtDt(now) },
      ],
    },
  ]
  const matchScope = (item) => {
    if (params.mine && item.mine !== params.mine) return false
    if (params.region && item.region !== params.region) return false
    if (kind !== 'ALL' && item.kind !== kind) return false
    return true
  }
  const groups = groupsAll.filter(matchScope)
  const history = [
    {
      key: 'PAIR|652923019551|LOCAL|72103材料道|demo1',
      mine: '652923019551', mineName: '天山俄矿', region: 'xj', kind: 'LOCAL', typeName: '局扇同停',
      address: '72103材料道', sensor: '65292301955101KG1001018D01',
      start: fmtDt(new Date(now.getTime() - 3600000)), end: fmtDt(new Date(now.getTime() - 2468000)),
      ongoing: false, durationSeconds: 1132, repeatCount: 1, closeReasonText: '已有风机恢复运行',
    },
  ].filter(matchScope)
  const suppressed = [
    {
      key: 'SUP|demo1',
      mine: '652923021507', mineName: '夏阔坦', region: 'xj', kind: 'LOCAL', groupName: '110505材料巷掘进面',
      sensor: '65292302150701KG1001033Z01', address: '110505材料巷掘进面局部工作一级',
      start: fmtDt(new Date(now.getTime() - 420000)), end: null,
      ongoing: true, durationSeconds: 420, mineReason: '切换风机',
    },
  ].filter(matchScope)
  return {
    summary: {
      totalGroups: groups.length,
      localGroups: groups.filter((g) => g.kind === 'LOCAL').length,
      mainGroups: groups.filter((g) => g.kind === 'MAIN').length,
      dualStopNow: groups.filter((g) => g.status === 'dual_stop').length,
      backupFaultNow: groups.filter((g) => g.status === 'backup_fault').length,
      longStopNow: groups.filter((g) => g.status === 'long_stop').length,
      backupRunningNow: groups.filter((g) => g.status === 'backup_running').length,
      normalGroups: groups.filter((g) => g.status === 'normal').length,
      historyCount: history.length,
      localHistoryCount: history.filter((h) => h.kind === 'LOCAL').length,
      mainHistoryCount: history.filter((h) => h.kind === 'MAIN').length,
      suppressed24hCount: suppressed.length,
      days,
      updateTime: fmtDt(now),
    },
    groups,
    history,
    suppressed,
  }
}
