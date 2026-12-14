<template>
  <div class="trend">
    <div class="legend">
      <span><i class="now" />每小时报警</span>
      <span><i class="prev" />前一天同时段</span>
    </div>
    <div ref="el" class="chart" :class="{ clickable: !empty }" />
    <!-- 授权的矿报警一个都没载入（A6：数全是 null）：不画贴地的 0，写一句 -->
    <div v-if="empty" class="empty">报警数据未载入</div>
  </div>
</template>

<script setup>
import { ref, computed } from 'vue'
import { useChart, tooltipStyle } from '../../utils/echarts'
import { NUM_FONT } from '../../config/fonts'
import { T, onIntroAt } from '../../composables/useIntro'
import { parseWallMs, fmtWallMs, beijingNowMs } from '../../utils/historyWindow'

const props = defineProps({
  trend: { type: Array, required: true },
  updateTime: { type: String, default: '' },
})
const emit = defineEmits(['select-hour'])
const el = ref(null)
const empty = computed(() => props.trend.every((t) => t.alarm == null))
const n = (v) => (v == null ? '—' : v)

let lastClickAt = 0
function triggerHour(idx) {
  if (empty.value || idx < 0 || idx >= props.trend.length) return
  const nowClick = Date.now()
  if (nowClick - lastClickAt < 350) return
  lastClickAt = nowClick
  const t = props.trend[idx]
  const refMs = parseWallMs(props.updateTime)
  const baseMs = Number.isFinite(refMs) ? refMs : beijingNowMs()
  const curHourMs = Math.floor(baseMs / 3600_000) * 3600_000
  const startMs = curHourMs - (props.trend.length - 1 - idx) * 3600_000
  const endMs = startMs + 3600_000
  emit('select-hour', {
    from: fmtWallMs(startMs),
    to: fmtWallMs(endMs),
    alarm: t.alarm || 0,
    fault: t.fault || 0,
    hour: t.hour,
  })
}

// 冷色：历史统计不用红橙；实线是近 24 小时，虚线是再往前 24 小时
const { replay } = useChart(el, () => ({
  grid: { left: 30, right: 8, top: 30, bottom: 24 },
  tooltip: {
    ...tooltipStyle,
    show: !empty.value,
    trigger: 'axis',
    axisPointer: { type: 'line', lineStyle: { color: 'rgba(140, 220, 255, 0.4)' } },
    formatter: (ps) => {
      const t = props.trend[ps[0].dataIndex]
      return `${t.hour.replace('时', ':00')} 起这一小时<br/>报警 <b>${n(t.alarm)}</b>（前一天 ${n(t.alarmPrev)}）<br/><span style="color:#8fb0d2">设备故障 ${n(t.fault)}</span><br/><span style="color:#4fd8ff;font-size:12px">点击查看该小时明细 ›</span>`
    },
  },
  xAxis: {
    type: 'category',
    boundaryGap: false,
    data: props.trend.map((t) => t.hour.replace('时', ':00')), // 原来只写"22""02"，看不出是几点
    axisLine: { lineStyle: { color: 'rgba(120, 170, 230, 0.3)' } },
    axisTick: { show: false },
    axisLabel: { color: '#7f9cbd', fontSize: 12, fontFamily: NUM_FONT, interval: 3 },
  },
  yAxis: {
    type: 'value',
    minInterval: 1,
    splitNumber: 3,
    axisLabel: { color: '#7f9cbd', fontSize: 12, fontFamily: NUM_FONT },
    splitLine: { lineStyle: { color: 'rgba(120, 170, 230, 0.1)' } },
  },
  series: [
    {
      name: '前一天',
      type: 'line',
      smooth: 0.35,
      symbol: 'none',
      data: props.trend.map((t) => t.alarmPrev),
      lineStyle: { width: 1.2, type: [4, 4], color: 'rgba(150, 175, 205, 0.55)' },
    },
    {
      name: '近 24 小时',
      type: 'line',
      smooth: 0.35,
      symbol: 'circle',
      symbolSize: 4,
      showSymbol: false,
      data: props.trend.map((t) => t.alarm),
      lineStyle: { width: 2, color: '#4fd8ff' },
      itemStyle: { color: '#bff6ff' },
      areaStyle: { color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1, colorStops: [{ offset: 0, color: 'rgba(34, 200, 255, 0.32)' }, { offset: 1, color: 'rgba(34, 200, 255, 0)' }] } },
      markPoint: {
        symbol: 'circle',
        symbolSize: 7,
        itemStyle: { color: '#e9fbff', shadowColor: '#22e4ff', shadowBlur: 8 },
        label: { show: false },
        data: props.trend.at(-1)?.alarm == null ? [] : [{ coord: [props.trend.length - 1, props.trend.at(-1).alarm] }], // 空数组也不抛错（第十三轮 #14）
      },
    },
  ],
}), () => props.trend, (chart) => {
  const onTap = (params) => {
    const pt = [params.offsetX, params.offsetY]
    if (!chart.containPixel('grid', pt)) return
    const coord = chart.convertFromPixel({ seriesIndex: 1 }, pt)
    const idx = Array.isArray(coord) ? Math.round(coord[0]) : -1
    triggerHour(idx)
  }
  chart.getZr().on('click', onTap)
  chart.getZr().on('dblclick', onTap)
})
// 入场（⑥）：左翼第 2 块滑进来时折线从左往右重画一遍
onIntroAt(T.wing + T.wingStep, replay)
</script>

<style scoped>
.trend { position: relative; height: 262px; }
.legend { position: absolute; right: 0; top: 0; z-index: 1; display: flex; gap: 14px; font-size: 13px; color: #7f9cbd; }
.legend span { display: flex; align-items: center; gap: 6px; }
.legend i { width: 14px; height: 0; border-top: 2px solid #4fd8ff; }
.legend i.prev { border-top: 1.5px dashed rgba(150, 175, 205, 0.8); }
.chart { position: absolute; inset: 0; }
.chart.clickable { cursor: pointer; }
.empty { position: absolute; left: 30px; right: 8px; top: 30px; bottom: 24px; display: flex; align-items: center; justify-content: center; font-size: 14px; letter-spacing: 1px; color: var(--data-light); }
</style>
