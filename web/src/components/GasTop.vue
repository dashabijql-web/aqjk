<template>
  <div ref="el" class="chart" />
</template>

<script setup>
import { ref, computed } from 'vue'
import { useChart, tooltipStyle, axisCommon } from '../utils/echarts'
import { GAS } from '../config/dict'
import { NUM_FONT } from '../config/fonts'

// 各矿某种气体的最高值，按大小排序；到报警值的条变红
const props = defineProps({
  mines: { type: Array, required: true },
  kind: { type: String, default: 'ch4' },
})
const el = ref(null)

const rows = computed(() => {
  const key = props.kind === 'ch4' ? 'ch4Max' : 'coMax'
  return props.mines
    .filter((m) => m[key] != null)
    .map((m) => ({ name: m.name, value: m[key] }))
    .sort((a, b) => a.value - b.value)
})

function color(v, alarm) {
  if (v >= alarm) return ['#ff3d57', '#ff8a9a']
  if (v >= alarm * 0.6) return ['#ff9a2e', '#ffd23f']
  return ['#1c6dff', '#22e4ff']
}

useChart(el, () => {
  const g = GAS[props.kind]
  const max = Math.max(g.alarm * 1.25, ...rows.value.map((r) => r.value))
  return {
    animationDurationUpdate: 800,
    grid: { left: 70, right: 62, top: 14, bottom: 26 },
    tooltip: { ...tooltipStyle, trigger: 'axis', axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(34,228,255,0.08)' } },
      formatter: (ps) => `${ps[0].name}<br/>${g.name}最高 <b>${ps[0].value.toFixed(g.digits)}</b> ${g.unit}<br/><span style="color:#8aa6c8">报警值 ${g.alarm} ${g.unit}</span>` },
    xAxis: { type: 'value', max, ...axisCommon, axisLabel: { ...axisCommon.axisLabel, fontSize: 12 }, splitNumber: 4 },
    yAxis: { type: 'category', data: rows.value.map((r) => r.name), ...axisCommon, axisLabel: { color: '#c4dcf5', fontSize: 14 } },
    series: [{
      type: 'bar',
      barWidth: 9,
      data: rows.value.map((r) => {
        const [c0, c1] = color(r.value, g.alarm)
        return {
          value: r.value,
          itemStyle: {
            color: { type: 'linear', x: 0, y: 0, x2: 1, y2: 0, colorStops: [{ offset: 0, color: c0 }, { offset: 1, color: c1 }] },
            borderRadius: [0, 5, 5, 0],
            shadowColor: c1,
            shadowBlur: 6,
          },
        }
      }),
      showBackground: true,
      backgroundStyle: { color: 'rgba(64,160,255,0.07)' },
      label: { show: true, position: 'right', color: '#eaf6ff', fontFamily: NUM_FONT, fontSize: 15, fontWeight: 600,
        formatter: (p) => p.value.toFixed(g.digits) },
      markLine: {
        symbol: 'none',
        silent: true,
        lineStyle: { color: '#ff3d57', type: 'dashed', width: 1.5 },
        label: { formatter: `报警值 ${g.alarm.toFixed(g.digits)}${g.unit}`, color: '#ff8a9a', fontSize: 12, position: 'end' },
        data: [{ xAxis: g.alarm }],
      },
    }],
  }
}, () => [props.mines, props.kind])
</script>

<style scoped>
.chart { width: 100%; height: 100%; }
</style>
