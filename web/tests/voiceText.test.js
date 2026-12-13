import { expect, test } from 'vitest'
import { isGasAlert } from '../src/config/dict'
import { mineSpoken, rank, readingLine, sayParts, sayText, spoken, statText } from '../src/utils/voiceText'

const co = { mineName: '新安', address: '井下其他-一采区回风CO', gas: 'co', type: '001', value: 35 }

test('优先采用后端的气体分类，明确的 null 不按 0044 猜成甲烷', () => {
  const alarm = { sensorType: '0044', type: '001' }
  expect(isGasAlert(alarm)).toBe(true)
  expect(isGasAlert({ ...alarm, gas: null })).toBe(false)
  expect(isGasAlert({ ...alarm, gas: 'ch4' })).toBe(true)
})

test('位置保留地名、负标高，编号逐位读，设备尾号不读', () => {
  expect(spoken('井下其他-瓦斯抽采泵房-回风甲烷T1')).toBe('瓦斯抽采泵房，回风')
  expect(spoken('-500m52111工作面无线甲烷')).toBe('负500米五二一一一工作面')
})

test('断线前峰值不能念成当前读数，演示数据两种播法都声明', () => {
  const lost = { ...co, readingLost: true }
  expect(sayText([lost], true)).toBe('演示数据，注意，新安矿，一采区回风，一氧化碳超限。')
  expect(sayParts([lost], true).map(p => p.key)).toEqual(['演示数据', '注意', '新安矿，一采区回风，一氧化碳超限'])
})

test.each([
  ['哈密能源', '哈密矿', '220储煤井'],
  ['红山能源', '赛尔红山矿', '地面东煤仓'],
])('%s 本机语音、统计补检读新名，离线包的位置和通用句仍命中旧录音', (mineName, old, address) => {
  const alarms = [{ ...co, gas: 'ch4', mineName, address: `${address}甲烷`, value: 1.1 }]
  expect(mineSpoken(mineName)).toBe(mineName)
  expect(sayText(alarms)).toContain(`${mineName}，${address}，甲烷超限`)
  expect(statText(alarms)).toContain(`${mineName}，${address}，甲烷曾超限`)
  expect(sayParts(alarms)[1]).toMatchObject({ key: `${old}，${address}，甲烷超限`, alt: `${old}，一处甲烷测点超限` })
})

test.each([['002', '断电'], ['003', '馈电异常']])('%s 不能降级成语音包里的超限', (type, typeName) => {
  const alarm = { ...co, type, typeName }
  expect(sayText([alarm])).toContain('一氧化碳' + typeName)
  expect(sayParts([alarm])[1].key).toBeNull()
})

test('统计补检说清已回落和峰值时间', () => {
  expect(statText([{ ...co, start: '2026-12-12 10:04:11' }])).toBe('提示，5分钟统计补检，新安矿，一采区回风，一氧化碳曾超限，最高 35 ppm，10点04分，已回落。')
})

test('先排气体和类型，再排超限倍数；只报前三处，其余汇总', () => {
  const ch4 = { ...co, gas: 'ch4', value: 1.1 }
  const high = { ...co, value: 289, alarmValue: 24 }
  const feed = { ...ch4, type: '003', typeName: '馈电异常' }
  const list = [co, feed, high, ch4]
  expect(rank(list)).toEqual([ch4, high, co, feed])
  expect(sayText(list)).not.toContain('馈电异常')
  expect(sayParts(list).at(-1).key).toBe('另有1处')
})

test('语音包区分缺读数、零值和超出录音范围', () => {
  expect(readingLine(null, true)).toBeNull()
  expect(readingLine('0', true)).toBe('当前百分之0')
  expect(readingLine(1000, false)).toBe('当前 1000 ppm')
  expect(readingLine(1001, false)).toBeUndefined()
})
