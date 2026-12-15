import { AuthLost } from './index'

/**
 * 下钻查询与智能模块（D 单矿页 / B 测点历史 / C 报警中心 / F 异常发现 / F0 突变试算 / E 每日简报）统一接口层。
 * 与 api/index.js 同样位于登录后异步边界内（assets/app/），未登录前绝不进入公开入口包。
 */

let mockDrillMod = null
async function loadMock() {
  mockDrillMod = mockDrillMod || (await import('../mock/drill'))
  return mockDrillMod
}

async function getJson(url) {
  let res
  try {
    res = await fetch(url, { cache: 'no-store', credentials: 'same-origin' })
  } catch (e) {
    throw new Error('与平台服务连接中断，请稍后重试', { cause: e })
  }
  if (res.status === 401) {
    let code = ''
    try { code = (await res.json()).code } catch {}
    throw new AuthLost(code)
  }
  if (!res.ok) {
    let msg = `请求失败（${res.status}）`
    try {
      const body = await res.json()
      if (body && body.message) msg = body.message
    } catch {}
    throw new Error(msg)
  }
  return res.json()
}

function buildQuery(params) {
  const sp = new URLSearchParams()
  for (const [k, v] of Object.entries(params || {})) {
    if (v !== undefined && v !== null && v !== '') sp.set(k, String(v))
  }
  const s = sp.toString()
  return s ? '?' + s : ''
}

export async function fetchMinePoints(mineCode, mock, screenData) {
  if (mock) return (await loadMock()).getMockMinePoints(mineCode, screenData)
  return getJson(`./api/mines/${encodeURIComponent(mineCode)}/points`)
}

export async function fetchSensorHistory(params, mock, screenData) {
  if (mock) return (await loadMock()).getMockSensorHistory(params, screenData)
  return getJson(`./api/history${buildQuery({ sensor: params.sensor, from: params.from, to: params.to })}`)
}

export async function fetchAlarms(params, mock, screenData) {
  if (mock) return (await loadMock()).getMockAlarms(params, screenData)
  return getJson(`./api/alarms${buildQuery(params)}`)
}

export async function fetchFanDualStop(params, mock, screenData) {
  if (mock) return (await loadMock()).getMockFanDualStop(params, screenData)
  return getJson(`./api/fans/dual-stop${buildQuery(params)}`)
}

export async function fetchMineAnomalies(mineCode, mock, screenData) {
  if (mock) return (await loadMock()).getMockMineAnomalies(mineCode, screenData)
  return getJson(`./api/mines/${encodeURIComponent(mineCode)}/anomalies`)
}

export async function fetchAllAnomalies(params, mock, screenData) {
  if (mock) return (await loadMock()).getMockAllAnomalies(params, screenData)
  return getJson(`./api/anomalies${buildQuery(params)}`)
}

export async function fetchMineMutations(mineCode, mock, screenData) {
  if (mock) return (await loadMock()).getMockMineMutations(mineCode, screenData)
  return getJson(`./api/mines/${encodeURIComponent(mineCode)}/mutations`)
}

export async function fetchBriefs(mock, screenData) {
  if (mock) return (await loadMock()).getMockBriefs(screenData)
  return getJson('./api/briefs')
}

export async function fetchBriefByDate(date, mock, screenData) {
  if (mock) return (await loadMock()).getMockBriefByDate(date, screenData)
  return getJson(`./api/briefs/${encodeURIComponent(date)}`)
}
