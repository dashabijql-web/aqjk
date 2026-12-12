<template>
  <div class="fusion-trend">
    <div class="legend">
      <span><i class="bar" />每小时报警</span>
      <span><i class="dash" />前一天同时段</span>
    </div>
    <div ref="el" class="chart" :class="{ hidden: empty }" />
    <div v-if="empty" class="empty">报警数据未载入</div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { useChart, tooltipStyle } from '../../utils/echarts'
import { NUM_FONT } from '../../config/fonts'
import { T, onIntroAt } from '../../composables/useIntro'

const props = defineProps({ trend: { type: Array, required: true } })
const el = ref(null)
const empty = computed(() => props.trend.every((t) => t.alarm == null))
const hour = (t) => t.hour.replace('时', ':00')
const n = (v) => v ?? '—'

function tooltip(params) {
  const t = props.trend[params[0]?.dataIndex]
  if (!t) return ''
  return `${hour(t)} 起这一小时<br/>报警 <b>${n(t.alarm)}</b>（前一天 ${n(t.alarmPrev)}）<br/><span style="color:#8fb0d2">设备故障 ${n(t.fault)}</span>`
}

const gradient = (top, middle, bottom) => ({
  type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
  colorStops: [{ offset: 0, color: top }, { offset: 0.45, color: middle }, { offset: 1, color: bottom }],
})
const blue = gradient('#88ecff', '#309fff', '#2154c6')
const cyan = gradient('#c3ffff', '#29ecff', '#1387ea')
const tick = { fontFamily: NUM_FONT, fontWeight: 500, fontSize: 14, color: '#9bb6cf', margin: 9 }

function buildOption() {
  const values = props.trend.map((t) => t.alarm)
  // 并列峰值只标最近一根。全零时保留真实的零刻度，不标峰值。
  const peak = Math.max(0, ...values)
  const index = peak > 0 ? values.lastIndexOf(peak) : -1
  return {
    // 图例在画布外，另给柱顶数字留出 27px。
    grid: { containLabel: true, left: 3, right: 15, top: 27, bottom: 3 },
    tooltip: {
      ...tooltipStyle, show: !empty.value, trigger: 'axis', confine: true, formatter: tooltip,
      axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(128, 210, 255, 0.09)' } },
    },
    xAxis: {
      type: 'category', boundaryGap: true, data: props.trend.map(hour),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: 'rgba(143, 186, 223, 0.32)' } },
      axisLabel: { ...tick, interval: 3, showMaxLabel: true },
    },
    yAxis: {
      type: 'value', min: 0, minInterval: 1, splitNumber: 4,
      axisLabel: tick,
      splitLine: { lineStyle: { color: 'rgba(145, 191, 231, 0.14)', type: [3, 4] } },
    },
    series: [
      {
        name: '近 24 小时', type: 'bar', barWidth: 7,
        animationDuration: 560, animationDelay: (i) => i * 14, animationEasing: 'cubicOut',
        itemStyle: { color: blue, borderRadius: [2, 2, 0, 0] },
        emphasis: { itemStyle: { color: cyan } },
        data: values.map((value, i) => i !== index ? value : {
          value,
          itemStyle: { color: cyan, shadowBlur: 7, shadowColor: 'rgba(39, 225, 255, 0.32)' },
          label: {
            show: true, position: 'top', distance: 4,
            fontFamily: NUM_FONT, fontSize: 17, fontWeight: 600, color: '#7ef8ff',
            textBorderColor: '#081a30', textBorderWidth: 3,
          },
        }),
        // 首尾小时也可能是峰值，按实际字宽把数字收在画布内；y 自己给，不然会压进柱子里
        labelLayout: ({ rect, labelRect }) => {
          const pad = labelRect.width / 2 + 3
          return { x: Math.max(pad, Math.min(rect.x + rect.width / 2, el.value.clientWidth - pad)), y: rect.y - 3, align: 'center', verticalAlign: 'bottom' }
        },
      },
      {
        name: '前一天', type: 'line', z: 3, symbol: 'none', smooth: 0.2,
        data: props.trend.map((t) => t.alarmPrev),
        lineStyle: { width: 1.5, type: [5, 4], color: '#a6bed6', opacity: 0.85 },
      },
    ],
  }
}

const { replay } = useChart(el, buildOption, () => props.trend)
onIntroAt(T.wing + T.wingStep, replay)
</script>

<style scoped>
.fusion-trend { position: relative; height: calc(100% - 46px); }
.legend { display: flex; justify-content: flex-end; align-items: center; gap: 18px; height: 22px; padding-right: 2px; font-size: 13px; color: #b7cfe6; }
.legend span { display: inline-flex; align-items: center; gap: 7px; }
.bar { width: 7px; height: 12px; border-radius: 2px 2px 0 0; background: linear-gradient(#88ecff, #309fff 45%, #2154c6); }
.dash { width: 19px; height: 2px; background: repeating-linear-gradient(90deg, #a6bed6 0 5px, transparent 5px 7px); }
.chart, .empty { position: absolute; inset: 22px 0 0; }
.hidden { visibility: hidden; }
.empty { display: grid; place-items: center; font-size: 14px; letter-spacing: 1px; color: var(--data-light); }
</style>
