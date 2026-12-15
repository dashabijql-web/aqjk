import { describe, it, expect } from 'vitest'
import { keyOf, sensorOf, rootId, makeBaseline } from '../src/composables/alarmBaseline.js'
import { worse } from '../src/composables/useAlarmSound.js'

describe('alarmBaseline 与静音升级判定', () => {
  it('sensorOf 与 keyOf 正确识别矿上与平台判出的测点编码', () => {
    expect(sensorOf('62082300920101MN00040039|001|2026-12-12 10:00:00')).toBe('62082300920101MN00040039')
    expect(sensorOf('RT|62082300920101MN00040039|HIGH|2026-12-12 10:00:00')).toBe('62082300920101MN00040039')
    expect(sensorOf('STAT|62082300920101MN00040039|HIGH|2026-12-12 10:00:00')).toBe('62082300920101MN00040039')
    expect(sensorOf('PAIR|652923021507|LOCAL|110505材料巷掘进面|2026-12-15 11:20:00')).toBe('652923021507|LOCAL|110505材料巷掘进面')
    expect(sensorOf('demo-1')).toBeNull()

    expect(keyOf({ id: 'RT|S1|HIGH|t1', mineCode: 'm1', address: 'a', type: '001' })).toBe('S1|001')
    expect(keyOf({ id: 'RT|S2|HIGH|t1', mineCode: 'm1', address: 'b', type: '001' })).toBe('S2|001')
  })

  it('rootId 在平台报警交接给矿上报警后保持稳定', () => {
    const rt = { id: 'RT|S9|HIGH|2026-12-12 10:00:00' }
    const mine = { id: 'S9|001|2026-12-12 10:00:05', mergedFromId: rt.id }
    expect(rootId(rt)).toBe(rt.id)
    expect(rootId(mine)).toBe(rt.id)
  })

  it('makeBaseline 开页存量静默，后续迟载入库超过 2 分钟存量静默、新报警照响', () => {
    const split = makeBaseline()
    const baseData = {
      serverTime: '2026-12-12 12:00:00',
      mines: [
        { code: 'm1', db: 'xj' },
        { code: 'm2', db: 'sg' },
      ],
      health: [
        { key: 'xj', alarms: { loaded: true, okAt: '2026-12-12 11:59:55' } },
        { key: 'sg', alarms: { loaded: false, okAt: null } },
      ],
    }

    const r1 = split(baseData, [{ id: 'a1', mineCode: 'm1', start: '2026-12-12 11:59:50' }])
    expect(r1.quiet).toHaveLength(1)
    expect(r1.loud).toHaveLength(0)

    const laterData = {
      ...baseData,
      serverTime: '2026-12-12 12:00:20',
      health: [
        { key: 'xj', alarms: { loaded: true, okAt: '2026-12-12 12:00:15' } },
        { key: 'sg', alarms: { loaded: true, okAt: '2026-12-12 12:00:15' } },
      ],
    }
    const r2 = split(laterData, [
      { id: 'old-sg', mineCode: 'm2', start: '2026-12-12 11:50:00' },
      { id: 'new-sg', mineCode: 'm2', start: '2026-12-12 12:00:05' },
    ])
    expect(r2.quiet.map((a) => a.id)).toEqual(['old-sg'])
    expect(r2.loud.map((a) => a.id)).toEqual(['new-sg'])
  })

  it('worse 静音恢复：2 倍涨或过红线且涨 20% 以上才唤醒，断线峰值不唤醒', () => {
    const co = { sensorType: '0004', gas: 'co', value: 144 }
    expect(worse(co, { value: 120 })).toBe(true)
    expect(worse({ ...co, value: 135 }, { value: 120 })).toBe(false)
    expect(worse({ ...co, value: 60 }, { value: 30 })).toBe(true)
    expect(worse({ ...co, value: 240, readingLost: true }, { value: 120 })).toBe(false)

    const ch4 = { sensorType: '0001', gas: 'ch4', value: 1.8 }
    expect(worse(ch4, { value: 1.5 })).toBe(true)
    expect(worse({ ...ch4, value: 1.7 }, { value: 1.5 })).toBe(false)
  })
})
