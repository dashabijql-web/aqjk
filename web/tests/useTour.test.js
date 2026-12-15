import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { useTour, TOUR_STEPS } from '../src/composables/useTour'

function createMemStorage() {
  const map = new Map()
  return {
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => map.set(k, String(v)),
    removeItem: (k) => map.delete(k),
  }
}

describe('useTour onboarding spotlight state machine', () => {
  beforeEach(() => { vi.useFakeTimers() })
  afterEach(() => { vi.useRealTimers() })

  it('shows 10s gentle bubble only once on first visit and never forces fullscreen overlay', () => {
    const storage = createMemStorage()
    const t1 = useTour({ storage, userKey: () => 'xkjt', bubbleDurationMs: 10000 })

    expect(t1.active.value).toBe(false)
    expect(t1.bubbleVisible.value).toBe(false)

    t1.onStageReady()
    expect(t1.active.value).toBe(false) // never auto-opens fullscreen mask
    expect(t1.bubbleVisible.value).toBe(true)

    vi.advanceTimersByTime(10000)
    expect(t1.bubbleVisible.value).toBe(false)

    // Second visit: never shows bubble again
    const t2 = useTour({ storage, userKey: () => 'xkjt' })
    t2.onStageReady()
    expect(t2.bubbleVisible.value).toBe(false)
    expect(t2.active.value).toBe(false)
  })

  it('steps through all 6 cards and supports pro-user hiding topbar button while allowing reopen', () => {
    const storage = createMemStorage()
    const t = useTour({ storage, userKey: () => 'xkjt' })

    t.start()
    expect(t.active.value).toBe(true)
    expect(t.stepIndex.value).toBe(0)
    expect(t.isFirst.value).toBe(true)

    for (let i = 0; i < TOUR_STEPS.length - 1; i++) t.next()
    expect(t.isLast.value).toBe(true)
    expect(t.currentStep.value.id).toBe('magnifier')

    t.prev()
    expect(t.stepIndex.value).toBe(TOUR_STEPS.length - 2)
    t.next()

    // Pro user finishes and chooses to hide topbar "?" button
    t.finish({ hideBtn: true })
    expect(t.active.value).toBe(false)
    expect(t.done.value).toBe(true)
    expect(t.hideTopBtn.value).toBe(true)

    // Reload preserves hidden button and zero nagging, yet account menu can still start()
    const reloaded = useTour({ storage, userKey: () => 'xkjt' })
    expect(reloaded.hideTopBtn.value).toBe(true)
    reloaded.onStageReady()
    expect(reloaded.bubbleVisible.value).toBe(false)
    reloaded.start()
    expect(reloaded.active.value).toBe(true)
  })

  it('stays completely silent in quiet mode and yields immediately on high-risk alarm', () => {
    const storage = createMemStorage()
    const t = useTour({ storage, userKey: () => 'xkjt' })

    t.onStageReady({ quiet: true })
    expect(t.bubbleVisible.value).toBe(false)

    t.start()
    expect(t.active.value).toBe(true)
    t.interruptForAlarm()
    expect(t.active.value).toBe(false)
    expect(t.bubbleVisible.value).toBe(false)
  })
})
