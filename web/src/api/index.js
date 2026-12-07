// 页面只从这里拿数据。现在用演示数据；后端写好后，启动时加 VITE_USE_MOCK=false 就切到真接口。
import { getMockScreen } from '../mock/screen'

export const USE_MOCK = import.meta.env.VITE_USE_MOCK !== 'false'

export async function fetchScreen() {
  if (USE_MOCK) return getMockScreen()
  const res = await fetch('./api/screen', { cache: 'no-store' })
  if (!res.ok) throw new Error(`接口返回 ${res.status}`)
  return res.json()
}
