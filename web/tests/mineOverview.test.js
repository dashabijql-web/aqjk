import { h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { expect, test } from 'vitest'
import MineOverview from '../src/components/a/MineOverview.vue'

const mine = { code: 'A', name: '甲矿', fullName: '甲矿全名', status: 'normal', alarmNow: 0, faultNow: 0 }
const alarm = { id: 'e1', mineCode: 'A', ongoing: true, address: '一采区回风', level: 'alarm', sensorName: '甲烷', typeName: '超限', value: 2, unit: '%' }
const render = (changes, alarms = [], props = {}) => {
  const current = { ...mine, ...changes }
  return renderToString(h(MineOverview, {
    mine: current, data: { mines: [current], alarms, updateTime: '2026-12-12 12:30:00' }, ...props,
  }))
}

test('切矿仅提供授权列表，报警按当前矿过滤，断线前读数标峰值', async () => {
  const html = await render({ status: 'alarm', alarmNow: 1 }, [
    { ...alarm, readingLost: true }, { ...alarm, id: 'e2', mineCode: 'B', address: '乙矿测点' },
  ])
  expect(html.match(/aria-pressed="true"/g)).toHaveLength(2) // 当前矿和当前气体
  expect(html).toContain('一采区回风')
  expect(html).toContain('断线前峰值')
  expect(html).not.toContain('乙矿测点')
  expect(html).not.toContain('哈密能源')
})

test('离线前未恢复的记录单列，不显示成当前正常', async () => {
  const html = await render({ status: 'offline', gasBeforeOffline: [alarm] })
  expect(html).toContain('离线前未恢复的气体报警')
  expect(html).toContain('一采区回风')
  expect(html).not.toContain('当前无进行中')
})

test('只有数据正常、可信时才能显示无报警', async () => {
  expect(await render({})).toContain('当前无进行中')
  expect(await render({ alarmNow: null, status: 'unknown' })).not.toContain('当前无进行中')
  expect(await render({ dq: { alFrozen: true } })).not.toContain('当前无进行中')
  expect(await render({}, [], { link: { kind: 'offline' } })).not.toContain('当前无进行中')
})
