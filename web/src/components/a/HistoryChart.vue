<template><div ref="el" class="history-chart" /></template>
<script setup>
import { ref, watch } from 'vue'
import { useChart, tooltipStyle } from '../../utils/echarts'
import { tick, stamp, unitKey } from '../../utils/history'
import { unitText } from '../../utils/alarmText'
import { duration } from '../../utils/format'

const props = defineProps({ views: Array, colors: Array, hideCal: Boolean, full: Boolean, recover: Boolean, zoomed: Boolean, trial: Object })
const el = ref(null)
const eventColor = { ALARM: '#ff455e26', FAULT: '#ffad4626', INFO: '#95b5db26', WARN: '#ffdc7121' }
function option() {
  const primary = props.views[0]
  const p = primary.point
  const lo = tick(primary.from), hi = tick(primary.to)
  const analog = props.views.filter(v => v.point.analog)
  const switches = props.views.filter(v => !v.point.analog)
  const units = [...new Set(analog.map(v => unitKey(v.point)))]
  const grid = [], xAxis = [], yAxis = [], series = []
  const bottom = switches.length && analog.length ? 113 : 46
  const main = { left: 87, right: units.length > 1 ? 85 : 42, top: 30, bottom }
  function axis(index, labels) {
    return { gridIndex: index, type: 'time', min: lo, max: hi, boundaryGap: [0, 0], splitNumber: 10,
      axisLabel: { show: labels, hideOverlap: true, color: '#91b4d7', fontSize: 15, formatter: t => stamp(t).slice(hi - lo > 86400000 ? 5 : 11, 16) },
      axisLine: { show: true, lineStyle: { color: '#264665' } }, axisTick: { show: false } }
  }
  if (analog.length) {
    grid.push(main)
    xAxis.push(axis(0, !switches.length))
    units.forEach((u, i) => yAxis.push({ type: 'value', gridIndex: 0, scale: true, splitNumber: 5, position: i ? 'right' : 'left',
      name: unitText(u), nameTextStyle: { color: '#a1bcda', fontSize: 15 }, axisLabel: { color: '#aac6e2', fontSize: 15, formatter: v => String(+v.toFixed(5)) },
      splitLine: { show: !i, lineStyle: { color: '#173653', type: 'dashed' } } }))
  }
  for (const [i, v] of switches.entries()) {
    const idx = grid.length
    const height = (analog.length ? 62 : 320) / switches.length
    grid.push({ left: main.left, right: main.right, bottom: 43 + height * (switches.length - 1 - i), height: height - 4 })
    xAxis.push(axis(idx, i === switches.length - 1))
    yAxis.push({ gridIndex: idx, type: 'value', min: -.2, max: x => Math.max(1, x.max) + .2, splitLine: { show: false },
      axisLabel: { show: false }, name: `测点 ${props.views.indexOf(v) + 1}`, nameLocation: 'center', nameRotate: 0, nameGap: 41,
      nameTextStyle: { color: props.colors[props.views.indexOf(v)], fontSize: 15 } })
  }
  const guides = [[p.alarmMax, '报警', '#ff814f'], [p.alarmMin, '下限', '#ff814f'], [p.cutoffMax, '断电', '#e63e55'],
    [props.recover && primary.recoverMax, '复电', '#42dbaa']].filter(([n]) => n > 0)
  if (p.analog && (props.full || !props.zoomed)) {
    yAxis[0].max = v => Math.max(v.max, ...guides.map(g => g[0])) * 1.08 || 1
    yAxis[0].min = v => Math.min(v.min, ...guides.map(g => g[0]), 0)
  }
  props.views.forEach((view, index) => {
    const { point, series: src, events } = view
    const color = props.colors[index]
    const sw = !point.analog
    const xAxisIndex = sw ? (analog.length ? 1 : 0) + switches.indexOf(view) : 0
    const yAxisIndex = sw ? units.length + switches.indexOf(view) : units.indexOf(unitKey(point))
    const data = [], floor = [], band = []
    const spans = events.map(e => ({ ...e, a: tick(e.start), b: e.end ? tick(e.end) : e.ongoing ? hi : tick(e.start) }))
    const blocks = spans.filter(e => e.level === 'FAULT' || (props.hideCal && e.type === '007')).sort((a, b) => a.a - b.a)
    const masks = []
    for (const e of blocks) {
      const last = masks.at(-1)
      if (last && e.a <= last.b) last.b = Math.max(last.b, e.b)
      else masks.push({ a:e.a, b:e.b })
    }
    const rows = src.plot ? src.plot.map(i => src.rows[i]) : src.rows
    let prior, maskIndex = 0
    function push(t, v, r) {
      data.push({ value: [t, v], row: r })
      floor.push([t, v == null ? null : r?.min ?? null])
      band.push([t, v == null || r?.min == null ? null : v - r.min])
    }
    for (const r of rows) {
      const t = tick(r.time)
      const prev = prior ? tick(prior.until || prior.time) : t
      while (maskIndex < masks.length && masks[maskIndex].b < prev) maskIndex++
      const mask = masks[maskIndex]
      const hit = mask && mask.a <= t && mask.b >= prev
      while (maskIndex < masks.length && masks[maskIndex].b < t) maskIndex++
      const inside = masks[maskIndex]?.a <= t
      if (prior && (prior.segment !== r.segment || hit)) push((prev + t) / 2, null)
      const hidden = r.missing || (props.hideCal && r.calibration) || inside
      push(t, hidden ? null : r.value, r)
      if (sw && r.until && r.until !== r.time) push(tick(r.until), hidden ? null : r.value, r)
      prior = r
    }
    const line = { type: 'line', name: `${index + 1} · ${point.address || point.name}`, xAxisIndex, yAxisIndex, color, data,
      showSymbol: data.length < 75, symbol: 'circle', symbolSize: 5, connectNulls: false, step: sw ? 'end' : false,
      lineStyle: { width: index ? 2 : 2.6, shadowColor: `${color}44`, shadowBlur: 7 }, z: 5 }
    if (!index) {
      line.markArea = { silent: false, data: spans.map(e => [{ xAxis: Math.max(lo, e.a), itemStyle: { color: eventColor[e.level] || '#8daae122' },
        tooltip: { formatter: () => eventInfo(e) } }, { xAxis: Math.min(hi, Math.max(e.b, e.a + (hi - lo) / 900)) }]) }
      if (!sw && (!props.zoomed || props.full)) line.markLine = { symbol: 'none', silent: true, data: guides.map(([yAxis, label, c]) => ({
        yAxis, lineStyle: { color: c, type: label === '断电' ? 'solid' : 'dashed', width: 1.6 },
        label: { formatter: `${label} ${yAxis}`, color: c, position: 'insideEndTop', fontSize: 14 } })) }
      const trial = props.trial
      if (trial && trial.sensorCode === point.code && tick(trial.time) >= lo && tick(trial.time) < hi) {
        line.markLine ??= { symbol:'none', silent:true, data:[] }
        const label = { A:'原始突升', STAT:'统计极值时刻', B:'统计峰值时刻', C:'持续变化起点', FAN_GAS:'局扇矿报' }[trial.kind]
        line.markLine.data.push({ xAxis:tick(trial.time), lineStyle:{color:'#96c7ff',type:'dashed',width:1.5},
          label:{formatter:`${label}  ${trial.time.slice(11)}`,position:'end',fontSize:15,color:'#b4d9ff'} })
      }
    }
    series.push(line)
    if (src.mode === 'STATS') {
      const area = { type: 'line', xAxisIndex, yAxisIndex, showSymbol: false, silent: true, lineStyle: { opacity: 0 },
        stack: `span-${index}`, stackStrategy: 'all', tooltip: { show: false }, z: 1 }
      series.push({ ...area, data: floor }, { ...area, data: band, areaStyle: { color, opacity: .17 } })
    }
  })
  function eventInfo(e) {
    const length = e.estimated ? (e.start === e.end ? '统计补检 · <1分' : '统计补检 · 时长未知') : e.end ? duration((tick(e.end) - e.a) / 1000) : e.ongoing ? '进行中' : '未收结束'
    return [e.name + '  ' + length, e.peak != null && `${e.low ? '最低' : '峰值'} ${e.peak}`, e.report?.reason, e.report?.handle].filter(Boolean).join('\n')
  }
  return { grid, xAxis, yAxis, series, useUTC: true, animation: false, axisPointer: { link: [{ xAxisIndex: 'all' }] },
    tooltip: { ...tooltipStyle, confine: true, trigger: 'axis', renderMode: 'richText', textStyle: { fontSize: 16, color: '#e0f3ff' },
      formatter(params) {
        const lines = []
        for (const item of params) {
          const r = item.data?.row
          if (!r || item.value[1] == null) continue
          if (!lines.length) lines.push(r.time)
          lines.push(`${item.seriesName}    ${r.text ?? r.value}${r.avg == null ? '' : `  均 ${r.avg}  最低 ${r.min}`}`)
        }
        const time = params[0]?.axisValue
        for (const e of primary.events) if (tick(e.start) <= time && time <= (e.end ? tick(e.end) : e.ongoing ? hi : tick(e.start))) {
          lines.push(eventInfo({ ...e, a: tick(e.start) }))
        }
        return lines.join('\n')
      } } }
}
const { replay } = useChart(el, option)
watch(() => [props.views, props.hideCal, props.full, props.recover, props.zoomed, props.trial], replay)
</script>
