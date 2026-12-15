import { describe, it, expect } from 'vitest'
import { what, typeText, srcTag, limitText, repeatText, notRecovered, endedDur, liveOf, platformLive } from '../src/utils/alarmText.js'

describe('alarmText 报警展示口径与排序', () => {
  it('what 与 typeText 正确拼接开关量状态和伴生类型', () => {
    expect(what({ sensorName: '局部通风机', type: '001', typeName: '超限', value: '停' })).toBe('局扇停')
    expect(what({ sensorName: '局部通风机', type: '001', typeName: '局扇同停', value: '同停', source: 'PAIR_LOCAL_FAN' })).toBe('局扇同停')
    expect(what({ sensorName: '主通风机', type: '001', typeName: '主扇同停', value: '同停', source: 'PAIR_MAIN_FAN', companions: ['002'] })).toBe('主扇同停·断电')
    expect(what({ sensorName: '一氧化碳', type: '001', typeName: '超限', value: 60, companions: ['002'] })).toBe('CO超限·断电')
    expect(typeText({ typeName: '超限', companions: ['002', '003'] })).toBe('超限·断电·馈电异常')
  })

  it('srcTag 仅在 unreported 为真或主备同停时显示小标', () => {
    expect(srcTag({ source: 'REALTIME', unreported: false })).toBeNull()
    expect(srcTag({ source: 'REALTIME', unreported: true })?.text).toBe('实时值')
    expect(srcTag({ source: 'STAT', unreported: true })?.text).toBe('统计')
    expect(srcTag({ source: 'PAIR_LOCAL_FAN', unreported: false })?.text).toBe('主备同停')
    expect(srcTag({ source: 'PAIR_MAIN_FAN', unreported: false })?.text).toBe('主备同停')
  })

  it('limitText、repeatText、notRecovered、endedDur 口径正确', () => {
    expect(limitText({ value: 0.1, alarmValue: 0.25, unit: 'm/s', low: true })).toBe('报警下限 0.25m/s')
    expect(limitText({ value: 1.2, alarmValue: 1.0, unit: '%CH4', low: false })).toBe('报警值 1%')
    expect(repeatText({ repeatCount: 3, ongoing: true })).toBe('反复第 3 次')
    expect(repeatText({ repeatCount: 3, ongoing: false })).toBe('反复 3 次')
    expect(endedDur({ durationEstimated: true, seconds: 0 })).toBe('<1分')
    expect(notRecovered({ ongoing: false, closeReason: 'MINE_OFFLINE' })?.text).toBe('矿离线')
    expect(notRecovered({ ongoing: true, closeReason: 'MINE_OFFLINE' })).toBeNull()
  })

  it('liveOf 排除标校与离线矿，气体报警排最前', () => {
    const mines = [
      { code: 'm1', status: 'alarm' },
      { code: 'm2', status: 'offline' },
    ]
    const alarms = [
      { id: '1', mineCode: 'm1', ongoing: true, level: 'info', type: '007', start: '2026-12-12 10:05:00' },
      { id: '2', mineCode: 'm2', ongoing: true, level: 'alarm', type: '001', sensorType: '0004', gas: 'co', start: '2026-12-12 10:04:00' },
      { id: '3', mineCode: 'm1', ongoing: true, level: 'fault', type: '004', start: '2026-12-12 10:03:00' },
      { id: '4', mineCode: 'm1', ongoing: true, level: 'alarm', type: '001', sensorType: '0004', gas: 'co', unreported: true, start: '2026-12-12 10:01:00' },
      { id: '5', mineCode: 'm1', ongoing: true, level: 'alarm', type: '001', sensorType: '1001', start: '2026-12-12 10:02:00' },
    ]
    expect(liveOf(alarms, mines).map((a) => a.id)).toEqual(['4', '5', '3'])
    expect(platformLive(alarms, mines).map((a) => a.id)).toEqual(['4'])
  })
})
