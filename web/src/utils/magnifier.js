export const LENS_DIAMETER = 268
export const LENS_RADIUS = LENS_DIAMETER / 2
export const LENS_PADDING = 10
const ZOOM_LEVELS = [1.5, 1.75, 2, 2.5, 3]
export const DEFAULT_ZOOM = 2

const clamp = (n, min, max) => Math.min(max, Math.max(min, n))

export function lensGeometry(clientX, clientY, rect, width, height, zoom) {
  const px = (clientX - rect.left) * width / rect.width
  const py = (clientY - rect.top) * height / rect.height
  const inset = LENS_RADIUS + LENS_PADDING
  return {
    lx: clamp(px, inset, width - inset),
    ly: clamp(py, inset, height - inset),
    tx: clamp(LENS_RADIUS - px * zoom, LENS_DIAMETER - width * zoom, 0),
    ty: clamp(LENS_RADIUS - py * zoom, LENS_DIAMETER - height * zoom, 0),
  }
}

export function stepZoom(zoom, direction) {
  return ZOOM_LEVELS[clamp(ZOOM_LEVELS.indexOf(zoom) + Math.sign(direction), 0, ZOOM_LEVELS.length - 1)]
}

export function isEditingTarget(target) {
  return !!(target?.closest?.('input, textarea, select') || target?.isContentEditable)
}

export function contextMenuAction({ shiftKey, target }, open, selection = '') {
  if (shiftKey) return 'native'
  if (open) return 'close'
  return isEditingTarget(target) || selection.trim() ? 'native' : 'open'
}
