import { expect, test } from 'vitest'
import { resetZoom, zoomControls } from '../src/utils/chartZoom'

test('曲线统一提供内部缩放和平移及底部范围滑块', () => {
  const controls = zoomControls('all')
  expect(controls[0]).toMatchObject({ type: 'inside', xAxisIndex: 'all', zoomOnMouseWheel: true, moveOnMouseMove: true })
  expect(controls[1]).toMatchObject({ type: 'slider', xAxisIndex: 'all', showDetail: false })
  expect(zoomControls(0, { slider: false })).toHaveLength(1)
})

test('恢复全程通过 dataZoom action 复位', () => {
  const actions = []
  resetZoom({ isDisposed: () => false, dispatchAction: action => actions.push(action) })
  expect(actions).toEqual([{ type: 'dataZoom', start: 0, end: 100 }])
})
