import { describe, it, expect } from 'vitest'
import {
  resolveAlarmSensor,
  computeAlarmWindow,
  computePresetRange,
  buildCurveSeries,
  parseWallMs,
  fmtWallMs,
  localAxisMsToWallMs,
  findNearestPointIndex,
  staggerBandTiers,
  mergeVisualBands,
  formatAlarmTag,
  switchStateLabel,
  switchStateInfo,
  findBandsNearTime,
} from '../src/utils/historyWindow'

describe('historyWindow', () => {
  it('resolveAlarmSensor 优先取 sensorCode，缺失时从真实 id 提取，绝不在真实模式下伪造假编码', () => {
    expect(resolveAlarmSensor({
      id: '65220102863001MN001208|004|2026-12-14 21:03:00',
      mineCode: '652201028630',
      sensorType: '0012',
      sensorCode: '65220102863001MN001208',
      value: null,
    })).toBe('65220102863001MN001208')

    // 旧响应或缺失 sensorCode 字段时从 id 提取真实测点编码（矿报与平台判出均支持）
    expect(resolveAlarmSensor({
      id: '65220102863001MN001208|004|2026-12-14 21:03:00',
      mineCode: '652201028630',
      sensorType: '0012',
      value: null,
    })).toBe('65220102863001MN001208')

    expect(resolveAlarmSensor({
      id: 'RT|62082300920101MN000405|001|2026-12-14 21:00:00',
      mineCode: '620823009201',
      sensorType: '0004',
      value: 32,
    })).toBe('62082300920101MN000405')

    // 真实模式既无 sensorCode 也无带 | 的 id：返回空串，绝不造 65220102863001KG001201
    expect(resolveAlarmSensor({
      id: 'unknown-1',
      mineCode: '652201028630',
      sensorType: '0012',
      value: null,
    }, { mock: false })).toBe('')

    // 演示模式下 0012 氧气按类型前缀 0 识别为 MN，不再因为 value===null 错造 KG
    expect(resolveAlarmSensor({
      id: 'mock-1',
      mineCode: '652201028630',
      sensorType: '0012',
      value: null,
    }, { mock: true })).toBe('65220102863001MN001201')
  })

  it('computeAlarmWindow 对刚发生的进行中报警不留大片未来空白，对历史已结束报警聚焦前后 30m', () => {
    // 进行中报警刚发生 3 分钟：to 收敛到此刻，不延伸到未来 +60m
    expect(computeAlarmWindow(
      { start: '2026-12-14 21:21:00', end: null },
      '2026-12-14 21:24:00',
    )).toEqual({
      from: '2026-12-14 20:51:00',
      to: '2026-12-14 21:24:00',
    })

    // 进行中报警已持续 4 小时：覆盖至此刻，不截断在 start+60m
    expect(computeAlarmWindow(
      { start: '2026-12-14 17:00:00', end: null },
      '2026-12-14 21:24:00',
    )).toEqual({
      from: '2026-12-14 16:30:00',
      to: '2026-12-14 21:24:00',
    })

    // 较早结束的报警：前后各 30 分钟
    expect(computeAlarmWindow(
      { start: '2026-12-14 19:00:00', end: '2026-12-14 19:10:00' },
      '2026-12-14 21:24:00',
    )).toEqual({
      from: '2026-12-14 18:30:00',
      to: '2026-12-14 19:40:00',
    })

    // 刚结束 5 分钟的报警：右边界截到此刻，不留 25 分钟未来空白
    expect(computeAlarmWindow(
      { start: '2026-12-14 21:10:00', end: '2026-12-14 21:19:00' },
      '2026-12-14 21:24:00',
    )).toEqual({
      from: '2026-12-14 20:40:00',
      to: '2026-12-14 21:24:00',
    })

    // 超 30 天超长进行中报警：跨度收敛在 30 天内，不触发后端 400
    const longWin = computeAlarmWindow(
      { start: '2026-10-01 00:00:00', end: null },
      '2026-12-14 21:24:00',
    )
    expect(parseWallMs(longWin.to) - parseWallMs(longWin.from)).toBe(30 * 24 * 3600_000)
  })

  it('computePresetRange 在无 updateTime 时按北京时间 UTC+8 折算而非浏览器本地时区', () => {
    // 2026-12-14 13:24:00 UTC == 2026-12-14 21:24:00 北京时间
    const utcEpoch = Date.UTC(2026, 11, 14, 13, 24, 0)
    expect(computePresetRange('1h', null, utcEpoch)).toEqual({
      from: '2026-12-14 20:24:00',
      to: '2026-12-14 21:24:00',
    })
  })

  it('buildCurveSeries 正确断弧、隐藏标校，并为长曲线中的孤立点保留可见圆点', () => {
    const pts = []
    for (let i = 0; i < 100; i++) {
      const t = fmtWallMs(parseWallMs('2026-12-14 10:00:00') + i * 60_000)
      pts.push({ t, v: 0.2, status: 0, gapAfter: i === 49 || i === 50 })
    }
    const res = buildCurveSeries(pts, 'v', { hideCal: false })
    expect(res.validCount).toBe(100)
    expect(res.sparse).toBe(false)
    expect(res.hasIsolated).toBe(true)
    // 第 50 个点前后各被断弧插入了 null，必须单独显示断弧端点圆圈避免“隐形”
    const isolatedItem = res.data.find((d) => d.metaPoint?.t === pts[50].t)
    expect(isolatedItem.symbol).toBe('emptyCircle')
    expect(res.gapCount).toBeGreaterThan(0)
    expect(res.indexByTime.get(pts[50].t)).toBeGreaterThan(0)
  })

  it('findNearestPointIndex 与 localAxisMsToWallMs 能在任意时区把鼠标时刻准确对齐到最近历史明细', () => {
    const pts = [
      { t: '2026-12-14 21:20:00', v: 0.1 },
      { t: '2026-12-14 21:22:00', v: 1.78 },
      { t: '2026-12-14 21:23:00', v: null },
      { t: '2026-12-14 21:24:00', v: 1.8 },
    ]
    const localMs = new Date(2026, 11, 14, 21, 23, 12).getTime()
    const wallMs = localAxisMsToWallMs(localMs)
    expect(wallMs).toBe(parseWallMs('2026-12-14 21:23:12'))
    expect(findNearestPointIndex(pts, wallMs)).toBe(2)
    expect(findNearestPointIndex(pts, parseWallMs('2026-12-14 21:19:00'))).toBe(0)
    expect(findNearestPointIndex(pts, parseWallMs('2026-12-14 21:30:00'))).toBe(3)
  })

  it('staggerBandTiers 对紧挨在一起的断线与超限色带自动上下错层，避免文字重叠', () => {
    const fromMs = parseWallMs('2026-12-14 20:55:00')
    const toMs = parseWallMs('2026-12-14 21:40:00')
    const bands = [
      { key: 'cal', start: '2026-12-14 21:20:20', end: '2026-12-14 21:22:20' },
      { key: 'brk', start: '2026-12-14 21:23:10', end: '2026-12-14 21:24:10' },
      { key: 'ovr', start: '2026-12-14 21:24:10', end: '2026-12-14 21:25:10' },
    ]
    const tiers = staggerBandTiers(bands, fromMs, toMs)
    expect(tiers.get('brk')).not.toBe(tiers.get('ovr'))
  })

  it('mergeVisualBands 把重叠的同级色带合并成单条（同名标 ×2，伴生无风+断电合成“无风 · 断电”）', () => {
    const merged = mergeVisualBands([
      { key: 'c1', kind: 'calibrate', type: '007', typeName: '标校', start: '2026-12-14 21:31:50', end: '2026-12-14 21:34:05', ended: true },
      { key: 'c2', kind: 'calibrate', type: '007', typeName: '标校', start: '2026-12-14 21:32:00', end: '2026-12-14 21:34:15', ended: true },
      { key: 'a2', kind: 'alarm', type: '002', typeName: '断电', start: '2026-12-14 21:36:20', end: '2026-12-14 21:38:50', ended: true },
      { key: 'a1', kind: 'alarm', type: '001', typeName: '无风', start: '2026-12-14 21:36:20', end: '2026-12-14 21:38:50', ended: true },
      { key: 'f1', kind: 'fault', type: '004', typeName: '断线', start: '2026-12-14 21:40:30', end: '2026-12-14 21:41:40', ended: true },
      { key: 's2', kind: 'alarm', type: '002', typeName: '断电', start: '2026-12-14 21:45:00', end: '2026-12-14 21:45:14', ended: true },
      { key: 's1', kind: 'alarm', type: '001', typeName: '无风', start: '2026-12-14 21:45:00', end: '2026-12-14 21:45:14', ended: true },
    ], '2026-12-14 21:50:00')
    expect(merged).toHaveLength(4)
    expect(merged[0].label).toBe('标校 ×2')
    expect(merged[1].label).toBe('无风 · 断电')
    expect(merged[2].label).toBe('断线')
    expect(merged[3].label).toBe('无风 · 断电 (14秒)')
    expect(formatAlarmTag('风门', '开')).toBe('风门开')
    expect(formatAlarmTag('风筒', '无风')).toBe('风筒无风')
    expect(formatAlarmTag('烟雾', '有烟雾')).toBe('有烟雾')
    expect(formatAlarmTag('设备开停', '停')).toBe('设备停机')
  })

  it('switchStateLabel 与 switchStateInfo 按国家标准 B.2 返回风筒/烟雾/局扇等文字', () => {
    expect(switchStateLabel('1003', 1)).toBe('有风')
    expect(switchStateLabel('1003', 0)).toBe('无风')
    expect(switchStateInfo('1003').alarmVal).toBe(0)
    expect(switchStateLabel('1008', 1)).toBe('有烟雾')
    expect(switchStateLabel('1008', 0)).toBe('无烟雾')
    expect(switchStateLabel('4002', 2)).toBe('直流供电')
  })

  it('findBandsNearTime 能在鼠标悬停时命中持续仅几秒的窄断线色带', () => {
    const faultBands = [{ kind: 'fault', typeName: '断线', start: '2026-12-14 21:29:40', end: '2026-12-14 21:29:46' }]
    const hits = findBandsNearTime(faultBands, parseWallMs('2026-12-14 21:29:50'), parseWallMs('2026-12-14 22:00:00'))
    expect(hits).toHaveLength(1)
    expect(hits[0].typeName).toBe('断线')
  })
})
