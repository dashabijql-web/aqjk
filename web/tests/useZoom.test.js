import { describe, it, expect, beforeEach } from 'vitest'
import { useZoomSwitch } from '../src/composables/useZoom'

describe('useZoomSwitch default behavior', () => {
  const store = new Map()
  beforeEach(() => {
    store.clear()
    globalThis.localStorage = {
      getItem: (k) => (store.has(k) ? store.get(k) : null),
      setItem: (k, v) => store.set(k, String(v)),
    }
  })

  it('defaults to OFF when nothing is saved in localStorage', () => {
    const sw = useZoomSwitch()
    expect(sw.on.value).toBe(false)
  })

  it('toggles ON and persists preference to localStorage', () => {
    const sw = useZoomSwitch()
    sw.toggle()
    expect(sw.on.value).toBe(true)
    expect(store.get('aqjk-zoom')).toBe('on')
    expect(useZoomSwitch().on.value).toBe(true)
  })
})
