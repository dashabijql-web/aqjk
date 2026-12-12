// 鼠标指到哪一块，哪一块整块放大（2026-12-12 用户提的：给年纪大、眼花的领导看）。现在是试看，网址加 ?zoom=1 才开。
// - 停 350ms 才放大（划过不触发），离开 180ms 后缩回；放大后鼠标能移进去、能照常点；按 Esc 缩回，移开再来才重新放大
// - 放大哪几块、放多大、往哪边长，都在 styles/zoom.css；这里只给元素挂 data-zoomed（不用 class：Vue 更新 :class 时会把它冲掉）
// - 鼠标 2 分钟没动就缩回：大屏没人动鼠标时，别一直盖着地图
import { onMounted, onBeforeUnmount } from 'vue'

const BLOCKS = '.wing > *, .kpi .k, .sband'
const IN_MS = 350
const OUT_MS = 180
const IDLE_MS = 120000

/** root：整页元素的 ref；blocked()：返回 true 时不放大（入场中、钉住了报警浮框） */
export function useZoom(root, { on, blocked }) {
  let cur = null // 正放大着的
  let want = null // 鼠标此刻在哪一块上
  let timer
  let idle
  const set = (el) => {
    if (cur === el) return
    if (cur) cur.removeAttribute('data-zoomed')
    cur = el
    if (cur) cur.setAttribute('data-zoomed', '')
  }
  const close = () => { clearTimeout(timer); set(null) }
  function onOver(e) {
    const el = e.target.closest ? e.target.closest(BLOCKS) : null
    if (el === want) return
    want = el
    clearTimeout(timer)
    if (el && el === cur) return
    if (!el) { timer = setTimeout(close, OUT_MS); return }
    timer = setTimeout(() => set(blocked() ? null : el), IN_MS)
  }
  function onLeave() { want = null; clearTimeout(timer); timer = setTimeout(close, OUT_MS) }
  function onMove() { clearTimeout(idle); idle = setTimeout(close, IDLE_MS) }
  const onKey = (e) => e.key === 'Escape' && close()
  if (on) {
    onMounted(() => {
      root.value.addEventListener('pointerover', onOver, { passive: true })
      root.value.addEventListener('pointerleave', onLeave, { passive: true })
      root.value.addEventListener('pointermove', onMove, { passive: true })
      window.addEventListener('keydown', onKey)
    })
    onBeforeUnmount(() => { close(); clearTimeout(idle); window.removeEventListener('keydown', onKey) })
  }
  return { close }
}
