import { describe, it, expect } from 'vitest'
import {
  STAGE_W,
  STAGE_H,
  LENS_DIAMETER,
  LENS_RADIUS,
  EDGE_PAD,
  DEFAULT_ZOOM,
  computeLensGeometry,
  stepZoom,
  formatZoom,
  shouldPassThroughContextMenu,
  useMagnifier,
} from '../src/composables/useMagnifier'

describe('useMagnifier geometry & controls', () => {
  it('centers lens 1:1 on cursor in the interior of the 1920x1080 stage', () => {
    const g = computeLensGeometry(960, 540, 2.0)
    expect(g.lx).toBe(960)
    expect(g.ly).toBe(540)
    expect(g.tx).toBe(LENS_RADIUS - 960 * 2.0)
    expect(g.ty).toBe(LENS_RADIUS - 540 * 2.0)
    // Cursor focal point lands at the exact center of the circular viewport
    expect(g.fx).toBe(LENS_RADIUS)
    expect(g.fy).toBe(LENS_RADIUS)
  })

  it('clamps lens cleanly inside viewport near top-left and bottom-right corners without void', () => {
    const tl = computeLensGeometry(20, 15, 2.0)
    expect(tl.lx).toBe(LENS_RADIUS + EDGE_PAD)
    expect(tl.ly).toBe(LENS_RADIUS + EDGE_PAD)
    expect(tl.tx).toBe(0)
    expect(tl.ty).toBe(0)

    const br = computeLensGeometry(STAGE_W - 10, STAGE_H - 8, 2.0)
    expect(br.lx).toBe(STAGE_W - LENS_RADIUS - EDGE_PAD)
    expect(br.ly).toBe(STAGE_H - LENS_RADIUS - EDGE_PAD)
    expect(br.tx).toBe(LENS_DIAMETER - STAGE_W * 2.0)
    expect(br.ty).toBe(LENS_DIAMETER - STAGE_H * 2.0)
  })

  it('steps zoom smoothly within bounds and formats cleanly', () => {
    expect(stepZoom(2.0, 1)).toBe(2.5)
    expect(stepZoom(2.5, 1)).toBe(3.0)
    expect(stepZoom(3.0, 1)).toBe(3.0)
    expect(stepZoom(2.0, -1)).toBe(1.75)
    expect(stepZoom(1.75, -1)).toBe(1.5)
    expect(stepZoom(1.5, -1)).toBe(1.5)

    expect(formatZoom(2.0)).toBe('2.0×')
    expect(formatZoom(1.75)).toBe('1.75×')
    expect(formatZoom(2.5)).toBe('2.5×')
  })

  it('respects smart native contextmenu passthrough guards', () => {
    const plainTarget = { closest: () => null }
    const inputTarget = { closest: (sel) => (sel.includes('input') ? {} : null) }

    // Normal right-click when inactive -> intercept to open magnifier
    expect(shouldPassThroughContextMenu({ shiftKey: false, target: plainTarget }, false, '')).toBe(false)
    // Shift + right-click -> always pass through to browser native menu
    expect(shouldPassThroughContextMenu({ shiftKey: true, target: plainTarget }, false, '')).toBe(true)
    expect(shouldPassThroughContextMenu({ shiftKey: true, target: plainTarget }, true, '')).toBe(true)
    // Inside editable input when inactive -> pass through for paste/copy
    expect(shouldPassThroughContextMenu({ shiftKey: false, target: inputTarget }, false, '')).toBe(true)
    // Selected text when inactive -> pass through for copy
    expect(shouldPassThroughContextMenu({ shiftKey: false, target: plainTarget }, false, '新安煤矿')).toBe(true)
    // When magnifier is ALREADY active, ordinary right-click closes it cleanly
    expect(shouldPassThroughContextMenu({ shiftKey: false, target: inputTarget }, true, '新安煤矿')).toBe(false)
  })

  it('initializes closed at default 2.0x and toggles/adjusts state cleanly', () => {
    const mag = useMagnifier()
    expect(mag.active.value).toBe(false)
    expect(mag.zoom.value).toBe(DEFAULT_ZOOM)
    mag.toggle()
    expect(mag.active.value).toBe(true)
    mag.adjustZoom(1)
    expect(mag.zoom.value).toBe(2.5)
    mag.close()
    expect(mag.active.value).toBe(false)
  })
})
