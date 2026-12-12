<template>
  <div class="stage" :class="{ decor }">
    <!-- 底图（晕渲、省份、厚度、发光边）和边界流光自己画在两层画布上；上面的 ECharts 只画点、线、标签 -->
    <canvas ref="baseEl" class="base" />
    <canvas ref="flowEl" class="base" />
    <div ref="el" class="chart" />
    <!-- decor（登录页当背景用）：不要标牌、图例，只留地图、飞线、光圈；南海诸岛小框一定要有（版图完整，第八轮评审），位置由登录页自己挪 -->
    <template v-if="!decor">
      <MapTags :fusion="fusion" :focus="focus" :mines="mines" :alarms="alarms" :anchors="anchors" :point-hover="pointHover" :fx="fx" waves :ratio="GROUND[1] / GROUND[0]" :suppress-tip="suppressTip"
        @select="(c) => emit('select', c)" @detail="(c) => emit('detail', c)" @hover="(on) => emit('hover', on)" @open-alarms="(e) => emit('open-alarms', e)" />
      <MapLegend :data-bad="mines.some((m) => m.dq && m.dq.state !== 'loading')" />
    </template>
    <ScsInset />
  </div>
</template>

<script setup>
import { ref, onMounted, inject, onBeforeUnmount, watch } from 'vue'
import { echarts } from '../../utils/echarts'
import { MINES, HQ } from '../../config/mines'
import { STATUS, statusOf, DATA } from '../../config/dict'
import { prepareGeo, loadRelief, drawBase, startBorderFlow, loadChinaGeo, mainGeo, ASPECT, MINE_PROVINCES } from './baseMap'
import MapTags from './MapTags.vue'
import ScsInset from './ScsInset.vue'
import MapLegend from './MapLegend.vue'
import { LITE } from '../../config/lite'

const STILL = new URLSearchParams(location.search).has('still') // 截图用：流光停在固定位置

const props = defineProps({
  mines: { type: Array, required: true },
  alarms: { type: Array, default: () => [] }, // 悬停提示用
  focus: { type: String, default: null },
  paused: Boolean, // 3D 版拿来停镜头慢漂；2D 地图不动，用不到（声明了免得落到根元素上变成 paused="false"）
  fx: { type: Object, default: null }, // 报警时刻（④）：{ key, code }
  cam: { type: Object, default: null }, // 3D 版报警推近用；2D 不动地图，用不到
  go: Boolean, // 3D 版入场用（开场推近从这一刻算起）；2D 的入场是 LayoutA 里的 CSS 动画，用不到
  fusion: Boolean, // 融合版（?layout=fusion）：整张地图收在两翼中间，四周不压字；矿点不画光柱，标牌都用引线
  routes: { type: Boolean, default: true }, // 画不画各矿到调度中心的连线（融合版左上角的开关）
  decor: Boolean, // 登录页当背景用（2026-12-09）：只画地图、飞线、光圈，不要标牌、图例，也不接悬停
  suppressTip: Boolean, // 钉住了报警浮框：地图悬停框不弹（第九轮评审）
  center: { type: Array, default: null }, // 地图中心（ECharts layoutCenter），默认 ['50%', '55%']；登录页左移给登录框让位（第八轮评审）
})
// ready：底图画完了（入场动画 ⑥ 以它为第 0 秒）
const emit = defineEmits(['select', 'detail', 'hover', 'ready', 'open-alarms'])
const el = ref(null)
const baseEl = ref(null)
const flowEl = ref(null)
const anchors = ref(null) // 各矿点位的像素坐标，标牌层用
const pointHover = ref(null) // 鼠标停在哪个矿点上（悬停提示、暂停巡视都由 MapTags 统一管）
let chart = null
let stopFlow = null
const scale = inject('screenScale', { value: 1 })

// 主图：整个中国（北纬 17.9° 以北），地图铺满全屏，两侧被暗幕压住
// 融合版：没矿的省份压暗多少（?dim=0.3 试别的档）。现在线上那版 0.62，GPT 那版 0.15，第十六轮定取中间
const DIM = Number(new URLSearchParams(location.search).get('dim')) || 0.42
const MAIN = {
  map: 'china-main',
  boundingCoords: [[73.4, 53.7], [135.2, 17.9]],
  layoutCenter: props.center || (props.fusion ? [947, 554] : ['50%', '55%']),
  layoutSize: props.fusion ? 1000 : 1360,
  aspectScale: props.fusion ? 0.91 : ASPECT,
  roam: false,
}

// ECharts 只留一个透明的 geo 当坐标系，底图在 baseMap.js 里画
function geoLayers() {
  return [{ ...MAIN, silent: true, itemStyle: { areaColor: 'rgba(0,0,0,0)', borderColor: 'rgba(0,0,0,0)', borderWidth: 0 }, label: { show: false }, emphasis: { disabled: true } }]
}

const color = (s) => statusOf(s).color
// 数据新鲜度（A5，第十二轮第 6 题 9）：unknown = 什么都不知道（空心靛紫点、不扩散、没有光柱、静态靛紫虚线飞线）；
// frozen = 有旧数但库滞后 / 中断（点和光柱压暗、不扩散，飞线换成靛紫虚线）
const unknown = (m) => m.status === 'unknown'
const frozen = (m) => !!m.dq && !m.dq.empty && m.dq.state !== 'loading'
const dim = (m) => (frozen(m) ? 0.55 : 1)
// 地图上的点、线只用两种颜色：状态色（平时是青色）和冰白（高亮：飞线光点、巡视圈、调度中心）
const ICE = '#dff9ff'
const rgba = (hex, a) => {
  const n = parseInt(hex.slice(1), 16)
  return `rgba(${n >> 16}, ${(n >> 8) & 255}, ${n & 255}, ${a})`
}
// 贴地的椭圆：和地图厚度一样是"略微俯视"的感觉
const GROUND = props.fusion ? [26, 14] : [30, 12]
// 低功耗模式（?lite=1）：光圈都不扩散、飞线上的光点不走——ECharts 只要有一样在动，就每帧（笔记本 120Hz）重画整层；
// 都停了它就歇着，地图上只剩边界流光（约 15 帧）在动。报警、故障照样按颜色看得出来
const RIPPLE = LITE ? 'scatter' : 'effectScatter'

// 报警时刻（④）：2D 地图不缩放、不平移（四层叠在一起，缩放会把底图拉糊，也容易看晕），只动光影（第三轮评审第一部分第 2 条）：
// 该矿雷达波（MapTags 里画）、套红色双环；该矿飞线变粗变亮、光点跑快，其余飞线压暗；8 秒后和横幅一起恢复（第四轮评审：原来 6 秒，
// 横幅还在聚焦就先灭了）。聚焦期间该矿不画冰白巡视圈（和红双环叠在一起糊成粉白）。标牌轻跳也在 MapTags 里
const SPOT_MS = 8000
const spot = ref(null) // 正在聚焦的矿编码
let spotTimer
watch(() => props.fx && props.fx.key, () => {
  if (!props.fx) return
  spot.value = props.fx.code
  clearTimeout(spotTimer)
  spotTimer = setTimeout(() => (spot.value = null), SPOT_MS)
})

function buildOption() {
  const byCode = Object.fromEntries(props.mines.map((m) => [m.code, m]))
  const points = MINES.map((cfg) => ({ cfg, m: byCode[cfg.code] })).filter((x) => x.m)
  const maxSensors = Math.max(1, ...points.map((p) => p.m.sensors))
  const focusPt = points.find((p) => p.m.code === props.focus)
  const spotPt = spot.value && points.find((p) => p.m.code === spot.value)
  // 飞线：平时各自的样子；聚焦时该矿那条提亮提速，其余压暗到 0.15
  const flowLine = (p) => {
    const red = p.m.status === 'alarm'
    if (spotPt && p === spotPt) return { lineStyle: { color: STATUS.alarm.color, width: 2.2, opacity: 0.95 }, effect: { color: '#ffd0d6', period: 2.4, symbolSize: 5 } }
    if (spotPt) return { lineStyle: { color: red ? STATUS.alarm.color : STATUS.normal.color, opacity: 0.15 }, effect: { color: rgba(ICE, 0.25) } }
    // 融合版：正在巡视的那条线亮一档（标牌、光圈也一起亮），一眼看出此刻在看哪个矿
    if (props.fusion && p === focusPt) return { lineStyle: { color: red ? STATUS.alarm.color : STATUS.normal.color, opacity: 0.9, width: 1.8 }, effect: { color: red ? '#ffb3bd' : ICE } }
    return { lineStyle: { color: red ? STATUS.alarm.color : STATUS.normal.color, opacity: red ? 0.65 : 0.4 }, effect: { color: red ? '#ffb3bd' : ICE } }
  }

  return {
    animation: true,
    geo: geoLayers(),
    series: [
      // 数据有问题的矿：静态靛紫虚线飞线（不走光点）
      {
        name: 'flowData',
        type: 'lines',
        coordinateSystem: 'geo',
        zlevel: 2,
        silent: true,
        effect: { show: false },
        lineStyle: { width: 1.1, curveness: 0.2, type: [4, 4], color: DATA.color, opacity: 0.45 },
        data: !props.routes ? [] : points.filter((p) => p.m.status !== 'offline' && (unknown(p.m) || frozen(p.m))).map((p) => ({ coords: [[p.cfg.lon, p.cfg.lat], [HQ.lon, HQ.lat]] })),
      },
      // 飞线：各矿 → 集团调度中心（离线的矿、数据有问题的矿不画）；有报警的那条变红
      {
        name: 'flow',
        type: 'lines',
        coordinateSystem: 'geo',
        zlevel: 2,
        silent: true,
        effect: { show: props.routes && !LITE, period: 5, trailLength: 0.35, symbol: 'circle', symbolSize: 4 },
        lineStyle: { width: 1.2, curveness: 0.2 },
        data: !props.routes ? [] : points
          .filter((p) => p.m.status !== 'offline' && !unknown(p.m) && !frozen(p.m))
          .map((p) => ({ coords: [[p.cfg.lon, p.cfg.lat], [HQ.lon, HQ.lat]], ...flowLine(p) })),
      },
      // 贴地光圈：每个矿一圈椭圆，慢慢往外扩；调度中心用冰白
      {
        name: 'ground',
        type: RIPPLE,
        coordinateSystem: 'geo',
        zlevel: 3,
        silent: true,
        symbol: 'circle',
        symbolSize: GROUND,
        showEffectOn: 'render',
        data: [
          ...points.map((p) => {
            const c = color(p.m.status)
            const off = p.m.status === 'offline' || unknown(p.m) || frozen(p.m)
            const k = dim(p.m)
            return {
              value: [p.cfg.lon, p.cfg.lat],
              itemStyle: { color: rgba(c, unknown(p.m) ? 0 : 0.16 * k), borderColor: rgba(c, 0.8 * k), borderWidth: 1, borderType: unknown(p.m) ? 'dashed' : 'solid' },
              rippleEffect: { brushType: 'stroke', scale: off ? 1 : 2.2, period: 4, number: 1, color: rgba(c, 0.7 * k) },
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
        data: props.fusion ? [] : points.filter((p) => !unknown(p.m)).map((p) => {
          const h = 16 + ((p.m.sensors || 0) / maxSensors) * 32
          const c = color(p.m.status)
          const k = dim(p.m)
          return {
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: [3, h],
            symbolOffset: [0, -h / 2],
            itemStyle: { color: { type: 'linear', x: 0, y: 1, x2: 0, y2: 0, colorStops: [{ offset: 0, color: rgba(c, k) }, { offset: 0.55, color: rgba(c, 0.4 * k) }, { offset: 1, color: rgba(c, 0) }] } },
          }
        }),
      },
      // 巡视到的矿：外面套一个圈
      {
        name: 'focus',
        type: RIPPLE,
        coordinateSystem: 'geo',
        zlevel: 3,
        silent: true,
        symbolSize: [GROUND[0] * 2, GROUND[1] * 2],
        showEffectOn: 'render',
        rippleEffect: { brushType: 'stroke', scale: 1.7, period: 2.4, number: 1, color: rgba(ICE, 0.8) },
        itemStyle: { color: 'rgba(0,0,0,0)', borderColor: rgba(ICE, 0.95), borderWidth: 1.6 },
        data: focusPt && focusPt !== spotPt ? [{ value: [focusPt.cfg.lon, focusPt.cfg.lat] }] : [],
      },
      // 报警时刻：该矿套一个红色双环（呼吸）
      {
        name: 'spot',
        type: RIPPLE,
        coordinateSystem: 'geo',
        zlevel: 3,
        silent: true,
        symbolSize: [GROUND[0] * 2.2, GROUND[1] * 2.2],
        showEffectOn: 'render',
        rippleEffect: { brushType: 'stroke', scale: 1.6, period: 1.6, number: 2, color: rgba(STATUS.alarm.color, 0.9) },
        itemStyle: { color: rgba(STATUS.alarm.color, 0.1), borderColor: rgba('#ff6b7f', 0.95), borderWidth: 1.6, shadowColor: STATUS.alarm.color, shadowBlur: 10 },
        data: spotPt ? [{ value: [spotPt.cfg.lon, spotPt.cfg.lat] }] : [],
      },
      // 矿井点（矿名和标牌在 MapTags.vue 里，网页元素叠在上面）
      {
        name: 'mines',
        type: RIPPLE,
        coordinateSystem: 'geo',
        zlevel: 4,
        showEffectOn: 'render',
        data: points.map((p) => {
          const s = p.m.status
          const c = color(s)
          const hot = s === 'alarm' || s === 'fault'
          const still = unknown(p.m) || frozen(p.m) // 数据有问题：不扩散
          const k = dim(p.m)
          return {
            name: p.m.name,
            code: p.m.code,
            value: [p.cfg.lon, p.cfg.lat],
            symbolSize: hot ? 11 : unknown(p.m) ? 9 : 7,
            // 不知道的矿：空心靛紫环
            itemStyle: unknown(p.m)
              ? { color: 'rgba(0,0,0,0)', borderColor: c, borderWidth: 1.6, shadowBlur: 0 }
              : { color: rgba(c, k), shadowColor: c, shadowBlur: (hot ? 14 : 8) * k },
            // 平时不扩散（贴地光圈已经在动）；报警、故障才有一圈圈往外扩
            rippleEffect: { brushType: 'stroke', scale: still ? 1 : s === 'alarm' ? 5 : s === 'fault' ? 4 : 1, period: s === 'alarm' ? 1.6 : 2.4, number: hot ? 2 : 1 },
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
        data: [{ name: HQ.name, value: [HQ.lon, HQ.lat] }],
      },
    ],
  }
}

onMounted(async () => {
  const full = await loadChinaGeo()
  if (!echarts.getMap('china')) echarts.registerMap('china', full)
  echarts.registerMap('china-main', mainGeo(full))
  // 低功耗模式（?lite=1）：画布按 1 倍像素画（Mac 视网膜屏上像素少四分之三）
  const dpr = LITE ? 1 : Math.min(3, (window.devicePixelRatio || 1) * Math.max(1, scale.value || 1))
  chart = echarts.init(el.value, null, { devicePixelRatio: dpr })
  chart.setOption(buildOption(), true)
  chart.on('dblclick', (p) => p.seriesName === 'mines' && emit('detail', p.data.code))
  chart.on('click', (p) => p.seriesName === 'mines' && emit('select', p.data.code))
  chart.on('mouseover', (p) => p.seriesName === 'mines' && (pointHover.value = p.data.code))
  chart.on('mouseout', (p) => p.seriesName === 'mines' && (pointHover.value = null))

  // ECharts 的经纬度 → 像素是线性的，取两个点算系数，底图、流光和 ECharts 的点线就对齐了
  const a = chart.convertToPixel({ geoIndex: 0 }, [80, 50])
  const b = chart.convertToPixel({ geoIndex: 0 }, [130, 20])
  const kx = (b[0] - a[0]) / 50
  const ky = (b[1] - a[1]) / -30
  const proj = ([lon, lat]) => [a[0] + (lon - 80) * kx, a[1] + (lat - 50) * ky]
  anchors.value = { ...Object.fromEntries(MINES.map((m) => [m.code, proj([m.lon, m.lat])])), hq: proj([HQ.lon, HQ.lat]) }
  const W = el.value.clientWidth
  const H = el.value.clientHeight
  const geo = prepareGeo(mainGeo(full), MINE_PROVINCES)
  const relief = await loadRelief().catch(() => null) // 晕渲图没加载到也照样画，只是没有地形
  drawBase(baseEl.value, { geo, relief, proj, W, H, dpr, dim: props.fusion ? DIM : null })
  stopFlow = startBorderFlow(flowEl.value, { lines: geo.mineOutline, proj, W, H, dpr, still: STILL, fps: LITE ? 15 : 30 })
  emit('ready')
})
watch(() => [props.mines, props.focus, props.routes, spot.value], () => chart && chart.setOption(buildOption()), { deep: true })
onBeforeUnmount(() => { chart && chart.dispose(); stopFlow && stopFlow(); clearTimeout(spotTimer) })
</script>

<style scoped>
.stage { position: absolute; inset: 0; }
.chart { position: absolute; inset: 0; }
.base { position: absolute; left: 0; top: 0; width: 100%; height: 100%; pointer-events: none; }
/* 当背景用时不接鼠标（矿点不出手形、不触发悬停） */
.decor .chart { pointer-events: none; }
</style>
