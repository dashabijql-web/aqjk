import { describe, expect, test } from 'vitest'
import { defaultGas, gasHasAlarm, gasTrendIndex, peakForIndex } from '../src/utils/gasTrend'

const ch4 = (extra = {}) => ({ at: 0.12, alarm: 1, trend: [0.1, 0.2], ...extra })
const co = (extra = {}) => ({ at: 0, alarm: 24, trend: [0, 5], ...extra })

describe('气体峰值曲线共用口径', () => {
  test('甲烷近 24 小时超限时风险优先', () => {
    expect(defaultGas({ ch4: ch4({ trend: [0.2, 1.02] }), co: co({ alarm24h: 3 }) })).toBe('ch4')
  })

  test('甲烷未超限而 CO 超限时选择 CO', () => {
    expect(defaultGas({ ch4: ch4(), co: co({ alarm24h: 1 }) })).toBe('co')
    expect(gasHasAlarm(co({ alarm24h: 1 }))).toBe(true)
  })

  test('都未超限时默认甲烷，只有甲烷为零且 CO 至少 5ppm 才选 CO', () => {
    expect(defaultGas({ ch4: ch4(), co: co({ at: 4 }) })).toBe('ch4')
    expect(defaultGas({ ch4: ch4({ at: 0 }), co: co({ at: 5 }) })).toBe('co')
  })

  test('峰值下钻只接受真实测点编码，不拼接假编码', () => {
    const gas = { peaks: [{ hour: 2, sensorCode: 'M01MN00010001', address: '回风巷', time: '2026-12-14 10:00:00' }, { hour: 3, address: '无编码' }] }
    expect(peakForIndex(gas, 2)).toEqual({ code: 'M01MN00010001', address: '回风巷', at: '2026-12-14 10:00:00' })
    expect(peakForIndex(gas, 3)).toBeNull()
  })

  test('网格点击按最近小时映射并忽略网格外点击', () => {
    const chart = {
      containPixel: (_grid, [x]) => x >= 0 && x <= 240,
      convertFromPixel: (_axis, [x]) => [x / 10, 0],
    }
    expect(gasTrendIndex(chart, { offsetX: 26, offsetY: 3 })).toBe(3)
    expect(gasTrendIndex(chart, { offsetX: 300, offsetY: 3 })).toBe(-1)
  })
})
