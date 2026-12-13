// 鼠标指到哪一块，哪一块整块放大（2026-12-12 用户提的：给年纪大、眼花的领导看）。顶栏右边有"放大 开 / 关"，默认开，
// 每台电脑自己记住（localStorage 的 aqjk-zoom）。
// - 停 350ms 才放大（划过不触发），离开 180ms 后缩回；放大后鼠标能移进去、能照常点；按 Esc 缩回，移开再来才重新放大
// - 放大哪几块、放多大、往哪边长，都在 styles/zoom.css；这里只给元素挂 data-zoomed（不用 class：Vue 更新 :class 时会把它冲掉）
// - 鼠标 2 分钟没动就缩回：大屏没人动鼠标时，别一直盖着地图
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'

const BLOCKS = '.wing > *, .kpi .k, .sband, .top .side, .am .banner, .am .notice'
const IN_MS = 350
const OUT_MS = 180
const IDLE_MS = 120000

const KEY = 'aqjk-zoom'
/** 顶栏那个开关：默认关（不自动放大），需要放大时由用户手动开启；读不了 localStorage 时也默认关 */
export function useZoomSwitch() {
  let saved = null
  try { saved = localStorage.getItem(KEY) } catch { /* 隐私模式：不记 */ }
  const on = ref(saved === 'on')
  const toggle = () => {
    on.value = !on.value
    try { localStorage.setItem(KEY, on.value ? 'on' : 'off') } catch { /* 同上 */ }
  }
  return { on, toggle }
}

/** root：整页元素的 ref；on：要不要放大（ref，随时能开关）；blocked()：返回 true 时先不放大（入场中） */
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
    if (!on.value) return
    const el = e.target.closest ? e.target.closest(BLOCKS) : null
    if (el === want) return
    want = el
    clearTimeout(timer)
    if (el && el === cur) return
    if (!el) { timer = setTimeout(close, OUT_MS); return }
    timer = setTimeout(() => set(blocked() ? null : el), IN_MS)
  }
  function onLeave() { release(); want = null; clearTimeout(timer); timer = setTimeout(close, OUT_MS) }
  function onMove(e) {
    if (!on.value) return
    clearTimeout(idle); idle = setTimeout(close, IDLE_MS)
    hintMove(e)
  }

  // ---- 灰色的系统小提示（元素的 title）：浏览器自己画的，放不大，换成自己画的大字 ----
  // 鼠标进了带 title 的元素就把 title 摘下来存着（系统提示就不出了），移开再装回去；停着的时候页面刷新又写回 title 的，跟着换
  const HINT_MS = 900 // 比放大晚：大多数时候放大了就看全了，停久了才出来，免得盖住下一行
  let hint = null // 提示框
  let host = null // 摘了 title 的那个元素
  let text = ''
  let hintTimer
  const hideHint = () => { clearTimeout(hintTimer); if (hint) hint.style.display = 'none' }
  function release() {
    hideHint()
    if (host && !host.hasAttribute('title')) host.setAttribute('title', text)
    host = null
  }
  function take() {
    if (host && host.hasAttribute('title')) { text = host.getAttribute('title'); host.removeAttribute('title') }
  }
  function hintMove(e) {
    const el = e.target.closest ? e.target.closest('[title]') : null
    if (host && !host.contains(e.target)) release()
    if (el && el !== host) { release(); host = el }
    if (!host) return
    take()
    hideHint()
    if (!text) return
    const { clientX, clientY } = e
    hintTimer = setTimeout(() => {
      take()
      if (!hint) { hint = document.createElement('div'); hint.className = 'zoom-hint'; root.value.appendChild(hint) }
      hint.textContent = text
      hint.style.display = 'block'
      // 整页外面套了缩放：屏幕坐标换回 1920×1080 的
      const r = root.value.getBoundingClientRect()
      const k = r.width / root.value.offsetWidth
      const x = (clientX - r.left) / k
      const y = (clientY - r.top) / k
      const top = y + 26 + hint.offsetHeight > root.value.offsetHeight - 8 ? y - 14 - hint.offsetHeight : y + 26
      hint.style.left = Math.max(8, Math.min(root.value.offsetWidth - 8 - hint.offsetWidth, x + 10)) + 'px'
      hint.style.top = top + 'px'
    }, HINT_MS)
  }
  const onKey = (e) => e.key === 'Escape' && close()
  onMounted(() => {
    root.value.addEventListener('pointerover', onOver, { passive: true })
    root.value.addEventListener('pointerleave', onLeave, { passive: true })
    root.value.addEventListener('pointermove', onMove, { passive: true })
    root.value.addEventListener('pointerdown', hideHint, { passive: true })
    window.addEventListener('keydown', onKey)
  })
  // 开关一拨：关 = 马上缩回、小提示还给浏览器；开 = 下一次挪鼠标就生效
  watch(on, () => { release(); close(); want = null })
  onBeforeUnmount(() => { release(); close(); clearTimeout(idle); window.removeEventListener('keydown', onKey) })
  return { close }
}
