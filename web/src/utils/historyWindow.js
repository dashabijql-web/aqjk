import { sensorOf } from '../composables/alarmBaseline'

const MIN_MS = 60_000
const HOUR_MS = 3_600_000
const MAX_SPAN_MS = 30 * 24 * HOUR_MS

const DT_RE = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?$/

/**
 * 将北京时间字符串（yyyy-MM-dd HH:mm:ss）解析为与浏览器时区/夏令时无关的壁钟毫秒数（以 UTC 槽位存放）。
 */
export function parseWallMs(ts) {
  if (!ts || typeof ts !== 'string') return NaN
  const m = DT_RE.exec(ts.trim())
  if (!m) return NaN
  return Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +(m[6] || 0))
}

/** 将壁钟毫秒数格式化为 yyyy-MM-dd HH:mm:ss（北京时间）。 */
export function fmtWallMs(ms) {
  if (!Number.isFinite(ms)) return ''
  const d = new Date(ms)
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getUTCFullYear()}-${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())} ${p(d.getUTCHours())}:${p(d.getUTCMinutes())}:${p(d.getUTCSeconds())}`
}

/** 取北京时间“此刻”的壁钟毫秒数：优先用后端 screenData.updateTime，缺省按 UTC+8 折算（不受本机时区影响）。 */
export function beijingNowMs(updateTime, nowEpochMs = Date.now()) {
  const parsed = parseWallMs(updateTime)
  if (Number.isFinite(parsed)) return parsed
  return nowEpochMs + 8 * HOUR_MS
}

/**
 * 解析报警对象对应的真实测点编码：
 * 1) 优先取后端显式返回的 sensorCode / sensor；
 * 2) 其次从真实报警 id（测点|类型|开始 或 RT|测点|... / STAT|测点|...）解析；
 * 3) 真实模式下绝不凭空伪造假编码（如 ...01KG001201），仅在 mock 演示模式下允许兜底构造。
 */
export function resolveAlarmSensor(alarm, { mock = false } = {}) {
  if (!alarm) return ''
  const direct = alarm.sensorCode || alarm.sensor || sensorOf(alarm.id)
  if (direct) return String(direct).trim()
  if (!mock) return ''
  const mineCode = alarm.mineCode || alarm.mine
  if (!mineCode) return ''
  const st = String(alarm.sensorType || '0004')
  const kind = st.startsWith('0') || typeof alarm.value === 'number' ? 'MN' : 'KG'
  return `${mineCode}01${kind}${st}01`
}

/**
 * 计算“报警时段”查询窗 [from, to]（北京时间）：
 * - 已结束报警：start - 30m 至 min(end + 30m, now)（若 end 晚于 now 则保留 end + 30m），避免在右半屏留出大片未来空白；
 * - 进行中报警：start - 30m 至 max(now, start + 5m)，既不错过持续多小时的实时进展，也不把刚发生的报警挤在左端；
 * - 跨度强制收敛在 30 天内（后端单次查询上限）。
 */
export function computeAlarmWindow(alarm, updateTime, nowEpochMs = Date.now()) {
  const startMs = parseWallMs(alarm?.start)
  if (!Number.isFinite(startMs)) return { from: null, to: null }
  const nowMs = beijingNowMs(updateTime, nowEpochMs)
  const endMs = parseWallMs(alarm?.end)

  let fromMs = startMs - 30 * MIN_MS
  let toMs
  if (Number.isFinite(endMs)) {
    const padded = endMs + 30 * MIN_MS
    toMs = nowMs > endMs ? Math.min(padded, nowMs) : padded
    if (toMs <= fromMs) toMs = endMs + 5 * MIN_MS
  } else {
    toMs = Math.max(nowMs, startMs + 1000)
  }

  if (toMs - fromMs > MAX_SPAN_MS) {
    fromMs = toMs - MAX_SPAN_MS
  }
  return { from: fmtWallMs(fromMs), to: fmtWallMs(toMs) }
}

/** 计算常用时间跨度（1h / 6h / 24h / 7d / 30d）的北京起止时间。 */
export function computePresetRange(preset, updateTime, nowEpochMs = Date.now()) {
  const hoursMap = { '1h': 1, '6h': 6, '24h': 24, '7d': 168, '30d': 720 }
  const h = hoursMap[preset] || 24
  const toMs = beijingNowMs(updateTime, nowEpochMs)
  return { from: fmtWallMs(toMs - h * HOUR_MS), to: fmtWallMs(toMs) }
}

/**
 * 将 ECharts 时间轴返回的本地毫秒数（或时间字符串）转为与浏览器时区无关的壁钟毫秒数，
 * 以便与后端北京时间字符串（parseWallMs）做精确秒级对齐。
 */
export function localAxisMsToWallMs(axisValue) {
  if (typeof axisValue === 'string') return parseWallMs(axisValue)
  if (typeof axisValue !== 'number' || !Number.isFinite(axisValue)) return NaN
  const d = new Date(axisValue)
  if (Number.isNaN(d.getTime())) return NaN
  return Date.UTC(d.getFullYear(), d.getMonth(), d.getDate(), d.getHours(), d.getMinutes(), d.getSeconds())
}

/**
 * 在按时间升序排列的读数列表中二分查找距离 targetWallMs 最近的索引。
 */
export function findNearestPointIndex(pointsAsc, targetWallMs) {
  const n = pointsAsc?.length || 0
  if (!n || !Number.isFinite(targetWallMs)) return -1
  let lo = 0
  let hi = n - 1
  while (lo < hi) {
    const mid = (lo + hi) >> 1
    const t = parseWallMs(pointsAsc[mid].t)
    if (t < targetWallMs) lo = mid + 1
    else hi = mid
  }
  if (lo > 0) {
    const prevT = parseWallMs(pointsAsc[lo - 1].t)
    const curT = parseWallMs(pointsAsc[lo].t)
    if (Math.abs(prevT - targetWallMs) <= Math.abs(curT - targetWallMs)) return lo - 1
  }
  return lo
}

/**
 * 开关量国家标准 B.2 状态字典（与后端 SensorTypes.java 一致）。
 */
const SWITCH_DICT = {
  1001: { states: ['停', '开'], normal: '开', alarm: '停', alarmVal: 0 },
  1002: { states: ['关', '开'], normal: '关', alarm: '开', alarmVal: 1 },
  1003: { states: ['无风', '有风'], normal: '有风', alarm: '无风', alarmVal: 0 },
  1004: { states: ['停', '开'], normal: '开', alarm: '停', alarmVal: 0 },
  1005: { states: ['关', '开'], normal: null, alarm: null, alarmVal: null },
  1006: { states: ['逆风', '顺风'], normal: '顺风', alarm: '逆风', alarmVal: 0 },
  1007: { states: ['空仓', '满仓'], normal: null, alarm: null, alarmVal: null },
  1008: { states: ['无烟雾', '有烟雾'], normal: '无烟雾', alarm: '有烟雾', alarmVal: 1 },
  1009: { states: ['断电', '复电'], normal: '复电', alarm: '断电', alarmVal: 0 },
  1010: { states: ['停', '开'], normal: '开', alarm: '停', alarmVal: 0 },
  1011: { states: ['无电', '有电'], normal: '有电', alarm: '无电', alarmVal: 0 },
  1012: { states: ['无报警', '报警'], normal: '无报警', alarm: '报警', alarmVal: 1 },
  1013: { states: ['停止', '开启'], normal: '开启', alarm: '停止', alarmVal: 0 },
  1014: { states: ['断开', '合并'], normal: null, alarm: null, alarmVal: null },
  1015: { states: ['关', '开'], normal: null, alarm: null, alarmVal: null },
  4001: { states: ['故障', '正常'], normal: '正常', alarm: '故障', alarmVal: 0 },
  4002: { states: ['无电', '交流供电', '直流供电'], normal: '交流供电', alarm: '直流供电', alarmVal: 2 },
}

export function switchStateInfo(sensorType) {
  return SWITCH_DICT[String(sensorType || '')] || { states: ['停', '开'], normal: null, alarm: null, alarmVal: null }
}

export function switchStateLabel(sensorType, v) {
  if (v == null) return '—'
  const idx = Math.round(Number(v))
  const info = switchStateInfo(sensorType)
  if (Number.isInteger(idx) && idx >= 0 && idx < info.states.length) return info.states[idx]
  return Number(v) ? '开' : '停'
}

/**
 * 组合传感器类型名与报警类型名，避免“风门超限”“烟雾有烟雾”“设备开停停”等拗口拼接。
 */
export function formatAlarmTag(sensorTypeName, typeName) {
  const st = (sensorTypeName || '').trim()
  const tp = (typeName || '').trim()
  if (tp === '局扇同停' || tp === '主扇同停') return tp
  if (!st) return tp
  if (!tp) return st
  if (tp.includes(st)) return tp
  if (st === '设备开停' && tp === '停') return '设备停机'
  return `${st}${tp}`
}

/**
 * 合并图上同级别（alarm / fault / calibrate）且重叠或间隔 ≤ 30 秒的背景色带：
 * - 同名重叠（如两条标校）合并成“标校 ×2”；
 * - 同级伴生（如无风 + 断电、超限 + 断电）合并成一条红带“无风 · 断电”，主报警（001）排在断电（002）之前；
 * - 对不足 60 秒的极窄已结束色带自动附带持续秒数（如“无风 · 断电 (14秒)”），便于一眼看出是短时报警而非画错；
 * - 底部“测点历史报警与标校”明细表仍保留原始逐条记录供核查。
 */
export function mergeVisualBands(bands, fallbackEndStr) {
  if (!bands?.length) return []
  const byKind = new Map()
  for (const b of bands) {
    const groupKey = b.kind || 'other'
    if (!byKind.has(groupKey)) byKind.set(groupKey, [])
    byKind.get(groupKey).push(b)
  }
  const formatLabel = (names, count, ended, durationSec) => {
    const uniq = [...new Set(names.filter(Boolean))]
    let base
    if (uniq.length > 1) base = uniq.join(' · ')
    else {
      const first = uniq[0] || ''
      base = count > 1 ? `${first} ×${count}` : first
    }
    if (ended && Number.isFinite(durationSec) && durationSec < 60) {
      return `${base} (${durationSec <= 0 ? '瞬时' : `${durationSec}秒`})`
    }
    return base
  }
  const merged = []
  for (const list of byKind.values()) {
    const sorted = [...list].sort((a, b) => {
      const cmp = (a.start || '').localeCompare(b.start || '')
      if (cmp !== 0) return cmp
      return (a.type || '999').localeCompare(b.type || '999')
    })
    let cur = null
    for (const b of sorted) {
      const aMs = parseWallMs(b.start)
      const bMs = parseWallMs(b.end || fallbackEndStr)
      if (!Number.isFinite(aMs)) continue
      const endMs = Number.isFinite(bMs) && bMs >= aMs ? bMs : aMs
      const isEnded = b.ended !== false && !!b.end
      if (!cur) {
        cur = {
          key: b.key,
          kind: b.kind,
          typeName: b.typeName,
          names: [b.typeName],
          start: b.start,
          end: b.end || fallbackEndStr,
          startMs: aMs,
          endMs,
          ended: isEnded,
          count: 1,
        }
      } else if (aMs <= cur.endMs + 30_000) {
        if (endMs > cur.endMs) {
          cur.endMs = endMs
          cur.end = b.end || fallbackEndStr
        }
        cur.ended = cur.ended && isEnded
        cur.names.push(b.typeName)
        cur.count += 1
      } else {
        const durSec = Math.max(0, Math.round((cur.endMs - cur.startMs) / 1000))
        merged.push({ ...cur, durationSec: durSec, label: formatLabel(cur.names, cur.count, cur.ended, durSec) })
        cur = {
          key: b.key,
          kind: b.kind,
          typeName: b.typeName,
          names: [b.typeName],
          start: b.start,
          end: b.end || fallbackEndStr,
          startMs: aMs,
          endMs,
          ended: isEnded,
          count: 1,
        }
      }
    }
    if (cur) {
      const durSec = Math.max(0, Math.round((cur.endMs - cur.startMs) / 1000))
      merged.push({ ...cur, durationSec: durSec, label: formatLabel(cur.names, cur.count, cur.ended, durSec) })
    }
  }
  return merged.sort((a, b) => a.startMs - b.startMs)
}

/**
 * 计算背景色带标签的错层（0 / 1）：相邻两个色带若在横轴上距离过近（< 7% 跨度），自动错开上下高度防止文字打架。
 */
export function staggerBandTiers(bands, fromMs, toMs) {
  const span = Math.max(1, toMs - fromMs)
  const sorted = [...(bands || [])].sort((a, b) => (a.start || '').localeCompare(b.start || ''))
  const tiers = new Map()
  let lastCenter = -Infinity
  let lastTier = 0
  for (const b of sorted) {
    const aMs = Math.max(fromMs, parseWallMs(b.start))
    const bMs = Math.min(toMs, b.end ? parseWallMs(b.end) : toMs)
    const center = Number.isFinite(aMs) && Number.isFinite(bMs) ? (aMs + bMs) / 2 : aMs
    const close = Number.isFinite(center) && (center - lastCenter) / span < 0.075
    const tier = close ? (lastTier === 0 ? 1 : 0) : 0
    tiers.set(b.key, tier)
    if (Number.isFinite(center)) {
      lastCenter = center
      lastTier = tier
    }
  }
  return tiers
}

/**
 * 查找覆盖或紧邻 targetWallMs 的报警/故障/标校时段（支持几秒的窄断线带，默认前后容差 15 秒）。
 */
export function findBandsNearTime(bands, targetWallMs, fallbackEndMs, toleranceSec = 15) {
  if (!bands?.length || !Number.isFinite(targetWallMs)) return []
  const tolMs = toleranceSec * 1000
  return bands.filter((b) => {
    const aMs = parseWallMs(b.start)
    if (!Number.isFinite(aMs)) return false
    const bMs = b.end ? parseWallMs(b.end) : fallbackEndMs
    const endMs = Number.isFinite(bMs) && bMs >= aMs ? bMs : aMs
    return targetWallMs >= aMs - tolMs && targetWallMs <= endMs + tolMs
  })
}

/**
 * 将历史点序列转为 ECharts 数据数组，并在断弧（gapAfter）或被隐藏标校处插入 null 阻断斜线；
 * - 标记孤立有效点（确保长曲线 showSymbol=false 时孤立点依然可见）；
 * - 标记断弧两端端点（空心环点），让“此处因断线断开”一目了然；
 * - 返回 indexByTime 映射，便于明细表悬停反向联动曲线提示框。
 */
export function buildCurveSeries(points, field, { hideCal = false, color = '#22e4ff' } = {}) {
  const raw = []
  let validCount = 0
  for (let i = 0; i < (points?.length || 0); i++) {
    const p = points[i]
    if (hideCal && (p.status & 4) !== 0) {
      raw.push({ value: [p.t, null], metaPoint: p, isBreak: true })
      continue
    }
    const val = field === 'avg' ? p.avg : field === 'max' ? p.max : field === 'min' ? p.min : p.v
    if (val != null) validCount++
    raw.push({ value: [p.t, val ?? null], metaPoint: p, isBreak: false })
    if (p.gapAfter && i < points.length - 1) {
      const nextMs = parseWallMs(p.t) + 1000
      if (Number.isFinite(nextMs)) {
        raw.push({ value: [fmtWallMs(nextMs), null], isBreak: true })
      }
    }
  }

  const sparse = validCount <= 80
  let hasIsolated = false
  let hasGapEndpoint = false
  let gapCount = 0
  const indexByTime = new Map()

  for (let i = 1; i < raw.length - 1; i++) {
    if (raw[i].value[1] == null && raw[i - 1].value[1] != null) gapCount++
  }

  const data = raw.map((item, idx) => {
    if (item.metaPoint?.t && !indexByTime.has(item.metaPoint.t)) {
      indexByTime.set(item.metaPoint.t, idx)
    }
    const v = item.value[1]
    if (v == null) return item
    const prevNull = idx > 0 && raw[idx - 1]?.value?.[1] == null
    const nextNull = idx < raw.length - 1 && raw[idx + 1]?.value?.[1] == null
    const isolated = (idx === 0 || prevNull) && (idx === raw.length - 1 || nextNull)
    const gapEdge = prevNull || nextNull
    if (isolated) hasIsolated = true
    if (gapEdge) {
      hasGapEndpoint = true
      return {
        ...item,
        symbol: 'emptyCircle',
        symbolSize: 7,
        itemStyle: { color: '#051428', borderColor: color, borderWidth: 2 },
      }
    }
    if (sparse) return item
    return { ...item, symbol: 'none', symbolSize: 0 }
  })

  return {
    data,
    validCount,
    sparse,
    hasIsolated,
    hasGapEndpoint,
    gapCount,
    indexByTime,
    showSymbol: sparse || hasIsolated || hasGapEndpoint,
    symbol: 'circle',
    symbolSize: sparse ? 4.5 : 6,
  }
}

/** 格式化 ECharts 时间横轴刻度，避免跨浏览器默认格式不统一。 */
export function formatAxisTick(value, spanMs) {
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return ''
  const p = (n) => String(n).padStart(2, '0')
  const hhmm = `${p(d.getHours())}:${p(d.getMinutes())}`
  if (spanMs > 24 * HOUR_MS) {
    return `${p(d.getMonth() + 1)}-${p(d.getDate())}\n${hhmm}`
  }
  return hhmm
}
