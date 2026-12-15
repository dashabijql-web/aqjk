<template><div ref="chart" /></template>

<script setup>
import { computed, ref, onBeforeUnmount } from 'vue'
import { trendHour } from '../../utils/format'
import { useChart, tooltipStyle } from '../../utils/echarts'
import { gasTrendIndex, peakForIndex } from '../../utils/gasTrend'
import { resetZoom, zoomControls } from '../../utils/chartZoom'

const props = defineProps({ gas: { type: Object, required: true }, data: { type: Object, required: true } })
const emit = defineEmits(['history'])
const chart = ref(null)
const series = computed(() => props.gas)
let clickTimer = null
useChart(chart, () => {
  const { trend = [], unit, name, alarm } = series.value
  // 按接口时间标整点，不让大屏电脑的时区或夏令时改变横轴。
  const hours = trend.map((_, i) => `${trendHour(props.data.updateTime || props.data.serverTime, trend.length - 1 - i)}:00`)
  const vals = trend.filter(v => v != null)
  const peak = vals.length ? Math.max(...vals) : null
  const at = trend.lastIndexOf(peak)
  // 一段只有一个小时有值时也保留该点，不跨过缺失时段连线。
  const points = trend.map((v, i) => v != null && trend[i - 1] == null && trend[i + 1] == null
    ? { value: v, symbolSize: 7 } : v)
  const color = '#54deff'
  const alarmValue = Number(alarm) > 0 ? Number(alarm) : null
  return {
    animation: false, grid: { left: 57, right: 38, top: 45, bottom: 70 }, dataZoom: zoomControls(0),
    title: { text: vals.length ? `${name} (${unit})` : '暂无统计数据', left: vals.length ? 10 : 'center', top: vals.length ? 4 : 'center', textStyle: { color: vals.length ? '#b9d8f1' : '#93aaca', fontSize: vals.length ? 18 : 16, fontWeight: 'normal' } },
    tooltip: { ...tooltipStyle, trigger: 'axis', confine: true, formatter: ps => {
      const p = ps[0], peak = series.value.peaks?.find(x => x.hour === p.dataIndex)
      return `${p.axisValue}<br/>最高值 <b>${p.value ?? '—'} ${unit}</b>${peak ? `<br/>测点 ${peak.address || peak.sensorCode}<br/><span style="color:#8fb0d2">点击查看该时段测点曲线</span>` : ''}`
    } },
    xAxis: { type: 'category', data: hours, boundaryGap: false, axisLabel: { color: '#89a9ce', fontSize: 16, interval: 2,
      formatter: (label,i) => i && label.startsWith('昨天 ') ? label.slice(3) : label }, axisTick: { show: false }, axisLine: { lineStyle: { color: '#244267' } } },
    yAxis: { type: 'value', min: 0, splitNumber: 4, axisLabel: { color: '#89a9ce', fontSize: 16 }, splitLine: { lineStyle: { color: '#162944', type: 'dashed' } } },
    visualMap: { show: false, seriesIndex: 0, dimension: 1, pieces: [{ gte: -1, lt: alarmValue ?? 1e9, color }, { gte: alarmValue ?? 1e9, lte: 1e9, color: '#ff4d64' }] },
    series: [{ type: 'line', name, data: points, connectNulls: false, symbol: 'circle', symbolSize: 4, showAllSymbol: true,
      color, lineStyle: { width: 2.7, shadowBlur: 9, shadowColor: '#27c5ff99' },
      markPoint: { symbol: 'circle', symbolSize: 10, itemStyle: { color: '#eefeff', shadowColor: '#12cfff', shadowBlur: 14 },
        label: { position: 'top', distance: 9, color: '#baf1ff', fontSize: 17, align: at < 3 ? 'left' : at > 20 ? 'right' : 'center', formatter: `峰值 ${peak} ${unit}` },
        data: peak > 0 ? [{ coord: [at, peak] }] : [] },
      markLine: { silent: true, symbol: 'none', label: { show: false }, lineStyle: { color: 'rgba(255,77,100,.65)', type: [4, 4], width: 1.4 }, data: alarmValue ? [{ yAxis: alarmValue }] : [] },
      areaStyle: { color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [{ offset: 0, color: '#16b9ff96' }, { offset: 1, color: '#005fb508' }] } } }],
  }
}, () => [series.value, props.data.updateTime], chart => {
  const drill = index => {
    const target = peakForIndex(series.value, index)
    if (target) emit('history', target)
  }
  const single = index => {
    clearTimeout(clickTimer)
    clickTimer = setTimeout(() => { clickTimer = null; drill(index) }, 350)
  }
  const zr = chart.getZr()
  zr.on('click', event => {
    const index = gasTrendIndex(chart, event)
    if (index >= 0) single(index)
  })
  zr.on('dblclick', event => {
    clearTimeout(clickTimer)
    clickTimer = null
    const index = gasTrendIndex(chart, event)
    if (event.event?.shiftKey) resetZoom(chart)
    else if (index >= 0) drill(index)
  })
})
onBeforeUnmount(() => clearTimeout(clickTimer))
</script>
