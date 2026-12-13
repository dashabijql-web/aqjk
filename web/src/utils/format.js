// 接口返回北京时间，无时区后缀。统一按东八区计算，避免客户端夏令时吃掉或重复一个小时。
const CHINA_OFFSET = 8 * 3600000
export function parseTime(s) {
  return s ? Date.parse(s.replace(' ', 'T') + '+08:00') : NaN
}

export const stamp = ms => new Date(ms + CHINA_OFFSET).toISOString().slice(0, 19).replace('T', ' ')

export function screenClock(ms) {
  const text = stamp(ms)
  const weekday = new Date(ms + CHINA_OFFSET).getUTCDay()
  return { date: `${text.slice(0, 10)} 星期${'日一二三四五六'[weekday]}`, time: text.slice(11) }
}

export function trendHour(updateTime, hoursAgo) {
  const hour = Number(updateTime?.slice(11, 13)) - hoursAgo
  if (!Number.isFinite(hour)) return '—'
  return (hour < 0 ? '昨天 ' : '') + String((hour + 24) % 24).padStart(2, '0')
}

// 多久以前：8秒前 / 3分钟前 / 2小时前 / 90天前
export function ago(s, now = Date.now()) {
  const t = parseTime(s)
  if (!Number.isFinite(t) || !Number.isFinite(now)) return '—' // 没有时间（没取到，A6）：不写"NaN天前"
  const sec = Math.max(0, Math.round((now - t) / 1000))
  if (sec < 60) return `${sec}秒前`
  if (sec < 3600) return `${Math.floor(sec / 60)}分钟前`
  if (sec < 86400) return `${Math.floor(sec / 3600)}小时前`
  return `${Math.floor(sec / 86400)}天前`
}

// 持续时长：45秒 / 6分12秒 / 1时05分
export function duration(sec) {
  if (sec == null || sec < 0) return ''
  if (sec < 60) return `${sec}秒`
  if (sec < 3600) return `${Math.floor(sec / 60)}分${String(sec % 60).padStart(2, '0')}秒`
  return `${Math.floor(sec / 3600)}时${String(Math.floor((sec % 3600) / 60)).padStart(2, '0')}分`
}

export function hhmmss(s) {
  return s ? s.slice(11, 19) : ''
}
