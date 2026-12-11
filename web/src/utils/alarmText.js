// 报警的简短说法和进行中的取法：实时报警（AlarmFeed）、报警浮框（AlarmPopover）、地图悬停提示（MapTip）、巡视卡共用一套，几处写法一致
import { isGasAlert, ALARM_TYPES } from '../config/dict'
import { parseTime } from './format'

// 地方窄，放不下"局部通风机超限 + 位置"：开关量超限直接写报警时的状态（局扇停、风筒无风、风门开，
// 和计划里"报警构成"的统计口径一样），其余写"测点类型 + 报警类型"（CO超限、甲烷断线）；测点名用行业通用简称
const SHORT = { 局部通风机: '局扇', 主通风机: '主扇', 一氧化碳: 'CO', 管道一氧化碳: '管道CO', 设备开停: '设备', 电源状态: '分站' }
export function what(a) {
  return whatMain(a) + (a.companions || []).map((t) => '·' + (ALARM_TYPES[t]?.name || t)).join('') // 一起报的："CO超限·断电"
}
function whatMain(a) {
  if (a.type === '001' && typeof a.value === 'string') return a.sensorName === '烟雾' ? '有烟雾' : (SHORT[a.sensorName] || a.sensorName) + a.value
  if (a.sensorName === '分站') return a.typeName // "基站不通""基站断电"本身就是说分站
  return (SHORT[a.sensorName] || a.sensorName) + a.typeName
}
// 类型标：同一事件一起报的写在一起，"超限·断电"（第十二轮 #26）
export const typeText = (a) => [a.typeName, ...(a.companions || []).map((t) => ALARM_TYPES[t]?.name || t)].join('·')
// 完整说法（鼠标悬停时看）
export const full = (a) => `${a.sensorName}${a.typeName}${typeof a.value === 'string' ? `（${a.value}）` : ''} · ${a.address}`
export const unitText = (u) => (u === '%CH4' ? '%' : u)
export const valueText = (a) => (a.value == null ? '' : typeof a.value === 'number' ? `${a.value}${unitText(a.unit)}` : a.value)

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
