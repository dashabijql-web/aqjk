import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { isGasOver, GAS_SENSOR } from '../config/dict'
import { alarmTone, speak, stopSpeak } from '../utils/sound'

// 报警声音（2026-12-09 用户定：按 Claude 和 Gemini 的推荐，"正常响，处置完才静音；可以暂时静音，处置完才彻底关"）：
//   - 只给甲烷、CO 超限（isGasOver），其余报警（局扇停等一天两三百条）不响
//   - 每次响 = 一组提示音"嘀嘀嘀—嘀嘀" + 1.5 秒后语音念出哪个矿、哪个测点、什么超限、现在多少（用户要的；最多念 3 条，其余说"另有 N 处"）
//   - 刚超限：连响 2 次（第 1 次念完 3 秒后响第 2 次，上一句没念完绝不打断）；同一个测点 10 分钟内又超限，不再连响，只跟着下面的提醒
//   - 只要还有没结束、没静音的超限：每 2 分钟再响一组（页面打开时已经在超限的，也按这个响）
//   - "暂时静音"：此刻在响的这几条静音 10 分钟，到时还没结束就接着响；静音期间新来的超限照样响
//   - "处置完" = 矿上传了这条报警的结束（超限恢复）：这条从此不再响
//   - 顶栏总开关关着时一律不响
// ?sndtest=1：提醒间隔 10 秒、静音 20 秒，检查用
const TEST = new URLSearchParams(location.search).has('sndtest')
export const REPEAT_MS = TEST ? 10000 : 2 * 60000
export const SNOOZE_MS = TEST ? 20000 : 10 * 60000
const BURST_TIMES = 2
const BURST_GAP_MS = 3000
const BURST_DEBOUNCE_MS = 10 * 60000
const keyOf = (a) => `${a.mineCode}|${a.address}`

// 念给人听的地址：去掉末尾的"一氧化碳 / 甲烷"（后面会说），"800m"念成"800米"，"+800"念"800"、"-500"念"负500"，"4205-1"念"4 2 0 5杠1"（4 位以上的编号逐位念），"#"念"号"
function spoken(addr) {
  return (addr || '')
    .replace(/(一氧化碳|CO|甲烷|激光甲烷)$/i, '')
    .replace(/(\d)\s*m(?![a-z])/gi, '$1米')
    .replace(/\+(?=\d)/g, '')
    .replace(/(^|[^\d])-(?=\d)/g, '$1负')
    .replace(/(\d)-(?=\d)/g, '$1杠')
    .replace(/\d{4,}(?![\d米])/g, (n) => n.split('').join(' ')) // 工作面编号逐位念："52111" → "5 2 1 1 1"（不然会念成"五万二千……"）
    .replace(/#/g, '号')
}
export function sayText(list, demo = false) {
  const parts = list.slice(0, 3).map((a) => {
    const co = GAS_SENSOR[a.sensorType] === 'co'
    const v = co ? `${a.value} ppm` : `百分之${a.value}`
    return `${a.mineName}，${spoken(a.address)}，${co ? '一氧化碳' : '甲烷'}超限，${v}`
  })
  // 演示数据时开头先说"演示数据"，免得听的人当成真报警
  return `${demo ? '演示数据，' : ''}注意，${parts.join('；')}${list.length > 3 ? `；另有${list.length - 3}处` : ''}。`
}

export function useAlarmSound(data, enabled, demo = () => false) {
  const now = ref(Date.now())
  const snoozed = ref(new Map()) // 报警 id → 静音到几点
  const live = computed(() => (data.value?.alarms || []).filter((a) => a.ongoing && isGasOver(a)))
  const ringing = computed(() => live.value.filter((a) => !((snoozed.value.get(a.id) || 0) > now.value)))
  // 在超限、但全都静音着：还剩多久恢复（毫秒）
  const snoozeLeft = computed(() => {
    if (!live.value.length || ringing.value.length) return 0
    return Math.max(0, Math.min(...live.value.map((a) => snoozed.value.get(a.id) || 0)) - now.value)
  })

  const seen = new Set()
  const lastBurst = new Map() // 测点 → 上次连响的时刻
  let lastRing = 0 // 上一次响完（念完）的时刻；浏览器拦着没响出来的不算，解锁后马上补响
  let busy = false // 正在响或念：定时提醒不插进来，下一次连响等这句念完（12-09 用户：没念完就被新的"嘀嘀"打断、从头再念）
  let gen = 0 // 静音、关声音时加一：正在进行的连响就此打住
  let bursting = false
  let first = true
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

  // 响一次 = 一组提示音 + 1.5 秒后念；念完才 resolve。返回 false = 这次没响出来
  async function announce(g) {
    if (!enabled() || !ringing.value.length || g !== gen) return false
    if (!alarmTone()) return false
    busy = true
    try {
      await sleep(1500)
      if (enabled() && ringing.value.length && g === gen) await speak(sayText(ringing.value, demo()))
    } finally {
      busy = false
      lastRing = Date.now()
    }
    return true
  }
  // 刚超限：连响 2 次，第 2 次在第 1 次念完 3 秒后
  // 已经在连响时又来新的：不另起一轮（下一次念的时候会把新的一起念进去）；正在念定时提醒时，等它念完再连响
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

  watch(data, () => {
    const t = Date.now()
    const fresh = live.value.filter((a) => !seen.has(a.id))
    fresh.forEach((a) => seen.add(a.id))
    // 结束了的从静音表里去掉
    const ids = new Set(live.value.map((a) => a.id))
    if ([...snoozed.value.keys()].some((id) => !ids.has(id))) snoozed.value = new Map([...snoozed.value].filter(([id]) => ids.has(id)))
    if (first) {
      first = false // 打开页面时已经在超限的：不连响，交给定时提醒（第一次提醒马上就来）
      return
    }
    const loud = fresh.filter((a) => !(t - (lastBurst.get(keyOf(a)) ?? -Infinity) < BURST_DEBOUNCE_MS))
    loud.forEach((a) => lastBurst.set(keyOf(a), t))
    if (loud.length) burst()
  })

  // 每秒看一次：有在响的超限、没在响或念、离上次响完过了 2 分钟（或者还从没响出来过），就响一次
  const tick = setInterval(() => {
    now.value = Date.now()
    if (!enabled()) gen++ // 关了声音：正在进行的连响打住
    if (!busy && !bursting && ringing.value.length && now.value - lastRing >= REPEAT_MS) announce(gen)
  }, 1000)
  onBeforeUnmount(() => {
    clearInterval(tick)
    gen++
    stopSpeak()
  })

  return {
    live,
    ringing,
    snoozeLeft,
    // 暂时静音：此刻在响的这几条
    snooze() {
      const until = Date.now() + SNOOZE_MS
      const m = new Map(snoozed.value)
      for (const a of ringing.value) m.set(a.id, until)
      snoozed.value = m
      gen++
      stopSpeak()
      now.value = Date.now()
    },
    isRinging: (id) => ringing.value.some((a) => a.id === id),
  }
}
