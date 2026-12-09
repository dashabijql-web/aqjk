import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { isGasOver, GAS_SENSOR } from '../config/dict'
import { alarmTone, stopTone, speak, stopSpeak } from '../utils/sound'

// 报警声音（2026-12-09 用户定：按 Claude 和 Gemini 的推荐，"正常响，处置完才静音；可以暂时静音，处置完才彻底关"）：
//   - 只给甲烷、CO 超限（isGasOver），其余报警（局扇停等一天两三百条）不响。甲烷断电、馈电异常、主通风机停以后再加（第七轮评审，写后端时查库核实条数）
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
const keyOf = (a) => `${a.mineCode}|${a.address}`
const isCh4 = (a) => GAS_SENSOR[a.sensorType] === 'ch4'
const num = (v) => (v == null || v === '' || isNaN(Number(v)) ? null : Number(v))

// 念给人听的地址（第七轮评审拿真实测点名试出来的坑）：
//   去掉"井下其他-"前缀；气体名不管在哪都去掉（后面会说"一氧化碳超限"），连带"高低浓、激光、无线、传感器"，但"瓦斯抽采泵房"这种地名里的不去；
//   去掉末尾带字母的设备号（"T1""11-T3""2-Y5-2""10-K""C"，念出来是一串字母数字，领导听不懂）；
//   "800m"念"800米"，"+800"念"800"，开头或字后面的"-500"念"负500"，汉字之间的"-"念成停顿，数字之间的"-"念"杠"；
//   4 位以上的编号转成中文数字逐位念（"52111"→"五二一一一"；本机语音会无视空格念成"五万二千……"）；"#"念"号"
const DIGIT = '零一二三四五六七八九'
export function spoken(addr) {
  return (addr || '')
    .replace(/^井下其他[-—]?/, '')
    .replace(/(高低浓|激光|无线)?(一氧化碳|CO|甲烷|瓦斯)(?![抽泵管])(传感器)?/gi, '')
    .replace(/传感器/g, '')
    .replace(/[-\s]*\d*-?[A-Za-z]+[\dA-Za-z]*(-[\dA-Za-z]+)*$/, '')
    .replace(/(\d)\s*m(?![a-z])/gi, '$1米')
    .replace(/\+(?=\d)/g, '')
    .replace(/(^|[^\d])-(?=\d)/g, '$1负')
    .replace(/([一-龥])-(?=[一-龥])/g, '$1，')
    .replace(/(\d)-(?=\d)/g, '$1杠')
    .replace(/\d{4,}(?![\d米])/g, (n) => n.split('').map((d) => DIGIT[d]).join(''))
    .replace(/#/g, '号')
    .replace(/[-—\s]+$/, '')
}
// 危险度排序：甲烷优先，同类按超限倍数（读数 / 报警值）从高到低（第七轮评审：几条一起时甲烷不能被挤到"另有 N 处"里）
function rank(list) {
  const ratio = (a) => (num(a.value) ?? 0) / (num(a.alarmValue) || 1)
  return [...list].sort((a, b) => (isCh4(b) - isCh4(a)) || (ratio(b) - ratio(a)))
}
export function sayText(list, demo = false) {
  const parts = rank(list).slice(0, 3).map((a) => {
    const v = num(a.value)
    const reading = v == null ? '' : isCh4(a) ? `，当前百分之${v}` : `，当前 ${v} ppm`
    const mine = a.mineName.endsWith('矿') ? a.mineName : `${a.mineName}矿` // 光说"新安""哈密"容易听成地名
    return `${mine}，${spoken(a.address)}，${isCh4(a) ? '甲烷' : '一氧化碳'}超限${reading}`
  })
  // 演示数据时开头先说"演示数据"，免得听的人当成真报警
  return `${demo ? '演示数据，' : ''}注意，${parts.join('；')}${list.length > 3 ? `；另有${list.length - 3}处` : ''}。`
}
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
  const live = computed(() => (data.value?.alarms || []).filter((a) => a.ongoing && isGasOver(a)))
  const ringing = computed(() => live.value.filter((a) => !((snoozed.value.get(a.id)?.until || 0) > now.value)))
  // 在超限、但全都静音着：还剩多久恢复（毫秒）
  const snoozeLeft = computed(() => {
    if (!live.value.length || ringing.value.length) return 0
    return Math.max(0, Math.min(...live.value.map((a) => snoozed.value.get(a.id)?.until || 0)) - now.value)
  })

  const seen = new Set()
  const lastBurst = new Map() // 测点 → 上次连响的时刻
  let lastRing = 0 // 上一次响完（念完）的时刻；浏览器拦着没响出来的不算，解锁后马上补响
  let busy = false // 正在响或念：定时提醒不插进来，下一次连响等这句念完（12-09 用户：没念完就被新的"嘀嘀"打断、从头再念）
  let gen = 0 // 静音、关声音时加一：正在进行的连响就此打住
  let bursting = false
  let first = true
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const can = () => enabled() && ready()

  // 响一次 = 一组提示音 + 1.8 秒后念；念完才 resolve。返回 false = 这次没响出来
  async function announce(g) {
    if (!can() || !ringing.value.length || g !== gen) return false
    if (!alarmTone()) return false
    busy = true
    try {
      await sleep(SAY_DELAY_MS)
      if (can() && ringing.value.length && g === gen) await speak(sayText(ringing.value, demo()))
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
    if (first) {
      first = false // 打开页面时已经在超限的：不连响，交给定时提醒（入场动画走完就来第一次）
      return
    }
    const loud = fresh.filter((a) => !(t - (lastBurst.get(keyOf(a)) ?? -Infinity) < BURST_DEBOUNCE_MS))
    loud.forEach((a) => lastBurst.set(keyOf(a), t))
    if (loud.length || woke) burst()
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
