// 登录相关的接口（A1a，后端 server/.../auth/）。页面只从这里发登录、退出、"在用"、查登录状态的请求。
// CSRF：后端把令牌放在 Cookie XSRF-TOKEN 里（前端能读），每个 POST 都放进请求头 X-XSRF-TOKEN；
//       Cookie 还没有（第一次开页）或刚换过时，先 GET /api/auth/me 种一个。回 403 CSRF 时重取一次再发
// 没登录 / 会话没了：后端回 401 + 原因码（SESSION_EXPIRED 超时、KICKED_OUT 别处登录挤掉、ACCOUNT_CHANGED 账号变了、UNAUTHORIZED）

const BASE = './api/auth/'

function cookie(name) {
  const m = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]*)'))
  return m ? decodeURIComponent(m[1]) : ''
}

async function json(res) {
  try {
    return await res.json()
  } catch {
    return {}
  }
}

// 连不上后端：网络断了、服务在重启（502、503），或本机开发时没起后端（vite 代理回 500）
export class Offline extends Error {}

async function call(path, init = {}) {
  let res
  try {
    res = await fetch(BASE + path, { cache: 'no-store', credentials: 'same-origin', ...init })
  } catch (e) {
    throw new Offline(e.message)
  }
  if (res.status >= 500) throw new Offline(`接口返回 ${res.status}`)
  return res
}

/**
 * 开页时问：登录没有、我是谁。返回 { authenticated, user?, idleTimeoutSeconds, touchSeconds }；连不上抛 Offline。
 * 被挤下线、账号变了以后的第一个请求后端回 401 + 原因码：返回 { authenticated: false, reason }，不当成连不上（第十轮 6-1）
 */
export async function me() {
  const res = await call('me')
  if (res.status === 401) return { authenticated: false, reason: (await json(res)).code || 'UNAUTHORIZED' }
  if (!res.ok) throw new Offline(`接口返回 ${res.status}`)
  return json(res)
}

async function post(path, params, retried = false) {
  if (!cookie('XSRF-TOKEN')) await me()
  const res = await call(path, {
    method: 'POST',
    headers: { 'X-XSRF-TOKEN': cookie('XSRF-TOKEN'), 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams(params || {}),
  })
  if (res.status === 403 && !retried) {
    const body = await json(res.clone())
    if (body.code === 'CSRF') {
      await me()
      return post(path, params, true)
    }
  }
  return res
}

/** 登录。成功 { ok: true, me }；失败 { ok: false, code, message, left?, retryAfter? }；连不上抛 Offline */
export async function login(username, password, remember) {
  const p = { username, password }
  if (remember) p['remember-me'] = 'on'
  const res = await post('login', p)
  const body = await json(res)
  return res.ok ? { ok: true, me: body } : { ok: false, ...body }
}

/** 个人账号改密码（到期、被管理员重置后）。成功 { ok: true }；失败 { ok: false, code, message, problems? } */
export async function changePassword(username, oldPassword, newPassword) {
  const res = await post('password', { username, oldPassword, newPassword })
  const body = await json(res)
  return res.ok ? { ok: true } : { ok: false, ...body }
}

/** 退出。返回服务器收到没有（false = 网断了等：服务器上的会话和记住我都还在，要提示用户） */
export async function logout() {
  try {
    return (await post('logout')).ok
  } catch {
    return false
  }
}

/** 报"在用"（前端动了鼠标键盘时报一次）。会话没了返回 401 的原因码，报上了返回 ''；没报上（断网、5xx、403）抛 Offline */
export async function touch() {
  const res = await post('touch')
  if (res.status === 401) return (await json(res)).code || 'UNAUTHORIZED'
  if (!res.ok) throw new Offline(`接口返回 ${res.status}`)
  return ''
}

/** 轮询登录状态（演示数据阶段代替 /api/screen；后端不把它算"在用"）。会话没了返回原因码，否则 '' */
export async function state() {
  const res = await call('state')
  return res.status === 401 ? (await json(res)).code || 'UNAUTHORIZED' : ''
}

// 被退回登录页时登录框上的橙色提示（第八轮第 7 题）
export const REASON_TEXT = {
  SESSION_EXPIRED: '登录已超时，请重新登录',
  KICKED_OUT: '账号已在其他位置登录，请重新登录',
  ACCOUNT_CHANGED: '账号已停用或权限有变动，请重新登录',
  UNAUTHORIZED: '请重新登录',
  LOGOUT_FAILED: '退出没送到服务器，公用电脑请关掉浏览器', // 服务器上的会话、记住我都还在
}

// 后端跳回登录页时带的 ?reason=（被挤下线、账号变了时按了 F5，第十轮 3-1）→ 原因码
export const URL_REASON = { kicked: 'KICKED_OUT', changed: 'ACCOUNT_CHANGED', expired: 'SESSION_EXPIRED' }
