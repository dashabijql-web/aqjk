// 页面只从这里拿数据。现在用演示数据；后端写好后，启动时加 VITE_USE_MOCK=false 就切到真接口。
// 这个文件和演示数据只在登录后才加载（打包在 assets/app/ 里，后端要登录才给）
import { getMockScreen } from '../mock/screen'

export const USE_MOCK = import.meta.env.VITE_USE_MOCK !== 'false'

/** 会话没了（401）：code 是原因码，页面据此回登录页 */
export class AuthLost extends Error {
  constructor(code) {
    super('需要重新登录')
    this.code = code || 'UNAUTHORIZED'
  }
}

export async function fetchScreen() {
  if (USE_MOCK) return getMockScreen()
  const res = await fetch('./api/screen', { cache: 'no-store', credentials: 'same-origin' })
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
