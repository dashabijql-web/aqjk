import { ref, watch, onBeforeUnmount } from 'vue'
import { isGasAlert } from '../config/dict'
import { rank } from '../utils/voiceText'
import { parseTime } from '../utils/format'
import { keyOf, makeBaseline } from './alarmBaseline'
import { DEBOUNCE_MS } from './useAlarmMoment'

// 5 分钟统计判出、矿上没传记录的井下甲烷 / CO 超限（3.11f，用户 12-11 19:15 定）：判出来时早过去 5～10 分钟了，
// 所以只念一遍 + 顶上 8 秒短横幅；不循环响、不泛红、不抢巡视和镜头。其他类型只进"最近恢复"。
//   - 开页时已经有的不提；之后才载入的库里的也不提（和报警时刻一个基线）
//   - 超过 1 小时前的不提：后端停机补算会一下补出几小时前的，只进列表
//   - 同一测点 10 分钟内提过的、此刻正在报着的不提
//   - 报警时刻的横幅在时等它退了再出；出着时报警时刻来了让位，等它退了重新出（两条都在 KPI 下面同一个地方）
export const STAT_MAX_AGE_MS = 60 * 60000

export function useStatNotice(data, { seconds, busy, onNew }) {
  const notice = ref(null) // { key, list（最要紧的在前） }
  const seen = new Set()
  const last = new Map() // 测点|类型 → 上次提的时刻
  const baseline = makeBaseline()
  let waiting = []
  let seq = 0
  let timer = null

  function show() {
    if (notice.value || busy() || !waiting.length) return
    notice.value = { key: ++seq, list: rank(waiting) }
    waiting = []
    timer = setTimeout(close, seconds * 1000)
  }
  function close() {
    clearTimeout(timer)
    notice.value = null
    show()
  }

  watch(data, (d) => {
    if (!d) return
    const gas = (d.alarms || []).filter(isGasAlert)
    const fresh = gas.filter((a) => !a.ongoing && a.source === 'STAT' && a.unreported && !seen.has(a.id))
    fresh.forEach((a) => seen.add(a.id))
    const { loud } = baseline(d, fresh)
    const t = Date.now()
    const now = Number.isFinite(parseTime(d.serverTime)) ? parseTime(d.serverTime) : t
    const reporting = new Set(gas.filter((a) => a.ongoing).map(keyOf))
    const list = loud.filter((a) => now - parseTime(a.start) <= STAT_MAX_AGE_MS && !reporting.has(keyOf(a)) && !(t - (last.get(keyOf(a)) ?? -Infinity) < DEBOUNCE_MS))
    if (!list.length) return
    list.forEach((a) => last.set(keyOf(a), t))
    waiting.push(...list)
    show()
    onNew(list)
  }, { immediate: true })

  watch(busy, (on) => {
    if (!on) return show()
    if (!notice.value) return
    clearTimeout(timer)
    waiting.unshift(...notice.value.list)
    notice.value = null
  })
  onBeforeUnmount(() => clearTimeout(timer))

  return { notice, close }
}
