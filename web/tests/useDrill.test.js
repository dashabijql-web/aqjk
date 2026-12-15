import { describe, it, expect } from 'vitest'
import { useDrill } from '../src/composables/useDrill'

describe('useDrill single-layer Command Deck state machine', () => {
  it('opens mine overview, toggles to points, and steps back cleanly via back()', () => {
    const d = useDrill()
    expect(d.open.value).toBe(false)

    d.openMine('620823009201', '新安')
    expect(d.open.value).toBe(true)
    expect(d.current.value.view).toBe('mine')
    expect(d.current.value.mode).toBe('overview')
    expect(d.lastMineCode.value).toBe('620823009201')

    d.setMineMode('points', '0004')
    expect(d.current.value.mode).toBe('points')
    expect(d.current.value.filterType).toBe('0004')

    // back() from points returns to mine overview rather than closing deck
    d.back()
    expect(d.open.value).toBe(true)
    expect(d.current.value.mode).toBe('overview')

    // second back() closes deck while preserving lastMineCode for 30s patrol hold
    d.back()
    expect(d.open.value).toBe(false)
    expect(d.lastMineCode.value).toBe('620823009201')
  })

  it('pushes history on top of mine or alarms and replaces in place when switching sensors', () => {
    const d = useDrill()
    d.openAlarms({ mineCode: '620823009201' })
    expect(d.stack.value).toHaveLength(1)

    d.openHistory({ mineCode: '620823009201', mineName: '新安', sensor: '62082300920101MN000401', address: '回风CO' })
    expect(d.stack.value).toHaveLength(2)
    expect(d.current.value.view).toBe('history')

    // opening another sensor replaces the top history frame instead of growing stack infinitely
    d.openHistory({ mineCode: '620823009201', mineName: '新安', sensor: '62082300920101MN000102', address: '采面甲烷' })
    expect(d.stack.value).toHaveLength(2)
    expect(d.current.value.sensor).toBe('62082300920101MN000102')

    d.back()
    expect(d.current.value.view).toBe('alarms')
  })

  it('preserves alarm center 2x2 tab and filters via patchCurrent across history drill-down and back()', () => {
    const d = useDrill()
    d.openAlarms()
    const origId = d.current.value.id
    d.patchCurrent({ tab: 'analytics', scopeKey: 'mine:620823009202', timePreset: '7d' })
    expect(d.current.value.id).toBe(origId)

    d.openHistory({ mineCode: '620823009202', mineName: '百贯沟', sensor: 'S1', address: '2513CO' })
    expect(d.current.value.view).toBe('history')

    d.back()
    expect(d.current.value.view).toBe('alarms')
    expect(d.current.value.id).toBe(origId)
    expect(d.current.value.tab).toBe('analytics')
    expect(d.current.value.scopeKey).toBe('mine:620823009202')
    expect(d.current.value.timePreset).toBe('7d')
  })

  it('clears brief unread dot on open and prioritizes closing brief on back()', () => {
    const d = useDrill()
    expect(d.briefUnread.value).toBe(true)
    d.openMine('141026014453', '玉华')
    d.openBrief()
    expect(d.briefOpen.value).toBe(true)
    expect(d.briefUnread.value).toBe(false)

    // Esc/back closes Brief first without losing underlying Command Deck state
    d.back()
    expect(d.briefOpen.value).toBe(false)
    expect(d.open.value).toBe(true)
    expect(d.current.value.mineCode).toBe('141026014453')
  })

  it('navigates directly via breadcrumbs', () => {
    const d = useDrill()
    d.openMine('620823009201', '新安')
    d.openHistory({ mineCode: '620823009201', sensor: 'S1', address: '点1' })
    d.goBreadcrumb(0)
    expect(d.stack.value).toHaveLength(1)
    expect(d.current.value.view).toBe('mine')

    d.goBreadcrumb(-1)
    expect(d.open.value).toBe(false)
  })

  it('opens fan dual-stop deck, pushes sensor history, and steps back to fans view', () => {
    const d = useDrill()
    d.openFans({ mineCode: '652923019551', kind: 'LOCAL', days: 7 })
    expect(d.open.value).toBe(true)
    expect(d.current.value.view).toBe('fans')
    expect(d.current.value.mineCode).toBe('652923019551')
    expect(d.current.value.kind).toBe('LOCAL')

    d.openHistory({ mineCode: '652923019551', mineName: '天山俄矿', sensor: 'S_FAN', address: '72103材料道' })
    expect(d.stack.value).toHaveLength(2)
    expect(d.current.value.view).toBe('history')

    d.back()
    expect(d.current.value.view).toBe('fans')
    expect(d.current.value.kind).toBe('LOCAL')
  })
})
