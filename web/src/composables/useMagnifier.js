// 圆形光学放大镜（右键开关，全站可用）：
// - 任意位置单击鼠标右键：开启 / 关闭圆形光学放大镜（不占顶栏按钮，指哪放哪）
// - 智能放行原生右键菜单：按住 Shift + 右键、在输入框/文本框内右键、或页面选中了文字时右键，保留浏览器原菜单
// - 放大镜开启时：按 Esc 优先关闭放大镜；Alt + 滚轮 或 + / - 键可在 1.5×～3.0× 间调倍率；3 分钟无鼠标操作自动收起
import { ref } from 'vue'

export const STAGE_W = 1920
export const STAGE_H = 1080
export const LENS_DIAMETER = 268
export const LENS_RADIUS = LENS_DIAMETER / 2
export const EDGE_PAD = 10
export const ZOOM_STEPS = [1.5, 1.75, 2.0, 2.5, 3.0]
export const DEFAULT_ZOOM = 2.0
export const IDLE_HIDE_MS = 180000

const clamp = (v, min, max) => Math.max(min, Math.min(max, v))

/**
 * 计算圆形镜片在 1920×1080 舞台中的圆心位置 (lx, ly) 与镜内缩放镜像的平移量 (tx, ty)。
 * 靠近屏边时镜片平滑收在屏内（保持完整圆形不裁切），镜像同步贴边（镜内不露黑边），
 * 中间 90% 区域严格 1:1 居中锁定鼠标光标。
 */
export function computeLensGeometry(
  mx,
  my,
  zoom = DEFAULT_ZOOM,
  { stageW = STAGE_W, stageH = STAGE_H, diameter = LENS_DIAMETER, edgePad = EDGE_PAD } = {},
) {
  const r = diameter / 2
  const px = clamp(mx, 0, stageW)
  const py = clamp(my, 0, stageH)
  const lx = clamp(px, r + edgePad, stageW - r - edgePad)
  const ly = clamp(py, r + edgePad, stageH - r - edgePad)
  const minTx = Math.min(0, diameter - stageW * zoom)
  const minTy = Math.min(0, diameter - stageH * zoom)
  const tx = clamp(r - px * zoom, minTx, 0)
  const ty = clamp(r - py * zoom, minTy, 0)
  return {
    lx,
    ly,
    tx,
    ty,
    fx: tx + px * zoom,
    fy: ty + py * zoom,
  }
}

/** 步进调整倍率（delta > 0 放大，delta < 0 缩小） */
export function stepZoom(current, delta) {
  let idx = ZOOM_STEPS.findIndex((z) => Math.abs(z - current) < 0.01)
  if (idx === -1) {
    idx = ZOOM_STEPS.reduce((best, z, i) => (Math.abs(z - current) < Math.abs(ZOOM_STEPS[best] - current) ? i : best), 0)
  }
  const nextIdx = clamp(idx + (delta > 0 ? 1 : delta < 0 ? -1 : 0), 0, ZOOM_STEPS.length - 1)
  return ZOOM_STEPS[nextIdx]
}

/** 格式化倍率展示（2.0× / 1.75×） */
export function formatZoom(zoom) {
  const rounded = Math.round(zoom * 100) / 100
  if (Number.isInteger(rounded) || Math.round(rounded * 10) === rounded * 10) {
    return `${rounded.toFixed(1)}×`
  }
  return `${rounded.toFixed(2)}×`
}

/** 判断事件目标是否处于可编辑表单控件内 */
export function isEditableTarget(target) {
  if (!target || typeof target.closest !== 'function') return false
  return !!target.closest('input, textarea, select, [contenteditable="true"], [contenteditable=""]')
}

/**
 * 判断此次右键是否应放行给浏览器原生菜单：
 * - 按住 Shift + 右键：始终放行（便于复制 / 检查元素）
 * - 放大镜已打开时：普通右键始终用于关闭放大镜
 * - 放大镜关闭时：在输入框内或当前有选中文本时放行原生菜单，其余全部拦截并开启放大镜
 */
export function shouldPassThroughContextMenu(event, isActive, selectionText = '') {
  if (!event) return true
  if (event.shiftKey) return true
  if (isActive) return false
  if (isEditableTarget(event.target)) return true
  if (selectionText && selectionText.trim().length > 0) return true
  return false
}

/** 创建放大镜控制状态（挂在 LayoutA，同步传给 MagnifierLens 与 Esc 优先级链） */
export function useMagnifier() {
  const active = ref(false)
  const zoom = ref(DEFAULT_ZOOM)
  const close = () => { active.value = false }
  const toggle = () => { active.value = !active.value }
  const adjustZoom = (delta) => { zoom.value = stepZoom(zoom.value, delta) }
  return { active, zoom, close, toggle, adjustZoom }
}
