import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { isGasAlert } from '../config/dict'
import { keyOf, makeBaseline } from './alarmBaseline'
import { alarmTone, stopTone, speakAlarm, preloadAlarm, stopSpeak } from '../utils/sound'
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
//     静音期间读数涨到静音时的 2 倍以上，或过红线（甲烷 ≥1.5%、CO ≥100ppm）且比静音时高，这条立刻恢复响（第七轮评审）
//   - "处置完" = 矿上传了这条报警的结束（超限恢复）：这条从此不再响
//   - 顶栏总开关关着时一律不响；关的那一刻正在响的提示音、正在念的话都马上停
//   - 打开页面时：入场动画走完才允许第一次响（不然面板还没滑出来就先响了）
// ?sndtest=1：提醒间隔 10 秒、静音 20 秒，检查用
const TEST = new URLSearchParams(location.search).has('sndtest')
export const REPEAT_MS = TEST ? 10000 : 3 * 60000
export const SNOOZE_MS = TEST ? 20000 : 10 * 60000
const SAY_DELAY_MS = 1800 // 提示音约 1.34 秒响完，留半秒再开口
const BURST_TIMES = 2
const BURST_GAP_MS = 3000
const BURST_DEBOUNCE_MS = 10 * 60000
const RELAY_SOUND_MS = 30000
// 念法（地址怎么念、排序、整句、语音包拆段）在 utils/voiceText.js，生成离线语音包的脚本也用它
// 静音期间变严重了：读数涨到静音时 2 倍以上，或者过红线且比静音时高
export function worse(a, snap) {
  const v = num(a.value)
  const s0 = num(snap.value)
  if (v == null || s0 == null) return false
  if (s0 > 0 && v >= 2 * s0) return true
  return v > s0 && (isCh4(a) ? v >= 1.5 : v >= 100)
}

export function useAlarmSound(data, enabled, demo = () => false, ready = () => true) {
  const now = ref(Date.now())
  const snoozed = ref(new Map()) // 报警 id → { until 静音到几点, value 静音时的读数 }
  const live = computed(() => (data.value?.alarms || []).filter((a) => a.ongoing && isGasAlert(a)))
  const ringing = computed(() => live.value.filter((a) => !((snoozed.value.get(a.id)?.until || 0) > now.value)))
  // 在超限、但全都静音着：还剩多久恢复（毫秒）
  const snoozeLeft = computed(() => {
    if (!live.value.length || ringing.value.length) return 0
    return Math.max(0, Math.min(...live.value.map((a) => snoozed.value.get(a.id)?.until || 0)) - now.value)
  })

  const seen = new Set()
  const lastBurst = new Map() // 测点|类型 → 上次连响的时刻
  const baseline = makeBaseline()
  let lastBurstAt = -Infinity // 上一次开始连响的时刻
  let lastRing = 0 // 上一次响完（念完）的时刻；浏览器拦着没响出来的不算，解锁后马上补响
  let busy = false // 正在响或念：定时提醒不插进来，下一次连响等这句念完（12-09 用户：没念完就被新的"嘀嘀"打断、从头再念）
  let gen = 0 // 静音、关声音时加一：正在进行的连响就此打住
  let bursting = false
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const can = () => enabled() && ready()

  // 响一次 = 一组提示音 + 1.8 秒后念；念完才 resolve。返回 false = 这次没响出来
  async function announce(g) {
    if (!can() || !ringing.value.length || g !== gen) return false
    preloadAlarm(ringing.value, demo()) // 提示音响的这 1.8 秒里先把语音包的几段取好、解码好
    if (!alarmTone()) return false
    busy = true
    try {
      await sleep(SAY_DELAY_MS)
      if (can() && ringing.value.length && g === gen) await speakAlarm(ringing.value, demo())
    } finally {
      busy = false
      lastRing = Date.now()
    }
    return true
  }
  // 刚超限：连响 2 次，第 2 次在第 1 次念完 3 秒后。已经在连响时又来新的：不另起一轮（下一次念的时候会把新的一起念进去）；
  // 正在念定时提醒时，等它念完再连响
  async function burst() {
    if (bursting) return
    bursting = true
    lastBurstAt = Date.now()
    try {
      while (busy) await sleep(300)
      const g = gen
      for (let i = 0; i < BURST_TIMES; i++) {
        if (i) await sleep(BURST_GAP_MS)
        if (!(await announce(g))) break
      }
    } finally {
      bursting = false
    }
  }
  // 只念一次：等正在念的、正在连响的完了再开口
  async function once() {
    while (busy || bursting) await sleep(300)
    await announce(gen)
  }
  // 静音、关声音：正在进行的连响打住，提示音和语音马上停
  function hush() {
    gen++
    stopTone()
    stopSpeak()
  }

  watch(data, (d) => {
    if (!d) return
    const t = Date.now()
    const fresh = live.value.filter((a) => !seen.has(a.id))
    fresh.forEach((a) => seen.add(a.id))
    // 结束了的从静音表里去掉；静音期间变严重了的，解除静音、马上响
    const ids = new Set(live.value.map((a) => a.id))
    let woke = false
    const m = new Map()
    for (const [id, snap] of snoozed.value) {
      if (!ids.has(id)) continue
      const a = live.value.find((x) => x.id === id)
      if (snap.until > t && worse(a, snap)) { woke = true; continue }
      m.set(id, snap)
    }
    if (m.size !== snoozed.value.size) snoozed.value = m
    // 打开页面时已经在报的、后来才载入的库里早就在报的：不连响，交给定时提醒（入场动画走完就来第一次）
    const { quiet, loud: cand, recovered, dbOf } = baseline(d, fresh)
    quiet.forEach((a) => lastBurst.set(keyOf(a), t))
    const loud = cand.filter((a) => !(t - (lastBurst.get(keyOf(a)) ?? -Infinity) < BURST_DEBOUNCE_MS))
    loud.forEach((a) => lastBurst.set(keyOf(a), t))
    if (!loud.length && !woke) return
    // 几个库错开几秒恢复：这一批都来自刚恢复的库、30 秒内刚连响过 → 只追加念一次（等上一句念完），不再连响
    if (!woke && loud.every((a) => recovered.has(dbOf(a.mineCode))) && t - lastBurstAt < RELAY_SOUND_MS) once()
    else burst()
  }, { immediate: true })

  watch(enabled, (on) => { if (!on) hush() })

  // 每秒看一次：有在响的超限、没在响或念、离上次响完过了 3 分钟（或者还从没响出来过），就响一次
  const tick = setInterval(() => {
    now.value = Date.now()
    if (!busy && !bursting && ringing.value.length && now.value - lastRing >= REPEAT_MS) announce(gen)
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
      for (const a of ringing.value) m.set(a.id, { until, value: a.value })
      snoozed.value = m
      hush()
      now.value = Date.now()
    },
    isRinging: (id) => ringing.value.some((a) => a.id === id),
  }
}
