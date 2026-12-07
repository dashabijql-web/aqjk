<template>
  <div class="stage">
    <!-- 底图（晕渲、省份、厚度、发光边）和边界流光自己画在两层画布上；上面的 ECharts 只画点、线、标签 -->
    <canvas ref="baseEl" class="base" />
    <canvas ref="flowEl" class="base" />
    <div ref="el" class="chart" />
    <!-- 南海诸岛小框：主图只画到海南岛，南海部分放这里，保证版图完整 -->
    <div class="scs">
      <canvas ref="scsEl" class="scs-chart" />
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
import { prepareGeo, loadRelief, drawBase, startBorderFlow } from './baseMap'

const STILL = new URLSearchParams(location.search).has('still') // 截图用：流光停在固定位置

const props = defineProps({
  mines: { type: Array, required: true },
  focus: { type: String, default: null },
})
const emit = defineEmits(['select', 'hover'])
const el = ref(null)
const baseEl = ref(null)
const flowEl = ref(null)
const scsEl = ref(null)
let chart = null
let stopFlow = null
const scale = inject('screenScale', { value: 1 })
const legend = Object.entries(STATUS).map(([key, v]) => ({ key, ...v }))

// 有矿的省份（含徐州所在的江苏）：底图上亮一档、外轮廓发光、走流光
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

// ECharts 只留一个透明的 geo 当坐标系，底图在 baseMap.js 里画
function geoLayers() {
  return [{ ...MAIN, silent: true, itemStyle: { areaColor: 'rgba(0,0,0,0)', borderColor: 'rgba(0,0,0,0)', borderWidth: 0 }, label: { show: false }, emphasis: { disabled: true } }]
}

const color = (s) => STATUS[s].color
// 地图上的点、线只用两种颜色：状态色（平时是青色）和冰白（高亮：飞线光点、巡视圈、调度中心）
const ICE = '#dff9ff'
const rgba = (hex, a) => {
  const n = parseInt(hex.slice(1), 16)
  return `rgba(${n >> 16}, ${(n >> 8) & 255}, ${n & 255}, ${a})`
}
// 贴地的椭圆：和地图厚度一样是"略微俯视"的感觉
const GROUND = [30, 12]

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
        effect: { show: true, period: 5, trailLength: 0.35, symbol: 'circle', symbolSize: 4 },
        lineStyle: { width: 1.2, curveness: 0.2 },
        data: points
          .filter((p) => p.m.status !== 'offline')
          .map((p) => ({
            coords: [[p.cfg.lon, p.cfg.lat], [HQ.lon, HQ.lat]],
            lineStyle: { color: p.m.status === 'alarm' ? STATUS.alarm.color : STATUS.normal.color, opacity: p.m.status === 'alarm' ? 0.65 : 0.4 },
            effect: { color: p.m.status === 'alarm' ? '#ffb3bd' : ICE },
          })),
      },
      // 贴地光圈：每个矿一圈椭圆，慢慢往外扩；调度中心用冰白
      {
        name: 'ground',
        type: 'effectScatter',
        coordinateSystem: 'geo',
        zlevel: 3,
        silent: true,
        symbol: 'circle',
        symbolSize: GROUND,
        showEffectOn: 'render',
        data: [
          ...points.map((p) => {
            const c = color(p.m.status)
            const off = p.m.status === 'offline'
            return {
              value: [p.cfg.lon, p.cfg.lat],
              itemStyle: { color: rgba(c, 0.16), borderColor: rgba(c, 0.8), borderWidth: 1 },
              rippleEffect: { brushType: 'stroke', scale: off ? 1 : 2.2, period: 4, number: 1, color: rgba(c, 0.7) },
            }
          }),
          {
            value: [HQ.lon, HQ.lat],
            symbolSize: [GROUND[0] * 1.3, GROUND[1] * 1.3],
            itemStyle: { color: rgba(ICE, 0.16), borderColor: rgba(ICE, 0.85), borderWidth: 1 },
            rippleEffect: { brushType: 'stroke', scale: 2.4, period: 3, number: 2, color: rgba(ICE, 0.8) },
          },
        ],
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
          const h = 16 + (p.m.sensors / maxSensors) * 32
          const c = color(p.m.status)
          return {
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: [3, h],
            symbolOffset: [0, -h / 2],
            itemStyle: { color: { type: 'linear', x: 0, y: 1, x2: 0, y2: 0, colorStops: [{ offset: 0, color: rgba(c, 1) }, { offset: 0.55, color: rgba(c, 0.4) }, { offset: 1, color: rgba(c, 0) }] } },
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
        symbolSize: [GROUND[0] * 2, GROUND[1] * 2],
        showEffectOn: 'render',
        rippleEffect: { brushType: 'stroke', scale: 1.7, period: 2.4, number: 1, color: rgba(ICE, 0.8) },
        itemStyle: { color: 'rgba(0,0,0,0)', borderColor: rgba(ICE, 0.95), borderWidth: 1.6 },
        data: focusPt ? [{ value: [focusPt.cfg.lon, focusPt.cfg.lat] }] : [],
      },
      // 矿井点 + 标签：正常的只写矿名、不加框；报警红、故障橙、离线灰才挂标牌
      {
        name: 'mines',
        type: 'effectScatter',
        coordinateSystem: 'geo',
        zlevel: 4,
        showEffectOn: 'render',
        // 挤在一起的点（张双楼）标签挪开，细引线连回点位
        labelLayout: (params) => {
          const c = points[params.dataIndex]?.cfg.callout
          return c ? { dx: c[0], dy: c[1] } : {}
        },
        labelLine: { show: true, showAbove: false, lineStyle: { color: 'rgba(160, 225, 255, 0.7)', width: 1 } },
        data: points.map((p) => {
          const s = p.m.status
          const c = color(s)
          const hot = s === 'alarm' || s === 'fault'
          return {
            name: p.m.name,
            code: p.m.code,
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: hot ? 11 : 7,
            itemStyle: { color: c, shadowColor: c, shadowBlur: hot ? 14 : 8 },
            // 平时不扩散（贴地光圈已经在动）；报警、故障才有一圈圈往外扩
            rippleEffect: { brushType: 'stroke', scale: s === 'alarm' ? 5 : s === 'fault' ? 4 : 1, period: s === 'alarm' ? 1.6 : 2.4, number: hot ? 2 : 1 },
            label: {
              show: true,
              position: p.cfg.label,
              distance: p.cfg.label === 'left' || p.cfg.label === 'right' ? 13 : 9, // 左右要让开贴地光圈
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
        type: 'scatter',
        coordinateSystem: 'geo',
        zlevel: 4,
        silent: true,
        symbol: 'diamond',
        symbolSize: 14,
        itemStyle: { color: '#ffffff', shadowColor: rgba(ICE, 0.95), shadowBlur: 14 },
        labelLayout: { dx: HQ.callout[0], dy: HQ.callout[1] },
        labelLine: { show: true, showAbove: false, lineStyle: { color: 'rgba(160, 225, 255, 0.7)', width: 1 } },
        label: {
          show: true, position: 'right', distance: 10, formatter: HQ.name,
          color: '#f2fbff', fontSize: 14, padding: [4, 9],
          backgroundColor: 'rgba(6, 28, 56, 0.85)', borderColor: 'rgba(150, 230, 255, 0.6)', borderWidth: 1,
        },
        data: [{ name: HQ.name, value: [HQ.lon, HQ.lat] }],
      },
    ],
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

  // ECharts 的经纬度 → 像素是线性的，取两个点算系数，底图、流光和 ECharts 的点线就对齐了
  const a = chart.convertToPixel({ geoIndex: 0 }, [80, 50])
  const b = chart.convertToPixel({ geoIndex: 0 }, [130, 20])
  const kx = (b[0] - a[0]) / 50
  const ky = (b[1] - a[1]) / -30
  const proj = ([lon, lat]) => [a[0] + (lon - 80) * kx, a[1] + (lat - 50) * ky]
  const W = el.value.clientWidth
  const H = el.value.clientHeight
  const geo = prepareGeo(mainGeo(full), MINE_PROVINCES)
  const relief = await loadRelief().catch(() => null) // 晕渲图没加载到也照样画，只是没有地形
  drawBase(baseEl.value, { geo, relief, proj, W, H, dpr })
  stopFlow = startBorderFlow(flowEl.value, { lines: geo.mineOutline, proj, W, H, dpr, still: STILL })

  // 南海诸岛小框：同样的画法，缩小版（不画晕渲，那一带图上没有）
  const sw = scsEl.value.clientWidth
  const sh = scsEl.value.clientHeight
  const box = [[105.6, 24.6], [124.4, 2.6]] // 经纬度范围：左上、右下
  const sx = Math.min(sw / ((box[1][0] - box[0][0]) * MAIN.aspectScale), sh / (box[0][1] - box[1][1]))
  const ox = (sw - (box[1][0] - box[0][0]) * MAIN.aspectScale * sx) / 2
  const oy = (sh - (box[0][1] - box[1][1]) * sx) / 2
  const sproj = ([lon, lat]) => [ox + (lon - box[0][0]) * MAIN.aspectScale * sx, oy + (box[0][1] - lat) * sx]
  drawBase(scsEl.value, { geo: prepareGeo(full, MINE_PROVINCES), relief: null, proj: sproj, W: sw, H: sh, dpr, small: true })
})
watch(() => [props.mines, props.focus], () => chart && chart.setOption(buildOption()), { deep: true })
onBeforeUnmount(() => { chart && chart.dispose(); stopFlow && stopFlow() })
</script>

<style scoped>
.stage { position: absolute; inset: 0; }
.chart { position: absolute; inset: 0; }
.base { position: absolute; left: 0; top: 0; width: 100%; height: 100%; pointer-events: none; }
.scs {
  position: absolute;
  left: 1366px; /* 不能再往左：台湾在 x≈1325～1350 */
  top: 872px;
  width: 96px; /* 右边到 1462，离右翼（x=1488）留 26px */
  height: 158px;
  border: 1px solid rgba(110, 190, 250, 0.4);
  background: rgba(4, 16, 36, 0.6);
  z-index: 2;
}
.scs-chart { position: absolute; left: 4px; top: 4px; width: calc(100% - 8px); height: calc(100% - 26px); }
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
  left: 760px; /* 不压在海南岛上（海南岛在 x≈1090 一带） */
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
