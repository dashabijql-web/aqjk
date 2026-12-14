import { describe, expect, it } from 'vitest'
import { contextMenuAction, DEFAULT_ZOOM, lensGeometry, LENS_DIAMETER, LENS_RADIUS, stepZoom } from '../src/utils/magnifier'

const width = 1920
const height = 1080
const rect = { left: 25, top: 76, width: 1440, height: 810 }

function at(px, py, zoom = DEFAULT_ZOOM) {
  return lensGeometry(rect.left + px * rect.width / width, rect.top + py * rect.height / height, rect, width, height, zoom)
}

describe('放大镜坐标', () => {
  it('把偏移、等比缩放的窗口坐标换回舞台坐标并锁定鼠标', () => {
    const x = 945.25
    const y = 354.5
    const zoom = 1.75
    const { lx, ly, tx, ty } = at(x, y, zoom)
    expect(lx).toBe(x)
    expect(ly).toBe(y)
    expect(x * zoom + tx).toBe(LENS_RADIUS)
    expect(y * zoom + ty).toBe(LENS_RADIUS)
  })

  it.each([
    [-10, -10, 144, 144, 0, 0],
    [width, 0, 1776, 144, LENS_DIAMETER - 2 * width, 0],
    [0, height, 144, 936, 0, LENS_DIAMETER - 2 * height],
    [width + 1, height + 1, 1776, 936, LENS_DIAMETER - 2 * width, LENS_DIAMETER - 2 * height],
  ])('定位边角 (%s, %s) 时留足边距并填满镜内画面', (x, y, lx, ly, tx, ty) => {
    expect(at(x, y)).toEqual({ lx, ly, tx, ty })
  })

  it('分别限制镜框和采样区，在靠边但仍可居中采样时锁定鼠标', () => {
    const { lx, ly, tx, ty } = at(80, 90)
    expect([lx, ly]).toEqual([144, 144])
    expect([tx + 80 * 2, ty + 90 * 2]).toEqual([LENS_RADIUS, LENS_RADIUS])
  })
})

describe('放大倍率', () => {
  it('从 2.0× 起按档位增减，在两端停止', () => {
    expect(DEFAULT_ZOOM).toBe(2)
    expect(stepZoom(2, 1)).toBe(2.5)
    expect(stepZoom(2.5, 1)).toBe(3)
    expect(stepZoom(3, 1)).toBe(3)
    expect(stepZoom(3, -1)).toBe(2.5)
    expect(stepZoom(2.5, -1)).toBe(2)
    expect(stepZoom(2, -1)).toBe(1.75)
    expect(stepZoom(1.75, -1)).toBe(1.5)
    expect(stepZoom(1.5, -1)).toBe(1.5)
  })
})

describe('右键原生菜单', () => {
  it.each([false, true])('Shift + 右键始终放行，开启状态为 %s', (open) => {
    expect(contextMenuAction({ shiftKey: true }, open)).toBe('native')
  })

  it.each(['input', 'textarea', 'select'])('关闭时放行 %s 控件，开启时右键关闭镜片', (name) => {
    const target = { closest: (selector) => selector.split(', ').includes(name) ? { localName: name } : null }
    expect(contextMenuAction({ target }, false)).toBe('native')
    expect(contextMenuAction({ target }, true)).toBe('close')
  })

  it('关闭时放行可编辑元素的后代和已选中的文本', () => {
    expect(contextMenuAction({ target: { isContentEditable: true } }, false)).toBe('native')
    expect(contextMenuAction({}, false, '  已选中文本  ')).toBe('native')
    expect(contextMenuAction({}, true, '已选中文本')).toBe('close')
  })

  it('普通右键在空白选择时开启，再右键关闭', () => {
    expect(contextMenuAction({}, false)).toBe('open')
    expect(contextMenuAction({}, false, ' \t\n ')).toBe('open')
    expect(contextMenuAction({}, true)).toBe('close')
  })
})
