import { afterEach, test, expect, vi } from 'vitest'
import { preference, remember } from '../src/utils/preferences'

afterEach(() => vi.unstubAllGlobals())

test('读取受限或写入失败时仍可执行页面操作', () => {
  const denied = () => { throw new Error('disabled') }
  vi.stubGlobal('localStorage', { getItem:denied, setItem:denied })
  expect(preference('setting')).toBeNull()
  expect(() => remember('setting','off')).not.toThrow()
})

test('允许保存时各设置分别记忆', () => {
  const values = new Map()
  vi.stubGlobal('localStorage', { getItem:k => values.get(k) ?? null, setItem:(k,v) => values.set(k,v) })
  remember('aqjk-sound-demo','off')
  expect(preference('aqjk-sound-demo')).toBe('off')
  expect(preference('aqjk-sound')).toBeNull()
})
