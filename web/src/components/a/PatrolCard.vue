<template>
  <div class="card" v-if="mine" :class="mine.status">
    <div class="hd">
      <div class="name">{{ mine.name }}<span class="full">{{ mine.fullName }}</span></div>
      <span class="st">{{ stText }}</span>
    </div>
    <div class="grid">
      <div>
        <div class="k">测点有数据</div>
        <div class="v num">{{ mine.sensorsOnline }}<small>/ {{ mine.sensors }}</small></div>
      </div>
      <div>
        <div class="k">进行中</div>
        <div class="v num two"><span :class="{ red: mine.alarmNow }"><small>报警</small>{{ mine.alarmNow }}</span><span :class="{ org: mine.faultNow }"><small>故障</small>{{ mine.faultNow }}</span></div>
      </div>
      <div>
        <div class="k">甲烷最高</div>
        <div class="v num" :class="{ over: over(mine.ch4At) }">{{ mine.ch4At ? mine.ch4At.value.toFixed(2) : '—' }}<small>%</small></div>
        <div class="w">{{ where(mine.ch4At, '%') }}</div>
      </div>
      <div>
        <div class="k">CO 最高</div>
        <div class="v num" :class="{ over: over(mine.coAt) }">{{ mine.coAt ? mine.coAt.value : '—' }}<small>ppm</small></div>
        <div class="w">{{ where(mine.coAt, 'ppm') }}</div>
      </div>
    </div>
    <div class="spark">
      <div class="k">近 24 小时甲烷最高值（每小时）</div>
      <div ref="el" class="chart" />
    </div>
    <div class="ft">
      <span>最后上传 {{ ago(mine.lastTime, now) }}</span>
      <span>{{ paused ? '巡视已暂停' : `自动巡视 ${index + 1}/${total}` }}</span>
    </div>
    <div class="bar"><i :key="mine.code + paused" :class="{ run: !paused }" :style="{ animationDuration: period + 'ms' }" /></div>
  </div>
</template>

<script setup>
import { ref, computed } from 'vue'
import { useChart } from '../../utils/echarts'
import { useNow } from '../../composables/useNow'
import { ago } from '../../utils/format'

const props = defineProps({
  mine: { type: Object, default: null },
  index: Number,
  total: Number,
  paused: Boolean,
  period: { type: Number, default: 15000 },
})
const el = ref(null)
const now = useNow()

const stText = computed(() => ({ alarm: '报警', fault: '故障', offline: '离线', normal: '正常' })[props.mine?.status] || '')
// 读数是 0 时不写位置（全矿都是 0，说不上哪个最高）
// 超过这个测点自己的报警值才变红
const over = (g) => g && g.alarm != null && g.value >= g.alarm
const where = (g, unit) => (!g || !g.value || !g.address ? '' : `${g.address} · 报警值 ${g.alarm}${unit}`)

useChart(el, () => {
  const d = props.mine?.ch4Trend || []
  return {
    grid: { left: 2, right: 2, top: 6, bottom: 2 },
    xAxis: { type: 'category', show: false, boundaryGap: false, data: d.map((_, i) => i) },
    yAxis: { type: 'value', show: false, min: 0, max: (v) => Math.max(0.1, v.max * 1.25) },
    series: [{
      type: 'line', smooth: 0.4, symbol: 'none', data: d,
      lineStyle: { width: 1.6, color: '#4fd8ff' },
      areaStyle: { color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1, colorStops: [{ offset: 0, color: 'rgba(34, 200, 255, 0.28)' }, { offset: 1, color: 'rgba(34, 200, 255, 0)' }] } },
    }],
  }
}, () => props.mine?.code + (props.mine?.ch4Trend || []).join())
</script>

<style scoped>
.card {
  position: relative;
  padding: 14px 16px 10px;
  background: linear-gradient(180deg, rgba(10, 34, 66, 0.82), rgba(5, 18, 38, 0.82));
  border: 1px solid rgba(110, 200, 255, 0.26);
  box-shadow: 0 8px 30px rgba(0, 6, 18, 0.6);
}
.hd { display: flex; align-items: baseline; justify-content: space-between; }
.name { font-family: var(--title); font-size: 22px; letter-spacing: 2px; color: #f4faff; }
.full { font-family: var(--cn); font-size: 13px; letter-spacing: 0; color: #7f9cbd; margin-left: 10px; }
.st { font-size: 14px; color: #22e4ff; }
.alarm .st { color: #ff6b7f; }
.fault .st { color: #ffa24a; }
.offline .st { color: #8a97ab; }
.grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 10px 16px; margin-top: 10px; }
.k { font-size: 13px; color: #7f9cbd; }
.v { margin-top: 1px; font-family: var(--num); font-size: 24px; font-weight: 600; color: #f4faff; white-space: nowrap; }
.v small { font-size: 14px; font-weight: 500; color: #7f9cbd; margin-left: 3px; }
.v.two { display: flex; gap: 18px; }
.v.two small { margin: 0 4px 0 0; font-family: var(--cn); font-size: 13px; }
.v.over { color: #ff6b7f; }
.v .red { color: #ff6b7f; }
.v .org { color: #ffa24a; }
.w { min-height: 18px; font-size: 13px; color: #6f8aa8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.spark { margin-top: 10px; }
.chart { height: 46px; }
.ft { display: flex; justify-content: space-between; margin-top: 6px; font-size: 13px; color: #6f8aa8; }
.bar { height: 2px; margin-top: 6px; background: rgba(120, 170, 230, 0.12); overflow: hidden; }
.bar i { display: block; height: 100%; width: 100%; background: #22e4ff; transform-origin: left; transform: scaleX(0); }
.bar i.run { animation: grow linear forwards; }
@keyframes grow { to { transform: scaleX(1); } }
</style>
