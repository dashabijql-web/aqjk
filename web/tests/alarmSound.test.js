import { createRenderer, nextTick, ref, shallowRef } from 'vue'
import { afterAll, afterEach, beforeEach, expect, test, vi } from 'vitest'
import { alarmTone, speakAlarm, speakStat, stopSpeak } from '../src/utils/sound'
import { useAlarmMoment } from '../src/composables/useAlarmMoment'
import { keyOf, makeBaseline } from '../src/composables/alarmBaseline'

vi.mock('../src/utils/sound', () => ({
  alarmTone: vi.fn(() => true), speakAlarm: vi.fn(), speakStat: vi.fn(async () => ({ ok: true })),
  preloadAlarm: vi.fn(), stopTone: vi.fn(), stopSpeak: vi.fn(),
}))
vi.stubGlobal('location', { search: '' })
const { useAlarmSound, worse } = await import('../src/composables/useAlarmSound')
afterAll(() => vi.unstubAllGlobals())

const alarm = { id: 'RT|A|1', type: '001', ongoing: true, gas: 'co', value: 120, mineCode: 'M' }
const mines = [{ code: 'M', db: 'sg' }]
const snapshot = (alarms, loaded = true) => ({ mines, alarms, health: [{ key: 'sg', realtime: { loaded }, alarms: { loaded } }] })

// 用真实的 Vue 生命周期和响应式更新，替换声音输出和计时器，不依赖浏览器或音箱。
const renderer = createRenderer({ createComment: () => ({}), insert() {}, remove() {}, parentNode() {}, nextSibling() {} })
let app
function mount(alarms = []) {
  const data = shallowRef(snapshot(alarms))
  const enabled = ref(true)
  let sound
  app = renderer.createApp({ setup() {
    sound = useAlarmSound(data, () => enabled.value)
    return () => null
  } })
  app.mount({})
  return { sound, enabled, async refresh(list, loaded) { data.value = snapshot(list, loaded); await nextTick() } }
}

beforeEach(() => vi.useFakeTimers())
afterEach(() => {
  app?.unmount()
  app = null
  vi.useRealTimers()
  vi.clearAllMocks()
})

test.each([
  ['co', 120, 143, false], ['co', 120, 144, true],
  ['co', 30, 60, true], ['co', 50, 99, false],
  ['ch4', 1.25, 1.49, false], ['ch4', 1.25, 1.5, true],
  ['ch4', null, 2, false], ['ch4', 1, null, false],
])('%s 静音时 %s，现值 %s，是否唤醒 %s', (gas, initial, value, expected) => {
  expect(worse({ gas, value }, { value: initial })).toBe(expected)
  expect(worse({ gas, value, readingLost: true }, { value: initial })).toBe(false)
})

test('同一测点相同类型防抖，不吞其他测点或其他报警类型', () => {
  expect(keyOf(alarm)).toBe(keyOf({ ...alarm, id: 'A|001|2' }))
  expect(keyOf(alarm)).not.toBe(keyOf({ ...alarm, id: 'RT|B|1' }))
  expect(keyOf(alarm)).not.toBe(keyOf({ ...alarm, type: '003' }))
})

test('迟到的库首次载入只报新报警；断后恢复不丢期间新增的报警', () => {
  const split = makeBaseline()
  const packet = (time, okAt) => ({ mines, serverTime: `2026-12-12 ${time}`, health: [
    { key: 'sg', alarms: { loaded: !!okAt, okAt: okAt && `2026-12-12 ${okAt}` } },
  ] })
  split(packet('11:59:55'), [])
  const old = { ...alarm, start: '2026-12-12 11:57:59' }
  const recent = { ...alarm, id: 'RT|B|1', start: '2026-12-12 11:59:05' }
  const first = split(packet('12:00:00', '12:00:00'), [old, recent])
  expect(first.quiet).toEqual([old])
  expect(first.loud).toEqual([recent])
  split(packet('12:03:00', '12:00:00'), [])
  const during = { ...alarm, id: 'RT|C|1', start: '2026-12-12 12:00:15' }
  const back = split(packet('12:03:10', '12:03:09'), [during])
  expect(back.recovered.has('sg')).toBe(true)
  expect(back.loud).toEqual([during])
})

test('新报警响两轮，三分钟后再提醒，解除后不再响', async () => {
  const { refresh } = mount()
  await refresh([alarm])
  expect(alarmTone).toHaveBeenCalledTimes(1)
  await vi.advanceTimersByTimeAsync(1799)
  expect(speakAlarm).not.toHaveBeenCalled()
  await vi.advanceTimersByTimeAsync(4801)
  expect(speakAlarm).toHaveBeenCalledTimes(2)
  await vi.advanceTimersByTimeAsync(179999)
  expect(alarmTone).toHaveBeenCalledTimes(2)
  await vi.advanceTimersByTimeAsync(3000)
  expect(speakAlarm).toHaveBeenCalledTimes(3)
  await refresh([])
  await vi.advanceTimersByTimeAsync(185000)
  expect(alarmTone).toHaveBeenCalledTimes(3)
})

test('库重启、矿上记录替换平台记录仍静音；恶化时马上唤醒', async () => {
  const { sound, refresh } = mount([alarm])
  sound.snooze()
  await refresh([], false)
  const official = { ...alarm, id: 'A|001|1', mergedFromId: alarm.id, value: 143 }
  await refresh([official])
  expect(sound.isRinging(official.id)).toBe(false)
  expect(alarmTone).not.toHaveBeenCalled()
  await refresh([{ ...official, value: 144 }])
  expect(sound.isRinging(official.id)).toBe(true)
  expect(alarmTone).toHaveBeenCalledOnce()
})

test('静音只影响当前报警，十分钟到期恢复', async () => {
  const { sound, refresh } = mount([alarm])
  sound.snooze()
  expect(sound.snoozeLeft.value).toBe(600000)
  await refresh([alarm, { ...alarm, id: 'RT|B|2' }])
  expect(sound.ringing.value.map(a => a.id)).toEqual(['RT|B|2'])
  await vi.advanceTimersByTimeAsync(599999)
  expect(sound.isRinging(alarm.id)).toBe(false)
  await vi.advanceTimersByTimeAsync(1)
  expect(sound.isRinging(alarm.id)).toBe(true)
})

test('补检只念一次；总开关能取消正在等待的播报', async () => {
  const { sound, enabled, refresh } = mount()
  sound.sayOnce([{ ...alarm, ongoing: false }])
  await nextTick()
  expect(speakStat).toHaveBeenCalledOnce()
  expect(alarmTone).not.toHaveBeenCalled()
  await refresh([alarm])
  expect(alarmTone).toHaveBeenCalledOnce()
  enabled.value = false
  await nextTick()
  expect(stopSpeak).toHaveBeenCalledOnce()
  await vi.advanceTimersByTimeAsync(10000)
  expect(speakAlarm).not.toHaveBeenCalled()
})

test('整包替换刷新横幅读数，矿报接替不重弹，恢复后关闭', async () => {
  const data = shallowRef(null)
  const onStart = vi.fn()
  let banner
  app = renderer.createApp({ setup() {
    banner = useAlarmMoment(data, { seconds: () => 8, operating: () => false, onStart })
    return () => null
  } })
  app.mount({})
  async function publish(...alarms) {
    data.value = Object.freeze(snapshot(alarms))
    await nextTick()
  }
  await publish()
  await publish(Object.freeze(alarm))
  const first = banner.moment.value
  expect(first.id).toBe(alarm.id)
  await publish({ ...alarm, id: 'A|001|later', mergedFromId: alarm.id, value: 144 })
  expect(banner.moment.value).toBe(first)
  expect(banner.alarm.value).toMatchObject({ id: 'A|001|later', value: 144 })
  expect(onStart).toHaveBeenCalledOnce()
  await publish()
  expect(banner.moment.value).toBeNull()
})
