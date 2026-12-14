import { onMounted, onBeforeUnmount } from 'vue'
import { contextMenuAction, DEFAULT_ZOOM, isEditingTarget, lensGeometry, LENS_DIAMETER, LENS_RADIUS, stepZoom } from '../utils/magnifier'
import { cancelCanvasCopy, copyOnCanvasFrame } from '../utils/canvasFrames'
import '../styles/magnifier.css'

const UI_SELECTOR = '[data-magnifier-ui="1"]'
const IDLE_MS = 180_000
const MIRROR_MS = 90
const CANVAS_MS = 180

function createLens(stage) {
  const lens = document.createElement('div')
  lens.className = 'mag-lens'
  lens.dataset.magnifierUi = '1'
  lens.setAttribute('aria-hidden', 'true')
  lens.inert = true
  lens.style.setProperty('--mag-diameter', LENS_DIAMETER + 'px')
  lens.style.setProperty('--mag-stage-width', stage.offsetWidth + 'px')
  lens.style.setProperty('--mag-stage-height', stage.offsetHeight + 'px')
  lens.innerHTML = `
    <div class="mag-frame">
      <div class="mag-viewport">
        <div class="mag-glass"></div>
        <div class="mag-badge"></div>
      </div>
      <svg class="mag-ring" viewBox="0 0 288 288" fill="none">
        <circle class="mag-ring-track" cx="144" cy="144" r="142"/>
        <circle class="mag-ring-outer" cx="144" cy="144" r="136"/>
        <circle class="mag-ring-inner" cx="144" cy="144" r="132"/>
        <path class="mag-ring-ticks" d="M144 3v9m0 264v9M3 144h9m264 0h9"/>
        <path class="mag-ring-dots" d="M46 46h.01m195.99 0h.01M46 242h.01m195.99 0h.01"/>
      </svg>
    </div>`
  stage.append(lens)
  return lens
}

function copyFormValue(source, copy) {
  switch (source.localName) {
    case 'input':
      if (source.type !== 'file') copy.value = source.value
      copy.checked = source.checked
      copy.indeterminate = source.indeterminate
      break
    case 'textarea':
      copy.value = source.value
      break
    case 'select':
      if (source.multiple) {
        for (let i = 0; i < source.options.length; i++) copy.options[i].selected = source.options[i].selected
      } else {
        copy.selectedIndex = source.selectedIndex
      }
      break
  }
}

function copyCanvas({ source, copy }) {
  if (!source.width || !source.height) return
  copyOnCanvasFrame(source, () => {
    try {
      const ctx = copy.getContext('2d')
      if (!ctx) return
      ctx.globalCompositeOperation = 'copy'
      ctx.drawImage(source, 0, 0)
    } catch {
      // WebGL 上下文丢失等情况可能暂时无法读取，保留上一帧。
    }
  })
}

function cloneStage(stage, previous) {
  const elements = new WeakMap()
  const canvases = []
  const newCanvases = []
  const forms = []
  const scrolled = []
  function clone(source) {
    if (source.nodeType !== Node.ELEMENT_NODE) return source.cloneNode(false)
    if (source.matches(UI_SELECTOR)) return null

    const isCanvas = source.localName === 'canvas'
    const existing = isCanvas && previous?.elements.get(source)
    const sameSize = existing && existing.width === source.width && existing.height === source.height
    const copy = sameSize ? existing : source.cloneNode(false)
    if (sameSize) {
      // 保留画布像素，只更新布局等属性。重设 width/height 会清空缓冲。
      for (const { name } of copy.attributes) if (!source.hasAttribute(name)) copy.removeAttribute(name)
      for (const { name, value } of source.attributes) {
        if (name !== 'id' && copy.getAttribute(name) !== value) copy.setAttribute(name, value)
      }
    }
    copy.removeAttribute('id')
    elements.set(source, copy)
    if (isCanvas) {
      const pair = { source, copy }
      canvases.push(pair)
      if (!sameSize) newCanvases.push(pair)
    }
    if (source.matches('input, textarea, select')) {
      // 克隆的单选按钮或表单控件不能和舞台上的原件共享分组。
      if (source.type === 'radio') copy.removeAttribute('name')
      copy.removeAttribute('form')
      forms.push({ source, copy })
    }
    if (source.scrollTop || source.scrollLeft) scrolled.push({ source, copy })
    for (const child of source.childNodes) {
      const childCopy = clone(child)
      if (childCopy) copy.append(childCopy)
    }
    return copy
  }

  const root = clone(stage)
  root.classList.add('mag-mirror-root')
  return { root, elements, canvases, newCanvases, forms, scrolled }
}

export function useMagnifier(stageRef) {
  let stage
  let session

  function close() {
    if (!session) return
    const current = session
    session = null
    current.listeners.abort()
    current.observer.disconnect()
    clearTimeout(current.idleTimer)
    clearTimeout(current.mirrorTimer)
    clearInterval(current.canvasTimer)
    cancelAnimationFrame(current.frame)
    cancelAnimationFrame(current.enterFrame)
    for (const { source } of current.canvases) cancelCanvasCopy(source)
    current.lens.remove()
  }

  function open(event) {
    const lens = createLens(stage)
    const frame = lens.querySelector('.mag-frame')
    const viewport = lens.querySelector('.mag-viewport')
    const badge = lens.querySelector('.mag-badge')
    const listeners = new AbortController()
    const { signal } = listeners
    const current = { lens, listeners }
    session = current

    let zoom = DEFAULT_ZOOM
    let { clientX, clientY } = event
    let inside = true
    let lastMove = performance.now()
    let mirror
    let transform = ''
    let sample
    let dirty = false

    function rebuild() {
      const next = cloneStage(stage, mirror)
      for (const { source, copy } of mirror?.canvases || []) {
        if (next.elements.get(source) !== copy) cancelCanvasCopy(source)
      }
      next.root.style.transform = transform
      if (mirror) mirror.root.replaceWith(next.root)
      else viewport.prepend(next.root)
      mirror = next
      for (const { source, copy } of next.forms) copyFormValue(source, copy)
      for (const { source, copy } of next.scrolled) {
        copy.scrollTop = source.scrollTop
        copy.scrollLeft = source.scrollLeft
      }
      current.canvases = next.canvases
      next.newCanvases.forEach(copyCanvas)
      dirty = false
    }

    function updateCanvas() {
      if (!inside || !sample) return
      const { left, top, right, bottom } = sample
      for (const pair of mirror.canvases) {
        const rect = pair.source.getBoundingClientRect()
        if (rect.width && rect.height && rect.right > left && rect.left < right &&
            rect.bottom > top && rect.top < bottom && getComputedStyle(pair.source).visibility === 'visible') {
          copyCanvas(pair)
        }
      }
    }

    function draw() {
      current.frame = 0
      const rect = stage.getBoundingClientRect()
      if (!rect.width || !rect.height) return
      const width = stage.offsetWidth
      const height = stage.offsetHeight
      const { lx, ly, tx, ty } = lensGeometry(clientX, clientY, rect, width, height, zoom)
      lens.style.transform = `translate3d(${lx - LENS_RADIUS}px, ${ly - LENS_RADIUS}px, 0)`
      transform = `translate3d(${tx}px, ${ty}px, 0) scale(${zoom})`
      mirror.root.style.transform = transform

      // 把镜内实际采样的矩形换回客户区坐标，贴边时也能找到镜片里的画布。
      const sx = rect.width / (width * zoom)
      const sy = rect.height / (height * zoom)
      sample = {
        left: rect.left - tx * sx,
        top: rect.top - ty * sy,
        right: rect.left + (LENS_DIAMETER - tx) * sx,
        bottom: rect.top + (LENS_DIAMETER - ty) * sy,
      }
    }

    function scheduleDraw() {
      if (!current.frame) current.frame = requestAnimationFrame(draw)
    }

    function show() {
      inside = true
      if (dirty && !current.mirrorTimer) rebuild()
      scheduleDraw()
      frame.classList.add('mag-visible')
    }

    function hide() {
      inside = false
      frame.classList.remove('mag-visible')
    }

    function onMove(e) {
      if (e.pointerType === 'touch') return
      if (clientX !== e.clientX || clientY !== e.clientY) lastMove = performance.now()
      clientX = e.clientX
      clientY = e.clientY
      if (!inside) show()
      else scheduleDraw()
    }

    function checkIdle() {
      const remaining = IDLE_MS - (performance.now() - lastMove)
      if (remaining <= 0) close()
      else current.idleTimer = setTimeout(checkIdle, remaining)
    }

    function changeZoom(direction) {
      zoom = stepZoom(zoom, direction)
      badge.textContent = `${zoom.toFixed(zoom === 1.75 ? 2 : 1)}× · 右键关`
      scheduleDraw()
    }

    function onKey(e) {
      if (e.key === 'Escape') {
        e.preventDefault()
        e.stopImmediatePropagation()
        close()
      } else if (!e.isComposing && !e.ctrlKey && !e.metaKey && !isEditingTarget(e.target) && (e.key === '+' || e.key === '-')) {
        e.preventDefault()
        changeZoom(e.key === '+' ? 1 : -1)
      }
    }

    function onWheel(e) {
      if (!e.altKey || !e.deltaY) return
      e.preventDefault()
      e.stopPropagation()
      changeZoom(e.deltaY < 0 ? 1 : -1)
    }

    function syncScroll({ target }) {
      const copy = mirror.elements.get(target)
      if (copy) {
        copy.scrollTop = target.scrollTop
        copy.scrollLeft = target.scrollLeft
      }
    }

    function syncInput({ target }) {
      const copy = mirror.elements.get(target)
      if (copy) copyFormValue(target, copy)
    }

    current.observer = new MutationObserver((records) => {
      if (!records.some(({ target }) => !(target.nodeType === Node.ELEMENT_NODE ? target : target.parentElement)?.closest(UI_SELECTOR))) return
      dirty = true
      if (!inside || current.mirrorTimer) return
      current.mirrorTimer = setTimeout(() => {
        current.mirrorTimer = 0
        if (inside) rebuild()
      }, MIRROR_MS)
    })
    rebuild()
    current.observer.observe(stage, { attributes: true, childList: true, characterData: true, subtree: true })
    window.addEventListener('pointermove', onMove, { signal, passive: true })
    window.addEventListener('pointerout', (e) => { if (!e.relatedTarget) hide() }, { signal, passive: true })
    document.documentElement.addEventListener('pointerenter', onMove, { signal, passive: true })
    window.addEventListener('blur', hide, { signal })
    window.addEventListener('resize', scheduleDraw, { signal, passive: true })
    window.addEventListener('keydown', onKey, { signal, capture: true })
    window.addEventListener('wheel', onWheel, { signal, capture: true, passive: false })
    stage.addEventListener('scroll', syncScroll, { signal, capture: true, passive: true })
    stage.addEventListener('input', syncInput, { signal, capture: true })
    stage.addEventListener('change', syncInput, { signal, capture: true })
    current.idleTimer = setTimeout(checkIdle, IDLE_MS)
    current.canvasTimer = setInterval(updateCanvas, CANVAS_MS)
    changeZoom(0)
    // 先提交一帧初始位置和透明度，再开始入场过渡。
    current.enterFrame = requestAnimationFrame(() => {
      current.enterFrame = requestAnimationFrame(() => { if (inside) show() })
    })
  }

  function onContextMenu(e) {
    const selection = !e.shiftKey && !session ? window.getSelection()?.toString() : ''
    const action = contextMenuAction(e, !!session, selection)
    if (action === 'native') return
    e.preventDefault()
    if (action === 'close') close()
    else open(e)
  }

  onMounted(() => {
    stage = stageRef.value
    window.addEventListener('contextmenu', onContextMenu)
  })
  onBeforeUnmount(() => {
    window.removeEventListener('contextmenu', onContextMenu)
    close()
  })
}
