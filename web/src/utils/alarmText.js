// 报警的简短说法和进行中的取法：实时报警（AlarmFeed）、报警浮框（AlarmPopover）、地图悬停提示（MapTip）、巡视卡共用一套，几处写法一致
import { isGasAlert, ALARM_TYPES } from '../config/dict'
import { parseTime, duration, hhmmss } from './format'

// 地方窄，放不下"局部通风机超限 + 位置"：开关量超限直接写报警时的状态（局扇停、风筒无风、风门开，
// 和计划里"报警构成"的统计口径一样），其余写"测点类型 + 报警类型"（CO超限、甲烷断线）；测点名用行业通用简称
const SHORT = { 局部通风机: '局扇', 主通风机: '主扇', 一氧化碳: 'CO', 管道一氧化碳: '管道CO', 设备开停: '设备', 电源状态: '分站' }
export function what(a) {
  return whatMain(a) + (a.companions || []).map((t) => '·' + (ALARM_TYPES[t]?.name || t)).join('') // 一起报的："CO超限·断电"
}
function whatMain(a) {
  if (a.source === 'PAIR_LOCAL_FAN') return '局扇同停'
  if (a.source === 'PAIR_MAIN_FAN') return '主扇同停'
  if (a.type === '001' && typeof a.value === 'string') return a.sensorName === '烟雾' ? '有烟雾' : (SHORT[a.sensorName] || a.sensorName) + a.value
  if (a.sensorName === '分站') return a.typeName // "基站不通""基站断电"本身就是说分站
  return (SHORT[a.sensorName] || a.sensorName) + a.typeName
}
// 类型标：同一事件一起报的写在一起，"超限·断电"（第十二轮 #26）
export const typeText = (a) => [a.typeName, ...(a.companions || []).map((t) => ALARM_TYPES[t]?.name || t)].join('·')
export const unitText = (u) => (u === '%CH4' ? '%' : u)
export const valueText = (a) => (a.value == null ? '' : typeof a.value === 'number' ? `${a.value}${unitText(a.unit)}` : a.value)

// ---- 3.11：平台判的、反复报的、读数不可信的怎么写（第十四轮第 6 题的标法，字照用户 12-11 改过的） ----
// 来源小标：看 unreported（等够 90 秒矿上还没有记录），不看 source——等的时候什么都不加（用户定）
export function srcTag(a) {
  if (a.source === 'PAIR_LOCAL_FAN' || a.source === 'PAIR_MAIN_FAN') {
    return { text: '主备同停', title: '该掘进面/风井的主备通风机全部停止运行超过 15 秒，由平台按成对规则实时判出' }
  }
  if (!a.unreported) return null
  return a.source === 'STAT'
    ? { text: '统计', title: '由 5 分钟统计的最大、最小值判出，暂未收到矿上的报警记录' }
    : { text: '实时值', title: '由实时读数判出，暂未收到矿上的报警记录' }
}
// "报警值 24ppm"；低于下限报的（风速、氧气等）写"报警下限 0.25m/s"。没有读数、报警值是空的或 0：不写
export const limitText = (a) => (typeof a.value === 'number' && a.alarmValue > 0 ? `${a.low ? '报警下限' : '报警值'} ${a.alarmValue}${unitText(a.unit)}` : '')
// 平台判的写"检出"（几点读到的，不是矿上说的开始）
export const startText = (a) => `${hhmmss(a.start)} ${a.unreported ? '检出' : '开始'}`
// 短时间反复报：进行中"反复第 3 次"，已结束"反复 12 次"
export const repeatText = (a) => (a.repeatCount > 1 ? (a.ongoing ? `反复第 ${a.repeatCount} 次` : `反复 ${a.repeatCount} 次`) : '')
// 断线 / 故障了，value 是断线前峰值，不是此刻读数
export const isLost = (a) => !!a.readingLost && typeof a.value === 'number'
// 矿上还报着、读数已经回到报警值以下（15 分钟以上）
export const backText = (a) => (a.recoveredSince ? `此刻读数已${a.low ? '高于报警下限' : '低于报警值'}` : '')
// 时长：统计判的只知道一个时刻，写"<1分"，不写"0秒"
export const endedDur = (a) => (a.durationEstimated ? '<1分' : duration(a.seconds))
// 平台判的、不是读数恢复才结束的：不能让人看成恢复了
const NOT_RECOVERED = {
  MINE_OFFLINE: ['矿离线', '矿离线了，离线前读数没有恢复'],
  SENSOR_REMOVED: ['测点失效', '测点失效了，之前读数没有恢复'],
  SENSOR_FAULT: ['断线', '测点断线 / 故障了，之前读数没有恢复'],
  COLLECT_GAP: ['读数中断', '半小时没有新读数，之前读数没有恢复'],
  ENTERED_CALIBRATION: ['转标校', '测点进入标校，之后不再按报警算'],
  RULE_CHANGED: ['报警值取消', '测点的报警值被取消了'],
}
export function notRecovered(a) {
  const x = !a.ongoing && NOT_RECOVERED[a.closeReason]
  return x ? { text: x[0], title: x[1] } : null
}
// 完整说法（鼠标悬停时看），一行一件事
export function full(a) {
  const head = (a.source === 'PAIR_LOCAL_FAN' || a.source === 'PAIR_MAIN_FAN')
    ? `${a.typeName} · ${a.address}`
    : `${a.sensorName}${a.typeName}${typeof a.value === 'string' ? `（${a.value}）` : ''} · ${a.address}`
  const out = [head]
  if (limitText(a)) out.push(`${isLost(a) ? '断线前峰值' : a.ongoing ? '读数' : a.low ? '最低' : '最高'} ${valueText(a)} · ${limitText(a)}`)
  if (a.repeatCount > 1) {
    out.push(a.ongoing ? `短时间内反复报，这是第 ${a.repeatCount} 次，第一次 ${hhmmss(a.firstStart)} 开始`
      : `${hhmmss(a.firstStart).slice(0, 5)}～${hhmmss(a.end).slice(0, 5)} 反复 ${a.repeatCount} 次，累计报警 ${endedDur(a)}`)
  }
  if (a.recoveredSince) out.push(`${hhmmss(a.recoveredSince).slice(0, 5)} 起读数已${a.low ? '高于报警下限' : '低于报警值'}，矿上还没报结束`)
  if (srcTag(a)) out.push(srcTag(a).title)
  if (notRecovered(a)) out.push(notRecovered(a).title)
  return out.join('\n')
}

// 进行中的报警怎么排：井下甲烷、CO 的超限、断电、馈电异常最前（只有它们触发报警时刻），然后是其余报警、预警、故障；同级按开始时间新的在前
const RANK = { alarm: 0, warn: 1, fault: 2 }
const rank = (a) => (isGasAlert(a) ? -1 : RANK[a.level] ?? 3)
export const byUrgency = (a, b) => rank(a) - rank(b) || parseTime(b.start) - parseTime(a.start)

// 进行中的报警、故障（第九轮评审）：标校不算；离线的矿不算（和各矿 alarmNow、KPI 一个口径）；给了矿编码就只要这个矿；按上面的排法排好。
// 右上实时报警、报警浮框、地图悬停提示、巡视卡都用它，条数才对得上
export function liveOf(alarms, mines, mineCode = null) {
  const off = new Set((mines || []).filter((m) => m.status === 'offline').map((m) => m.code))
  return (alarms || []).filter((a) => a.ongoing && a.level !== 'info' && !off.has(a.mineCode) && (!mineCode || a.mineCode === mineCode)).sort(byUrgency)
}
// 报警还是故障（预警算报警一边，排在报警后面）
export const isFaultLevel = (a) => a.level === 'fault'
// 进行中的报警里，由实时读数判出、矿上没有记录的（故障不会有）
export const platformLive = (alarms, mines, mineCode = null) => liveOf(alarms, mines, mineCode).filter((a) => a.unreported && !isFaultLevel(a))
