import { describe, it, expect } from 'vitest'
import { ref } from 'vue'
import { partState, dbHealth, dbSentence, lagText, useDataHealth } from '../src/composables/useDataHealth.js'
import { parseTime } from '../src/utils/format.js'

const NOW = parseTime('2026-12-12 12:00:00')

describe('useDataHealth 数据新鲜度与三库隔离判定', () => {
  it('partState 正确区分载入中、正常、滞后、中断', () => {
    expect(partState({ loaded: false, failsInRow: 0 }, NOW, 20)).toBe('loading')
    expect(partState({ loaded: false, failsInRow: 1 }, NOW, 20)).toBe('down')
    expect(partState({ loaded: false, failsInRow: 0 }, NOW, 65)).toBe('down')
    expect(partState({ loaded: true, okAt: '2026-12-12 11:59:30', failsInRow: 0 }, NOW, 120)).toBe('ok')
    expect(partState({ loaded: true, okAt: '2026-12-12 11:58:20', failsInRow: 0 }, NOW, 120)).toBe('stale')
    expect(partState({ loaded: true, okAt: '2026-12-12 11:59:50', failsInRow: 3 }, NOW, 120)).toBe('stale')
    expect(partState({ loaded: true, okAt: '2026-12-12 11:54:59', failsInRow: 0 }, NOW, 120)).toBe('down')
  })

  it('lagText 至少显示 1 分', () => {
    expect(lagText(20)).toBe('滞后 1 分')
    expect(lagText(180)).toBe('滞后 3 分')
  })

  it('dbHealth 区分实时与报警各自状态，不互相误伤', () => {
    const h = dbHealth({
      key: 'sg',
      name: '陕甘库',
      dataTime: '2026-12-12 11:59:55',
      realtime: { loaded: true, okAt: '2026-12-12 11:59:55', failsInRow: 0 },
      alarms: { loaded: true, okAt: '2026-12-12 11:52:00', failsInRow: 5 },
      stats: { loaded: true, okAt: '2026-12-12 11:55:00', failsInRow: 0 },
    }, NOW, 300)

    expect(h.state).toBe('down')
    expect(h.scope).toBe('alarms')
    expect(h.rtP.frozen).toBe(false)
    expect(h.alP.frozen).toBe(true)
    expect(dbSentence(h, false)).toBe('陕甘库 报警数据中断 · 停在 11:52')
    expect(dbSentence(h, true)).toBe('报警数据中断 · 停在 11:52')
  })

  it('useDataHealth 正确生成顶栏摘要与 notIn 片区清单，受限账号不漏库名', () => {
    const payload = ref({
      serverTime: '2026-12-12 12:00:00',
      startedAt: '2026-12-12 11:00:00',
      updateTime: '2026-12-12 12:00:00',
      health: [
        {
          key: 'xj',
          name: '新疆库',
          dataTime: '2026-12-12 11:59:55',
          realtime: { loaded: true, okAt: '2026-12-12 11:59:55', failsInRow: 0 },
          alarms: { loaded: true, okAt: '2026-12-12 11:59:55', failsInRow: 0 },
          stats: { loaded: true, okAt: '2026-12-12 11:58:00', failsInRow: 0 },
        },
        {
          key: 'sg',
          name: '陕甘库',
          dataTime: '2026-12-12 11:54:00',
          realtime: { loaded: true, okAt: '2026-12-12 11:54:00', failsInRow: 4 },
          alarms: { loaded: true, okAt: '2026-12-12 11:54:00', failsInRow: 4 },
          stats: { loaded: true, okAt: '2026-12-12 11:50:00', failsInRow: 0 },
        },
      ],
      mines: [
        { code: '652201028630', name: '哈密能源', region: 'xj', db: 'xj', status: 'normal', lastTime: '2026-12-12 11:59:50' },
        { code: '620823009201', name: '新安', region: 'sg', db: 'sg', status: 'normal', lastTime: '2026-12-12 11:53:50' },
      ],
      regions: [
        { key: 'xj', name: '新疆片区', online: 1, total: 1, alarmNow: 0, alarmToday: 2 },
        { key: 'sg', name: '陕甘片区', online: 1, total: 1, alarmNow: 0, alarmToday: 3 },
      ],
    })

    const full = useDataHealth(payload, () => false)
    expect(full.top.value?.text).toBe('陕甘库中断')
    expect(full.notIn('rt').map((x) => x.key)).toEqual(['sg'])

    const limited = useDataHealth(payload, () => true)
    expect(limited.top.value?.text).toBe('数据中断')
    expect(limited.top.value?.title).not.toContain('陕甘库')
  })
})
