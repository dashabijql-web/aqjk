// WebGL 默认会在合成后清空缓冲，必须在绘制完成的同一帧取像素。
const frameSources = new WeakMap()

export function registerCanvasFrames(canvas, renderStill) {
  const source = {
    pending: null,
    flush() {
      const capture = source.pending
      source.pending = null
      capture?.()
    },
    renderStill,
  }
  frameSources.set(canvas, source)
  return source
}

export function copyOnCanvasFrame(canvas, capture) {
  const source = frameSources.get(canvas)
  if (!source) {
    capture()
    return
  }
  source.pending = capture
  source.renderStill()
}

export function cancelCanvasCopy(canvas) {
  const source = frameSources.get(canvas)
  if (source) source.pending = null
}
