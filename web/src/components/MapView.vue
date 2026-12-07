<template>
  <div class="map-box">
    <div class="stage">
      <div class="ring r1" /><div class="ring r2" />
      <div ref="el" class="chart" />
    </div>
    <div class="caption">
      <span class="t">矿井分布与联网态势</span>
      <span class="s">{{ onlineText }}</span>
    </div>
    <div class="legend">
      <span v-for="s in legend" :key="s.key"><i :style="{ background: s.color, boxShadow: `0 0 8px ${s.color}` }" />{{ s.name }}</span>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, inject, onBeforeUnmount, watch } from 'vue'
import { echarts, tooltipStyle } from '../utils/echarts'
import { MINES, HQ, REGIONS } from '../config/mines'
import { STATUS } from '../config/dict'
import { ago } from '../utils/format'

const props = defineProps({ mines: { type: Array, required: true } })
const emit = defineEmits(['select'])
const el = ref(null)
let chart = null
const scale = inject('screenScale', { value: 1 })

const legend = Object.entries(STATUS).map(([key, v]) => ({ key, ...v }))
const onlineText = computed(() => {
  const on = props.mines.filter((m) => m.status !== 'offline').length
  return `${on} / ${props.mines.length} 座矿井在线 · 数据实时汇聚`
})

const MINE_PROVINCES = ['新疆维吾尔自治区', '甘肃省', '陕西省', '山西省']
const view = {
  map: 'china',
  // 只看西北到华北这一块：12 个矿都在这里
  center: [95.2, 39.6],
  zoom: 1.66,
  layoutCenter: ['50%', '50%'],
  layoutSize: '100%',
  aspectScale: 0.82,
  roam: false,
}

function geoLayers() {
  const top = {
    ...view,
    z: 5,
    silent: true,
    itemStyle: {
      areaColor: {
        type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [{ offset: 0, color: 'rgba(16, 64, 128, 0.92)' }, { offset: 1, color: 'rgba(8, 34, 80, 0.92)' }],
      },
      borderColor: 'rgba(92, 190, 255, 0.45)',
      borderWidth: 0.8,
    },
    label: { show: false },
    regions: MINE_PROVINCES.map((name) => ({
      name,
      itemStyle: {
        areaColor: {
          type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
          colorStops: [{ offset: 0, color: 'rgba(28, 112, 196, 0.95)' }, { offset: 1, color: 'rgba(12, 58, 128, 0.95)' }],
        },
        borderColor: 'rgba(120, 220, 255, 0.85)',
        borderWidth: 1.2,
      },
      label: { show: false },
    })),
  }
  // 下面几层往下错开，叠出厚度
  const depth = [
    { dy: 0.9, area: 'rgba(10, 52, 112, 0.95)', border: 'rgba(40, 150, 255, 0.35)' },
    { dy: 1.8, area: 'rgba(7, 38, 86, 0.95)', border: 'rgba(30, 120, 230, 0.3)' },
    { dy: 2.7, area: 'rgba(4, 24, 58, 0.95)', border: 'rgba(34, 228, 255, 0.75)', glow: true },
  ]
  return [
    top,
    ...depth.map((d, i) => ({
      ...view,
      z: 4 - i,
      silent: true,
      layoutCenter: ['50%', `${50 + d.dy}%`],
      itemStyle: {
        areaColor: d.area,
        borderColor: d.border,
        borderWidth: d.glow ? 1.5 : 0.6,
        ...(d.glow ? { shadowColor: 'rgba(34, 228, 255, 0.55)', shadowBlur: 18, shadowOffsetY: 6 } : {}),
      },
      label: { show: false },
      emphasis: { disabled: true },
    })),
  ]
}

function buildOption() {
  const byCode = Object.fromEntries(props.mines.map((m) => [m.code, m]))
  const points = MINES.map((cfg) => ({ cfg, m: byCode[cfg.code] })).filter((x) => x.m)
  const maxSensors = Math.max(...points.map((p) => p.m.sensors))

  const statusColor = (s) => STATUS[s].color
  const labelPos = (pos) => pos

  return {
    tooltip: {
      ...tooltipStyle,
      trigger: 'item',
      formatter: (p) => {
        if (p.seriesName !== 'mines') return ''
        const m = byCode[p.data.code]
        const st = STATUS[m.status]
        const row = (k, v) => `<div style="display:flex;justify-content:space-between;gap:24px;line-height:24px"><span style="color:#8aa6c8">${k}</span><span>${v}</span></div>`
        return `<div style="min-width:210px">
          <div style="font-size:16px;font-weight:600;margin-bottom:4px">${m.name}
            <span style="font-size:12px;color:#8aa6c8;font-weight:400;margin-left:6px">${REGIONS[m.region].name}</span>
            <span style="float:right;color:${st.color}">● ${st.name}</span></div>
          ${row('测点 / 分站', `${m.sensors} / ${m.stations}`)}
          ${row('当前报警', m.alarmNow)}
          ${row('今日报警', m.alarmToday)}
          ${row('甲烷最高', m.ch4Max == null ? '—' : m.ch4Max.toFixed(2) + ' %')}
          ${row('CO 最高', m.coMax == null ? '—' : m.coMax + ' ppm')}
          ${row('最后上传', ago(m.lastTime))}
        </div>`
      },
    },
    geo: geoLayers(),
    series: [
      // 飞线：各矿 → 调度中心，离线的矿不画
      {
        name: 'flow',
        type: 'lines',
        coordinateSystem: 'geo',
        geoIndex: 0,
        zlevel: 2,
        silent: true,
        effect: { show: true, period: 4.5, trailLength: 0.45, symbol: 'circle', symbolSize: 4 },
        lineStyle: { width: 1.2, opacity: 0.35, curveness: 0.22 },
        data: points
          .filter((p) => p.m.status !== 'offline')
          .map((p) => ({
            coords: [[p.cfg.lon, p.cfg.lat], [HQ.lon, HQ.lat]],
            lineStyle: { color: p.m.status === 'alarm' ? STATUS.alarm.color : '#4fe6ff' },
            effect: { color: p.m.status === 'alarm' ? '#ff8a9a' : '#c8fbff' },
          })),
      },
      // 光柱：高度表示测点规模
      {
        name: 'pillar',
        type: 'scatter',
        coordinateSystem: 'geo',
        geoIndex: 0,
        zlevel: 3,
        silent: true,
        symbol: 'rect',
        data: points.map((p) => {
          const h = 18 + (p.m.sensors / maxSensors) * 46
          const c = statusColor(p.m.status)
          return {
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: [5, h],
            symbolOffset: [0, -h / 2],
            itemStyle: {
              color: { type: 'linear', x: 0, y: 1, x2: 0, y2: 0, colorStops: [{ offset: 0, color: c }, { offset: 1, color: 'rgba(255,255,255,0)' }] },
              shadowColor: c,
              shadowBlur: 10,
            },
          }
        }),
      },
      // 矿井点 + 标签
      {
        name: 'mines',
        type: 'effectScatter',
        coordinateSystem: 'geo',
        geoIndex: 0,
        zlevel: 4,
        showEffectOn: 'render',
        data: points.map((p) => {
          const c = statusColor(p.m.status)
          const alarm = p.m.status === 'alarm'
          const offline = p.m.status === 'offline'
          return {
            name: p.m.name,
            code: p.m.code,
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: alarm ? 12 : 9,
            itemStyle: { color: c, shadowColor: c, shadowBlur: 12 },
            rippleEffect: { brushType: 'stroke', scale: alarm ? 6 : offline ? 1 : 3.5, period: alarm ? 1.4 : 3, number: alarm ? 3 : 2 },
            label: {
              show: true,
              position: labelPos(p.cfg.label),
              distance: 10,
              formatter: alarm ? `{a|${p.m.name}}{b|报警 ${p.m.alarmNow}}` : offline ? `{o|${p.m.name} · 离线}` : `{n|${p.m.name}}`,
              rich: {
                n: { color: '#e6f6ff', fontSize: 14, padding: [4, 8], backgroundColor: 'rgba(4, 22, 50, 0.82)', borderColor: 'rgba(34, 228, 255, 0.55)', borderWidth: 1 },
                a: { color: '#fff', fontSize: 14, padding: [4, 8], backgroundColor: 'rgba(120, 14, 34, 0.9)', borderColor: STATUS.alarm.color, borderWidth: 1 },
                b: { color: '#fff', fontSize: 13, padding: [4, 6], backgroundColor: STATUS.alarm.color, borderColor: STATUS.alarm.color, borderWidth: 1 },
                o: { color: '#9aa8bd', fontSize: 14, padding: [4, 8], backgroundColor: 'rgba(30, 38, 52, 0.85)', borderColor: STATUS.offline.color, borderWidth: 1 },
              },
            },
          }
        }),
      },
      // 调度中心
      {
        name: 'hq',
        type: 'effectScatter',
        coordinateSystem: 'geo',
        geoIndex: 0,
        zlevel: 4,
        silent: true,
        symbol: 'diamond',
        symbolSize: 16,
        rippleEffect: { brushType: 'stroke', scale: 4, period: 2.5 },
        itemStyle: { color: '#ffd23f', shadowColor: '#ffd23f', shadowBlur: 16 },
        label: {
          show: true, position: 'bottom', distance: 10, formatter: HQ.name,
          color: '#ffe9a6', fontSize: 15, fontWeight: 600, padding: [4, 8],
          backgroundColor: 'rgba(60, 44, 4, 0.75)', borderColor: 'rgba(255, 210, 63, 0.7)', borderWidth: 1,
        },
        data: [{ name: HQ.name, value: [HQ.lon, HQ.lat] }],
      },
    ],
  }
}

onMounted(async () => {
  const geo = await fetch('./geo/china.json').then((r) => r.json())
  echarts.registerMap('china', geo)
  const dpr = Math.min(3, (window.devicePixelRatio || 1) * Math.max(1, scale.value || 1))
  chart = echarts.init(el.value, null, { devicePixelRatio: dpr })
  chart.setOption(buildOption(), true)
  chart.on('click', (p) => p.seriesName === 'mines' && emit('select', p.data.code))
})
watch(() => props.mines, () => chart && chart.setOption(buildOption()), { deep: true })
onBeforeUnmount(() => chart && chart.dispose())
</script>

<style scoped>
.map-box {
  position: relative;
  height: 100%;
}
.stage {
  position: absolute;
  inset: 0;
  overflow: hidden;
  -webkit-mask-image: radial-gradient(ellipse 72% 78% at 50% 50%, #000 62%, transparent 100%);
  mask-image: radial-gradient(ellipse 72% 78% at 50% 50%, #000 62%, transparent 100%);
}
.chart { position: absolute; inset: 0; }
.ring {
  position: absolute;
  left: 50%;
  top: 52%;
  border-radius: 50%;
  pointer-events: none;
}
.r1 {
  width: 820px;
  height: 820px;
  margin: -410px 0 0 -410px;
  border: 1px dashed rgba(34, 228, 255, 0.16);
  animation: spin 80s linear infinite;
}
.r2 {
  width: 600px;
  height: 600px;
  margin: -300px 0 0 -300px;
  border: 2px solid transparent;
  border-top-color: rgba(34, 228, 255, 0.3);
  border-bottom-color: rgba(34, 228, 255, 0.12);
  animation: spin 24s linear infinite reverse;
}
.caption {
  position: absolute;
  left: 50%;
  top: 8px;
  transform: translateX(-50%);
  text-align: center;
  pointer-events: none;
}
.caption .t { display: block; font-family: var(--title); font-size: 18px; letter-spacing: 4px; color: #eaf6ff; text-shadow: 0 0 10px rgba(34, 228, 255, 0.7); }
.caption .s { font-size: 13px; color: var(--text-dim); letter-spacing: 1px; }
.legend {
  position: absolute;
  left: 60px;
  bottom: 40px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 14px;
  color: var(--text-dim);
  pointer-events: none;
}
.legend span { display: flex; align-items: center; gap: 8px; }
.legend i { width: 9px; height: 9px; border-radius: 50%; }
</style>
