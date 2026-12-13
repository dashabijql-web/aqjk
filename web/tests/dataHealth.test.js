import { ref } from 'vue'
import { expect, test } from 'vitest'
import { partState, dbHealth, useDataHealth } from '../src/composables/useDataHealth'

const at = time => `2026-12-12 ${time}`
const now = new Date('2026-12-12T12:00:00+08:00').getTime()
const loaded = (time, failsInRow = 0) => ({ loaded: true, okAt: at(time), failsInRow })

test.each([
  [null, 59, 'loading'],
  [{ loaded: false, failsInRow: 0 }, 60, 'down'],
  [{ loaded: false, failsInRow: 1 }, 1, 'down'],
  [loaded('11:58:31', 2), 100, 'ok'],
  [loaded('11:59:59', 3), 100, 'stale'],
  [loaded('11:58:30'), 100, 'stale'],
  [loaded('11:55:01'), 300, 'stale'],
  [loaded('11:55:00'), 300, 'down'],
])('启动与滞后边界 %j，开机 %i 秒 → %s', (part, up, expected) => {
  expect(partState(part, now, up)).toBe(expected)
})

test('实时滞后、报警中断时，各自保留自己的时间和状态', () => {
  const db = dbHealth({ realtime: loaded('11:57:00'), alarms: loaded('11:54:00') }, now, 600)
  expect(db).toMatchObject({ state: 'down', scope: 'all', label: '停 11:54',
    rtP: { frozen: true, label: '滞后 3 分' }, alP: { frozen: true, label: '停 11:54' } })
})

test('统计滞后或对账失败不影响主屏状态', () => {
  const ok = loaded('12:00:00')
  const db = dbHealth({ realtime: ok, alarms: ok, stats: loaded('11:45:00'), reconcile: loaded('11:59:59', 4) }, now, 600)
  expect(db).toMatchObject({ state: 'ok', stats: 'stale', recon: true })
})

test('受限账号只见对应片区，报警未载入不影响实时数，恢复后撤掉提示', () => {
  const data = ref({ serverTime: at('12:00:00'), startedAt: at('11:00:00'),
    health: [{ key: 'sg', name: '陕甘库', dataTime: at('11:59:52'), realtime: loaded('11:59:59'), alarms: null }],
    mines: [{ db: 'sg', region: 'xz', status: 'unknown', lastTime: at('11:59:50') }],
    regions: [{ key: 'xz', online: 1, alarmToday: null, alarmNow: null }] })
  const h = useDataHealth(data, () => true)
  expect(h.top.value.text).toBe('数据中断')
  expect(h.top.value.title).not.toContain('陕甘')
  expect(h.view.value.mines[0]).toMatchObject({ dbOffset: 8000, dq: { rtKnown: true, rtFrozen: false } })
  expect(h.notIn('rt')).toEqual([])
  for (const k of ['al', 'live']) expect(h.notIn(k)).toEqual([{ key: 'xz', short: '徐州', empty: true, state: 'down', label: '中断' }])
  data.value.health[0].alarms = loaded('12:00:00')
  data.value.mines[0].status = 'normal'
  Object.assign(data.value.regions[0], { alarmToday: 0, alarmNow: 0 })
  expect(h.top.value).toBeNull()
  expect(h.notIn('live')).toEqual([])
})
