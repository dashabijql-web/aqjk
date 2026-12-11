// 数据滞后、连接中断怎么判定（A5，第十二轮第 4 题；逐条说明见 docs/首页接口字段.md"A5 判定规则"）。
// 全用后端的钟算：lag = serverTime − okAt，uptime = serverTime − startedAt（不用浏览器的钟：领导电脑的钟可能差几分钟）。
//   - 实时 realtime、报警 alarms 各自：载入中 / 正常 / 滞后（≥ 90 秒或连续失败 3 次）/ 中断（≥ 5 分钟；或没载入过且失败过、开机过了 60 秒）
//   - 一个库的状态 = 两者里重的那个；只报警坏了叫"报警数据…"，只实时坏了叫"实时数据…"
//   - 统计 stats 只管巡视卡曲线；对账 reconcile 不惊动主屏，只在顶栏的库状态卡里加一行灰字
// 这里只算状态和文字，不管样子；各组件拿 mine.dq / region.dq / top 自己标（第 6 题）
import { computed } from 'vue'
import { parseTime } from '../utils/format'
import { REGIONS } from '../config/mines'

export const TH = { staleSec: 90, staleFails: 3, downSec: 300, bootSec: 60, statsStaleSec: 900, reconLagSec: 7200, reconFails: 4 }
const SEV = { ok: 0, loading: 1, stale: 2, down: 3 }
const worse = (a, b) => (SEV[a] >= SEV[b] ? a : b)

const lagOf = (p, now) => (p && p.okAt ? Math.max(0, (now - parseTime(p.okAt)) / 1000) : null)
const hhmm = (s) => (s ? s.slice(11, 16) : '')
/** "滞后 3 分"：不到 1 分钟也写 1 分（90 秒起才算滞后） */
export const lagText = (sec) => `滞后 ${Math.max(1, Math.round(sec / 60))} 分`

/** 一类数据（实时或报警）此刻的状态 */
export function partState(p, now, up) {
  if (!p || !p.loaded) return (!p || p.failsInRow === 0) && up < TH.bootSec ? 'loading' : 'down'
  const lag = lagOf(p, now)
  if (lag >= TH.downSec) return 'down'
  if (lag >= TH.staleSec || p.failsInRow >= TH.staleFails) return 'stale'
  return 'ok'
}

/**
 * 一个库：state（ok / loading / stale / down）、scope（all 两类都有问题 / realtime / alarms）、empty（重的那类一次都没载入过）、
 * lag（秒）、stop（停在几点 HH:MM）、label（短：中断 / 停 10:00 / 滞后 3 分 / 载入中）、stats（曲线：ok / loading / none / stale）、
 * statsLag、recon（对账久没成功，只给详情卡）
 */
export function dbHealth(h, now, up) {
  const rt = partState(h.realtime, now, up)
  const al = partState(h.alarms, now, up)
  const state = worse(rt, al)
  const scope = rt === 'ok' && al === 'ok' ? 'all' : rt !== 'ok' && al !== 'ok' ? 'all' : rt !== 'ok' ? 'realtime' : 'alarms'
  // 实时、报警各自的状态和字（第十三轮 #4、#10：只有报警坏了时不能把实时的数压暗、换掉"最后上传"；
  // 实时滞后 + 报警中断时，实时那边要写"滞后"不是"中断"）
  const piece = (st, q) => {
    const e = !q || !q.loaded
    const lg = lagOf(q, now)
    const sp = hhmm(q && q.okAt)
    const lb = st === 'ok' ? '' : st === 'loading' ? '载入中' : st === 'stale' ? lagText(lg) : e || !sp ? '中断' : `停 ${sp}`
    // frozen：有旧数、但停住了（滞后或中断）
    return { state: st, empty: e, lag: lg, stop: sp, label: lb, frozen: !e && (st === 'stale' || st === 'down') }
  }
  const rtP = piece(rt, h.realtime)
  const alP = piece(al, h.alarms)
  const p = scope === 'alarms' ? h.alarms : scope === 'realtime' ? h.realtime : SEV[rt] >= SEV[al] ? h.realtime : h.alarms
  const empty = !p || !p.loaded
  const lag = lagOf(p, now)
  const stop = hhmm(p && p.okAt)
  let label = ''
  if (state === 'loading') label = '载入中'
  else if (state === 'stale') label = lagText(lag)
  else if (state === 'down') label = empty || !stop ? '中断' : `停 ${stop}`
  // 统计（巡视卡曲线）
  const s = h.stats
  let stats = 'ok'
  const statsLag = lagOf(s, now)
  if (!s || !s.loaded) stats = (s ? s.failsInRow === 0 : true) && up < TH.bootSec ? 'loading' : 'none'
  else if (statsLag >= TH.statsStaleSec) stats = 'stale'
  const r = h.reconcile
  const recon = !!r && ((r.loaded && lagOf(r, now) >= TH.reconLagSec) || r.failsInRow >= TH.reconFails)
  // 详情卡上每类一行的字
  const text = (st, q) => (st === 'ok' ? '正常' : st === 'loading' ? '载入中' : st === 'stale' ? lagText(lagOf(q, now)) : q && q.loaded && q.okAt ? `中断 · 停在 ${hhmm(q.okAt)}` : '中断')
  const statsText = stats === 'ok' ? '正常' : stats === 'loading' ? '载入中' : stats === 'none' ? '未载入' : `${lagText(statsLag)}`
  return {
    key: h.key, name: h.name, state, scope, empty, lag, stop, label, rt, al, rtP, alP, stats, statsLag, recon, dataTime: h.dataTime,
    rtText: text(rt, h.realtime), alText: text(al, h.alarms), statsText,
  }
}

/** 库的状态说成一句（悬停、详情卡用）："新疆库 实时数据中断 · 停在 10:00" */
export function dbSentence(d, restricted = false) {
  const who = restricted ? '' : d.name + ' '
  const what = d.scope === 'all' ? '' : d.scope === 'realtime' ? '实时数据' : '报警数据'
  if (d.state === 'ok') return `${who}正常`
  if (d.state === 'loading') return `${who}${what}载入中`
  if (d.state === 'stale') return `${who}${what || '数据'}${lagText(d.lag)}`
  return `${who}${what || '连接'}中断${d.empty || !d.stop ? '' : ` · 停在 ${d.stop}`}`
}

/**
 * 首页用：data 是 /api/screen 的返回。restricted：受限账号（不是全部矿）不直接显示库名（第十二轮 #3）。
 * 返回 { dbs, byDb, view, top, bad, notIn }：
 *   view = data 的浅拷贝，每个矿、片区多一个 dq（数据状态；正常是 null），各组件按它标
 *   top  = 顶栏总入口：{ state, text, title }；全部正常是 null
 *   notIn(kind) = 哪几个片区的这类数没算进来（"不含新疆"）：kind 是 'rt'（实时）或 'al'（报警）
 */
export function useDataHealth(data, restricted = () => false) {
  const dbs = computed(() => {
    const d = data.value
    if (!d || !d.health) return []
    const now = parseTime(d.serverTime || d.updateTime)
    const up = d.startedAt ? (now - parseTime(d.startedAt)) / 1000 : Infinity
    return d.health.map((h) => dbHealth(h, now, up))
  })
  const byDb = computed(() => Object.fromEntries(dbs.value.map((x) => [x.key, x])))

  /**
   * 一个矿的数据状态：所在库正常、这个矿也知道是什么状态时是 null。
   * rtFrozen / alFrozen：实时 / 报警有旧数但停住了（各组件按它们分开标：实时停了才压暗读数、换掉"最后上传"）
   */
  function mineDq(m) {
    const d = byDb.value[m.db]
    if (!d) return m.status === 'unknown' ? { state: 'down', empty: true, label: '中断', scope: 'all', rtKnown: m.lastTime != null } : null
    if (d.state === 'ok' && m.status !== 'unknown') return null
    const parts = { rtFrozen: d.rtP.frozen, alFrozen: d.alP.frozen }
    if (m.status === 'unknown') {
      // 什么都不知道（实时没取到），或报警不知道（实时好的）
      const state = d.state === 'ok' ? 'loading' : d.state === 'stale' ? 'down' : d.state
      const label = state === 'loading' ? '载入中' : '中断'
      return { ...d, ...parts, state, label, empty: true, rtKnown: m.lastTime != null }
    }
    return { ...d, ...parts, empty: false, rtKnown: true }
  }

  const view = computed(() => {
    const d = data.value
    if (!d) return null
    // dbOffset：后端的钟比这个矿所在库的钟快多少毫秒（serverTime − 库的 dataTime）。"最后上传 X 前"用
    // 浏览器此刻 + clockSkew − dbOffset 当"库的此刻"，和 lastTime 同一个钟（第十二轮 #6），两次刷新之间也一秒一秒走
    const server = parseTime(d.serverTime || d.updateTime)
    const mines = d.mines.map((m) => {
      const dt = byDb.value[m.db]?.dataTime
      return { ...m, dq: mineDq(m), dbOffset: dt ? server - parseTime(dt) : 0 }
    })
    const regions = (d.regions || []).map((r) => {
      const ms = mines.filter((m) => m.region === r.key)
      let dq = null
      for (const m of ms) if (m.dq && (!dq || SEV[m.dq.state] > SEV[dq.state])) dq = m.dq
      // rtEmpty：实时没取到（在线数是 null）；alEmpty：报警表没取到（今日报警是 null）；liveEmpty：进行中不知道（实时或报警有一个没取到）
      return { ...r, dq: dq && { ...dq, rtEmpty: r.online == null, alEmpty: r.alarmToday == null, liveEmpty: r.alarmNow == null } }
    })
    return { ...d, mines, regions }
  })

  // 顶栏总入口（第 6 题 1）：全部正常不显示；只有在载入的写"数据载入中…"；有滞后 / 中断的写哪个库（受限账号不写库名）
  const bad = computed(() => dbs.value.filter((x) => x.state !== 'ok'))
  const top = computed(() => {
    const b = bad.value
    if (!b.length) return null
    const real = b.filter((x) => x.state !== 'loading')
    const title = dbs.value.map((x) => dbSentence(x, restricted())).join('\n')
    if (!real.length) return { state: 'loading', text: '数据载入中…', title }
    if (real.length === 1) {
      const x = real[0]
      const name = restricted() ? '数据' : x.name
      const text = x.state === 'stale' ? `${name}${lagText(x.lag)}` : `${name}中断`
      return { state: x.state, text, title }
    }
    const allDown = real.every((x) => x.state === 'down')
    const allStale = real.every((x) => x.state === 'stale')
    const text = restricted() ? (allStale ? '数据滞后' : '数据中断') : `${real.length} 库${allDown ? '中断' : allStale ? '滞后' : '数据异常'}`
    return { state: allStale ? 'stale' : 'down', text, title }
  })

  /**
   * 这类数哪几个片区没算进来或停住了：[{ key, short, empty, state, label }]。
   * kind：rt 实时（在线、测点）；al 报警表（今日报警、曲线）；live 进行中的报警（实时、报警两张表都要有）
   */
  function notIn(kind) {
    const v = view.value
    if (!v) return []
    const out = []
    for (const r of v.regions) {
      const dq = r.dq
      if (!dq || !dq.rtP) continue
      const p = kind === 'rt' ? dq.rtP : kind === 'al' ? dq.alP : SEV[dq.rtP.state] >= SEV[dq.alP.state] ? dq.rtP : dq.alP
      const empty = kind === 'rt' ? dq.rtEmpty : kind === 'al' ? dq.alEmpty : dq.liveEmpty
      if (p.state === 'ok' && !empty) continue
      const state = empty && p.state === 'ok' ? 'loading' : p.state
      out.push({ key: r.key, short: REGIONS[r.key]?.short || r.name, empty, state, label: empty ? (state === 'loading' ? '载入中' : '中断') : p.label })
    }
    return out
  }

  return { dbs, byDb, view, top, bad, notIn }
}
