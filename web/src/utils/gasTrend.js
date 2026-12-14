// 气体峰值曲线共用的纯函数。首页巡视卡和单矿页必须使用同一套风险优先口径。

export function peakForIndex(gas, index) {
  const peak = gas?.peaks?.find(p => Number(p.hour) === Number(index))
  if (!peak || !(peak.sensorCode || peak.code || peak.sensor)) return null
  return {
    code: peak.sensorCode || peak.code || peak.sensor,
    address: peak.address || '',
    at: peak.time || '',
  }
}

export function gasHasAlarm(gas) {
  if (!gas) return false
  if (Number(gas.alarm24h) > 0) return true
  const alarm = Number(gas.alarm)
  return alarm > 0 && (gas.trend || []).some(value => value != null && Number(value) >= alarm)
}

export function defaultGas({ ch4, co } = {}) {
  if (gasHasAlarm(ch4)) return 'ch4'
  if (gasHasAlarm(co)) return 'co'
  if (!(Number(ch4?.at) > 0) && Number(co?.at) >= 5) return 'co'
  return 'ch4'
}

export function gasTrendIndex(chart, event) {
  if (!chart || !event) return -1
  const point = [event.offsetX, event.offsetY]
  if (typeof chart.containPixel === 'function' && !chart.containPixel({ gridIndex: 0 }, point)) return -1
  const converted = chart.convertFromPixel?.({ xAxisIndex: 0 }, point)
  const raw = Array.isArray(converted) ? converted[0] : converted
  const index = Number(raw)
  return Number.isFinite(index) ? Math.max(0, Math.round(index)) : -1
}

