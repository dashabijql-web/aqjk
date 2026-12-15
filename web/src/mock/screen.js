// 首页演示数据。2026-12-07 晚按真实情况重写（口径见 docs/改版计划.md"第二阶段 → 数据口径"）：
//   - 报警按各矿近 30 天真实的"报警类型 × 传感器类型"条数、真实测点地址、真实持续时长来抽（mock/realData.js），
//     所以大多是局扇停、风筒无风、风门开、烟雾/甲烷/CO 传感器断线，甲烷、CO 超限很少；
//   - 甲烷、CO 最高值只取井下环境测点，按各矿真实水平：甲烷 0～0.3%，CO 平时是 0；
//   - 判断超限用每个测点自己的报警值（甲烷 0.5～1.5%，CO 10/24/120ppm），不用一个写死的数。
// 数据结构和后端 /api/screen 一样（逐字段说明见 docs/首页接口字段.md；A6 12-11 补齐 serverTime、startedAt、health、db、gas、companions、
// gasBeforeOffline，删了页面不用的 ch4Max、coMax、alarm30d、sensorMix）。
// 截图用 ?health=xj:down,sg:stale:180 造库的状态（见下面 HEALTH），没取到的数和后端一样是 null。
// 平台判的、反复报的等少见情况用 ?cases=rt,stat,repeat… 造（见下面 CASES，12-12 3.10）。
import { notRecovered } from '../utils/alarmText'
import { MINES, REGIONS, OFFLINE_SECONDS } from '../config/mines'
import { levelOf as levelOfType, typeNameOf } from '../config/dict'
import { SOURCES, SENSORS, SENSOR_KINDS } from './realData'

function seeded(seed) {
  return () => {
    seed |= 0; seed = (seed + 0x6d2b79f5) | 0
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}
const rand = seeded(20261207)
const pick = (arr) => arr[Math.floor(rand() * arr.length)]
const between = (a, b) => a + rand() * (b - a)
const round = (v, d) => Math.round(v * 10 ** d) / 10 ** d
function poisson(lambda) {
  if (lambda <= 0) return 0
  const L = Math.exp(-lambda)
  let k = 0, p = 1
  do { k++; p *= rand() } while (p > L)
  return k - 1
}
// 持续时长：以真实中位数为中心的对数正态分布（少数会拖很久，比如局扇一停就是个把小时）
function duration(median) {
  const z = Math.sqrt(-2 * Math.log(rand() || 1e-9)) * Math.cos(2 * Math.PI * rand())
  return Math.min(6 * 3600, Math.max(2, Math.round(Math.max(median, 3) * Math.exp(z))))
}

// ---------- 传感器类型（接入标准 B.2）：名字、单位，开关量报警时的状态文字 ----------
const SENSOR = {
  '0001': { name: '甲烷', unit: '%CH4', gas: 'ch4' },
  '0011': { name: '甲烷', unit: '%CH4', gas: 'ch4' },
  '0043': { name: '甲烷', unit: '%CH4', gas: 'ch4' },
  '0044': { name: '甲烷', unit: '%CH4', gas: 'ch4' }, // 托管库玉华把激光甲烷填成了 0044（标准里是 0043）
  '0002': { name: '风速', unit: 'm/s' },
  '0003': { name: '温度', unit: '℃' },
  '0004': { name: '一氧化碳', unit: 'ppm', gas: 'co' },
  '0005': { name: '风压', unit: 'kPa' },
  '0006': { name: '负压', unit: 'kPa' },
  '0012': { name: '氧气', unit: '%' },
  '0013': { name: '二氧化碳', unit: '%' },
  '0014': { name: '粉尘', unit: 'mg/m³' },
  '0019': { name: '风量', unit: 'm³/min' },
  '0022': { name: '管道甲烷', unit: '%CH4' },
  '0023': { name: '管道温度', unit: '℃' },
  '0025': { name: '管道压力', unit: 'kPa' },
  '0036': { name: '混合瓦斯流量', unit: 'm³/min' },
  '0038': { name: '管道一氧化碳', unit: 'ppm' },
  '0039': { name: '氢气', unit: '%' },
  '0040': { name: '管道流量', unit: 'm³/min' },
  '0049': { name: '液位', unit: 'm' },
  '3002': { name: '瓦斯抽放量', unit: 'm³' },
  '1001': { name: '局部通风机', text: '停' },
  '1002': { name: '风门', text: '开' },
  '1003': { name: '风筒', text: '无风' },
  '1004': { name: '设备开停', text: '停' },
  '1006': { name: '风向', text: '逆风' },
  '1008': { name: '烟雾', text: '有烟雾' },
  '1009': { name: '断电器', text: '断电' },
  '1010': { name: '主通风机', text: '停' },
  '1011': { name: '馈电器', text: '无电' },
  '4001': { name: '分站' },
  '4002': { name: '电源状态', text: '直流供电' },
}

// ---------- 甲烷、CO 平时水平（各矿井下环境测点里的最高值，2026-12-07 实时值和近 24 小时去掉标校后的水平） ----------
// [平时最低, 平时最高, 最高值常出现在哪个测点, 该测点报警值]
const CH4 = {
  '652201028630': [0, 0.02, '+220储煤井甲烷', 1.5],
  '652923021494': [0.12, 0.3, '52110工作面-回风隅角T0甲烷', 1.0],
  '652923021507': [0.18, 0.35, '110505运输巷掘面-T2甲烷', 1.0],
  '654226009814': [0, 0.12, '井下其他-东翼总回风处甲烷', 0.75],
  '654226019550': [0.03, 0.07, '110701采面-辅助运输巷临时避难硐室2#室内甲烷', 0.5],
  '610301006605': [0.13, 0.28, '二盘区东翼区域放水巷下段掘进工作面回风流甲烷2-T2', 1.0],
  '620823009201': [0, 0.01, '3203运输道梭车高低浓瓦斯', 1.5],
  '620823009202': [0, 0, '一采区回风甲烷', 1.0],
  '620823009203': [0, 0, '-500m东翼7煤回风上山激光甲烷', 0.75],
  '110201801000': [0, 0.03, '9304回风巷掘进面甲烷T1', 0.8],
  '141026014453': [0.11, 0.22, '回风大巷激光甲烷', 0.75],
}
// CO 平时基本是 0；这几个矿偶尔有 1～6ppm 的小读数
const CO_BLIP = {
  '652923021494': ['72106采面-运输道皮带2000米CO', 24, 3],
  '654226009814': ['辅运大巷-主运输二部皮带机头一氧化碳', 24, 4],
  '141026014453': ['2407回风巷皮带机尾滚筒下风侧一氧化碳', 24, 6],
}
// 近 30 天真实的 CO 超限（甲烷超限 0 条）：[矿, 测点, 报警值, 峰值范围, 持续秒数范围, 30 天条数]
// 新安"一采区轨道上山回风"几乎每晚 21～24 点超限（像放炮后的炮烟），百贯沟"2513材料道"白天晚上都有。
const CO_EVENTS = [
  ['620823009201', '一采区轨道上山回风一氧化碳', 24, [43, 289], [320, 1180], 27],
  ['620823009201', '一采区回风巷一氧化碳', 24, [25, 48], [14, 350], 23],
  ['620823009202', '2513材料道一氧化碳', 24, [24, 272], [13, 510], 18],
  ['652923021494', '21采区下8煤运输石门一部皮带机头CO', 10, [10, 12], [3, 8], 2],
  ['654226009814', '辅运大巷-主运输二部皮带机头一氧化碳', 24, [24, 28], [10, 20], 2],
]
// 演示用：真实情况下 CO 超限约每天 2～3 次，演示时每隔几分钟来一次，好看到"报警时刻"的效果
const DEMO_CO_EVERY = [300, 480] // 秒

// 一天里各小时的报警多少（按 12-06、12-07 两天的真实分布：白班多、夜里少）
const HOUR_W = [0.6, 0.6, 0.4, 0.6, 0.4, 0.6, 0.7, 0.6, 1.5, 1.5, 2.0, 1.0, 2.0, 1.2, 1.1, 0.7, 1.2, 0.4, 1.2, 0.6, 0.6, 0.8, 0.6, 0.6]
const HOUR_MEAN = HOUR_W.reduce((s, v) => s + v, 0) / 24
// 报警还是故障：按类型，分站电源 4002 的"超限"算故障（用户 12-11 定，和后端一样）。参数是报警事件，或报警来源 [类型, 测点类型, …]
const levelOf = (e) => (Array.isArray(e) ? levelOfType(e[0], e[1]) : levelOfType(e.type, e.sensorType))
const isAlarm = (e) => levelOf(e) === 'alarm'
const isFault = (e) => levelOf(e) === 'fault'

const fmt = (t) => {
  const d = new Date(t)
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

// ---------- 报警事件 ----------
const mineByCode = Object.fromEntries(MINES.map((m) => [m.code, m]))
let seq = 1
// 报警时的读数：模拟量取该测点报警值上面一点，开关量用状态文字
function valueFor(type, st, alarmValue) {
  const s = SENSOR[st] || { name: '测点' }
  if (type === '004' || type === '005' || type === '006' || type === '003' || type === '007') return null
  if (s.text) return s.text
  if (alarmValue) return round(alarmValue * between(1.02, 1.3), s.unit === 'ppm' ? 0 : 2)
  return null
}
function makeEvent(code, src, start) {
  const [type, st, , median, places] = src
  const [address, alarmValue] = pick(places)
  // CO 超限：按真实的峰值、时长来（读数先升后降），巡视卡的 CO 曲线和报警列表对得上
  if (type === '001' && st === '0004') {
    let co = CO_EVENTS.find((e) => e[0] === code && e[1] === address)
    // 新安"一采区轨道上山回风"的大峰值几乎都在晚上 21～24 点；别的时段算到同矿"一采区回风巷"（峰值 25～48ppm）上
    if (co === CO_EVENTS[0] && new Date(start).getHours() < 21) co = CO_EVENTS[1]
    if (co) return makeCoEvent(co, start)
  }
  const s = SENSOR[st] || { name: '测点' }
  return {
    id: `m${seq++}`,
    mineCode: code,
    type,
    sensorType: st,
    sensorName: s.name,
    address,
    value: valueFor(type, st, alarmValue),
    unit: s.unit || '',
    alarmValue: alarmValue || null,
    start,
    dur: duration(median),
  }
}
function makeCoEvent(e, start, dur) {
  const [code, address, alarmValue, peak, durRange] = e
  return {
    id: `m${seq++}`, mineCode: code, type: '001', sensorType: '0004', sensorName: '一氧化碳',
    address, unit: 'ppm', alarmValue, start,
    dur: dur ?? Math.round(between(...durRange)),
    peak: Math.round(between(...peak)),
    gas: true,
  }
}
// CO 超限的读数随时间先升后降
function coValue(e, now) {
  const f = Math.min(1, Math.max(0, (now - e.start) / 1000 / e.dur))
  const shape = f < 0.35 ? f / 0.35 : 1 - ((f - 0.35) / 0.65) * 0.7
  return Math.max(e.alarmValue, Math.round(e.alarmValue + (e.peak - e.alarmValue) * shape))
}

const state = { events: [], nextCo: 0, last: 0, ch4: {}, ch4Trend: {}, coBase: {} }

// 在 [t0, t1) 这段时间里按真实频率生成报警
function simulate(t0, t1) {
  const STEP = 300000
  for (let b = t0; b < t1; b += STEP) {
    const span = Math.min(STEP, t1 - b)
    const hw = HOUR_W[new Date(b).getHours()] / HOUR_MEAN
    for (const [code, list] of Object.entries(SOURCES)) {
      for (const src of list) {
        const lambda = (src[2] / (30 * 86400000)) * span * hw
        for (let k = poisson(lambda); k > 0; k--) state.events.push(makeEvent(code, src, b + rand() * span))
      }
    }
  }
}

// ---------- 初始状态：从 48 小时前开始模拟到现在 ----------
const now0 = Date.now()
simulate(now0 - 48 * 3600000, now0)
// 录屏、截图用：?fire=8 = 开页面后第 8 秒新安"一采区轨道上山回风"CO 超限（真实测点、真实报警值 24ppm，读数照真实的样子先升后降，持续 5 分钟）；
// 可以写多个、指定矿：?fire=8,20:百贯沟（只有真实 CO 超限过的矿能指定：新安、百贯沟、天山俄矿、赛尔六矿）。
// 页面在这几个时刻会多取一次数（App.vue），不用等 10 秒一次的刷新。带 fire 时开页面那条新安 CO 超限不放，开场是平静的
export const MOCK_FIRE_AT = []
const FIRES = []
for (const item of (new URLSearchParams(location.search).get('fire') || '').split(',').filter(Boolean)) {
  const [sec, name] = item.split(':')
  const m = name ? MINES.find((x) => x.name === name || x.code === name) : MINES.find((x) => x.name === '新安')
  const e = m && CO_EVENTS.find((x) => x[0] === m.code)
  if (!e || !(Number(sec) >= 0)) continue
  FIRES.push({ at: now0 + Number(sec) * 1000, e })
  MOCK_FIRE_AT.push(Number(sec))
}
// 页面打开时固定有这几条进行中的（都是真实发生过的测点）：
{
  // 1. 新安 CO 超限（报警），3 分钟前开始
  if (!FIRES.length) state.events.push(makeCoEvent(CO_EVENTS[0], now0 - 200000, 900))
  // 2. 郭家河一个掘进面的两台局扇"断电"（2026-12-07 18:44 真实情况就是这样，局扇一停常常一两个小时）
  const fan = SOURCES['610301006605'].find((s) => s[0] === '002' && s[1] === '1001')
  for (const p of fan[4].slice(0, 2)) {
    const e = makeEvent('610301006605', fan, now0 - 14 * 60000)
    Object.assign(e, { address: p[0], dur: 55 * 60 })
    state.events.push(e)
  }
  // 3. 玉华一个馈电器断线（故障）
  const feed = SOURCES['141026014453'].find((s) => s[0] === '004' && s[1] === '1011')
  const f = makeEvent('141026014453', feed, now0 - 100000)
  Object.assign(f, { address: '1411安装工作面煤机1140V馈电', dur: 420 })
  state.events.push(f)
}
// cases=calm（说明在下面 CASES 那里）：开页时还没结束的都算 5 秒前刚结束。放在 states 前面，这样 ?cases=calm&states=玉华:fault 就是只有一条故障
if ((new URLSearchParams(location.search).get('cases') || '').split(',').includes('calm')) {
  for (const e of state.events) if (e.start < now0 - 6000 && e.start + e.dur * 1000 > now0 - 5000) e.dur = Math.round((now0 - 5000 - e.start) / 1000)
}
// 截图用：?states=张双楼:fault,赛尔六矿:alarm,森泰:offline 让这几个矿一打开就处于指定状态
// （报警、故障是从该矿真实的报警来源里挑一条，持续 1 小时；离线是最后上传时间往前推 15 分钟）
const FORCE_OFFLINE = new Set()
for (const pair of (new URLSearchParams(location.search).get('states') || '').split(',').filter(Boolean)) {
  const [name, st] = pair.split(':')
  const m = MINES.find((x) => x.name === name || x.code === name)
  if (!m) continue
  if (st === 'offline') { FORCE_OFFLINE.add(m.code); continue }
  const want = st === 'fault' ? isFault : isAlarm
  const src = SOURCES[m.code].filter((s) => want(s)).sort((a, b) => b[2] - a[2])[0]
  if (!src) continue
  state.events.push(Object.assign(makeEvent(m.code, src, now0 - 120000), { dur: 3600 }))
}
// 截图、联调用：?cases=rt,handover 让少见的情况一打开就有（3.10 的接口字段；平时 8 天也碰不到一次，所以默认不放）
//   rt        平台按实时值判出、矿上没传的 CO 超限，进行中（小标"实时值"）
//   handover  开页 5 秒后平台判出 CO 超限（弹、响），25 秒后矿上的记录到了：换成矿上那条，带 mergedFromId，不该重弹、重响、丢静音
//   stat      5 分钟统计判出的 CO 超限（早过去了、矿上没传），开页 15 秒后才出来；时长是估的
//   repeat    一个馈电测点 49 秒报一次、连着 12 次，刚停（合成一行"反复 12 次"）
//   again     局扇停，刚恢复 1 分钟又停了：进行中，第 2 次
//   lost      CO 超限报着断了线：读数是断线前峰值
//   back      矿上还报着 CO 超限、读数 20 分钟前就回到报警值以下
//   low       风速低于下限（张双楼 12-12 真报过）：进行中，报警值给的是下限
//   feed      CO 测点的馈电异常挂了 2 小时，开页 10 秒后真超限、矿上没报超限：换成平台那条（超限·馈电异常，该弹该响），2 分钟后恢复、退回馈电异常（不该再弹）
//   calib     平台判的 CO 超限，读数没恢复、进了标校才结束（"最近恢复"里要写明）
//   removed   报着 CO 超限、测点被删了（mines[].gasRemoved）
//   calm      开页时没有一条进行中（看"当前没有进行中的报警和故障"的样子；要配 fire=600000，不然开页就有新安 CO 超限）
const CASES = new Set((new URLSearchParams(location.search).get('cases') || '').split(',').filter(Boolean))
const REMOVED = [] // 报着气体报警被删的测点：{ e, at }
{
  const has = (k) => CASES.has(k)
  const co = (i, ago, dur, more) => Object.assign(makeCoEvent(CO_EVENTS[i], now0 - ago * 1000, dur), more)
  if (has('report')) {
    const report = { reason: '演示原因：现场设备检修', handle: '演示处置：已通知值班人员核实', enteredAt: fmt(now0 - 12000) }
    state.events.push(co(1, 240, 3600, { report }), co(1, 1800, 360, { report }))
  }
  if (has('rt')) state.events.push(co(1, 240, 3600, { id: 'RT|62082300920101MN0004A1|HIGH|demo', source: 'REALTIME' }))
  if (has('handover')) state.events.push(co(2, -5, 900, { id: 'RT|62082300920201MN0004A1|HIGH|demo', source: 'REALTIME', mineAt: now0 + 25000, mineId: '62082300920201MN0004A1|001|demo' }))
  if (has('stat')) state.events.push(co(4, 480, 0, { id: 'STAT|65422600981401MN0004A1|HIGH|demo', source: 'STAT', closeReason: 'STAT_POINT', visibleFrom: now0 + 15000 }))
  if (has('lost')) state.events.push(co(3, 1200, 7200, { lost: true, companions: ['004'] }))
  if (has('back')) state.events.push(co(1, 3600, 7200, { backSince: now0 - 1200000 }))
  if (has('low')) state.events.push({ id: `m${seq++}`, mineCode: '620823009203', type: '001', sensorType: '0002', sensorName: '风速', address: '21采区回风风速', value: 0.1, unit: 'm/s', alarmValue: 0.25, low: true, start: now0 - 150000, dur: 3600 })
  if (has('feed')) {
    const at = now0 + 10000, dur = 120
    state.events.push(co(1, 7200, 14400, { id: '62082300920101MN0004A3|003|demo', type: '003', gas: undefined, peak: undefined, coveredFrom: at, coveredTo: at + dur * 1000 }))
    state.events.push(co(1, -10, dur, { id: 'RT|62082300920101MN0004A3|HIGH|demo', source: 'REALTIME', withFeed: true }))
  }
  if (has('calib')) state.events.push(co(1, 400, 250, { id: 'RT|62082300920101MN0004A2|HIGH|demo', source: 'REALTIME', closeReason: 'ENTERED_CALIBRATION' }))
  if (has('removed')) REMOVED.push({ e: co(2, 900, 7200), at: now0 - 120000 })
  const feed = ['001', '1004', 0, 12, [['A4301采面-回风巷馈电', null]]] // 赛尔六矿，12-11 真有一天报了 515 次
  if (has('repeat')) for (let i = 0; i < 12; i++) state.events.push(Object.assign(makeEvent('654226009814', feed, now0 - 90000 - i * 49000), { dur: 12 }))
  if (has('again')) {
    const fan = SOURCES['620823009203'].find((x) => isAlarm(x) && x[1] === '1001') || SOURCES['620823009203'].find(isAlarm)
    const a = makeEvent('620823009203', fan, now0 - 600000)
    state.events.push(Object.assign(a, { dur: 300 }), Object.assign(makeEvent('620823009203', fan, now0 - 240000), { address: a.address, dur: 3600 }))
  }
}
// 新安"一采区轨道上山回风"几乎每晚 21～24 点 CO 超限（真实情况，像放炮后的炮烟）：补上前两晚的
for (let d = 1; d <= 2; d++) {
  const t = new Date(now0 - d * 86400000).setHours(21, 0, 0, 0) + rand() * 3 * 3600000
  if (t > now0 - 48 * 3600000 && t < now0 - 3600000) state.events.push(makeCoEvent(CO_EVENTS[0], t))
}
state.nextCo = now0 + between(...DEMO_CO_EVERY) * 1000
state.last = now0
for (const m of MINES) {
  const [lo, hi] = CH4[m.code]
  state.ch4[m.code] = round(between(lo, hi), 2)
  // 近 24 小时每小时的甲烷最高值（巡视卡上的小曲线用）
  state.ch4Trend[m.code] = Array.from({ length: 24 }, () => round(between(lo, hi), 2))
  // 近 24 小时每小时 CO 的平时读数：大多是 0，CO_BLIP 里的几个矿偶尔有 1～6ppm（超限的峰值在 coTrendOf 里另加）
  const blip = CO_BLIP[m.code]
  state.coBase[m.code] = Array.from({ length: 24 }, () => (blip && rand() < 0.3 ? 1 + Math.floor(rand() * blip[2]) : 0))
}

// ---------- 每次刷新时往前推进 ----------
function tick() {
  const now = Date.now()
  simulate(state.last, now)
  state.last = now
  for (const f of FIRES) {
    if (f.done || now < f.at) continue
    f.done = true
    state.events.push(makeCoEvent(f.e, f.at, 300))
  }
  if (now >= state.nextCo) {
    const total = CO_EVENTS.reduce((s, e) => s + e[5], 0)
    let r = rand() * total
    const e = CO_EVENTS.find((x) => (r -= x[5]) <= 0) || CO_EVENTS[0]
    // 演示时把持续时间压到 3～6 分钟
    state.events.push(makeCoEvent(e, now, Math.round(between(180, 360))))
    state.nextCo = now + between(...DEMO_CO_EVERY) * 1000
  }
  // 只留 48 小时
  state.events = state.events.filter((e) => e.start > now - 48 * 3600000)
  // 甲烷读数慢慢游走
  for (const m of MINES) {
    const [lo, hi] = CH4[m.code]
    const v = state.ch4[m.code] + between(-0.02, 0.02)
    state.ch4[m.code] = round(Math.min(hi, Math.max(lo, v)), 2)
  }
}

const endOf = (e) => e.start + e.dur * 1000
const ongoingAt = (e, now) => now < endOf(e)
// 来源：矿上报的（默认）、平台按实时值 / 统计判的；handover 那条到点换成矿上的
const sourceOf = (e, now) => (e.mineAt && now >= e.mineAt ? 'MINE' : e.source || 'MINE')

// 短时间反复报的合成一次（和后端 AlarmTally.Merge 一样）：同一测点同一档，上一条结束到下一条开始不到 3 分钟，按自然日切；
// 没结束的只按开始时间接。标校不合、不给
const MERGE_GAP = 180000
function runsOf(events, now) {
  const last = new Map()
  const out = []
  for (const e of [...events].sort((x, y) => x.start - y.start)) {
    const lv = levelOf(e)
    if (lv === 'info') continue
    const k = `${e.mineCode}|${e.address}|${lv}`
    const day = new Date(e.start).toDateString()
    let r = last.get(k)
    if (!r || r.day !== day || e.start >= r.reach + MERGE_GAP) {
      r = { day, level: lv, mineCode: e.mineCode, start: e.start, reach: e.start, list: [] }
      last.set(k, r)
      out.push(r)
    }
    r.list.push(e)
    r.reach = Math.max(r.reach, ongoingAt(e, now) ? e.start : endOf(e))
  }
  return out
}
// 一次里已结束的合成一行：主类型取编码小的（超限 < 断电 < 馈电异常）、最后那条；同类型又在报着的并进进行中那条
function endedRow(r, now) {
  const live = r.list.find((e) => ongoingAt(e, now))
  const done = r.list.filter((e) => !ongoingAt(e, now) && !(live && live.type === e.type))
  if (!done.length) return null
  const type = done.map((e) => e.type).sort()[0]
  const same = done.filter((e) => e.type === type)
  const end = Math.max(...done.map(endOf))
  return {
    end,
    row: {
      ...toAlarm(same[same.length - 1], now),
      companions: [...new Set(done.flatMap((e) => [e.type, ...(e.companions || [])]))].filter((t) => t !== type).sort(),
      end: fmt(end), seconds: same.reduce((s, e) => s + e.dur, 0), repeatCount: done.length, firstStart: fmt(done[0].start),
    },
  }
}

function toAlarm(e, now) {
  const ongoing = ongoingAt(e, now)
  const gas = SENSOR[e.sensorType]?.gas || null // 井下环境甲烷 ch4、CO co（和后端一样按测点类型；管道里的不算）
  const source = sourceOf(e, now)
  let value = e.gas ? (ongoing && !e.lost ? (e.backSince ? 3 : coValue(e, now)) : e.peak) : e.value
  // 进行中的气体馈电异常给此刻读数（后端第十二轮 #7）；已结束的不给
  if (gas && e.type === '003') value = ongoing ? (gas === 'ch4' ? state.ch4[e.mineCode] : 0) : null
  return {
    report: e.report || null,
    id: e.mineAt && source === 'MINE' ? e.mineId : e.id,
    mineCode: e.mineCode,
    mineName: mineByCode[e.mineCode].name,
    type: e.type,
    typeName: typeNameOf(e.type, e.sensorType),
    level: levelOf(e),
    gas,
    companions: e.companions || (ongoing && e.withFeed ? ['003'] : []), // 同一事件里一起报的别的类型（如超限时一起报的断电 002）
    sensorType: e.sensorType,
    sensorName: e.sensorName,
    address: e.address,
    value,
    unit: e.unit,
    alarmValue: e.alarmValue, // 这个测点自己的报警值
    start: fmt(e.start),
    end: ongoing ? null : fmt(endOf(e)),
    seconds: ongoing ? null : e.dur,
    ongoing,
    // 3.10 加的（逐字段见 docs/首页接口字段.md）
    source,
    unreported: source !== 'MINE' && now - e.start >= 90000, // 等够 90 秒矿上还没有报警记录
    closeReason: !ongoing && source !== 'MINE' ? e.closeReason || 'VALUE_RECOVERED' : null,
    repeatCount: 1, // 合成一行的由 endedRow、snapshot 里改
    firstStart: fmt(e.start),
    durationEstimated: source === 'STAT',
    readingLost: ongoing && !!e.lost,
    recoveredSince: ongoing && e.backSince ? fmt(e.backSince) : null,
    low: !!e.low, // 低于下限报的：alarmValue 是下限（3.11a）
    mergedFromId: e.mineAt && source === 'MINE' ? e.id : null,
  }
}

// ---------- 库的状态（截图、看 A5 用）：?health=xj:down,sg:stale:180,tg:alarms ----------
//   down      实时、报警从启动起一次都没取到（那几个矿是 unknown，数是 null）
//   loading   刚开机还在载入（同上，但没失败过；顶层 startedAt 改成 20 秒前）
//   stale:N   实时、报警都停在 N 秒前（数照旧，库的时间停在那一刻；页面按 N 判滞后还是中断）
//   alarms    只有报警没载入（矿是 unknown，报警相关的数是 null，在线照算）
//   alarms:N  只有报警停在 N 秒前
//   stats:N   统计停在 N 秒前；stats 不带秒数 = 统计没载入（巡视卡曲线全是 null）
const DBS = { xj: '新疆库', sg: '陕甘库', tg: '托管库' }
const HEALTH = {}
for (const item of (new URLSearchParams(location.search).get('health') || '').split(',').filter(Boolean)) {
  const [db, kind, sec] = item.split(':')
  if (!DBS[db]) continue
  HEALTH[db] = { ...(HEALTH[db] || {}), [kind]: sec == null ? true : Number(sec) }
}
const anyLoading = Object.values(HEALTH).some((h) => h.loading)
const startedAt = anyLoading ? now0 - 20000 : now0 - 3 * 3600000 // 后端启动的时刻（演示：开页前 3 小时）
// 一类数据的状态：never = 没载入过；lag = 停在几秒前（0 = 刚刚）；fails = 连续失败几次
function part(now, { never = false, lag = 0, fails = 0 } = {}) {
  if (never) return { loaded: false, okAt: null, failAt: fails ? fmt(now - 3000) : null, errorKind: fails ? 'CONNECT' : null, failsInRow: fails }
  return { loaded: true, okAt: fmt(now - lag * 1000 - 1500), failAt: lag >= 20 ? fmt(now - 3000) : null, errorKind: lag >= 20 ? 'CONNECT' : null, failsInRow: lag >= 20 ? Math.floor(lag / 10) : 0 }
}
function dbState(db, now) {
  const h = HEALTH[db] || {}
  const rtNever = !!(h.down || h.loading)
  const alNever = rtNever || h.alarms === true
  const rtLag = typeof h.stale === 'number' ? h.stale : 0
  const alLag = typeof h.alarms === 'number' ? h.alarms : rtLag
  const fails = h.down ? 9 : 0
  const statsNever = rtNever || h.stats === true
  return {
    rtNever, alNever, statsNever, rtLag,
    health: {
      key: db,
      name: DBS[db],
      dataTime: rtNever ? null : fmt(now - rtLag * 1000 - 1500),
      realtime: part(now, { never: rtNever, lag: rtLag, fails }),
      alarms: part(now, { never: alNever, lag: alLag, fails }),
      reconcile: part(now, { never: alNever, lag: alLag, fails }),
      stats: part(now, { never: statsNever, lag: typeof h.stats === 'number' ? h.stats : Math.max(rtLag, 60), fails }),
    },
  }
}
// 几个数相加：只加取到了的，一个都没取到是 null（和后端一样）
const sumN = (arr) => arr.reduce((s, v) => (v == null ? s : (s ?? 0) + v), null)
const NULLS24 = Array(24).fill(null)

// 近 24 小时 CO 超限几次，和曲线上该画的报警值（取峰值最高那次超限的测点；没超限就取此刻读数所在测点的）
function coOver24h(code, now, coNow, seen) {
  const evs = seen.filter((e) => isCoOver(e) && e.mineCode === code && e.start > now - 86400000)
  const top = evs.sort((a, b) => (b.peak || b.value || 0) - (a.peak || a.value || 0))[0]
  return { coAlarm24h: runsOf(evs, now).length, coTrendAlarm: top ? top.alarmValue : coNow.alarm }
}

// 峰值下钻必须指向 mockPoints() 实际生成的测点编码，不能按小时拼一个不存在的编码。
function mockGasPoint(mine, kind) {
  const type = kind === 'ch4' ? '0001' : '0004'
  const kindIndex = KINDS.findIndex(k => k.key === kind)
  const before = KINDS.slice(0, kindIndex).reduce((sum, _k, index) => sum + (SENSOR_KINDS[mine.code]?.[index] || 0), 0)
  const total = SENSOR_KINDS[mine.code]?.[kindIndex] || 0
  if (!total) return null
  const address = kind === 'ch4' ? CH4[mine.code]?.[2] : CO_BLIP[mine.code]?.[0]
  return { sensorCode: `${mine.code}01MN${type}${String(before + 1).padStart(4, '0')}`, address: address || '' }
}

// 近 24 小时每小时的 CO 最高值（巡视卡曲线用），第 23 个是当前这个小时：
// 平时的小读数，加上这一小时里 CO 超限的最高读数（超限读数先升后降，取这一小时内的最大值）
// 传感器在线板块的 7 类（2026-12-09 领导要：瓦斯、CO、氧气、温度、局扇、主扇，用户加了设备开停）。各类包含哪些类型代码见 realData.js 的 SENSOR_KINDS
const KINDS = [
  { key: 'ch4', name: '甲烷' },
  { key: 'co', name: '一氧化碳' },
  { key: 'o2', name: '氧气' },
  { key: 'temp', name: '温度' },
  { key: 'fanLocal', name: '局部通风机' },
  { key: 'fanMain', name: '主通风机' },
  { key: 'onoff', name: '设备开停' },
]
const isCoOver = (e) => e.type === '001' && e.sensorType === '0004'
function coTrendOf(code, now) {
  const hourStart = new Date(now).setMinutes(0, 0, 0)
  const evs = state.events.filter((e) => e.gas && e.mineCode === code && e.start <= now && e.start + e.dur * 1000 > hourStart - 23 * 3600000)
  return state.coBase[code].map((v, i) => {
    const t0 = hourStart - (23 - i) * 3600000
    for (const e of evs) {
      const a = Math.max(t0, e.start)
      const b = Math.min(t0 + 3600000, e.start + e.dur * 1000, now)
      if (a >= b) continue
      const tp = e.start + 0.35 * e.dur * 1000 // 读数最高的时刻
      v = Math.max(v, tp >= a && tp <= b ? e.peak : Math.max(coValue(e, a), coValue(e, b)))
    }
    return v
  })
}

function snapshot() {
  const now = Date.now()
  const dayStart = new Date(new Date(now).toDateString()).getTime()
  const sinceToday = (e) => e.start >= dayStart && e.start <= now // 报警、合并后的一次都能用
  const sameTimeYesterday = (e) => e.start >= dayStart - 86400000 && e.start <= now - 86400000
  const seen = state.events.filter((e) => e.start <= now && (e.visibleFrom || 0) <= now)
  const live = seen.filter((e) => ongoingAt(e, now) && !(now >= e.coveredFrom && now < e.coveredTo))
  const allRuns = runsOf(seen, now)
  const dbs = Object.fromEntries(Object.keys(DBS).map((db) => [db, dbState(db, now)]))

  const mines = MINES.map((m) => {
    const d = dbs[m.db]
    if (d.rtNever) return unknownMine(m) // 库从启动起就连不上：这个矿什么都不知道
    const lastTime = now - d.rtLag * 1000 - (FORCE_OFFLINE.has(m.code) ? 900 : between(2, 18)) * 1000
    const offline = (now - d.rtLag * 1000 - lastTime) / 1000 > OFFLINE_SECONDS
    const mineLive = live.filter((e) => e.mineCode === m.code)
    const alarmNow = mineLive.filter((e) => isAlarm(e)).length
    const faultNow = mineLive.filter((e) => isFault(e)).length
    const today = allRuns.filter((r) => r.mineCode === m.code && sinceToday(r))
    const [, , ch4Addr, ch4Alarm] = CH4[m.code]
    const ch4 = state.ch4[m.code]
    // CO：有进行中的 CO 超限就取它，否则平时是 0，个别矿偶尔有一点
    const coLive = mineLive.find((e) => e.gas)
    let co = { value: 0, alarm: null, address: null }
    if (coLive) co = { value: coValue(coLive, now), alarm: coLive.alarmValue, address: coLive.address, sensorCode: coLive.sensorCode || mockGasPoint(m, 'co')?.sensorCode }
    else if (CO_BLIP[m.code] && rand() < 0.3) {
      const [addr, am, mx] = CO_BLIP[m.code]
      co = { value: 1 + Math.floor(rand() * mx), alarm: am, address: addr, sensorCode: mockGasPoint(m, 'co')?.sensorCode }
    }
    const [sensors, sensorsOnline] = SENSORS[m.code]
    const al = !d.alNever // 报警载入了
    const c24 = coOver24h(m.code, now, co, seen)
    return {
      code: m.code,
      name: m.name,
      fullName: m.fullName,
      region: m.region,
      db: m.db,
      // 报警没载入：不知道有没有报警，是 unknown（但实时好好的，算在线）
      status: offline ? 'offline' : !al ? 'unknown' : alarmNow ? 'alarm' : faultNow ? 'fault' : 'normal',
      lastTime: fmt(lastTime),
      sensors,
      sensorsOnline: offline ? 0 : sensorsOnline, // 离线矿的测点都算不在线（第七轮评审：玉华离线时顶上还是 99.7%，和传感器板块对不上）
      stations: STATIONS[m.code],
      alarmNow: !al ? null : offline ? 0 : alarmNow, // 进行中的报警（超限、断电、馈电异常）
      faultNow: !al ? null : offline ? 0 : faultNow, // 进行中的故障（断线、基站不通等）
      alarmToday: al ? today.filter((r) => r.level === 'alarm').length : null,
      faultToday: al ? today.filter((r) => r.level === 'fault').length : null,
      // 最高值所在测点和它自己的报警值（读数是 0 时不写位置）
      ch4At: offline ? null : { value: ch4, alarm: ch4Alarm, address: ch4 > 0 ? ch4Addr : null, sensorCode: ch4 > 0 ? mockGasPoint(m, 'ch4')?.sensorCode : null },
      coAt: offline ? null : co,
      ch4Trend: d.statsNever ? NULLS24 : state.ch4Trend[m.code],
      coTrend: d.statsNever ? NULLS24 : coTrendOf(m.code, now),
      ch4Peaks: d.statsNever ? [] : state.ch4Trend[m.code].map((value, hour) => ({ hour, time: fmt(new Date(now - (23 - hour) * 3600000).setMinutes(0, 0, 0)), value, ...mockGasPoint(m, 'ch4') })),
      coPeaks: d.statsNever ? [] : coTrendOf(m.code, now).map((value, hour) => ({ hour, time: fmt(new Date(now - (23 - hour) * 3600000).setMinutes(0, 0, 0)), value, ...mockGasPoint(m, 'co') })),
      coAlarm24h: al ? c24.coAlarm24h : null,
      coTrendAlarm: al ? c24.coTrendAlarm : co.alarm,
      // 离线矿：离线前没恢复的甲烷 / CO 报警（超限、断电、馈电异常）
      gasBeforeOffline: !al ? null : offline ? mineLive.filter((e) => SENSOR[e.sensorType]?.gas && isAlarm(e)).map((e) => toAlarm(e, now)) : [],
      // 报着甲烷 / CO 报警、测点却被删了的，30 分钟内的
      gasRemoved: !al ? null : REMOVED.filter((r) => r.e.mineCode === m.code && now - r.at < 1800000)
        .map((r) => ({ removedAt: fmt(r.at), alarm: { ...toAlarm(r.e, now), value: r.e.peak, readingLost: true } })),
    }
  })
  // 库从启动起就连不上的矿（和后端一样：状态 unknown，数是 null，曲线 24 个 null）
  function unknownMine(m) {
    return {
      code: m.code, name: m.name, fullName: m.fullName, region: m.region, db: m.db, status: 'unknown', lastTime: null,
      sensors: null, sensorsOnline: null, stations: null, alarmNow: null, faultNow: null, alarmToday: null, faultToday: null,
      ch4At: null, coAt: null, ch4Trend: NULLS24, coTrend: NULLS24, ch4Peaks: [], coPeaks: [], coAlarm24h: null, coTrendAlarm: null, gasBeforeOffline: null, gasRemoved: null,
    }
  }
  const known = new Set(mines.filter((m) => m.alarmToday != null).map((m) => m.code)) // 报警载入了的矿

  // 在线：只看实时（实时取到了、没离线）；一个矿的实时都没取到是 null（后端第十二轮 #5）
  const onlineOf = (ms) => (ms.some((m) => m.lastTime != null) ? ms.filter((m) => m.lastTime != null && m.status !== 'offline').length : null)
  const events = seen.filter((e) => known.has(e.mineCode))
  const runs = allRuns.filter((r) => known.has(r.mineCode)) // 短时间反复报的合成一次
  // 进行中：离线的矿不算（和各矿 alarmNow、KPI 一个口径；第九轮评审），一条不截；标校不给；写第几次、第一次几点
  const offlineCodes = new Set(mines.filter((m) => m.status === 'offline').map((m) => m.code))
  const liveAlarms = live.filter((e) => e.type !== '007' && !offlineCodes.has(e.mineCode) && known.has(e.mineCode)).sort((a, b) => b.start - a.start).map((e) => {
    const same = runs.find((r) => r.list.includes(e)).list.filter((x) => x.type === e.type)
    return { ...toAlarm(e, now), repeatCount: same.length, firstStart: fmt(same[0].start) }
  })
  const ended = runs.map((r) => endedRow(r, now)).filter(Boolean).sort((a, b) => b.end - a.end).slice(0, 40).map((r) => r.row)

  const regions = Object.entries(REGIONS).map(([key, r]) => {
    const ms = mines.filter((m) => m.region === key)
    const sum = (k) => sumN(ms.map((m) => m[k]))
    return {
      key, name: r.name,
      total: ms.length,
      online: onlineOf(ms),
      sensors: sum('sensors'),
      sensorsOnline: sum('sensorsOnline'),
      alarmNow: sum('alarmNow'),
      faultNow: sum('faultNow'),
      alarmToday: sum('alarmToday'),
      faultToday: sum('faultToday'),
    }
  })

  // 近 24 小时逐小时：本小时往前数 24 个整点；Prev 是再往前 24 小时（"昨天同一时段"）
  const hourStart = new Date(now).setMinutes(0, 0, 0)
  const trend24h = []
  const anyAlarms = known.size > 0 // 报警一个矿都没载入：小时照给，数全是 null（不画成贴地的 0）
  for (let h = 23; h >= 0; h--) {
    const t0 = hourStart - h * 3600000
    const inHour = (e, off) => e.start >= t0 - off && e.start < t0 + 3600000 - off && e.start <= now - off
    const cur = runs.filter((r) => inHour(r, 0))
    const prev = runs.filter((r) => inHour(r, 86400000))
    const count = (list, lv) => list.filter((r) => r.level === lv).length
    const hour = `${String(new Date(t0).getHours()).padStart(2, '0')}时`
    if (!anyAlarms) {
      trend24h.push({ hour, alarm: null, fault: null, info: null, alarmPrev: null, faultPrev: null })
      continue
    }
    trend24h.push({
      hour,
      alarm: count(cur, 'alarm'),
      fault: count(cur, 'fault'),
      info: events.filter((e) => e.type === '007' && inHour(e, 0)).length,
      alarmPrev: count(prev, 'alarm'),
      faultPrev: count(prev, 'fault'),
    })
  }

  // 传感器在线板块：按类型，全集团 → 片区 → 各矿；演示数据里离线矿算 0 个在线，其余全在线
  const sensorKinds = KINDS.map((k, i) => {
    const per = mines.map((m) => {
      if (m.lastTime == null) return { code: m.code, name: m.name, region: m.region, total: null, online: null, offline: false } // 实时没载入
      const total = SENSOR_KINDS[m.code][i]
      return { code: m.code, name: m.name, region: m.region, total, online: m.status === 'offline' ? 0 : total, offline: m.status === 'offline' }
    })
    const sum = (arr) => ({ total: sumN(arr.map((p) => p.total)), online: sumN(arr.map((p) => p.online)) })
    return {
      key: k.key, name: k.name, ...sum(per),
      regions: Object.entries(REGIONS).map(([key, r]) => ({ key, name: r.short, ...sum(per.filter((p) => p.region === key)) })),
      mines: per,
    }
  })

  const todayRuns = (lv) => runs.filter((r) => r.level === lv && sinceToday(r))
  const raw = (lv) => todayRuns(lv).flatMap((r) => r.list)
  const sumM = (k) => sumN(mines.map((m) => m[k]))
  // 三个库同一个"现在"：实时取到了的库里最晚的那个库的时间（库停住的往前）；都没取到用此刻
  const loadedTimes = Object.values(dbs).filter((d) => !d.rtNever).map((d) => now - d.rtLag * 1000)
  return {
    updateTime: fmt(loadedTimes.length ? Math.max(...loadedTimes) : now),
    serverTime: fmt(now), // 后端本机此刻的时钟（页面拿它算滞后，不用浏览器的钟）
    startedAt: fmt(startedAt),
    kpi: {
      minesTotal: mines.length,
      minesOnline: onlineOf(mines),
      sensors: sumM('sensors'),
      sensorsOnline: sumM('sensorsOnline'), // 近 30 分钟有数据的测点
      stations: sumM('stations'),
      alarmNow: sumM('alarmNow'),
      faultNow: sumM('faultNow'),
      // "今日报警"只算超限、断电、馈电异常（2026-12-07 用户定）；故障另算；标校不算
      alarmToday: known.size ? todayRuns('alarm').length : null,
      faultToday: known.size ? todayRuns('fault').length : null,
      alarmYesterday: known.size ? runs.filter((r) => sameTimeYesterday(r) && r.level === 'alarm').length : null, // 昨天同一时刻为止
      // 不合并的原始条数；其中平台判出、矿上没有报警记录的几条（矿上原始上报的 = 两个相减）
      alarmTodayRaw: known.size ? raw('alarm').length : null,
      faultTodayRaw: known.size ? raw('fault').length : null,
      alarmTodayPlatform: known.size ? raw('alarm').filter((e) => sourceOf(e, now) !== 'MINE').length : null,
    },
    regions,
    mines,
    sensorKinds,
    alarms: [...liveAlarms, ...ended], // 已结束的上面截了最近 40 条；进行中的全给（原来合在一起截 40 条，进行中多了会被截掉）
    trend24h,
    health: Object.values(dbs).map((d) => d.health),
  }
}

// 各矿分站数（STATION_INFO，2026-12-07；托管两矿沿用旧值）
const STATIONS = {
  '652201028630': 13, '652923021494': 35, '652923021507': 38, '654226009814': 31, '654226019550': 24,
  '610301006605': 30, '620823009201': 25, '620823009202': 21, '620823009203': 46,
  '110201801000': 22, '141026014453': 41,
}

let first = true
export function getMockScreen() {
  if (!first) tick()
  first = false
  return Promise.resolve(snapshot())
}

// 演示只保留最近 48 小时，中心读取同一批事件，不从首页 40 条结束记录反推合计。
export function mockCenter(data, from, to, raw) {
  const now = Date.now()
  const visible = state.events.filter(e => fmt(e.start) < to && (e.visibleFrom || 0) <= now && e.start <= now)
  const single = e => ({ list: [e] })
  const runs = raw ? visible.map(single) : [...runsOf(visible, now), ...visible.filter(e => levelOf(e) === 'info').map(single)]
  const rows = []
  for (const { list } of runs) {
    const a = toAlarm(list[0], now)
    const mine = data.mines.find(m => m.code === a.mineCode)
    if (!mine) continue
    const items = list.flatMap(e => {
      const item = toAlarm(e, now)
      return [item.type, ...item.companions].map(type => ({ ...item, type, name: typeNameOf(type, item.sensorType),
        peak: item.value, estimated: item.durationEstimated, ongoing: item.ongoing && mine.status !== 'offline',
        missingEnd: !!notRecovered(item) || item.ongoing && mine.status === 'offline' }))
    })
    const ongoing = items.some(i => i.ongoing), missingEnd = items.some(i => i.missingEnd)
    if (a.start < from && !ongoing) continue
    rows.push({ ...a, level: a.level.toUpperCase(), gasOver: !!a.gas && a.type === '001', switchPoint: /^[14]/.test(a.sensorType),
      sensorCode: `模拟-${a.mineCode}-${a.sensorType}-${a.address}`, items, ongoing, missingEnd, carried: a.start < from,
      end: ongoing || missingEnd ? null : items.map(i => i.end).sort().at(-1) })
  }
  return { from, to, rows, now: data.updateTime, gapSeconds: raw ? 0 : 180, staleMines: [] }
}
