<template><div ref="el" class="history-chart" /></template>
<script setup>
import { ref, watch } from 'vue'
import { useChart, tooltipStyle } from '../../utils/echarts'
import { tick, stamp, unitKey, historySymbols, switchStates } from '../../utils/history'
import { unitText } from '../../utils/alarmText'
import { duration } from '../../utils/format'
import { resetZoom, zoomControls } from '../../utils/chartZoom'

const props = defineProps({ views: Array, colors: Array, full: Boolean, recover: Boolean, zoomed: Boolean, trial: Object, hoveredTime: Number })
const emit = defineEmits(['hover'])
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
      axisLabel: { show: labels, hideOverlap: true, color: '#91b4d7', fontSize: 16, formatter: t => stamp(t).slice(hi - lo > 86400000 ? 5 : 11, 16) },
      axisLine: { show: true, lineStyle: { color: '#264665' } }, axisTick: { show: false } }
  }
  if (analog.length) {
    grid.push(main)
    xAxis.push(axis(0, !switches.length))
    units.forEach((u, i) => yAxis.push({ type: 'value', gridIndex: 0, scale: true, splitNumber: 5, position: i ? 'right' : 'left',
      name: unitText(u), nameTextStyle: { color: units.length>1 ? props.colors[props.views.findIndex(v => v.point.analog && unitKey(v.point)===u)] : '#a1bcda', fontSize: 17 }, axisLabel: { color: '#aac6e2', fontSize: 16, showMaxLabel:false, hideOverlap:true, formatter: v => String(+v.toFixed(5)) },
      splitLine: { show: !i, lineStyle: { color: '#173653', type: 'dashed' } } }))
  }
  for (const [i, v] of switches.entries()) {
    const idx = grid.length
    const height = (analog.length ? 62 : 320) / switches.length
    grid.push({ left: main.left, right: main.right, bottom: 43 + height * (switches.length - 1 - i), height: height - 4 })
    xAxis.push(axis(idx, i === switches.length - 1))
    yAxis.push({ gridIndex: idx, type: 'value', min: 0, max: 2, interval: 1, splitLine: { show: false },
      axisLabel: { show: true, color: '#aac6e2', fontSize: 14, formatter: n => switchStates(v.point.type)[n] ?? String(n) }, name: `测点 ${props.views.indexOf(v) + 1}`, nameLocation: 'center', nameRotate: 0, nameGap: 41,
      nameTextStyle: { color: props.colors[props.views.indexOf(v)], fontSize: 15 } })
  }
  const guides = [[p.alarmMax, '报警', '#ff814f'], [p.alarmMin, '下限', '#ff814f'], [p.cutoffMax, '断电', '#e63e55'],
    [props.recover && primary.recoverMax, '复电', '#42dbaa']].filter(([n]) => n > 0)
  if (p.analog && (props.full || !props.zoomed)) {
    yAxis[0].max = v => Math.max(v.max, ...guides.map(g => g[0])) * 1.08 || 1
    yAxis[0].min = v => Math.min(v.min, ...guides.map(g => g[0]), 0)
  }
  props.views.forEach((view, index) => {
    const { point, series: src, spans, data } = view
    const color = props.colors[index]
    const sw = !point.analog
    const xAxisIndex = sw ? (analog.length ? 1 : 0) + switches.indexOf(view) : 0
    const yAxisIndex = sw ? units.length + switches.indexOf(view) : units.indexOf(unitKey(point))
    const line = { type: 'line', name: `${index + 1} · ${point.address || point.name}`, xAxisIndex, yAxisIndex, color, data,
      ...historySymbols(data), symbolSize: 5, connectNulls: false, step: sw ? 'end' : false,
      lineStyle: { width: index ? 2 : 2.6, shadowColor: `${color}44`, shadowBlur: 4 }, z: 5 }
    if (!index) {
      if (!sw && src.mode==='RAW' && analog.length===1) {
        line.areaStyle = { color:{ type:'linear', x:0,y:0,x2:0,y2:1, colorStops:[
          {offset:0,color:`${color}35`}, {offset:1,color:`${color}02`},
        ] } }
      }
      line.markArea = { silent: false, data: spans.map(e => [{ xAxis: Math.max(lo, e.a), itemStyle: { color: eventColor[e.level] || '#8daae122', borderColor: e.shortSeconds < 60 ? '#fff2b0' : undefined, borderWidth: e.shortSeconds < 60 ? 1.5 : 0 },
        label: { show: true, color: '#d9eeff', fontSize: 13, formatter: () => `${e.name}${e.shortSeconds < 60 ? ` (${e.shortSeconds}秒)` : ''}` },
        tooltip: { formatter: () => eventInfo(e) } }, { xAxis: Math.min(hi, Math.max(e.b, e.a + (hi - lo) / 900)) }]) }
      if (!sw && (!props.zoomed || props.full)) line.markLine = { symbol: 'none', silent: true, data: guides.map(([yAxis, label, c]) => ({
        yAxis, lineStyle: { color: c, type: label === '断电' ? 'solid' : 'dashed', width: 1.6 },
        label: { formatter: `${label} ${yAxis}`, color: c, position: 'insideEndTop', fontSize: 14 } })) }
      const trial = props.trial
      if (trial && trial.sensorCode === point.code && tick(trial.time) >= lo && tick(trial.time) < hi) {
        line.markLine ??= { symbol:'none', silent:true, data:[] }
        const label = { A:'读数突升', B:'5分钟尖峰', FAN_GAS:'局扇矿报', PEAK:'小时峰值', EVENT:'事件起点', STAT:'统计极值时刻' }[trial.kind]
        line.markLine.data.push({ xAxis:tick(trial.time), lineStyle:{color:'#96c7ff',type:'dashed',width:1.5},
          label:{formatter:`${label}  ${trial.time.slice(11)}`,position:'end',fontSize:15,color:'#b4d9ff'} })
      }
      if (props.hoveredTime != null && props.hoveredTime >= lo && props.hoveredTime < hi) {
        line.markLine ??= { symbol:'none', silent:true, data:[] }
        line.markLine.data.push({ xAxis:props.hoveredTime, lineStyle:{color:'#e8fbff',type:'solid',width:1}, label:{show:false} })
      }
    }
    series.push(line)
    if (src.mode === 'STATS') {
      const floor = data.map(({value:[t], row}) => [t, row?.min ?? null])
      const band = data.map(({value:[t,v], row}) => [t, row?.min == null ? null : v - row.min])
      const area = { type: 'line', xAxisIndex, yAxisIndex, showSymbol: false, silent: true, lineStyle: { opacity: 0 },
        stack: `span-${index}`, stackStrategy: 'all', tooltip: { show: false }, z: 1 }
      series.push({ ...area, data: floor }, { ...area, data: band, areaStyle: { color, opacity: .17 } })
    }
  })
  function eventInfo(e) {
    const length = e.estimated ? (e.start === e.end ? '统计补检 · <1分' : '统计补检 · 时长未知') : e.end ? duration((tick(e.end) - e.a) / 1000) : e.ongoing ? '进行中' : '缺结束时间'
    return [e.name + '  ' + length, e.peak != null && `${e.low ? '最低' : '峰值'} ${e.peak}`, e.report?.reason, e.report?.handle].filter(Boolean).join('\n')
  }
  return { grid, xAxis, yAxis, series, dataZoom: zoomControls('all'), useUTC: true, animation: false, axisPointer: { link: [{ xAxisIndex: 'all' }] },
    tooltip: { ...tooltipStyle, confine: true, trigger: 'axis', renderMode: 'richText', textStyle: { fontSize: 16, color: '#e0f3ff' },
      formatter(params) {
        const lines = []
        for (const item of params) {
          const r = item.data?.row
          if (!r || item.value[1] == null) continue
          if (!lines.length) lines.push(stamp(item.value[0]))
          lines.push(`${item.seriesName}    ${r.text ?? r.value}${r.until && (r.carried || item.value[0] !== tick(r.time)) ? '（状态延续）' : ''}${r.avg == null ? '' : `  均 ${r.avg}  最低 ${r.min}`}`)
        }
        const time = params[0]?.axisValue
        for (const e of primary.events) if (tick(e.start) <= time && time <= (e.end ? tick(e.end) : e.ongoing ? hi : tick(e.start))) {
          lines.push(eventInfo({ ...e, a: tick(e.start) }))
        }
        return lines.join('\n')
      } } }
}
const { replay } = useChart(el, option, undefined, chart => {
  chart.on('updateAxisPointer', params => {
    const t = params.axesInfo?.[0]?.value
    if (Number.isFinite(t)) emit('hover', t)
  })
  chart.getZr().on('mouseout', () => emit('leave'))
  chart.getZr().on('dblclick', () => resetZoom(chart))
})
watch(() => [props.views, props.full, props.recover, props.zoomed, props.trial, props.hoveredTime], replay)
</script>
