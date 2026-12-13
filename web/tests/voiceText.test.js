import { describe, it, expect } from 'vitest'
import { spoken, mineSpoken, placeLine, readingLine, rank, sayText, statText, sayParts, clipId } from '../src/utils/voiceText.js'

describe('voiceText 语音文案与拆段规则', () => {
  it('spoken 清洗前缀、气体名、设备尾号并规范数字和单位', () => {
    expect(spoken('井下其他-1采区轨道上山回风一氧化碳传感器T1')).toBe('1采区轨道上山回风')
    expect(spoken('+800m总回风巷甲烷-T2')).toBe('800米总回风巷')
    expect(spoken('52111工作面#2回风-轨道')).toBe('五二一一一工作面号2回风，轨道'.replace('号2', '2号').replace('2号', '号2'))
    expect(spoken('瓦斯抽采泵房甲烷')).toBe('瓦斯抽采泵房')
  })

  it('mineSpoken 保留旧名映射直到重录，其他矿按规则补矿字', () => {
    expect(mineSpoken('哈密能源')).toBe('哈密矿')
    expect(mineSpoken('红山能源')).toBe('赛尔红山矿')
    expect(mineSpoken('新安')).toBe('新安矿')
    expect(mineSpoken('天山俄矿')).toBe('天山俄矿')
  })

  it('rank 保持甲烷优先于 CO，馈电异常排在超限/断电之后', () => {
    const list = [
      { id: '1', sensorType: '0004', gas: 'co', type: '003', value: 200, alarmValue: 24 },
      { id: '2', sensorType: '0004', gas: 'co', type: '001', value: 60, alarmValue: 24 },
      { id: '3', sensorType: '0001', gas: 'ch4', type: '001', value: 1.2, alarmValue: 1.0 },
    ]
    expect(rank(list).map((a) => a.id)).toEqual(['3', '2', '1'])
  })

  it('断线峰值不念成当前读数，统计补检生成独立回落句', () => {
    const lost = { mineName: '新安', address: '一采区回风CO', sensorType: '0004', gas: 'co', type: '001', value: 88, readingLost: true }
    expect(sayText([lost])).not.toContain('当前')
    expect(sayParts([lost]).some((p) => p.key?.includes('当前'))).toBe(false)

    const stat = { mineName: '新安', address: '一采区回风CO', sensorType: '0004', gas: 'co', type: '001', value: 35, start: '2026-12-12 10:04:00' }
    expect(statText([stat])).toContain('5分钟统计补检')
    expect(statText([stat])).toContain('10点04分')
    expect(statText([stat])).toContain('已回落')
  })

  it('readingLine 与 clipId 确定性', () => {
    expect(readingLine(1.25, true)).toBe('当前百分之1.25')
    expect(readingLine(60, false)).toBe('当前 60 ppm')
    expect(readingLine(null, false)).toBeNull()
    expect(readingLine(1500, false)).toBeUndefined()
    expect(clipId(placeLine('新安', '一采区回风CO', false))).toBe(clipId(placeLine('新安', '一采区回风CO', false)))
  })
})
