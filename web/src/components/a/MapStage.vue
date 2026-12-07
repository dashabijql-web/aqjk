<template>
  <div class="stage">
    <div ref="el" class="chart" />
    <!-- 南海诸岛小框：主图只画到海南岛，南海部分放这里，保证版图完整 -->
    <div class="scs">
      <div ref="scsEl" class="scs-chart" />
      <span>南海诸岛</span>
    </div>
    <div class="legend">
      <span v-for="s in legend" :key="s.key"><i :style="{ background: s.color }" />{{ s.name }}</span>
      <span><i class="hq" />集团调度中心</span>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, inject, onBeforeUnmount, watch } from 'vue'
import { echarts } from '../../utils/echarts'
import { MINES, HQ } from '../../config/mines'
import { STATUS } from '../../config/dict'

const props = defineProps({
  mines: { type: Array, required: true },
  focus: { type: String, default: null },
})
const emit = defineEmits(['select', 'hover'])
const el = ref(null)
const scsEl = ref(null)
let chart = null
let scs = null
const scale = inject('screenScale', { value: 1 })
const legend = Object.entries(STATUS).map(([key, v]) => ({ key, ...v }))

// 有矿的省份（含徐州所在的江苏）稍微亮一点
const MINE_PROVINCES = ['新疆维吾尔自治区', '甘肃省', '陕西省', '山西省', '江苏省']

// 主图：整个中国（北纬 17.9° 以北），地图铺满全屏，两侧被暗幕压住
const MAIN = {
  map: 'china-main',
  boundingCoords: [[73.4, 53.7], [135.2, 17.9]],
  layoutCenter: ['50%', '55%'],
  layoutSize: 1360,
  aspectScale: 0.82,
  roam: false,
}

// 主图用的地图数据：海南省只留海南岛一带，九段线只留台湾以东、北纬 18° 以北的几段
function mainGeo(full) {
  const keepNorth = (minLat) => (poly) => Math.min(...poly[0].map((p) => p[1])) >= minLat
  return {
    ...full,
    features: full.features.map((f) => {
      const code = String(f.properties.adcode)
      if (code !== '460000' && code !== '100000_JD') return f
      const parts = f.geometry.coordinates.filter(keepNorth(code === '460000' ? 17.5 : 17.9))
      return { ...f, geometry: { ...f.geometry, coordinates: parts } }
    }),
  }
}

function geoLayers() {
  const top = {
    ...MAIN,
    z: 5,
    silent: true,
    itemStyle: {
      areaColor: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1, colorStops: [{ offset: 0, color: 'rgba(14, 46, 92, 0.78)' }, { offset: 1, color: 'rgba(8, 28, 62, 0.78)' }] },
      borderColor: 'rgba(90, 170, 240, 0.28)',
      borderWidth: 0.7,
    },
    label: { show: false },
    emphasis: { disabled: true },
    regions: MINE_PROVINCES.map((name) => ({
      name,
      itemStyle: {
        areaColor: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1, colorStops: [{ offset: 0, color: 'rgba(26, 92, 168, 0.9)' }, { offset: 1, color: 'rgba(12, 52, 112, 0.9)' }] },
        borderColor: 'rgba(120, 210, 255, 0.62)',
        borderWidth: 1,
      },
    })),
  }
  // 往下错开两层叠出厚度，最底层描一圈发光边
  const depth = [
    { dy: 0.6, area: 'rgba(6, 30, 70, 0.95)', border: 'rgba(40, 140, 240, 0.25)' },
    { dy: 1.2, area: 'rgba(3, 18, 44, 0.95)', border: 'rgba(34, 228, 255, 0.55)', glow: true },
  ]
  return [
    top,
    ...depth.map((d, i) => ({
      ...MAIN,
      z: 4 - i,
      silent: true,
      layoutCenter: ['50%', `${55 + d.dy}%`],
      itemStyle: {
        areaColor: d.area,
        borderColor: d.border,
        borderWidth: d.glow ? 1.2 : 0.5,
        ...(d.glow ? { shadowColor: 'rgba(34, 228, 255, 0.45)', shadowBlur: 22, shadowOffsetY: 4 } : {}),
      },
      label: { show: false },
      emphasis: { disabled: true },
    })),
  ]
}

const color = (s) => STATUS[s].color

function buildOption() {
  const byCode = Object.fromEntries(props.mines.map((m) => [m.code, m]))
  const points = MINES.map((cfg) => ({ cfg, m: byCode[cfg.code] })).filter((x) => x.m)
  const maxSensors = Math.max(1, ...points.map((p) => p.m.sensors))
  const focusPt = points.find((p) => p.m.code === props.focus)

  const label = (m) => {
    if (m.status === 'alarm') return `{a|${m.name}}{ab|报警 ${m.alarmNow}}`
    if (m.status === 'fault') return `{f|${m.name}}{fb|故障 ${m.faultNow}}`
    if (m.status === 'offline') return `{o|${m.name} · 离线}`
    return `{n|${m.name}}`
  }
  const tag = { fontSize: 14, padding: [4, 8], color: '#fff' }

  return {
    animation: true,
    geo: geoLayers(),
    series: [
      // 飞线：各矿 → 集团调度中心（离线的矿不画）；有报警的那条变红
      {
        name: 'flow',
        type: 'lines',
        coordinateSystem: 'geo',
        zlevel: 2,
        silent: true,
        effect: { show: true, period: 5, trailLength: 0.4, symbol: 'circle', symbolSize: 3.5 },
        lineStyle: { width: 1, opacity: 0.32, curveness: 0.2 },
        data: points
          .filter((p) => p.m.status !== 'offline')
          .map((p) => ({
            coords: [[p.cfg.lon, p.cfg.lat], [HQ.lon, HQ.lat]],
            lineStyle: { color: p.m.status === 'alarm' ? STATUS.alarm.color : '#4fd8ff', opacity: p.m.status === 'alarm' ? 0.6 : 0.32 },
            effect: { color: p.m.status === 'alarm' ? '#ff9aa8' : '#d6fbff' },
          })),
      },
      // 细光柱：高度表示测点多少
      {
        name: 'pillar',
        type: 'scatter',
        coordinateSystem: 'geo',
        zlevel: 3,
        silent: true,
        symbol: 'rect',
        data: points.map((p) => {
          const h = 14 + (p.m.sensors / maxSensors) * 28
          const c = p.m.status === 'normal' ? '#5fe8ff' : color(p.m.status)
          return {
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: [3, h],
            symbolOffset: [0, -h / 2],
            itemStyle: { color: { type: 'linear', x: 0, y: 1, x2: 0, y2: 0, colorStops: [{ offset: 0, color: c }, { offset: 1, color: 'rgba(255,255,255,0)' }] } },
          }
        }),
      },
      // 巡视到的矿：外面套一个圈
      {
        name: 'focus',
        type: 'effectScatter',
        coordinateSystem: 'geo',
        zlevel: 3,
        silent: true,
        symbolSize: 26,
        showEffectOn: 'render',
        rippleEffect: { brushType: 'stroke', scale: 2.2, period: 2.4, number: 1 },
        itemStyle: { color: 'rgba(0,0,0,0)', borderColor: 'rgba(230, 250, 255, 0.9)', borderWidth: 1.5 },
        data: focusPt ? [{ value: [focusPt.cfg.lon, focusPt.cfg.lat] }] : [],
      },
      // 矿井点 + 标签：正常的只写矿名、不加框；报警红、故障橙、离线灰才挂标牌
      {
        name: 'mines',
        type: 'effectScatter',
        coordinateSystem: 'geo',
        zlevel: 4,
        showEffectOn: 'render',
        data: points.map((p) => {
          const s = p.m.status
          const c = color(s)
          const hot = s === 'alarm' || s === 'fault'
          return {
            name: p.m.name,
            code: p.m.code,
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: hot ? 11 : 8,
            itemStyle: { color: c, shadowColor: c, shadowBlur: hot ? 14 : 8 },
            rippleEffect: { brushType: 'stroke', scale: s === 'alarm' ? 5 : s === 'fault' ? 4 : s === 'offline' ? 1 : 2.6, period: s === 'alarm' ? 1.6 : s === 'fault' ? 2.4 : 4, number: hot ? 2 : 1 },
            label: {
              show: true,
              position: p.cfg.label,
              distance: 9,
              formatter: label(p.m),
              rich: {
                n: { color: '#d4eaff', fontSize: 14, textShadowColor: 'rgba(0, 8, 20, 0.95)', textShadowBlur: 6 },
                a: { ...tag, backgroundColor: 'rgba(118, 14, 34, 0.92)', borderColor: STATUS.alarm.color, borderWidth: 1 },
                ab: { ...tag, fontSize: 13, backgroundColor: STATUS.alarm.color },
                f: { ...tag, backgroundColor: 'rgba(110, 56, 6, 0.92)', borderColor: STATUS.fault.color, borderWidth: 1 },
                fb: { ...tag, fontSize: 13, color: '#1d1102', backgroundColor: STATUS.fault.color },
                o: { ...tag, color: '#9aa8bd', backgroundColor: 'rgba(30, 38, 52, 0.85)', borderColor: STATUS.offline.color, borderWidth: 1 },
              },
            },
          }
        }),
      },
      // 集团调度中心：白色菱形 + 冰青光圈（不用黄色，黄色留给预警）
      {
        name: 'hq',
        type: 'effectScatter',
        coordinateSystem: 'geo',
        zlevel: 4,
        silent: true,
        symbol: 'diamond',
        symbolSize: 14,
        rippleEffect: { brushType: 'stroke', scale: 3.2, period: 3, number: 2, color: 'rgba(120, 230, 255, 0.9)' },
        itemStyle: { color: '#ffffff', shadowColor: 'rgba(140, 235, 255, 0.9)', shadowBlur: 14 },
        label: {
          show: true, position: 'bottom', distance: 10, formatter: HQ.name,
          color: '#f2fbff', fontSize: 14, padding: [4, 9],
          backgroundColor: 'rgba(6, 28, 56, 0.85)', borderColor: 'rgba(150, 230, 255, 0.6)', borderWidth: 1,
        },
        data: [{ name: HQ.name, value: [HQ.lon, HQ.lat] }],
      },
    ],
  }
}

function scsOption() {
  return {
    geo: {
      map: 'china',
      boundingCoords: [[105.6, 24.6], [124.4, 2.6]],
      layoutCenter: ['50%', '50%'],
      layoutSize: '100%',
      aspectScale: 0.82,
      silent: true,
      itemStyle: { areaColor: 'rgba(40, 112, 196, 0.95)', borderColor: 'rgba(170, 225, 255, 0.95)', borderWidth: 0.8 },
      label: { show: false },
      emphasis: { disabled: true },
    },
  }
}

onMounted(async () => {
  const full = await fetch('./geo/china.json').then((r) => r.json())
  if (!echarts.getMap('china')) echarts.registerMap('china', full)
  echarts.registerMap('china-main', mainGeo(full))
  const dpr = Math.min(3, (window.devicePixelRatio || 1) * Math.max(1, scale.value || 1))
  chart = echarts.init(el.value, null, { devicePixelRatio: dpr })
  chart.setOption(buildOption(), true)
  chart.on('click', (p) => p.seriesName === 'mines' && emit('select', p.data.code))
  chart.on('mouseover', (p) => p.seriesName === 'mines' && emit('hover', true))
  chart.on('mouseout', (p) => p.seriesName === 'mines' && emit('hover', false))
  scs = echarts.init(scsEl.value, null, { devicePixelRatio: dpr })
  scs.setOption(scsOption())
})
watch(() => [props.mines, props.focus], () => chart && chart.setOption(buildOption()), { deep: true })
onBeforeUnmount(() => { chart && chart.dispose(); scs && scs.dispose() })
</script>

<style scoped>
.stage { position: absolute; inset: 0; }
.chart { position: absolute; inset: 0; }
.scs {
  position: absolute;
  left: 1366px;
  top: 862px;
  width: 112px;
  height: 172px;
  border: 1px solid rgba(110, 190, 250, 0.4);
  background: rgba(4, 16, 36, 0.6);
  z-index: 2;
}
.scs-chart { position: absolute; inset: 4px 4px 22px; }
.scs span {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 3px;
  text-align: center;
  font-size: 13px;
  color: #8fb0d2;
}
.legend {
  position: absolute;
  left: 50%;
  bottom: 30px;
  transform: translateX(-50%);
  display: flex;
  gap: 22px;
  font-size: 13px;
  color: #8fb0d2;
  pointer-events: none;
  z-index: 2;
}
.legend span { display: flex; align-items: center; gap: 7px; }
.legend i { width: 8px; height: 8px; border-radius: 50%; }
.legend i.hq { width: 8px; height: 8px; border-radius: 0; background: #fff; transform: rotate(45deg); }
</style>
