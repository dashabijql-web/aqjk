<template>
  <div class="mix">
    <div class="pie">
      <div ref="el" class="chart" />
      <div class="center">
        <b class="num">{{ total.toLocaleString() }}</b>
        <span>测点总数</span>
      </div>
    </div>
    <ul class="list">
      <li v-for="(x, i) in mix" :key="x.name">
        <i :style="{ background: COLORS[i % COLORS.length] }" />
        <span class="n">{{ x.name }}</span>
        <span class="v num">{{ x.value }}</span>
        <span class="p num">{{ ((x.value / total) * 100).toFixed(1) }}%</span>
      </li>
    </ul>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useChart, tooltipStyle } from '../utils/echarts'

const props = defineProps({ mix: { type: Array, required: true }, total: { type: Number, required: true } })
const el = ref(null)
// 构成图不表示状态，用一组冷色区分类别
const COLORS = ['#22e4ff', '#2f8bff', '#6f7dff', '#20e3b2', '#56c8ff', '#9a7bff', '#1fb5d6', '#7fb2e6', '#41608c']

useChart(el, () => ({
  tooltip: { ...tooltipStyle, trigger: 'item', formatter: '{b}<br/><b>{c}</b> 个（{d}%）' },
  series: [
    {
      type: 'pie',
      radius: ['64%', '82%'],
      center: ['50%', '50%'],
      padAngle: 2,
      itemStyle: { borderRadius: 2 },
      label: { show: false },
      data: props.mix.map((x, i) => ({ ...x, itemStyle: { color: COLORS[i % COLORS.length], shadowColor: COLORS[i % COLORS.length], shadowBlur: 6 } })),
    },
    {
      type: 'pie',
      radius: ['90%', '92%'],
      silent: true,
      label: { show: false },
      itemStyle: { color: 'rgba(34,228,255,0.35)' },
      data: [1],
    },
  ],
}), () => props.mix)
</script>

<style scoped>
.mix { height: 100%; display: flex; align-items: center; padding: 6px 14px 10px 6px; }
.pie { position: relative; width: 210px; height: 210px; flex: none; }
.chart { width: 100%; height: 100%; }
.center {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  pointer-events: none;
}
.center b { font-size: 28px; color: #f2fbff; text-shadow: 0 0 10px rgba(34, 228, 255, 0.7); line-height: 1; }
.center span { font-size: 12px; color: var(--text-dim); margin-top: 4px; }
.list { flex: 1; list-style: none; display: grid; gap: 5px; margin-left: 6px; }
.list li {
  display: grid;
  grid-template-columns: 10px 1fr auto 52px;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  padding: 2px 6px;
  background: linear-gradient(90deg, rgba(34, 228, 255, 0.07), transparent);
}
.list i { width: 8px; height: 8px; transform: rotate(45deg); }
.n { color: #c4dcf5; }
.v { color: #eaf6ff; font-size: 17px; font-weight: 600; }
.p { color: var(--text-dim); font-size: 15px; text-align: right; }
</style>
