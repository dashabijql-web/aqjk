// 页面只从这里拿首页数据（这个文件和演示数据只在登录后才加载：打包在 assets/app/ 里，后端要登录才给）。
// 用真接口还是演示数据，打开页面时定（A6，12-11 从打包时的 VITE_USE_MOCK 改成运行时开关）：
//   ?mock=1 演示数据（演示、截图、?fire= 用）；?mock=0 真接口；都没写时，有后端就用真接口，本机只开了 vite（没有后端）用演示数据
import { Offline } from './auth'

const Q = new URLSearchParams(globalThis.location?.search)

/** 这次用不用演示数据。hasBackend：开页时问到了后端（App.vue 的 authOn） */
export function useMock(hasBackend) {
  const q = Q.get('mock')
  if (q === '1') return true
  if (q === '0') return false
  return !hasBackend
}

/** 会话没了（401）：code 是原因码，页面据此回登录页 */
export class AuthLost extends Error {
  constructor(code) {
    super('需要重新登录')
    this.code = code || 'UNAUTHORIZED'
  }
}

// 截图用：?linkdown=20 演示数据开页 20 秒后假装和后端断了（看"和平台服务的连接中断"那条提示）
const LINKDOWN_AT = Q.has('linkdown') ? Date.now() + Number(Q.get('linkdown') || 0) * 1000 : Infinity

let mockMod = null
export async function fetchScreen(mock) {
  if (mock) {
    if (Date.now() >= LINKDOWN_AT) throw new Offline('演示：连接中断')
    mockMod = mockMod || (await import('../mock/screen'))
    return mockMod.getMockScreen()
  }
  return getData('screen')
}

export async function fetchPoints(mock, mine, data, signal, sensors = []) {
  if (mock) {
    if (Date.now() >= LINKDOWN_AT) throw new Offline('演示：连接中断')
    return (await import('../mock/points')).mockPoints(mine, data)
  }
  const params = new URLSearchParams({ mineCode:mine.code })
  for (const code of sensors) params.append('eventSensor',code)
  const result = await getData(`mine/points?${params}`, signal)
  if (result.mineCode !== mine.code) throw new Error('矿井不一致')
  return result
}

async function getData(path, signal) {
  // 断网、服务在重启（5xx）都当"连接中断"（页面提示，10 秒后接着试，不退出登录）
  let res
  try {
    res = await fetch(`./api/${path}`, { signal, cache: 'no-store', credentials: 'same-origin' })
  } catch (e) {
    throw new Offline(e.message)
  }
  if (res.status >= 500) throw new Offline(`接口返回 ${res.status}`)
  if (res.status === 401) {
    let code = ''
    try {
      code = (await res.json()).code
    } catch {
      // 没有 JSON 就按"请先登录"
    }
    throw new AuthLost(code)
  }
  if (!res.ok) throw new Error(`接口返回 ${res.status}`)
  return res.json()
}

/** 演示数据 ?fire= 的几个时刻（秒）：到点多取一次数。真接口时是空的 */
export async function mockFireAt(mock) {
  if (!mock) return []
  mockMod = mockMod || (await import('../mock/screen'))
  return mockMod.MOCK_FIRE_AT
}

export async function fetchHistory(mock, mine, point, from, to, alarm, signal, review, snapshotTime) {
  if (mock) {
    if (Date.now() >= LINKDOWN_AT) throw new Offline('演示：连接中断')
    return (await import('../mock/history')).mockHistory(mine, point, from, to, alarm, review, snapshotTime)
  }
  const params = new URLSearchParams({ mineCode: mine.code, sensorCode: point.code, from, to })
  const result = await getData(`mine/history?${params}`, signal)
  if (result.mineCode !== mine.code || result.point?.code !== point.code || result.from !== from || result.to !== to) throw new Error('历史查询结果不一致')
  return result
}

export async function fetchAlarms(mock, data, from, to, raw, signal) {
  if (mock) {
    if (Date.now() >= LINKDOWN_AT) throw new Offline('演示：连接中断')
    return (await import('../mock/screen')).mockCenter(data, from, to, raw)
  }
  const result = await getData(`alarms?${new URLSearchParams({ from, to, raw })}`, signal)
  const codes = new Set(data.mines.map(m => m.code))
  if (result.from !== from || result.to !== to || result.rows.some(r => !codes.has(r.mineCode))) throw new Error('范围不一致')
  return result
}

export async function fetchReviews(mock, mine, data, signal) {
  if (mock) {
    if (Date.now() >= LINKDOWN_AT) throw new Offline('演示：连接中断')
    const { mockPoints } = await import('../mock/points')
    const { tick, stamp, HOUR } = await import('../utils/history')
    const time = tick(data.updateTime)
    const points = mockPoints(mine,data).points || []
    const rows = points.filter(p=>p.analog && !p.level).slice(0,4).flatMap((p,i)=>i===2 && !(p.alarmMax>0) ? [] : [{
      mineCode:mine.code, sensorCode:p.code, address:p.address, stableValue:i===3 ? p.value || 0.1 : null, magnitude:[6,45,5,1440][i], rule:['BREAKS','POINT_GAP','OVERS','STABLE'][i],
      start:stamp(time-(i*25+(i===3?25.25:2))*HOUR), observed:stamp(time-(i*25+1.25)*HOUR),
      evidence:['1 小时内矿报断线 6 次，按开始时间去重','测点时间未更新 45 分钟','1 小时内矿报模拟量超限 5 次，按开始时间去重',`连续采样 1440 分钟均为 ${p.value || 0.1}${p.unit}，请核对原始读数`][i],
    }])
    const gas = points.find(p=>p.kind==='ch4' && !p.level)
    if (gas && points.some(p=>p.kind==='fanLocal')) {
      const at = time-4*HOUR
      rows.splice(1,0,{mineCode:mine.code, sensorCode:gas.code, address:gas.address, rule:'FAN_GAS',
        start:stamp(at), observed:stamp(at+5*60000), before:.11, after:.14,
        evidence:'局扇矿报前后各 5 分钟，甲烷从 0.11% 升至 0.14%（中位数），请核实现场动作'})
    }
    return rows
  }
  const rows=await getData(`reviews?mineCode=${encodeURIComponent(mine.code)}`,signal)
  if (rows.some(r=>r.mineCode!==mine.code)) throw new Error('复核矿井不一致')
  return rows
}

export async function fetchBrief(mock, data, date, signal) {
  const { validateBrief } = await import('../utils/brief')
  const view = mock ? (await import('../mock/brief')).mockBrief(data, date)
    : await getData('briefs' + (date ? '?' + new URLSearchParams({ date }) : ''), signal)
  return validateBrief(view, data.mines, date)
}

export async function fetchTrial(mock, mine, data, signal) {
  const view = mock ? (await import('../mock/gasTrial')).mockTrial(mine,data)
    : await getData(`mine/gas-trial?${new URLSearchParams({mineCode:mine.code})}`,signal)
  return view
}

export async function fetchFanDualStop(mock, options = {}, signal) {
  if (mock) return { activeStopped: 0, standbyCovering: 0, longStopped: 0, faultCheck: 0, localCount: 0, mainCount: 0, groupCount: 0, groups: [], history: [], switchRecords: [] }
  const params = new URLSearchParams()
  if (options.mine) params.set('mine', options.mine)
  if (options.region) params.set('region', options.region)
  params.set('kind', options.kind || 'all')
  params.set('days', String(options.days || 7))
  return getData(`fans/dual-stop?${params}`, signal)
}
