import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { isGasAlert } from '../config/dict'
import { keyOf, rootId, makeBaseline } from './alarmBaseline'
import { alarmTone, stopTone, speakAlarm, speakStat, preloadAlarm, stopSpeak } from '../utils/sound'
import { isCh4, num } from '../utils/voiceText'

// 报警声音（2026-12-09 用户定：按 Claude 和 Gemini 的推荐，"正常响，处置完才静音；可以暂时静音，处置完才彻底关"）：
//   - 只给井下甲烷、CO 的超限、断电、馈电异常（isGasAlert；断电、馈电异常 12-10 用户定加上，A6），其余报警（局扇停等一天两三百条）不响。
//     断电、馈电异常语音包里没有句子，整句退回本机语音念（utils/voiceText.js）
//   - 开页时已经在报的不连响；之后才载入的库按"首次载入基线"（alarmBaseline.js）；库断了又恢复、期间新开始的照常响，
//     但 30 秒内刚连响过、这一批又都来自刚恢复的库：只追加念一次，不再连响 2 遍（第十二轮 #18）
//   - 每次响 = 一组提示音"嘀嘀嘀—嘀嘀" + 1.8 秒后语音念出哪个矿、哪个测点、什么超限、现在多少（用户要的；按危险度排，最多念 3 条，其余说"另有 N 处"）
//   - 刚超限：连响 2 次（第 1 次念完 3 秒后响第 2 次，上一句没念完绝不打断）；同一个测点 10 分钟内又超限，不再连响，只跟着下面的提醒
//   - 只要还有没结束、没静音的超限：每 3 分钟再响一次，从上次念完算（第七轮评审：2 分钟对领导办公室偏密，新安放炮一次要响六七回）
//   - "暂时静音"：此刻在响的这几条静音 10 分钟，到时还没结束就接着响；静音期间新来的超限照样响；
//     静音期间读数涨到静音时的 2 倍以上，或过红线（甲烷 ≥1.5%、CO ≥100ppm）且比静音时再高 20% 以上，这条立刻恢复响
//     （第七轮评审；12-11 用户定加"20%"：原来过了红线只要比静音时高一点就恢复，CO 过 100 还在涨时静音几秒就失效）
//   - "处置完" = 矿上传了这条报警的结束（超限恢复）：这条从此不再响
//   - 平台先判出、后来换成矿上那条的：还是同一条，静音、念过没有都接着算（3.11b，下面一律按 rootId 认）
//   - 5 分钟统计判出、矿上没传的甲烷 / CO 超限（早过去了）：只念一遍、不响提示音、不重复（sayOnce，用户 12-11 定）；正念着时来了真的在报的，让它先念
//   - 顶栏总开关关着时一律不响；关的那一刻正在响的提示音、正在念的话都马上停
//   - 打开页面时：入场动画走完才允许第一次响（不然面板还没滑出来就先响了）
// ?sndtest=1：提醒间隔 10 秒、静音 20 秒，检查用
const TEST = typeof location !== 'undefined' && new URLSearchParams(location.search).has('sndtest')
export const REPEAT_MS = TEST ? 10000 : 3 * 60000
export const SNOOZE_MS = TEST ? 20000 : 10 * 60000
const SAY_DELAY_MS = 1800 // 提示音约 1.34 秒响完，留半秒再开口
const BURST_TIMES = 2
const BURST_GAP_MS = 3000
const BURST_DEBOUNCE_MS = 10 * 60000
const RELAY_SOUND_MS = 30000
// 念法（地址怎么念、排序、整句、语音包拆段）在 utils/voiceText.js，生成离线语音包的脚本也用它
// 静音期间变严重了：读数涨到静音时 2 倍以上，或者过红线且比静音时再高 20% 以上（静音时 CO 120，到 144 才恢复）
export const WAKE_RISE = 1.2
export function worse(a, snap) {
  if (a.readingLost) return false // 断线了：value 是断线前峰值，不是读数又涨了
  const v = num(a.value)
  const s0 = num(snap.value)
  if (v == null || s0 == null) return false
  if (s0 > 0 && v >= 2 * s0) return true
  return v > s0 && v >= s0 * WAKE_RISE && (isCh4(a) ? v >= 1.5 : v >= 100)
}

export function useAlarmSound(data, enabled, demo = () => false, ready = () => true) {
  const now = ref(Date.now())
  const snoozed = ref(new Map()) // 报警 rootId → { until 静音到几点, value 静音时的读数 }
  const live = computed(() => (data.value?.alarms || []).filter((a) => a.ongoing && isGasAlert(a)))
  const ringing = computed(() => live.value.filter((a) => !((snoozed.value.get(rootId(a))?.until || 0) > now.value)))
  // 在超限、但全都静音着：还剩多久恢复（毫秒）
  const snoozeLeft = computed(() => {
    if (!live.value.length || ringing.value.length) return 0
    return Math.max(0, Math.min(...live.value.map((a) => snoozed.value.get(rootId(a))?.until || 0)) - now.value)
  })

  const seen = new Set()
  const lastBurst = new Map() // 测点|类型 → 上次连响的时刻（只记真连响过的，开页存量不记，第十三轮 #6）
  const heard = new Set() // 念过至少一遍的报警 rootId
  const baseline = makeBaseline()
  let lastBurstAt = -Infinity // 上一次开始连响的时刻
  let lastRing = 0 // 上一次响完（念完）的时刻；浏览器拦着没响出来的不算，解锁后马上补响
  let busy = false // 正在响或念
  let gen = 0 // 静音、关声音时加一：正在进行的连响就此打住
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const can = () => enabled() && ready()

  // 响一次 = 一组提示音 + 1.8 秒后念；念完才 resolve。返回 false = 这次没响出来。只由下面的队列调用，不会两个同时开口
  async function announce(g) {
    if (busy || !can() || !ringing.value.length || g !== gen) return false
    preloadAlarm(ringing.value, demo()) // 提示音响的这 1.8 秒里先把语音包的几段取好、解码好
    if (!alarmTone()) return false
    busy = true
    try {
      await sleep(SAY_DELAY_MS)
      const list = ringing.value
      if (can() && list.length && g === gen) {
        await speakAlarm(list, demo())
        list.forEach((a) => heard.add(rootId(a)))
      }
    } finally {
      busy = false
      lastRing = Date.now()
    }
    return true
  }

  // 一条队列串行念（第十三轮 #2：原来连响中来的新报警被丢掉、两个"只念一次"会同时开口）。
  // 要念的事合成一件排着：ids 是这次因为哪几条要念，times 念几遍（刚超限 2 遍，错峰恢复、定时提醒 1 遍）；
  // 轮到它时这几条如果已经在前面那次里念过了，少念一遍
  let pend = null
  let once = [] // 统计判出的、等着念一遍的
  let sayingStat = false
  let running = false
  function request(ids, times) {
    if (sayingStat) stopSpeak() // 正在念的是早过去的那种：打住，先念真的在报的（没念完的排到后面）
    if (!pend) pend = { ids: new Set(), times: 0 }
    ids.forEach((id) => pend.ids.add(id))
    pend.times = Math.max(pend.times, times)
    pump()
  }
  async function pump() {
    if (running) return
    running = true
    try {
      while (pend || once.length) {
        if (!pend) {
          await sayStat()
          continue
        }
        const job = pend
        pend = null
        const g = gen
        const already = job.ids.size > 0 && [...job.ids].every((id) => heard.has(id))
        const times = Math.max(1, job.times - (already ? 1 : 0))
        if (job.times >= BURST_TIMES) lastBurstAt = Date.now()
        for (let i = 0; i < times; i++) {
          if (i) await sleep(BURST_GAP_MS)
          if (g !== gen || !(await announce(g))) break
        }
      }
    } finally {
      running = false
    }
  }
  // 统计判出的念一遍（不响提示音：那是"正在报"的声音）；本机没有中文语音念不了时，响一声提示音代替
  async function sayStat() {
    const list = once
    once = []
    if (!can()) return
    const g = gen
    busy = true
    sayingStat = true
    try {
      const r = await speakStat(list, demo())
      if (!r && g === gen) alarmTone()
      if (r && !r.ok && r.why === 'stopped' && pend && g === gen) once = [...list, ...once] // 被真报警打断的：等它念完再念
    } finally {
      sayingStat = false
      busy = false
    }
  }
  // 静音、关声音：正在进行的连响打住、排着的不念了，提示音和语音马上停
  function hush() {
    gen++
    pend = null
    once = []
    stopTone()
    stopSpeak()
  }

  watch(data, (d) => {
    if (!d) return
    const t = Date.now()
    const fresh = live.value.filter((a) => !seen.has(rootId(a)))
    fresh.forEach((a) => seen.add(rootId(a)))
    const ids = new Set(live.value.map(rootId))
    for (const id of heard) if (!ids.has(id)) heard.delete(id)
    // 结束了的从静音表里去掉；静音期间变严重了的，解除静音、马上响。
    // 那条报警所在的库此刻实时或报警没载入（后端刚重启）：列表里没有它不等于结束了，静音留着（第十三轮 #3）
    const loadedDb = new Set((d.health || []).filter((h) => h.realtime?.loaded && h.alarms?.loaded).map((h) => h.key))
    let woke = false
    const m = new Map()
    for (const [id, snap] of snoozed.value) {
      if (!ids.has(id)) {
        if (d.health && snap.db && !loadedDb.has(snap.db)) m.set(id, snap)
        continue
      }
      const a = live.value.find((x) => rootId(x) === id)
      if (snap.until > t && worse(a, snap)) { woke = true; continue }
      m.set(id, snap)
    }
    if (m.size !== snoozed.value.size) snoozed.value = m
    // 打开页面时已经在报的、后来才载入的库里早就在报的：不连响，交给定时提醒（入场动画走完就来第一次）；也不进防抖表
    const { loud: cand, recovered, dbOf } = baseline(d, fresh)
    const loud = cand.filter((a) => !(t - (lastBurst.get(keyOf(a)) ?? -Infinity) < BURST_DEBOUNCE_MS))
    loud.forEach((a) => lastBurst.set(keyOf(a), t))
    if (!loud.length && !woke) return
    // 几个库错开几秒恢复：这一批都来自刚恢复的库、30 秒内刚连响过 → 只追加念一次，不再连响
    const relay = !woke && loud.every((a) => recovered.has(dbOf(a.mineCode))) && t - lastBurstAt < RELAY_SOUND_MS
    request(loud.map(rootId), relay ? 1 : BURST_TIMES)
  }, { immediate: true })

  watch(enabled, (on) => { if (!on) hush() })

  // 每秒看一次：有在响的超限、没在响或念、离上次响完过了 3 分钟（或者还从没响出来过），就响一次
  const tick = setInterval(() => {
    now.value = Date.now()
    if (!running && !busy && ringing.value.length && now.value - lastRing >= REPEAT_MS) request([], 1)
  }, 1000)
  onBeforeUnmount(() => {
    clearInterval(tick)
    hush()
  })

  return {
    live,
    ringing,
    snoozeLeft,
    // 暂时静音：此刻在响的这几条（记下当时的读数，变严重了会自己恢复）
    snooze() {
      const until = Date.now() + SNOOZE_MS
      const m = new Map(snoozed.value)
      const dbOf = (code) => (data.value?.mines || []).find((x) => x.code === code)?.db || null
      for (const a of ringing.value) m.set(rootId(a), { until, value: a.value, db: dbOf(a.mineCode) })
      snoozed.value = m
      hush()
      now.value = Date.now()
    },
    // 统计判出的甲烷 / CO 超限：念一遍（useStatNotice 挑好新的给过来）。声音关着、入场没走完：不念，也不补念
    sayOnce(list) {
      if (!can() || !list.length) return
      once.push(...list)
      pump()
    },
    isRinging: (id) => ringing.value.some((a) => a.id === id),
  }
}
