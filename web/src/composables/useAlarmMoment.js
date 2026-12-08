import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { isGasOver } from '../config/dict'
import { parseTime } from '../utils/format'

// 报警时刻的状态机（④，2026-12-08）。2D、3D 两版共用；规则照第三轮评审第一部分第 3 条：
//   - 只认甲烷、CO 超限（isGasOver）；页面打开时已经在报的不弹（那时已经是稳态红色了）
//   - 同一个测点 10 分钟内再超限：不再弹横幅、不再泛红、不再响，只在列表里更新（防抖，从上一次弹出算起）
//   - 两个矿同时超限：横幅不叠多行。15 秒内接连来的，横幅保持第一条，右边"另有 N 矿超限"小胶囊可以点过去；
//     隔了 15 秒以上来的，横幅换成新的那条、重新计时；离上一次弹出不到 1 分钟的，红晕只轻轻再呼吸一次（不再连着两遍大泛红）
//   - 超限恢复了：横幅立刻退（列表里转入"最近恢复"）
//   - 用户正在操作（鼠标停在地图、名册、巡视卡上，或刚点过某个矿 30 秒内）：横幅和红晕照常（高危警情不能漏），
//     但不抢巡视卡和地图镜头，横幅上给"定位查看"让用户自己决定
// moment：{ key（每次弹出 +1，各处 CSS 动画按它重放）, id, code, light（接力的那次，效果轻一点）, steal（要不要抢镜头和巡视）}
export const DEBOUNCE_MS = 10 * 60000
export const RELAY_MS = 15000
export const LIGHT_MS = 60000
const keyOf = (a) => `${a.mineCode}|${a.address}`

export function useAlarmMoment(data, { seconds, operating, onStart }) {
  const moment = ref(null)
  const gasLive = computed(() => (data.value?.alarms || []).filter((a) => a.ongoing && isGasOver(a)))
  // 横幅上的那条（每次刷新取最新读数）
  const alarm = computed(() => moment.value && gasLive.value.find((a) => a.id === moment.value.id))
  // 别的矿也在超限：横幅右边的小胶囊
  const others = computed(() => {
    const m = moment.value
    if (!m) return []
    const out = []
    for (const a of gasLive.value) if (a.mineCode !== m.code && !out.some((x) => x.mineCode === a.mineCode)) out.push(a)
    // 按名册顺序排，新来一条时矿名的先后不跳
    const order = (data.value?.mines || []).map((x) => x.code)
    return out.sort((a, b) => order.indexOf(a.mineCode) - order.indexOf(b.mineCode))
  })

  const seen = new Set()
  const last = new Map() // 测点 → 上一次弹出的时刻
  let first = true
  let seq = 0
  let lastStart = -Infinity
  let timer = null
  let hovering = false

  function start(a, { light = false, steal } = {}) {
    clearTimeout(timer)
    last.set(keyOf(a), Date.now())
    lastStart = Date.now()
    moment.value = { key: ++seq, id: a.id, code: a.mineCode, light, steal: steal ?? !operating(), t0: Date.now() }
    if (!hovering) timer = setTimeout(end, seconds() * 1000)
    onStart && onStart(moment.value, a)
  }
  function end() {
    clearTimeout(timer)
    moment.value = null
  }

  watch(data, (d) => {
    if (!d) return
    const fresh = gasLive.value.filter((a) => !seen.has(a.id))
    fresh.forEach((a) => seen.add(a.id))
    const now = Date.now()
    if (first) {
      first = false
      fresh.forEach((a) => last.set(keyOf(a), now))
      return
    }
    // 横幅上那条恢复了：横幅立刻退
    if (moment.value && !alarm.value) end()
    const loud = fresh.filter((a) => !(now - (last.get(keyOf(a)) ?? -Infinity) < DEBOUNCE_MS))
    if (!loud.length) return
    const a = loud.sort((x, y) => parseTime(y.start) - parseTime(x.start))[0] // 同一次刷新来了几条：取最新的
    const m = moment.value
    if (m && now - m.t0 < RELAY_MS) {
      loud.forEach((x) => last.set(keyOf(x), now)) // 挂在小胶囊里，也算弹过了
      return
    }
    start(a, { light: now - lastStart < LIGHT_MS })
  })

  onBeforeUnmount(() => clearTimeout(timer))

  return {
    moment,
    alarm,
    others,
    // 点小胶囊：换成那个矿（用户主动点的，抢镜头）
    switchTo(id) {
      const a = gasLive.value.find((x) => x.id === id)
      if (a) start(a, { light: true, steal: true })
    },
    // "定位查看"：用户要看了，才去抢巡视和镜头
    locate() {
      if (moment.value) moment.value = { ...moment.value, steal: true }
    },
    close: end,
    // 鼠标停在横幅上：先不退；移开 2 秒后退
    hover(on) {
      hovering = on
      clearTimeout(timer)
      if (!on && moment.value) timer = setTimeout(end, 2000)
    },
  }
}
