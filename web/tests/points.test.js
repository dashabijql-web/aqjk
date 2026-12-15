import { test, expect, vi, afterEach } from 'vitest'
import { pointGroups, pointRows, pointLimit, stationLevel } from '../src/utils/points'
import { fetchPoints, AuthLost } from '../src/api'
import { mockPoints } from '../src/mock/points'

const sensors = [
  { code: 'MN01', type: '0004', kind: 'co', name: '一氧化碳', station: 'S1', address: '总回风', value: 0 },
  { code: 'MN02', type: '0004', kind: 'co', name: '一氧化碳', calibrationWindow: true },
  { code: 'MN03', type: '0004', name: '一氧化碳', unavailable: '数据过期' },
  { code: 'KG04', type: '1004', kind: 'fanLocal', level: 'alarm' },
  { code: 'KG05', type: '1004', kind: 'onoff', level: 'fault', unavailable: '断线' },
]

test('优先用首页分类，保留其他测点，不把其他 CO 混入井下 CO', () => {
  expect(pointGroups(sensors).map(g => [g.key, g.count])).toEqual([['co', 2], ['fanLocal', 1], ['onoff', 1], ['type:0004', 1]])
  expect(pointRows(sensors, '', '', '').map(p => p.code)).toEqual(['KG04', 'KG05', 'MN03', 'MN02', 'MN01'])
  expect(sensors[0].code).toBe('MN01')
})
test('状态、类型、分站、编码和位置筛选可以叠加', () => {
  expect(pointRows(sensors, 'co', 'cal', '')).toEqual([sensors[1]])
  expect(pointRows(sensors, '', 'event', ' kg0')).toEqual(sensors.slice(3))
  expect(pointRows(sensors, '', 'missing', 'mn')).toEqual([sensors[2]])
  expect(pointRows(sensors, 'co', '', '回风', 'S1')).toEqual([sensors[0]])
  expect(pointRows(sensors, '', '', 's1')).toEqual([sensors[0]])
  expect(pointRows(sensors, 'onoff', 'event', '回风')).toEqual([])
})
test('上下限不互相覆盖，开关量显示报警条件', () => {
  expect(pointLimit({ analog: true, alarmMax: 6, alarmMin: 0.25 })).toBe('↓ 0.25  ↑ 6')
  expect(pointLimit({ analog: true, alarmMax: 0 })).toBe('—')
  expect(pointLimit({ analog: false, alarmText: '无风' })).toBe('无风')
})
test('演示离线矿不显示读数，未载入不造空列表', () => {
  const data = { alarms: [], sensorKinds: [] }
  const mine = { status: 'offline', code: 'X', stations: 2, sensors: 10 }
  expect(mockPoints(mine, data).points.every(p => !p.online && p.value == null && p.text == null)).toBe(true)
  expect(mockPoints({ ...mine, sensors: null }, data).points).toBeNull()
})
afterEach(() => vi.unstubAllGlobals())
test('真实接口返回的矿必须匹配；连接失败和会话过期不回退到模拟数据', async () => {
  const fetch = vi.fn().mockResolvedValueOnce(Response.json({ mineCode: 'Y' }))
    .mockResolvedValueOnce(Response.json({ code: 'SESSION_EXPIRED' }, { status: 401 }))
    .mockRejectedValueOnce(new Error('连接失败'))
  vi.stubGlobal('fetch', fetch)
  const load = () => fetchPoints(false, { code: 'X' }, {})
  await expect(load()).rejects.toThrow('矿井不一致')
  await expect(load()).rejects.toBeInstanceOf(AuthLost)
  await expect(load()).rejects.toThrow('连接失败')
})

test('通讯与供电均已知且正常才显示正常；一项异常不被另一项未知掩盖', () => {
  const ok = { communication: '通讯正常', power: '交流供电' }
  expect(stationLevel(ok)).toBe('good')
  expect(stationLevel({ ...ok, note: '数据过期' })).toBe('unknown')
  expect(stationLevel({ ...ok, power: '未知' })).toBe('unknown')
  expect(stationLevel({ ...ok, power: '直流供电' })).toBe('warn')
  expect(stationLevel({ communication: '通讯中断', power: '未知' })).toBe('warn')
})

test('同状态同组模拟量按当前读数降序，开关量仍按编码稳定排序', () => {
  const rows = pointRows([
    { code: 'MN03', type: '0004', kind: 'co', analog: true, value: 3.2 },
    { code: 'MN01', type: '0004', kind: 'co', analog: true, value: 8.1 },
    { code: 'MN02', type: '0004', kind: 'co', analog: true, value: 0 },
    { code: 'KG02', type: '1004', kind: 'onoff', analog: false, value: 1 },
    { code: 'KG01', type: '1004', kind: 'onoff', analog: false, value: 2 },
  ], '', '', '')
  expect(rows.map(p => p.code)).toEqual(['MN01', 'MN03', 'MN02', 'KG01', 'KG02'])
})
