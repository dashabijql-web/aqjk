import { expect, test } from 'vitest'
import { ago, parseTime, screenClock, stamp, trendHour } from '../src/utils/format'

test('服务器与浏览器跨日，日期星期和业务时钟一起过零点', () => {
  const ms = Date.parse('2026-12-12T08:00:00-08:00')
  expect(screenClock(ms - 1)).toEqual({ date: '2026-12-12 星期六', time: '23:59:59' })
  expect(screenClock(ms)).toEqual({ date: '2026-12-13 星期日', time: '00:00:00' })
  expect(parseTime(stamp(ms))).toBe(ms)
})

test('美西夏令时跳时和回拨都不改变上报时刻及经过时长', () => {
  for (const day of ['2026-03-08', '2026-11-01']) {
    const now = parseTime(`${day} 03:30:00`)
    expect(ago(`${day} 01:30:00`, now)).toBe('2小时前')
    expect(stamp(now - 3600000)).toBe(`${day} 02:30:00`)
    expect(trendHour(`${day} 03:30:00`, 1)).toBe('02')
    expect(trendHour(`${day} 03:30:00`, 4)).toBe('昨天 23')
  }
})
