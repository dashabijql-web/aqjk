// 报警时刻（useAlarmMoment）、报警声音（useAlarmSound）共用：防抖键、按库的"首次载入基线"、库恢复（第十二轮 #18、#22）
import { parseTime } from '../utils/format'

/**
 * 同一个测点、同一种报警类型算一个键（10 分钟防抖按它）。原来只用"矿|位置"：馈电异常刚结束又来真超限时，
 * 超限被当成"10 分钟内又报"吞掉了（第十二轮 #22）。真接口的 id：矿上报的"测点|类型|开始时间"，平台判的"RT|测点|…""STAT|测点|…"
 * （12-12 以前一律取第一段：平台判的全成了"RT"，一个测点响过，别的测点 10 分钟内的超限不弹不响）；演示数据的 id 没有"|"
 */
export const keyOf = (a) => `${sensorOf(a.id) || `${a.mineCode}|${a.address}`}|${a.type}`
/** 从报警 id 里取测点编码；演示数据的 id 没有，给 null */
export function sensorOf(id) {
  if (!id || !id.includes('|')) return null
  const p = id.split('|')
  if (p[0] === 'PAIR') return p.length > 2 ? p.slice(1, -1).join('|') : p[1]
  return p[0] === 'RT' || p[0] === 'STAT' ? p[1] : p[0]
}

/**
 * 页面上当同一条报警用的 id。平台先判出、矿上的记录后到时，平台那条换成矿上那条（id 变了、mergedFromId 是平台那条的）：
 * 静音、响过没有、弹过没有、横幅、浮框冻结的行、列表的 key 都按它认，换的时候不重弹、不重响、行不跳（3.11b）。
 * 第一次见到一个 id 时定下来，以后不变（矿上一条先后对上平台两条时 mergedFromId 会变，不跟着变）。
 * 页面一直开着，别越攒越多：满了只丢最久没用到的——原来整张清掉，正在报的那条会换一个 id，重弹、重响、静音也丢（第十五轮 #29）
 */
const roots = new Map()
const ROOTS_MAX = 5000
export function rootId(a) {
  let r = roots.get(a.id)
  if (r) roots.delete(a.id) // 用到了就挪到最后（Map 按放进去的先后排）
  else {
    if (roots.size >= ROOTS_MAX) for (const k of [...roots.keys()].slice(0, 1000)) roots.delete(k)
    r = a.mergedFromId ? roots.get(a.mergedFromId) || a.mergedFromId : a.id
  }
  roots.set(a.id, r)
  return r
}

/** 库第一次载入（开页那一刻之后才载入）时，开始超过这么久的存量报警只记下、不弹不连响（交给 3 分钟一次的提醒） */
export const BASELINE_OLD_MS = 2 * 60000
/** 上一轮时报警数据已经停了这么久、这一轮又往前走了：算"库刚恢复" */
const RECOVER_GAP_MS = 60000

/**
 * 按库建基线。返回一个函数 split(data, fresh)，把这一轮新出现的报警分成 quiet（只记下）和 loud（照常弹、响），
 * 再给出这一轮刚恢复的库 recovered 和查矿在哪个库的 dbOf。
 *   - 开页那一刻已经在报的：全部只记下（第三轮评审用户定的"页面打开时已经在报的不弹"，照旧）
 *   - 开页时还没载入、后来才载入的库（后端刚启动、开页时那个库连不上）：开始超过 2 分钟的只记下，不到 2 分钟的是真新的、照常
 *     （原来一个全局的 first：开页第一包里新疆库报警还没载入，2 秒后载入时新疆的存量报警全被当成刚发生，第十二轮 #22）
 *   - 库断了又恢复：快照和前端记下的都没清，断之前就在报的 id 一样、不会再弹；断的期间新开始、此刻还在报的照常弹、照常响
 *     （是井下真在发生的，不能漏，第十二轮 #18），怎么合成一次由调用的地方管
 */
export function makeBaseline() {
  const done = new Set()
  const prevOk = new Map()
  let prevNow = null
  let first = true
  return function split(d, fresh) {
    const db = Object.fromEntries((d.mines || []).map((m) => [m.code, m.db || '*']))
    const dbOf = (code) => db[code] || '*'
    const health = d.health || [{ key: '*', alarms: { loaded: true } }] // 没有 health（旧数据）：当成一个库
    const now = Number.isFinite(parseTime(d.serverTime)) ? parseTime(d.serverTime) : Date.now()
    // 刚恢复：上一轮时这个库的报警就已经停了 60 秒以上（上一轮的"现在"减上一轮的 okAt），这一轮 okAt 往前走了。
    // 只看 okAt 跳了多少不行：标签页在后台时浏览器一分钟才取一次，okAt 本来就跳 60 秒以上（第十三轮 #13）
    const recovered = new Set()
    for (const h of health) {
      const t = parseTime(h.alarms?.okAt)
      if (!Number.isFinite(t)) continue
      const p = prevOk.get(h.key)
      if (p != null && prevNow != null && prevNow - p > RECOVER_GAP_MS && t > p) recovered.add(h.key)
      prevOk.set(h.key, t)
    }
    prevNow = now
    const quiet = []
    const loud = []
    for (const a of fresh) {
      const k = dbOf(a.mineCode)
      if (!done.has(k) && (first || now - parseTime(a.start) > BASELINE_OLD_MS)) quiet.push(a)
      else loud.push(a)
    }
    for (const h of health) if (h.alarms?.loaded) done.add(h.key)
    first = false
    return { quiet, loud, recovered, dbOf }
  }
}
