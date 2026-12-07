<template>
  <div ref="el" class="chart" />
</template>

<script setup>
import { ref } from 'vue'
import { useChart, tooltipStyle, axisCommon } from '../utils/echarts'
import { LEVEL_COLOR } from '../config/dict'

const props = defineProps({ trend: { type: Array, required: true } })
const el = ref(null)

const SERIES = [
  { key: 'alarm', name: '超限/断电', color: LEVEL_COLOR.alarm },
  { key: 'fault', name: '断线/故障', color: LEVEL_COLOR.fault },
  { key: 'info', name: '标校', color: LEVEL_COLOR.info },
]

useChart(el, () => ({
  grid: { left: 44, right: 14, top: 36, bottom: 26 },
  legend: {
    top: 4, right: 8, itemWidth: 10, itemHeight: 10, itemGap: 16,
    textStyle: { color: '#9ab6d6', fontSize: 13 },
    data: SERIES.map((s) => s.name),
  },
  tooltip: { ...tooltipStyle, trigger: 'axis', axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(34,228,255,0.08)' } } },
  xAxis: {
    type: 'category',
    data: props.trend.map((t) => t.hour),
    ...axisCommon,
    axisLabel: { ...axisCommon.axisLabel, fontSize: 12, interval: 3 },
  },
  yAxis: { type: 'value', ...axisCommon, splitNumber: 3, axisLine: { show: false } },
  series: SERIES.map((s, i) => ({
    name: s.name,
    type: 'bar',
    stack: 'a',
    barWidth: 9,
    data: props.trend.map((t) => t[s.key]),
    itemStyle: {
      color: {
        type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [{ offset: 0, color: s.color }, { offset: 1, color: s.color + '55' }],
      },
      borderRadius: i === SERIES.length - 1 ? [3, 3, 0, 0] : 0,
    },
  })),
}), () => props.trend)
</script>

<style scoped>
.chart { width: 100%; height: 100%; }
</style>
