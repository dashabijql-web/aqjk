<template>
  <!-- 圆形光学放大镜浮层（z-index: 30，全穿透点击，data-magnifier-ui 防自克隆） -->
  <div
    v-if="mounted"
    class="mag-overlay"
    :class="{ open: active && revealed && insideStage, closing: !active }"
    data-magnifier-ui="1"
    aria-hidden="true"
  >
    <div ref="lensEl" class="mag-lens" :style="lensBoxStyle">
      <div class="mag-frame">
        <!-- 圆形光学视口：装入 1920×1080 矢量实时镜像 -->
        <div class="mag-clip">
          <div ref="worldEl" class="mag-world" />
          <!-- 细微光学球面玻璃反光与边缘景深暗角 -->
          <div class="mag-glass" />
        </div>

        <!-- 精密光学刻度外环（四向微标尺 + 青色双环） -->
        <svg class="mag-bezel" viewBox="0 0 280 280" fill="none">
          <!-- 外圈微光轨迹 -->
          <circle cx="140" cy="140" r="137" stroke="rgba(79, 216, 255, 0.24)" stroke-width="1" stroke-dasharray="18 6 4 6" />
          <!-- 镜片主体青色精雕环 -->
          <circle cx="140" cy="140" r="133.5" stroke="rgba(130, 232, 255, 0.78)" stroke-width="1.6" />
          <circle cx="140" cy="140" r="131" stroke="rgba(220, 250, 255, 0.28)" stroke-width="0.7" />
          <!-- 四向光学刻度微线（不遮挡阅读区域） -->
          <line x1="140" y1="2.5" x2="140" y2="11" stroke="#8beaff" stroke-width="1.5" stroke-linecap="round" />
          <line x1="140" y1="269" x2="140" y2="277.5" stroke="#8beaff" stroke-width="1.5" stroke-linecap="round" />
          <line x1="2.5" y1="140" x2="11" y2="140" stroke="#8beaff" stroke-width="1.5" stroke-linecap="round" />
          <line x1="269" y1="140" x2="277.5" y2="140" stroke="#8beaff" stroke-width="1.5" stroke-linecap="round" />
          <!-- 斜向微刻度点 -->
          <circle cx="44" cy="44" r="1.4" fill="rgba(139, 234, 255, 0.65)" />
          <circle cx="236" cy="44" r="1.4" fill="rgba(139, 234, 255, 0.65)" />
          <circle cx="44" cy="236" r="1.4" fill="rgba(139, 234, 255, 0.65)" />
          <circle cx="236" cy="236" r="1.4" fill="rgba(139, 234, 255, 0.65)" />
        </svg>

        <!-- 贴合镜片下弧的微缩倍率标牌（绝不越界裁切） -->
        <div class="mag-badge">
          <span class="mag-zoom num">{{ zoomLabel }}</span>
          <i class="mag-sep" />
          <span class="mag-hint">右键关</span>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch, nextTick, onMounted, onBeforeUnmount } from 'vue'
import {
  STAGE_W,
  STAGE_H,
  LENS_DIAMETER,
  LENS_RADIUS,
  EDGE_PAD,
  IDLE_HIDE_MS,
  computeLensGeometry,
  formatZoom,
  isEditableTarget,
  shouldPassThroughContextMenu,
} from '../../composables/useMagnifier'

const props = defineProps({
  stageEl: { type: Object, default: null },
  active: { type: Boolean, default: false },
  zoom: { type: Number, default: 2.0 },
  blocked: { type: Boolean, default: false },
})

const emit = defineEmits(['toggle', 'close', 'adjust-zoom'])

const mounted = ref(false)
const revealed = ref(false)
const insideStage = ref(true)
const lensEl = ref(null)
const worldEl = ref(null)

const zoomLabel = computed(() => formatZoom(props.zoom))
const lensBoxStyle = { width: `${LENS_DIAMETER}px`, height: `${LENS_DIAMETER}px` }

// 最新逻辑坐标（1920×1080 舞台坐标系）
let ptrX = STAGE_W / 2
let ptrY = STAGE_H / 2
let rafId = 0
let revealRaf = 0
let posDirty = false
let closeTimer = 0
let idleTimer = 0
let syncTimer = 0
let canvasTimer = 0
let observer = null
let canvasPairs = []
let scrollMap = new WeakMap()
let inputMap = new WeakMap()

function clientToStage(clientX, clientY) {
  const el = props.stageEl
  if (!el) return null
  const r = el.getBoundingClientRect()
  if (!r.width || !r.height) return null
  const w = el.offsetWidth || STAGE_W
  const h = el.offsetHeight || STAGE_H
  const sx = r.width / w
  const sy = r.height / h
  return {
    x: (clientX - r.left) / sx,
    y: (clientY - r.top) / sy,
    stageW: w,
    stageH: h,
  }
}

function applyTransform() {
  rafId = 0
  posDirty = false
  const lens = lensEl.value
  const world = worldEl.value
  const stage = props.stageEl
  if (!lens || !world) return
  const stageW = stage?.offsetWidth || STAGE_W
  const stageH = stage?.offsetHeight || STAGE_H
  const g = computeLensGeometry(ptrX, ptrY, props.zoom, {
    stageW,
    stageH,
    diameter: LENS_DIAMETER,
    edgePad: EDGE_PAD,
  })
  lens.style.transform = `translate3d(${(g.lx - LENS_RADIUS).toFixed(2)}px, ${(g.ly - LENS_RADIUS).toFixed(2)}px, 0)`
  world.style.transform = `translate3d(${g.tx.toFixed(2)}px, ${g.ty.toFixed(2)}px, 0) scale(${props.zoom})`
}

function scheduleTransform() {
  posDirty = true
  if (!rafId) rafId = requestAnimationFrame(applyTransform)
}

function resetIdle() {
  clearTimeout(idleTimer)
  if (!props.active) return
  idleTimer = setTimeout(() => emit('close'), IDLE_HIDE_MS)
}

function copyCanvases(forceAll = false) {
  if (!canvasPairs.length) return
  const lr = !forceAll && lensEl.value ? lensEl.value.getBoundingClientRect() : null
  for (const [src, dst] of canvasPairs) {
    if (!src.isConnected || !dst.isConnected) continue
    if (!src.width || !src.height) continue
    if (lr) {
      const cr = src.getBoundingClientRect()
      if (cr.right < lr.left || cr.left > lr.right || cr.bottom < lr.top || cr.top > lr.bottom) continue
    }
    if (dst.width !== src.width) dst.width = src.width
    if (dst.height !== src.height) dst.height = src.height
    const ctx = dst.getContext('2d')
    if (!ctx) continue
    try {
      ctx.clearRect(0, 0, dst.width, dst.height)
      ctx.drawImage(src, 0, 0)
    } catch {
      // 跨域或 WebGL 未开 preserveDrawingBuffer 时安全跳过
    }
  }
}

function syncMirror() {
  const stage = props.stageEl
  const world = worldEl.value
  if (!stage || !world || !mounted.value) return

  const cloneRoot = document.createElement('div')
  for (const attr of stage.attributes) {
    if (attr.name === 'id') continue
    cloneRoot.setAttribute(attr.name, attr.value)
  }
  cloneRoot.classList.add('mag-mirror-root')
  cloneRoot.style.width = `${stage.offsetWidth || STAGE_W}px`
  cloneRoot.style.height = `${stage.offsetHeight || STAGE_H}px`
  cloneRoot.style.position = 'relative'
  cloneRoot.style.left = '0'
  cloneRoot.style.top = '0'
  cloneRoot.style.margin = '0'

  const nextCanvases = []
  const nextScrollPairs = []
  const nextScrollMap = new WeakMap()
  const nextInputMap = new WeakMap()

  function walk(src, dst) {
    if (!dst || dst.nodeType !== 1) return
    if (dst.hasAttribute('id')) dst.removeAttribute('id')
    const tag = src.tagName
    if (tag === 'CANVAS') {
      nextCanvases.push([src, dst])
    } else if (tag === 'INPUT' || tag === 'TEXTAREA') {
      dst.value = src.value
      if (tag === 'INPUT' && (src.type === 'checkbox' || src.type === 'radio')) dst.checked = src.checked
      nextInputMap.set(src, dst)
    } else if (tag === 'SELECT') {
      dst.selectedIndex = src.selectedIndex
      nextInputMap.set(src, dst)
    }
    if (
      src.scrollTop ||
      src.scrollLeft ||
      src.scrollHeight > src.clientHeight + 1 ||
      src.scrollWidth > src.clientWidth + 1
    ) {
      nextScrollPairs.push([src, dst])
      nextScrollMap.set(src, dst)
    }
    const sc = src.children
    const dc = dst.children
    const len = Math.min(sc.length, dc.length)
    for (let i = 0; i < len; i++) walk(sc[i], dc[i])
  }

  const frag = document.createDocumentFragment()
  for (const child of stage.children) {
    if (child.hasAttribute('data-magnifier-ui')) continue
    const cloned = child.cloneNode(true)
    walk(child, cloned)
    frag.appendChild(cloned)
  }
  cloneRoot.appendChild(frag)
  world.replaceChildren(cloneRoot)

  // 必须挂载后回填 scrollTop / scrollLeft（离屏节点忽略滚动值）
  for (const [src, dst] of nextScrollPairs) {
    if (src.scrollTop) dst.scrollTop = src.scrollTop
    if (src.scrollLeft) dst.scrollLeft = src.scrollLeft
  }

  canvasPairs = nextCanvases
  scrollMap = nextScrollMap
  inputMap = nextInputMap
  copyCanvases(true)
}

function scheduleSync() {
  if (syncTimer || !props.active) return
  syncTimer = setTimeout(() => {
    syncTimer = 0
    if (props.active) syncMirror()
  }, 85)
}

function stopTracking() {
  if (observer) {
    observer.disconnect()
    observer = null
  }
  clearTimeout(syncTimer)
  syncTimer = 0
  clearInterval(canvasTimer)
  canvasTimer = 0
  clearTimeout(idleTimer)
  idleTimer = 0
  if (rafId) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
  if (revealRaf) {
    cancelAnimationFrame(revealRaf)
    revealRaf = 0
  }
  canvasPairs = []
  scrollMap = new WeakMap()
  inputMap = new WeakMap()
}

function startTracking() {
  stopTracking()
  const stage = props.stageEl
  if (!stage) return
  syncMirror()
  applyTransform()
  resetIdle()

  observer = new MutationObserver((records) => {
    for (const rec of records) {
      const t = rec.target
      if (t && t.nodeType === 1 && t.closest && t.closest('[data-magnifier-ui]')) continue
      if (t && t.nodeType === 3 && t.parentElement?.closest?.('[data-magnifier-ui]')) continue
      scheduleSync()
      return
    }
  })
  observer.observe(stage, {
    subtree: true,
    childList: true,
    characterData: true,
    attributes: true,
    attributeFilter: ['class', 'style', 'data-state', 'aria-expanded', 'aria-selected', 'aria-pressed', 'open', 'hidden'],
  })

  // 每 180ms 轻量同步镜片覆盖到的 2D 画布（首页地图光波 / ECharts 动态更新）
  canvasTimer = setInterval(() => {
    if (props.active && !document.hidden) copyCanvases(false)
  }, 180)
}

watch(
  () => props.active,
  async (on) => {
    clearTimeout(closeTimer)
    if (on) {
      insideStage.value = true
      revealed.value = false
      mounted.value = true
      await nextTick()
      if (props.active) {
        startTracking()
        revealRaf = requestAnimationFrame(() => {
          revealRaf = 0
          if (props.active) revealed.value = true
        })
      }
    } else {
      revealed.value = false
      stopTracking()
      closeTimer = setTimeout(() => {
        if (!props.active) {
          if (worldEl.value) worldEl.value.replaceChildren()
          mounted.value = false
        }
      }, 160)
    }
  },
)

watch(
  () => props.zoom,
  () => {
    if (props.active) scheduleTransform()
  },
)

function onContextMenu(e) {
  if (props.blocked) return
  const stage = props.stageEl
  if (!stage || !stage.contains(e.target)) return
  const sel = window.getSelection ? window.getSelection().toString() : ''
  if (shouldPassThroughContextMenu(e, props.active, sel)) return
  e.preventDefault()
  const p = clientToStage(e.clientX, e.clientY)
  if (p) {
    ptrX = p.x
    ptrY = p.y
  }
  emit('toggle')
}

function onPointerMove(e) {
  const p = clientToStage(e.clientX, e.clientY)
  if (!p) return
  ptrX = p.x
  ptrY = p.y
  if (!props.active) return
  insideStage.value = true
  resetIdle()
  scheduleTransform()
}

function onPointerLeave() {
  if (props.active) insideStage.value = false
}

function onWheel(e) {
  if (!props.active || !e.altKey) return
  e.preventDefault()
  emit('adjust-zoom', e.deltaY < 0 ? 1 : -1)
  resetIdle()
}

function onKeyDown(e) {
  if (!props.active || isEditableTarget(e.target)) return
  if (e.key === '+' || e.key === '=' || e.code === 'NumpadAdd') {
    e.preventDefault()
    emit('adjust-zoom', 1)
    resetIdle()
  } else if (e.key === '-' || e.key === '_' || e.code === 'NumpadSubtract') {
    e.preventDefault()
    emit('adjust-zoom', -1)
    resetIdle()
  }
}

function onScrollCapture(e) {
  if (!props.active) return
  const t = e.target
  if (!t || t.nodeType !== 1) return
  const dst = scrollMap.get(t)
  if (dst) {
    dst.scrollTop = t.scrollTop
    dst.scrollLeft = t.scrollLeft
  }
}

function onInputCapture(e) {
  if (!props.active) return
  const t = e.target
  if (!t || t.nodeType !== 1) return
  const dst = inputMap.get(t)
  if (dst) {
    if (t.tagName === 'SELECT') dst.selectedIndex = t.selectedIndex
    else {
      dst.value = t.value
      if (t.tagName === 'INPUT' && (t.type === 'checkbox' || t.type === 'radio')) dst.checked = t.checked
    }
  }
}

function onResize() {
  if (props.active && !posDirty) scheduleTransform()
}

onMounted(() => {
  window.addEventListener('contextmenu', onContextMenu, true)
  window.addEventListener('pointermove', onPointerMove, { passive: true })
  document.documentElement.addEventListener('pointerleave', onPointerLeave)
  window.addEventListener('wheel', onWheel, { passive: false })
  window.addEventListener('keydown', onKeyDown)
  window.addEventListener('scroll', onScrollCapture, { capture: true, passive: true })
  window.addEventListener('input', onInputCapture, { capture: true, passive: true })
  window.addEventListener('resize', onResize, { passive: true })
})

onBeforeUnmount(() => {
  clearTimeout(closeTimer)
  stopTracking()
  window.removeEventListener('contextmenu', onContextMenu, true)
  window.removeEventListener('pointermove', onPointerMove)
  document.documentElement.removeEventListener('pointerleave', onPointerLeave)
  window.removeEventListener('wheel', onWheel)
  window.removeEventListener('keydown', onKeyDown)
  window.removeEventListener('scroll', onScrollCapture, true)
  window.removeEventListener('input', onInputCapture, true)
  window.removeEventListener('resize', onResize)
})
</script>

<style scoped>
.mag-overlay {
  position: absolute;
  inset: 0;
  z-index: 30;
  pointer-events: none;
  overflow: hidden;
}

.mag-lens {
  position: absolute;
  left: 0;
  top: 0;
  pointer-events: none;
  will-change: transform;
}

.mag-frame {
  position: relative;
  width: 100%;
  height: 100%;
  border-radius: 50%;
  opacity: 0;
  transform: scale(0.84);
  transition: opacity 0.16s cubic-bezier(0.16, 1, 0.3, 1), transform 0.18s cubic-bezier(0.16, 1, 0.3, 1);
  box-shadow:
    0 22px 54px rgba(0, 4, 14, 0.78),
    0 0 28px rgba(48, 200, 255, 0.24),
    0 0 0 1px rgba(120, 224, 255, 0.22);
}

.mag-overlay.open .mag-frame {
  opacity: 1;
  transform: scale(1);
}

.mag-overlay.closing .mag-frame {
  opacity: 0;
  transform: scale(0.88);
  transition-duration: 0.13s;
}

.mag-clip {
  position: relative;
  width: 100%;
  height: 100%;
  border-radius: 50%;
  overflow: hidden;
  background: #020a1c;
  /* 独立合成层，防 Safari/Chromium 圆形裁剪闪烁 */
  transform: translateZ(0);
}

.mag-world {
  position: absolute;
  left: 0;
  top: 0;
  width: 1920px;
  height: 1080px;
  transform-origin: 0 0;
  pointer-events: none;
}

.mag-glass {
  position: absolute;
  inset: 0;
  border-radius: 50%;
  pointer-events: none;
  background:
    radial-gradient(circle at 30% 22%, rgba(180, 240, 255, 0.12) 0%, rgba(180, 240, 255, 0.03) 28%, transparent 52%),
    radial-gradient(circle at 50% 50%, transparent 72%, rgba(2, 10, 28, 0.36) 94%, rgba(79, 216, 255, 0.24) 100%);
  box-shadow:
    inset 0 1.5px 2px rgba(210, 248, 255, 0.32),
    inset 0 -2px 6px rgba(0, 8, 24, 0.55);
}

.mag-bezel {
  position: absolute;
  inset: -6px;
  width: calc(100% + 12px);
  height: calc(100% + 12px);
  pointer-events: none;
  filter: drop-shadow(0 0 6px rgba(79, 216, 255, 0.35));
}

.mag-badge {
  position: absolute;
  left: 50%;
  bottom: 9px;
  transform: translateX(-50%);
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 20px;
  padding: 0 10px;
  border-radius: 999px;
  background: rgba(3, 12, 28, 0.88);
  border: 1px solid rgba(110, 220, 255, 0.42);
  box-shadow: 0 4px 14px rgba(0, 4, 14, 0.65);
  color: #bcecff;
  font-size: 11px;
  line-height: 1;
  letter-spacing: 0.4px;
  white-space: nowrap;
}

.mag-zoom {
  color: #7ee8ff;
  font-weight: 700;
  font-size: 11.5px;
}

.mag-sep {
  width: 2px;
  height: 2px;
  border-radius: 50%;
  background: rgba(130, 220, 255, 0.5);
}

.mag-hint {
  color: rgba(205, 232, 255, 0.78);
  font-size: 10.5px;
}
</style>

<style>
/* 镜像内部禁止重播入场/循环/过渡动画，零 CPU 损耗，保持瞬间与主屏同步、完全穿透 */
.mag-mirror-root,
.mag-mirror-root * {
  animation: none !important;
  transition: none !important;
  pointer-events: none !important;
}
</style>
