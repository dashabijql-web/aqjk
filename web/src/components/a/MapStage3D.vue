<template>
  <!-- B 版 3D 地图（⑤，网址 ?v=3d）。对外接口和 MapStage.vue 一样，外围不动。
       标牌、南海诸岛小框、图例和 2D 版共用同一套网页元素：3D 坐标投影成屏幕像素传给 MapTags -->
  <div class="stage">
    <div ref="el" class="gl" />
    <MapTags class="in3d" :mines="mines" :alarms="alarms" :anchors="anchors" :hidden="hiddenTags" :point-hover="pointHover" :pad="8" :fx="fx" :suppress-tip="suppressTip" @select="(c) => emit('select', c)" @hover="(on) => emit('hover', on)" @open-alarms="(e) => emit('open-alarms', e)" @drill-mine="(c, n) => emit('drill-mine', c, n)" />
    <ScsInset />
    <MapLegend />
  </div>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import * as THREE from 'three'
import { EffectComposer } from 'three/addons/postprocessing/EffectComposer.js'
import { RenderPass } from 'three/addons/postprocessing/RenderPass.js'
import { UnrealBloomPass } from 'three/addons/postprocessing/UnrealBloomPass.js'
import { OutputPass } from 'three/addons/postprocessing/OutputPass.js'
import { ShaderPass } from 'three/addons/postprocessing/ShaderPass.js'
import { Line2 } from 'three/addons/lines/Line2.js'
import { LineMaterial } from 'three/addons/lines/LineMaterial.js'
import { LineGeometry } from 'three/addons/lines/LineGeometry.js'
import { MINES, HQ } from '../../config/mines'
import { STATUS } from '../../config/dict'
import { loadChinaGeo, mainGeo, prepareGeo, loadRelief, drawBase, drawGround, ASPECT, MINE_PROVINCES, RELIEF } from './baseMap'
import MapTags from './MapTags.vue'
import ScsInset from './ScsInset.vue'
import MapLegend from './MapLegend.vue'
import { LITE } from '../../config/lite'

const Q = new URLSearchParams(location.search)
const STILL = Q.has('still') // 截图用：不推近、不漂移，画面停在固定的一帧
const AT = Q.has('at') ? Number(Q.get('at')) : null // 截图用：配合 ?still=1，画出开场后第几秒的样子（看推近、漂移）

const props = defineProps({
  mines: { type: Array, required: true },
  alarms: { type: Array, default: () => [] }, // 悬停提示用
  focus: { type: String, default: null },
  paused: Boolean, // 鼠标停在标牌、名册、巡视卡上（巡视已暂停）：镜头慢漂也停下
  fx: { type: Object, default: null }, // 报警时刻（④）：{ key, code }——雷达波、红色双环、飞线提亮
  cam: { type: Object, default: null }, // 报警时刻要推近的矿：{ key, code }；横幅退了变回 null，镜头跟着退回
  go: Boolean, // 入场动画（⑥）开始了：开场推近从这一刻算起，和外围的错开出场对上
  suppressTip: Boolean, // 钉住了报警浮框或打开指挥舱时不弹地图悬停框
  suspended: Boolean, // 指挥舱/简报浮层打开时彻底暂停 3D 渲染循环，省电降 GPU 占用
})
// ready：场景建好了（入场动画以"地图和数据都到了"为第 0 秒，LayoutA 收到后把 go 设成 true）
const emit = defineEmits(['select', 'hover', 'ready', 'open-alarms', 'drill-mine'])
const el = ref(null)
const anchors = ref(null)
const hiddenTags = ref([])
const pointHover = ref(null) // 鼠标停在哪个矿点（小球、光柱）上，见下面"拾取"

// ---------- 视觉参数（⑤d：三种方向对比后用户选了 1「深空浮雕」，并按 Claude 的建议从 2「冰晶厚墙」借了厚度，2026-12-08） ----------
// 起点是 Gemini 第三轮评审给的参数（docs/布局评审-Gemini-第三轮.md 第三部分），按截图调过；另外两种的截图在 docs/3D方向/。
// 高度单位：1 = 1 个纬度（中国东西宽约 51）。有矿的 5 个省高出一截（"聚光"变成台阶），沿有矿省份外轮廓立一圈矮光墙
const ST = {
  cam: { fov: 34, pitch: 46, yaw: -4 },
  hOther: 1.4, hMine: 2.5, hIsland: 0.22, // 沿海小岛压矮（第五轮评审）
  sides: { mine: ['#06203f', [0.2, 0.62, 0.95]], other: ['#030e1f', '#164a80'] }, // 有矿省份侧壁上沿亮一点（借方案 2）
  outline: 1.05, mineOutline: 1.3,
  wall: { h: 1.1, alpha: 0.3, color: '#3fd8ff' },
  ground: 1, pillar: 1,
  bloom: { strength: 0.5, radius: 0.45 },
}
const H_MINE = ST.hMine

// 点、线的效果强度。2026-12-08 用户定：默认用"张扬"版；领导要是嫌太花，换回"收敛"版——
// 网址加 ?fx=1 先看效果，确定了就把下面的 FX_DEFAULT 改成 '1'。两套的截图在 docs/3D方向/效果-张扬.png、效果-收敛.png
const FX_DEFAULT = '2'
const FX = (Q.get('fx') || FX_DEFAULT) === '2'
  ? {
      ring: 0.5, // 贴地光圈半径
      ripple: { alarm: [5, 1.6, 2], fault: [4, 2.4, 2], normal: [2.4, 4, 1] }, // [扩散倍数, 周期秒, 几圈]，和 2D 一样大
      rippleMax: 0.95, rippleMaxNormal: 0.75,
      pillar: 1.45, pillarGlow: 3.2, cap: 0.1,
      flow: { glow: 2.8, width: 2.6, dash: 9 }, // 边界流光
      head: 3.4, baseA: [0.7, 0.42], // 飞线光头亮度、线身透明度 [报警, 平时]
      wall: { h: 1.6, alpha: 0.46 },
      bloom: 0.72,
    }
  : { // 收敛版

      ring: 0.42,
      ripple: { alarm: [3, 1.6, 2], fault: [2.6, 2.4, 2], normal: [1.9, 4, 1] },
      rippleMax: 0.7, rippleMaxNormal: 0.5,
      pillar: 1, pillarGlow: 2.4, cap: 0.07,
      flow: { glow: 1.9, width: 2, dash: 6 },
      head: 2.6, baseA: [0.55, 0.32],
      wall: { h: ST.wall.h, alpha: ST.wall.alpha },
      bloom: ST.bloom.strength,
    }

// 世界坐标：1 = 1 个纬度；经度方向乘 ASPECT（和 2D 版一样的线性投影，点位、标牌和 2D 版一一对应）
const LON0 = 104
const LAT0 = 36
const ICE = '#dff9ff'
// 地图在屏幕上的位置和大小，和 2D 版差不多（中心、宽、高，单位像素）
const FRAME = { cx: 960, cy: 588, w: 1060, h: 720 }
const INTRO = 2.6 // 开场推近几秒（第五轮评审 3.2→2.6：原来最后 0.8 秒几乎不动、只是拖尾，改完和外围约 2.5 秒同时到位）

const toWorld = (lon, lat, h = 0) => new THREE.Vector3((lon - LON0) * ASPECT, h, -(lat - LAT0))
const hdr = (hex, k) => new THREE.Color(hex).multiplyScalar(k) // 乘到超过 1，辉光才会挑中它
const color3 = (c) => (Array.isArray(c) ? new THREE.Color(c[0], c[1], c[2]) : new THREE.Color(c))
const deg = (d) => (d * Math.PI) / 180
// 贴着侧壁、顶边的线和光墙，和省份的面在同一个位置，镜头一动显卡每帧判断"谁在前"的结果会变，就一闪一闪（深度冲突）。
// 让它们在深度上往前让一点，结果就固定了（2026-12-08 用户发现的闪烁）。
// 让多少：深度缓冲 24 位、近平面 0.5、镜头距离约 60 时，1 个单位约 0.0004 个世界单位；线和侧壁在屏幕上实际差约 0.03，
// 取 100 个单位（约 0.04）。只让 4 个单位时海岸线上还有零星的像素在眨
const FRONT = { polygonOffset: true, polygonOffsetFactor: -1, polygonOffsetUnits: -100 }

let renderer, composer, scene, camera, raf, dpr, W, H
let view = null // 镜头最终位置：{ yaw, pitch, dist, target }
let dyn = null // 随数据变的东西（矿点、光柱、飞线、巡视圈），数据一变整组重建
let anim = [] // 随数据变的动画：(t) => void
let animStatic = [] // 不随数据变的动画（边界流光、光墙扫光）
let flowMats = []

// ---------- 省份：按真实轮廓挤出 ----------
function clean(ring) {
  const out = []
  for (const p of ring) {
    const q = out[out.length - 1]
    if (!q || Math.abs(p[0] - q[0]) > 1e-6 || Math.abs(p[1] - q[1]) > 1e-6) out.push(p)
  }
  const a = out[0]
  const b = out[out.length - 1]
  if (out.length > 1 && Math.abs(a[0] - b[0]) < 1e-6 && Math.abs(a[1] - b[1]) < 1e-6) out.pop()
  return out
}
const v2 = ([lon, lat]) => new THREE.Vector2((lon - LON0) * ASPECT, lat - LAT0)
function shapesOf(feature) {
  const g = feature.geometry
  const polys = g.type === 'Polygon' ? [g.coordinates] : g.coordinates
  const out = []
  for (const [outer, ...holes] of polys) {
    const o = clean(outer)
    if (o.length < 3) continue
    const s = new THREE.Shape(o.map(v2))
    s.holes = holes.map(clean).filter((h) => h.length >= 3).map((h) => new THREE.Path(h.map(v2)))
    out.push(s)
  }
  return out
}

// 侧壁：从下到上的渐变（顶点色，可以超过 1 让上沿泛光）
// 小岛：面积（世界单位，约等于"度²"）小于 0.15 的单块陆地，比如舟山群岛、福建和广东沿海的岛；台湾、海南岛远大于这个数
const isIsland = (shape) => Math.abs(THREE.ShapeUtils.area(shape.getPoints())) < 0.15
const closed = (r) => r.length > 2 && Math.abs(r[0][0] - r[r.length - 1][0]) < 1e-6 && Math.abs(r[0][1] - r[r.length - 1][1]) < 1e-6
const perimeter = (r) => r.reduce((s, p, i) => (i ? s + Math.hypot((p[0] - r[i - 1][0]) * ASPECT, p[1] - r[i - 1][1]) : 0), 0)

function paintSides(geom, h, [bottom, top]) {
  const pos = geom.attributes.position
  const col = new Float32Array(pos.count * 3)
  const c0 = color3(bottom)
  const c1 = color3(top)
  const c = new THREE.Color()
  for (let i = 0; i < pos.count; i++) {
    c.copy(c0).lerp(c1, Math.pow(pos.getZ(i) / h, 1.4))
    col.set([c.r, c.g, c.b], i * 3)
  }
  geom.setAttribute('color', new THREE.BufferAttribute(col, 3))
}

// 晕渲图范围内的经纬度 → 挤出体顶面的贴图坐标（顶面 UV 就是形状平面坐标 x、y）
function mapToRelief(tex) {
  const lonSpan = RELIEF.lon1 - RELIEF.lon0
  const latSpan = RELIEF.lat0 - RELIEF.lat1
  tex.repeat.set(1 / (lonSpan * ASPECT), 1 / latSpan)
  tex.offset.set((LON0 - RELIEF.lon0) / lonSpan, (LAT0 - RELIEF.lat1) / latSpan)
  return tex
}

// 折线去掉前后重复的点：长度为 0 的线段，粗线着色器算方向时会得到"非数字"（NaN），
// 经辉光扩散成一闪一闪的大黑块（2026-12-08 用户发现，录屏逐帧查到；Mac 显卡上才明显）
function dedupe(ring) {
  const out = []
  for (const p of ring) {
    const q = out[out.length - 1]
    if (!q || Math.abs(p[0] - q[0]) > 1e-5 || Math.abs(p[1] - q[1]) > 1e-5) out.push(p)
  }
  return out
}

// ---------- 光墙、边界流光 ----------
const WALL_VS = `varying vec2 vUv; void main() { vUv = uv; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`
const WALL_FS = `
uniform vec3 uColor; uniform float uAlpha;
varying vec2 vUv;
void main() {
  float a = pow(clamp(1.0 - vUv.y, 0.0, 1.0), 1.8) * uAlpha; // 下亮上淡（底数夹到 0 以上，见 PILLAR_FS 的说明）
  gl_FragColor = vec4(uColor * a, a);
}`
// 沿着一组折线立一圈竖墙：uv.x = 走过的距离，uv.y = 0 底 / 1 顶
function wall(rings, h0, h1, { color, alpha }) {
  const pos = []
  const uv = []
  const idx = []
  let base = 0
  for (const r0 of rings) {
    const r = dedupe(r0)
    if (r.length < 2) continue
    let d = 0
    let prev = null
    r.forEach(([lon, lat], i) => {
      const p = toWorld(lon, lat, 0)
      if (prev) d += p.distanceTo(prev)
      prev = p
      pos.push(p.x, h0, p.z, p.x, h1, p.z)
      uv.push(d, 0, d, 1)
      if (i) { const a = base + (i - 1) * 2; idx.push(a, a + 1, a + 2, a + 1, a + 3, a + 2) }
    })
    base += r.length * 2
  }
  const g = new THREE.BufferGeometry()
  g.setAttribute('position', new THREE.Float32BufferAttribute(pos, 3))
  g.setAttribute('uv', new THREE.Float32BufferAttribute(uv, 2))
  g.setIndex(idx)
  const m = new THREE.ShaderMaterial({
    uniforms: { uColor: { value: hdr(color, 1.6) }, uAlpha: { value: alpha } },
    vertexShader: WALL_VS, fragmentShader: WALL_FS,
    transparent: true, depthWrite: false, side: THREE.DoubleSide, blending: THREE.AdditiveBlending, ...FRONT,
  })
  return new THREE.Mesh(g, m)
}

// 边界流光：粗线的虚线功能改成"一段光沿线走、尾巴渐隐"（和 2D 版一样每秒约 2.5 个单位，大圈一圈约 1 分钟）
const DASH_LINE = 'if ( mod( vLineDistance + dashOffset, dashSize + gapSize ) > dashSize ) discard; // todo - FIX'
function flowLine(r0, h, color, width) {
  const r = dedupe(r0)
  if (r.length < 2) return null
  const pts = r.map(([lon, lat]) => toWorld(lon, lat, h))
  let L = 0
  for (let i = 1; i < pts.length; i++) L += pts[i].distanceTo(pts[i - 1])
  if (L < 3) return null
  const n = L > 60 ? 2 : 1 // 大圈两道光、小圈一道
  const period = L / n
  const dash = Math.min(FX.flow.dash, period * 0.18)
  const g = new LineGeometry()
  g.setPositions(pts.flatMap((v) => [v.x, v.y, v.z]))
  const m = new LineMaterial({ color, linewidth: width * dpr, dashed: true, dashSize: dash, gapSize: period - dash, toneMapped: false, transparent: true, depthWrite: false, ...FRONT })
  m.onBeforeCompile = (sh) => {
    sh.fragmentShader = sh.fragmentShader.replace(DASH_LINE, 'float dashF = mod( vLineDistance + dashOffset, dashSize + gapSize ); if ( dashF > dashSize ) discard; alpha *= pow( clamp( dashF / dashSize, 0.0, 1.0 ), 1.8 );')
  }
  const line = new Line2(g, m)
  line.computeLineDistances()
  const phase = L * 0.37
  animStatic.push((t) => { m.dashOffset = -(t * 2.5 + phase) })
  return line
}

function buildProvinces(full, relief) {
  const geoMain = mainGeo(full)
  const geo = prepareGeo(geoMain, MINE_PROVINCES)
  const lonSpan = RELIEF.lon1 - RELIEF.lon0
  const latSpan = RELIEF.lat0 - RELIEF.lat1

  // 顶面贴图：和 2D 版同一个画法（晕渲 + 聚光 + 省界 + 发光外轮廓），按经纬度画成一张图
  const TW = 1400
  const TH = Math.round((TW * latSpan) / (lonSpan * ASPECT))
  const tproj = ([lon, lat]) => [((lon - RELIEF.lon0) / lonSpan) * TW, ((RELIEF.lat0 - lat) / latSpan) * TH]
  const topCanvas = document.createElement('canvas')
  drawBase(topCanvas, { geo, relief, proj: tproj, W: TW, H: TH, dpr: 2, flat: true })
  const topTex = mapToRelief(new THREE.CanvasTexture(topCanvas))
  topTex.colorSpace = THREE.SRGBColorSpace
  topTex.anisotropy = renderer.capabilities.getMaxAnisotropy()
  const capMat = new THREE.MeshBasicMaterial({ map: topTex })
  const sideMine = new THREE.MeshBasicMaterial({ vertexColors: true, toneMapped: false })
  const sideOther = new THREE.MeshBasicMaterial({ vertexColors: true, toneMapped: false })

  const group = new THREE.Group()
  group.rotation.x = -Math.PI / 2 // 形状画在 xy 平面、往 z 挤出；转过来后 z 朝上、北在远处
  for (const f of geoMain.features) {
    if (String(f.properties.adcode) === '100000_JD') continue
    const mine = MINE_PROVINCES.includes(f.properties.name)
    const h = mine ? ST.hMine : ST.hOther
    const shapes = shapesOf(f)
    // 沿海小岛单独压矮：按省的高度挤出时，舟山、福建、广东一带的小岛成了一根根细竖柱，像碎片（第五轮评审）
    const small = shapes.filter(isIsland)
    for (const [list, hh] of [[shapes.filter((x) => !small.includes(x)), h], [small, ST.hIsland]]) {
      if (!list.length) continue
      const geom = new THREE.ExtrudeGeometry(list, { depth: hh, bevelEnabled: false, curveSegments: 1 })
      paintSides(geom, hh, mine ? ST.sides.mine : ST.sides.other)
      group.add(new THREE.Mesh(geom, [capMat, mine ? sideMine : sideOther]))
    }
  }
  // 九段线（主图里只有台湾以东几小段）：薄薄一层亮色
  const jd = geoMain.features.find((f) => String(f.properties.adcode) === '100000_JD')
  if (jd) {
    const geom = new THREE.ExtrudeGeometry(shapesOf(jd), { depth: 0.15, bevelEnabled: false, curveSegments: 1 })
    group.add(new THREE.Mesh(geom, new THREE.MeshBasicMaterial({ color: '#82d7ff' })))
  }
  scene.add(group)

  // 国界、海岸线贴着地面一圈微光；有矿省份的外轮廓沿顶边一圈亮线 + 流光
  const line = (rings, h, color, width) => {
    for (const r0 of rings) {
      const r = dedupe(r0)
      if (r.length < 2) continue
      const g = new LineGeometry()
      g.setPositions(r.flatMap(([lon, lat]) => { const v = toWorld(lon, lat, h); return [v.x, v.y, v.z] }))
      scene.add(new Line2(g, new LineMaterial({ color, linewidth: width * dpr, toneMapped: false, ...FRONT })))
    }
  }
  // 小岛的那一圈不画：贴地亮线在小岛底下会亮成一个个光点（第五轮评审）。只跳过自成一圈的短环，大陆海岸线是连着的长线，不受影响
  line(geo.outline.filter((r) => !(closed(r) && perimeter(r) < 2.5)), 0.02, hdr('#22e4ff', ST.outline), 1.2)
  line(geo.mineOutline, ST.hMine + 0.015, hdr('#8eefff', ST.mineOutline), 1.4)
  for (const r of geo.mineOutline) {
    const f = flowLine(r, ST.hMine + 0.03, hdr('#bff4ff', FX.flow.glow), FX.flow.width)
    if (f) scene.add(f)
  }

  // 沿有矿省份外轮廓的矮光墙
  scene.add(wall(geo.mineOutline, ST.hMine, ST.hMine + FX.wall.h, { color: ST.wall.color, alpha: FX.wall.alpha }))

  // 地图外面的地面：一层很淡的地形，四边淡出
  const groundCanvas = document.createElement('canvas')
  if (relief) drawGround(groundCanvas, { relief, W: 1600, H: Math.round((1600 * latSpan) / (lonSpan * ASPECT)) })
  const groundTex = new THREE.CanvasTexture(groundCanvas)
  groundTex.colorSpace = THREE.SRGBColorSpace
  const ground = new THREE.Mesh(
    new THREE.PlaneGeometry(lonSpan * ASPECT, latSpan),
    new THREE.MeshBasicMaterial({ map: groundTex, transparent: true, opacity: ST.ground, depthWrite: false }),
  )
  ground.rotation.x = -Math.PI / 2
  ground.position.copy(toWorld((RELIEF.lon0 + RELIEF.lon1) / 2, (RELIEF.lat0 + RELIEF.lat1) / 2, -0.02))
  ground.renderOrder = -1
  scene.add(ground)

  return geo
}

// ---------- 矿点、光柱、贴地光圈、飞线、巡视圈、调度中心 ----------
const PILLAR_VS = `varying float vY; void main() { vY = uv.y; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`
// pow 的底数一律先夹到 0 以上：插值出来的纹理坐标在边上会略超过 1，负数的乘方在 Mac 显卡上是 NaN
const PILLAR_FS = `uniform vec3 uColor; varying float vY; void main() { float a = pow(clamp(1.0 - vY, 0.0, 1.0), 1.6); gl_FragColor = vec4(uColor * a, a); }`
const FLOW_VS = `varying vec2 vUv; void main() { vUv = uv; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`
const FLOW_FS = `
uniform vec3 uBase; uniform vec3 uHead; uniform float uTime; uniform float uPhase; uniform float uBaseA;
varying vec2 vUv;
void main() {
  float p = fract(uTime * 0.2 + uPhase);      // 光点走到哪了（5 秒走一趟，和 2D 一样）
  float d = p - vUv.x;                          // 在光点后面多远
  float head = d >= 0.0 && d < 0.22 ? pow(clamp(1.0 - d / 0.22, 0.0, 1.0), 2.2) : 0.0;
  head *= smoothstep(0.04, 0.14, vUv.x);        // 光头出发后慢慢亮起来：一出发就是最亮的话会扫过矿名（第五轮评审）
  // 两头淡出：十几条线都汇到调度中心，不淡出的话那里叠成一大团白光（第五轮评审：0.86～1.0 时还是一团白，提前到 0.76～0.96）
  float ends = smoothstep(0.0, 0.05, vUv.x) * (1.0 - smoothstep(0.76, 0.96, vUv.x));
  gl_FragColor = vec4((uBase * uBaseA + uHead * head) * ends, (uBaseA + head) * ends);
}`

function flatRing(r0, r1, color, opacity) {
  const m = new THREE.Mesh(
    new THREE.RingGeometry(r0, r1, 64),
    new THREE.MeshBasicMaterial({ color, transparent: true, opacity, depthWrite: false, toneMapped: false, side: THREE.DoubleSide }),
  )
  m.rotation.x = -Math.PI / 2
  return m
}
// 一圈圈往外扩的光圈（扩得不大、越扩越淡：陕甘一带几个矿挨得近，扩大了会叠成一片）
function ripple(pos, color, { scale, period, number = 1, r = FX.ring, max = FX.rippleMax, parent = dyn }) {
  for (let k = 0; k < number; k++) {
    const m = flatRing(r * 0.88, r, color, 1)
    m.position.copy(pos)
    parent.add(m)
    anim.push((t) => {
      const f = ((t / period + k / number) % 1 + 1) % 1
      m.scale.setScalar(1 + (scale - 1) * f)
      // 先淡入再扩散淡出：直接从最亮开始的话，每圈开头会"啪"地亮一下，看着像在闪
      m.material.opacity = max * Math.min(1, f / 0.15) * Math.pow(1 - f, 1.5)
    })
  }
}

function buildDynamic() {
  if (!scene) return
  if (dyn) {
    scene.remove(dyn)
    dyn.traverse((o) => { o.geometry && o.geometry.dispose(); o.material && o.material.dispose && o.material.dispose() })
  }
  dyn = new THREE.Group()
  anim = []
  flowMats = []
  pickers.forEach((m) => m.geometry.dispose())
  pickers = []
  const byCode = Object.fromEntries(props.mines.map((m) => [m.code, m]))
  const points = MINES.map((cfg) => ({ cfg, m: byCode[cfg.code] })).filter((x) => x.m)
  const maxSensors = Math.max(1, ...points.map((p) => p.m.sensors))
  const hq = toWorld(HQ.lon, HQ.lat, H_MINE + 0.03)

  for (const { cfg, m } of points) {
    const s = m.status
    const c = STATUS[s].color
    const hot = s === 'alarm' || s === 'fault'
    const base = toWorld(cfg.lon, cfg.lat, H_MINE + 0.03)
    // 矿点
    const dot = new THREE.Mesh(new THREE.SphereGeometry(hot ? 0.18 : 0.13, 20, 14), new THREE.MeshBasicMaterial({ color: hdr(c, hot ? 3 : 2), toneMapped: false }))
    dot.position.copy(base).add(new THREE.Vector3(0, 0.08, 0))
    dyn.add(dot)
    // 细光柱：高度表示测点多少；顶上一颗小光点
    const h = (1.2 + (m.sensors / maxSensors) * 2.4) * ST.pillar * FX.pillar
    const pillar = new THREE.Mesh(
      new THREE.CylinderGeometry(0.045, 0.045, h, 12, 1, true),
      new THREE.ShaderMaterial({ uniforms: { uColor: { value: hdr(c, FX.pillarGlow) } }, vertexShader: PILLAR_VS, fragmentShader: PILLAR_FS, transparent: true, depthWrite: false, blending: THREE.AdditiveBlending }),
    )
    pillar.position.copy(base).add(new THREE.Vector3(0, h / 2, 0))
    dyn.add(pillar)
    // 拾取柱：不画出来，只给鼠标拾取用。小球、光柱都很细（屏幕上几个像素），按它们拾取很难对准，
    // 换成一根粗一点的圆柱，从贴地光圈一直盖到光柱顶（半径 0.42 ≈ 10 像素）
    const pick = new THREE.Mesh(new THREE.CylinderGeometry(0.42, 0.42, h + 0.3, 10), PICK_MAT)
    pick.position.copy(base).add(new THREE.Vector3(0, h / 2 - 0.1, 0))
    pick.userData.code = cfg.code
    pick.updateMatrixWorld()
    pickers.push(pick)
    if (s !== 'offline') {
      const cap = new THREE.Mesh(new THREE.SphereGeometry(FX.cap, 12, 8), new THREE.MeshBasicMaterial({ color: hdr(c, 2.2), toneMapped: false, transparent: true, opacity: 0.85 }))
      // 光柱往上越来越淡，光点放在柱身还看得清的地方（原来在 72% 处，柱身只剩一成多亮度，光点像悬在半空，第五轮评审改 58%）
      cap.position.copy(base).add(new THREE.Vector3(0, h * 0.58, 0))
      dyn.add(cap)
    }
    // 贴地光圈：一个淡色圆面 + 一圈亮边；平时慢慢扩散，报警、故障扩得快、两圈
    const disc = new THREE.Mesh(new THREE.CircleGeometry(FX.ring * 0.95, 48), new THREE.MeshBasicMaterial({ color: c, transparent: true, opacity: 0.16, depthWrite: false }))
    disc.rotation.x = -Math.PI / 2
    disc.position.copy(base)
    dyn.add(disc)
    const ring = flatRing(FX.ring * 0.88, FX.ring, hdr(c, 1.3), 0.9)
    ring.position.copy(base)
    dyn.add(ring)
    if (s !== 'offline' && (hot || !LITE)) { // 低功耗模式：普通矿不扩散，只留报警、故障矿的
      const [scale, period, number] = FX.ripple[hot ? s : 'normal']
      ripple(base, hdr(c, 1.2), { scale, period, number, max: hot ? FX.rippleMax : FX.rippleMaxNormal })
    }
    // 飞线：各矿 → 集团调度中心（离线的不画），有报警的那条变红
    if (s !== 'offline') {
      const a = base.clone()
      const mid = a.clone().add(hq).multiplyScalar(0.5)
      mid.y += a.distanceTo(hq) * 0.2
      const mat = new THREE.ShaderMaterial({
        uniforms: {
          uBase: { value: new THREE.Color(s === 'alarm' ? STATUS.alarm.color : STATUS.normal.color) },
          uHead: { value: hdr(s === 'alarm' ? '#ffb3bd' : ICE, FX.head) },
          uBaseA: { value: s === 'alarm' ? FX.baseA[0] : FX.baseA[1] },
          uTime: { value: 0 },
          uPhase: { value: (cfg.lon * 0.37) % 1 },
        },
        vertexShader: FLOW_VS, fragmentShader: FLOW_FS, transparent: true, depthWrite: false, blending: THREE.AdditiveBlending,
      })
      mat.userData = { code: cfg.code, baseA: mat.uniforms.uBaseA.value, head: mat.uniforms.uHead.value.clone() }
      flowMats.push(mat)
      dyn.add(new THREE.Mesh(new THREE.TubeGeometry(new THREE.QuadraticBezierCurve3(a, mid, hq), 120, 0.028, 6, false), mat))
    }
  }

  // 巡视到的矿：外面套一个圈（报警时刻聚焦该矿期间藏起来，见 alertFrame）。平时冰白；巡视到报警、故障的矿时用状态色，
  // 圈也放大一点——冰白圈压在红点上会被辉光糊成粉白（第五轮评审：半径 0.8～0.88 → 0.98～1.05）
  const fp = points.find((p) => p.m.code === props.focus)
  focusRing = null
  if (fp) {
    const pos = toWorld(fp.cfg.lon, fp.cfg.lat, H_MINE + 0.05)
    focusRing = new THREE.Group()
    focusRing.userData.code = fp.m.code
    const tone = { alarm: '#ff6b7f', fault: '#ffb066' }[fp.m.status]
    const fr = flatRing(0.98, 1.05, tone ? hdr(tone, 1.2) : hdr(ICE, 1.4), 0.95)
    fr.position.copy(pos)
    focusRing.add(fr)
    ripple(pos, tone ? hdr(tone, 1.0) : hdr(ICE, 1.1), { scale: 1.6, period: 2.4, r: 1.05, parent: focusRing })
    dyn.add(focusRing)
  }

  // 集团调度中心：冰白菱形 + 冰白光圈
  // 亮度 1.6 → 1.25：十几条飞线也汇在这里，叠成一团白，菱形看不清（第五轮评审）
  const dia = new THREE.Mesh(new THREE.OctahedronGeometry(0.26), new THREE.MeshBasicMaterial({ color: hdr('#ffffff', 1.25), toneMapped: false }))
  dia.position.copy(hq).add(new THREE.Vector3(0, 0.45, 0))
  dia.scale.set(1, 1.4, 1)
  dyn.add(dia)
  anim.push((t) => { dia.rotation.y = t * 0.8 })
  const hr = flatRing(0.56, 0.62, hdr(ICE, 1.05), 0.8)
  hr.position.copy(hq)
  dyn.add(hr)
  ripple(hq, new THREE.Color(ICE), { scale: 2, period: 3, number: LITE ? 1 : 2, r: 0.62 })

  scene.add(dyn)
}

// ---------- 镜头 ----------
function setCamera(yaw, pitch, dist, target, cam = camera) {
  const p = deg(pitch)
  const y = deg(yaw)
  cam.position.set(target.x + dist * Math.cos(p) * Math.sin(y), target.y + dist * Math.sin(p), target.z + dist * Math.cos(p) * Math.cos(y))
  cam.lookAt(target)
  cam.updateMatrixWorld()
}
const toScreen = (v, cam = camera) => { const q = v.clone().project(cam); return [((q.x + 1) / 2) * W, ((1 - q.y) / 2) * H] }

// 自动定镜头距离和目标点：让全国轮廓在屏幕上落到 FRAME 这个框里（和 2D 版的大小、位置差不多），换了俯视角也不用手调
function fitView(geo) {
  const pts = geo.outline.flatMap((r) => r.filter((_, i) => i % 6 === 0)).map(([lon, lat]) => toWorld(lon, lat, 0))
  const { yaw, pitch } = ST.cam
  const target = new THREE.Vector3(0, 0, 0)
  let dist = 64
  for (let i = 0; i < 12; i++) {
    setCamera(yaw, pitch, dist, target)
    let x0 = Infinity, x1 = -Infinity, y0 = Infinity, y1 = -Infinity
    for (const v of pts) { const [x, y] = toScreen(v); x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y) }
    dist *= Math.max((x1 - x0) / FRAME.w, (y1 - y0) / FRAME.h)
    const wpp = (2 * dist * Math.tan(deg(ST.cam.fov) / 2)) / H // 目标点那么远处，1 像素是多少世界单位
    const dx = ((x0 + x1) / 2 - FRAME.cx) * wpp
    const dy = ((y0 + y1) / 2 - FRAME.cy) * wpp / Math.sin(deg(pitch))
    const ry = deg(yaw)
    target.x += dx * Math.cos(ry) + dy * Math.sin(ry)
    target.z += -dx * Math.sin(ry) + dy * Math.cos(ry)
  }
  return { yaw, pitch, dist, target }
}

// 镜头动作（⑤e，2026-12-08）。分几层叠起来，各管各的，互不打架：
//   1. 巡视：轮到哪个矿，目标点往该矿挪一点（patrol.k），1.5 秒缓动过去；只平移，不俯冲、不转
//   2. 报警推近：权重 0→1（推近）→ 停 → 1→0（退回），按权重把"巡视位置"和"推近位置"混起来。
//      退回时回到此刻的巡视位置——推近期间巡视换了矿也不会跳
//   3. 慢漂：方位 ±1.8°、俯仰 ±0.6°（周期 40 秒、52 秒），让人看得出是立体的又不晕。鼠标停在标牌、名册、巡视卡上时
//      慢慢停下（不是一下刹住），移开再慢慢走起来
//   4. 开场推近套在最外面：从高处、远处推进来（2.6 秒，先快后慢；第五轮评审从 3.2 收短），落到第 1 层的位置
// 缓动的做法照 Mapbox 的 easeTo：定时长，中途换目标就从此刻的位置接着走（不跳）。
// 报警的推近量、停留、退回时长来自第三轮评审（推近到视距的 78%～82%、目标点往该矿偏 30%～35%：
// 只推近不偏的话，边上的矿会被放大推到两翼底下；偏多了徐州的飞线会出画）
// 挪多少还要过一道"安全框"：所有标牌（矿名、状态牌、调度中心牌子）都得留在两翼之间，不然会压在两翼的字上。
// 全景时调度中心的牌子离右翼只有约 80 像素，所以往西挪得少（约 60 像素）、往东挪得多（2026-12-08 截图量的）。
// 做法和 Mapbox 的 padding 一个意思：给地图划出不被侧栏挡住的那块，镜头只在那块里取景
const CAM = {
  patrol: { k: 0.2, dur: 1.5 }, // 0.25 时巡视到张双楼整张图要横移约 107 像素，偏大；0.2 约 85
  alarm: { k: 0.33, dist: [0.8, 0.94], in: 1.4, hold: 7.5, out: 1.8 }, // dist：先试 0.8，放不下报警矿和调度中心就少推近一点，最多到 0.94
  drift: { yaw: 1.8, yawT: 40, pitch: 0.6, pitchT: 52, settle: 0.45 }, // settle：停下、走起来的快慢（秒，越小越快）
}
// 两翼之间（左翼右边 412、右翼左边 1488，各让 30 像素：只让 16 时调度中心的牌子贴着名册，太挤）；上面让开顶栏和大数字，下面让开图例
const SAFE = { x0: 442, x1: 1458, y0: 160, y1: 1040 }
// 报警推近时放不下全部：伸进两翼的标牌淡出（压在两翼的字上很乱），退回来再淡入。进出差 10 像素，免得慢漂时在边上反复闪
const WINGS = { x0: 412, x1: 1488, y0: 140, y1: 1060 }
// 藏标牌用的框比两翼再往里收 20 像素：标牌淡出要 0.2 秒，等碰到两翼才开始淡，淡完时已压进名册六十来像素（Edge 里实测，第五轮评审）
const HIDE = { x0: WINGS.x0 + 20, x1: WINGS.x1 - 20, y0: WINGS.y0, y1: WINGS.y1 }
const lerp = (a, b, k) => a + (b - a) * k
const clamp01 = (x) => Math.min(1, Math.max(0, x))
const easeOut = (x) => 1 - Math.pow(1 - x, 3)
const easeInOut = (x) => (1 - Math.cos(Math.PI * x)) / 2 // 起步、收尾都缓，中段也不冲
const easeInOutStrong = (x) => (x < 0.5 ? 4 * x * x * x : 1 - Math.pow(2 - 2 * x, 3) / 2) // 报警推近用，更果断一点

// 一组数（镜头目标点 x、z，视距倍数）从当前值缓动到新值；中途换目标就从此刻的值接着走
const glide = (v) => ({ a: v, b: v, t0: 0, dur: 0, ease: easeInOut })
function glideAt(g, now) {
  const k = g.dur ? g.ease(clamp01((now - g.t0) / g.dur)) : 1
  return g.a.map((a, i) => lerp(a, g.b[i], k))
}
function glideTo(g, to, now, dur, ease = easeInOut) {
  Object.assign(g, { a: glideAt(g, now), b: to, t0: now, dur, ease })
}
// 全景的目标点往某个矿挪 k（0 = 不挪，1 = 矿在画面正中），视距乘 dk：[x, z, dk]
function toward(code, k, dk = 1) {
  const m = MINES.find((x) => x.code === code)
  if (!m) return [view.target.x, view.target.z, dk]
  const p = toWorld(m.lon, m.lat, 0)
  return [lerp(view.target.x, p.x, k), lerp(view.target.z, p.z, k), dk]
}

// 各标牌相对自己的点位往四边伸出多远（按 1920×1080 的像素）：{ 编码或 'hq': [左, 右, 上, 下] }。
// 标牌宽窄随状态变（"玉华 故障 1"比"玉华"宽），所以每次要挪镜头时现量；点位本身连光圈算 ±14 像素
let extCache = {}
function tagExtents() {
  const out = (extCache = {})
  const stage = el.value?.getBoundingClientRect()
  if (!stage || !stage.width) return out
  const s = stage.width / W // 整屏等比缩放的倍数
  for (const t of el.value.parentElement.querySelectorAll('.tag[data-k]')) {
    const o = t.getBoundingClientRect() // 外层宽高为 0，左上角就在点位上
    const b = t.firstElementChild.getBoundingClientRect()
    out[t.dataset.k] = [Math.min(-14, (b.left - o.left) / s), Math.max(14, (b.right - o.left) / s), Math.min(-14, (b.top - o.top) / s), Math.max(14, (b.bottom - o.top) / s)]
  }
  return out
}
// 镜头在 pose（[x, z, dk]）时，checks 里每一项（点位 key 往四边伸出 e、要落在框 box 里）是不是都满足。
// 慢漂左右各转 1.8°，两头都要放得下
let probe = null // 试位置用的镜头，不动真镜头
const probeTarget = new THREE.Vector3()
const DOT = [-14, 14, -14, 14] // 只看点位（连光圈）
function fits(pose, checks) {
  const v = view
  probeTarget.set(pose[0], v.target.y, pose[1])
  for (const yaw of [v.yaw - CAM.drift.yaw, v.yaw + CAM.drift.yaw]) {
    setCamera(yaw, v.pitch, v.dist * pose[2], probeTarget, probe)
    for (const { key, e, box } of checks) {
      const p = key === 'hq' ? HQ : MINES.find((m) => m.code === key)
      const [x, y] = toScreen(toWorld(p.lon, p.lat, H_MINE + 0.1), probe)
      if (x + e[0] < box.x0 || x + e[1] > box.x1 || y + e[2] < box.y0 || y + e[3] > box.y1) return false
    }
  }
  return true
}
// 往该矿挪 k，放不下就往回收（二分），找能放下的最大挪动量；不挪也放不下返回 null
function plan(code, k, dk, checks) {
  if (fits(toward(code, k, dk), checks)) return toward(code, k, dk)
  if (!fits(toward(code, 0, dk), checks)) return null
  let lo = 0, hi = k
  for (let i = 0; i < 8; i++) { const mid = (lo + hi) / 2; if (fits(toward(code, mid, dk), checks)) lo = mid; else hi = mid }
  return toward(code, lo, dk)
}

let clock = 0 // 最近一帧的时间（秒）
let patrol = null // 第 1 层：巡视位置（glide）
let alarm = null // 第 2 层：{ t0, w0, hold, g: 推近的目标点 }
let drift = { s: 0, rate: 1, last: null } // 第 3 层：慢漂自己的钟，暂停时不走

// 巡视：所有标牌都要留在两翼之间
function patrolTo(code) {
  if (!view) return
  const ext = tagExtents()
  const checks = [...MINES.map((m) => m.code), 'hq'].map((key) => ({ key, e: ext[key] || DOT, box: SAFE }))
  const to = plan(code, CAM.patrol.k, 1, checks) || toward(code, 0)
  if (!patrol || STILL) patrol = glide(to) // 截图时直接就位
  else if (to.some((x, i) => Math.abs(x - patrol.b[i]) > 1e-4)) glideTo(patrol, to, clock, CAM.patrol.dur)
}

// 报警推近：推近该矿 → 停 hold 秒 → 退回。返回整套动作的秒数（④ 拿来和横幅对时间）。
// 上一次还没退完又来一次：从此刻的位置接着推过去，停留重新计时
// 推近时放不下全部，只保证：报警矿连标牌在安全框里；调度中心的点位（飞线汇到的地方）不进两翼——
// 它的牌子放不下就淡出（最西边的矿报警时会这样；要是连牌子也保住，镜头几乎不能往西挪，推近就成了以徐州为中心放大）。
// 先试推到 80%，放不下就少推一点
function alarmFocus(code, { hold = CAM.alarm.hold, at = clock } = {}) {
  if (!view) return 0
  const ext = tagExtents()
  const checks = [{ key: code, e: ext[code] || DOT, box: SAFE }, { key: 'hq', e: DOT, box: WINGS }]
  const [d0, d1] = CAM.alarm.dist
  let to = null
  for (let dk = d0; !to && dk <= d1 + 1e-6; dk += 0.02) to = plan(code, CAM.alarm.k, dk, checks)
  to = to || toward(code, 0, d1)
  const w0 = alarmWeight(at)
  if (alarm && w0 > 0) glideTo(alarm.g, to, at, CAM.alarm.in, easeInOutStrong)
  else alarm = { g: glide(to) }
  Object.assign(alarm, { t0: at, w0, hold })
  return CAM.alarm.in + hold + CAM.alarm.out
}
// 横幅退了（到时间、被关掉、超限恢复）：镜头现在就退回，不等原定的停留时间
function alarmRelease(at = clock) {
  if (!alarm || at >= alarm.t0 + CAM.alarm.in + alarm.hold) return
  alarm.hold = Math.max(0, at - alarm.t0 - CAM.alarm.in)
}
function alarmWeight(now) {
  if (!alarm) return 0
  const { t0, w0, hold } = alarm
  const { in: tin, out } = CAM.alarm
  if (now < t0 + tin) return lerp(w0, 1, easeInOutStrong(clamp01((now - t0) / tin)))
  if (now < t0 + tin + hold) return 1
  return 1 - easeInOut(clamp01((now - t0 - tin - hold) / out))
}

// 慢漂的钟：平时和真实时间一样走；鼠标停在标牌、名册、巡视卡上时慢慢减速到停，移开再慢慢加速
function driftClock(t) {
  if (STILL) return Math.max(0, t - INTRO)
  const dt = drift.last == null ? 0 : Math.min(0.1, Math.max(0, t - drift.last)) // 切走标签页再回来，别一下跳一大截
  drift.last = t
  if (t < INTRO) return 0
  drift.rate += ((props.paused ? 0 : 1) - drift.rate) * (1 - Math.exp(-dt / CAM.drift.settle))
  drift.s += dt * drift.rate
  return drift.s
}

const target = new THREE.Vector3()
function moveCamera(t) {
  const v = view
  const s = driftClock(t)
  let [x, z, dk] = glideAt(patrol, t)
  const w = alarmWeight(t)
  if (w > 0) {
    const [ax, az, adk] = glideAt(alarm.g, t)
    x = lerp(x, ax, w)
    z = lerp(z, az, w)
    dk = lerp(dk, adk, w)
  }
  target.set(x, v.target.y, z)
  const dist = v.dist * dk
  if (STILL && AT == null) return setCamera(v.yaw, v.pitch, dist, target)
  if (t < INTRO) {
    const k = easeOut(t / INTRO)
    return setCamera(v.yaw - 14 * (1 - k), v.pitch + (78 - v.pitch) * (1 - k), dist * (1 + 0.75 * (1 - k)), target)
  }
  const d = CAM.drift
  setCamera(v.yaw + d.yaw * Math.sin((2 * Math.PI * s) / d.yawT), v.pitch + d.pitch * Math.sin((2 * Math.PI * s) / d.pitchT), dist, target)
}

let lastKey = ''
function updateAnchors() {
  const a = {
    ...Object.fromEntries(MINES.map((m) => [m.code, toScreen(toWorld(m.lon, m.lat, H_MINE + 0.1))])),
    hq: toScreen(toWorld(HQ.lon, HQ.lat, H_MINE + 0.1)),
  }
  const key = Object.values(a).map(([x, y]) => `${x.toFixed(1)},${y.toFixed(1)}`).join('|') // 没变就不更新，省得标牌层每帧重排
  if (key === lastKey) return
  lastKey = key
  anchors.value = a
  // 伸进两翼的标牌藏起来：已经藏着的要退回框里 10 像素才再露出来
  const was = new Set(hiddenTags.value)
  const hide = Object.keys(a).filter((k) => {
    const e = extCache[k]
    if (!e) return false
    const m = was.has(k) ? 10 : 0
    const [x, y] = a[k]
    return x + e[0] < HIDE.x0 + m || x + e[1] > HIDE.x1 - m || y + e[2] < HIDE.y0 + m || y + e[3] > HIDE.y1 - m
  })
  if (hide.join() !== hiddenTags.value.join()) hiddenTags.value = hide
}

// 页面背景：和 LayoutA 的底色一样（画布不透明，辉光后处理和透明背景一起用容易出问题）
function backgroundTexture() {
  const c = document.createElement('canvas')
  c.width = 480
  c.height = 270
  const ctx = c.getContext('2d')
  const g = ctx.createLinearGradient(0, 0, 0, 270)
  g.addColorStop(0, '#050f22')
  g.addColorStop(0.55, '#030916')
  g.addColorStop(1, '#02060f')
  ctx.fillStyle = g
  ctx.fillRect(0, 0, 480, 270)
  ctx.setTransform(480 * 0.55, 0, 0, 270 * 0.5, 480 * 0.52, 270 * 0.46)
  const r = ctx.createRadialGradient(0, 0, 0, 0, 0, 1)
  r.addColorStop(0, 'rgba(20, 70, 140, 0.28)')
  r.addColorStop(0.72, 'rgba(20, 70, 140, 0)')
  ctx.fillStyle = r
  ctx.fillRect(-2, -2, 4, 4)
  const t = new THREE.CanvasTexture(c)
  t.colorSpace = THREE.SRGBColorSpace
  return t
}

// ---------- 报警时刻（④）的三维效果 ----------
// 不放进 dyn（dyn 每次刷新数据都整组重建），单独一组，到时间自己删掉。
//   该矿连发 3 圈红色雷达波（隔 0.4 秒，各 1.6 秒扩到半径 3.6，约 160 像素宽）；套红色双环呼吸 8 秒（和横幅一起退）；
//   该矿飞线变亮、光点跑快（5 秒一趟 → 2.4 秒），其余飞线压暗；冰白巡视圈这 8 秒藏起来（和红双环叠在一起被辉光糊成粉白）；
//   镜头推近见 alarmFocus。（2026-12-09 第四轮评审：雷达波从方案 3 借来、半径 4.6→3.6；聚焦 6→8 秒；压暗的飞线光头要压到辉光门槛以下）
const SPOT_S = 8
const RED = '#ff3d57'
let fxGroup = null
let focusRing = null // 冰白巡视圈（buildDynamic 里建）
let fxItems = [] // { t0, life, update(dt) }
const spot = { code: null, t0: -1e9 }
const flowClock = {} // 各条飞线自己的钟：报警那条跑快时不跳（数据刷新重建飞线也接着走）
let flowLast = null
// 0→1（0.4 秒）→ 停 → 0（最后 0.6 秒）
const spotEnv = (t) => { const d = t - spot.t0; return d < 0 || d > SPOT_S ? 0 : Math.min(1, d / 0.4, (SPOT_S - d) / 0.6) }

function addFx(life, meshes, update) {
  meshes.forEach((m) => fxGroup.add(m))
  fxItems.push({ t0: clock, life, meshes, update })
}
// 一圈从矿点扩出去的红环：亮细边 + 宽淡边（辉光会把亮边晕开）
function wave(pos, { r1, dur, delay = 0, k = 2.6 }) {
  const thin = flatRing(0.9, 1, hdr(RED, k), 0)
  const wide = flatRing(0.62, 1, hdr(RED, 1.1), 0)
  for (const m of [thin, wide]) { m.position.copy(pos); m.renderOrder = 5 }
  addFx(delay + dur, [thin, wide], (dt) => {
    const f = clamp01((dt - delay) / dur)
    const sc = 0.4 + (r1 - 0.4) * easeOut(f)
    thin.scale.setScalar(sc)
    wide.scale.setScalar(sc)
    const a = dt < delay ? 0 : Math.min(1, f / 0.1) * Math.pow(1 - f, 1.3)
    thin.material.opacity = a
    wide.material.opacity = a * 0.22
  })
}
function startFx(fx) {
  if (!scene || !view) return
  const m = MINES.find((x) => x.code === fx.code)
  if (!m) return
  const pos = toWorld(m.lon, m.lat, H_MINE + 0.06)
  for (let i = 0; i < 3; i++) wave(pos, { r1: 3.6, dur: 1.6, delay: i * 0.4, k: 1.9 })
  // 红色双环：一圈定住的 + 两圈慢慢往外呼吸
  const fixed = flatRing(0.86, 0.95, hdr(RED, 2), 0)
  const rings = [0, 1].map(() => flatRing(0.86, 0.95, hdr(RED, 1.6), 0))
  for (const r of [fixed, ...rings]) r.position.copy(pos)
  addFx(SPOT_S, [fixed, ...rings], (dt) => {
    const env = Math.min(1, dt / 0.4, (SPOT_S - dt) / 0.6)
    fixed.material.opacity = 0.95 * env
    rings.forEach((r, i) => {
      const f = ((dt / 1.6 + i / 2) % 1 + 1) % 1
      r.scale.setScalar(1 + 0.6 * f)
      r.material.opacity = env * Math.min(1, f / 0.15) * Math.pow(1 - f, 1.5)
    })
  })
  Object.assign(spot, { code: fx.code, t0: clock })
}
function alertFrame(t) {
  // 一次性的效果：到时间删掉
  fxItems = fxItems.filter((it) => {
    const dt = t - it.t0
    if (dt > it.life) {
      it.meshes.forEach((m) => { fxGroup.remove(m); m.geometry.dispose(); m.material.dispose() })
      return false
    }
    it.update(dt)
    return true
  })
  // 飞线：聚焦的那条提亮、跑快，其余压暗
  const env = spotEnv(t)
  if (focusRing) focusRing.visible = !(env > 0 && focusRing.userData.code === spot.code)
  const dt = flowLast == null ? 0 : Math.min(0.1, Math.max(0, t - flowLast))
  flowLast = t
  for (const mat of flowMats) {
    const { code, baseA, head } = mat.userData
    const on = env > 0 && code === spot.code
    flowClock[code] = (flowClock[code] ?? t) + dt * (on ? 1 + env * (5 / 2.4 - 1) : 1)
    mat.uniforms.uTime.value = flowClock[code]
    // 压暗的光头要压到辉光门槛（1）以下：张扬版光头 3.4 × 0.3 = 1.02 还会泛光，成了悬空的白条（第四轮评审），改 0.15
    mat.uniforms.uBaseA.value = on ? lerp(baseA, 0.95, env) : baseA * lerp(1, 0.22, env)
    mat.uniforms.uHead.value.copy(head).multiplyScalar(on ? lerp(1, 1.4, env) : lerp(1, 0.15, env))
  }
}

// ---------- 拾取（⑤f）：鼠标停在矿点、光柱上 → 悬停提示、暂停巡视；点一下选中该矿 ----------
// 外层整屏有 CSS 等比缩放，画布在屏幕上的实际大小和 1920×1080 不一样：鼠标坐标按画布的 getBoundingClientRect()
// （量的是缩放后的实际位置和大小）换算成 -1～1，不能拿 1920、1080 去除（第三轮评审"常见坑"④）
const PICK_MAT = new THREE.MeshBasicMaterial()
let pickers = [] // 拾取柱，不放进场景
const raycaster = new THREE.Raycaster()
const ndc = new THREE.Vector2()
let pointerIn = false
function pickAt() {
  if (!pointerIn || !camera) return null
  raycaster.setFromCamera(ndc, camera)
  const hit = raycaster.intersectObjects(pickers, false)[0]
  return hit ? hit.object.userData.code : null
}
// 每帧和鼠标移动时都拾取一次（镜头在动，鼠标不动也可能移到矿上、移出矿）
function updatePick() {
  const code = pickAt()
  if (code !== pointHover.value) {
    pointHover.value = code
    el.value.style.cursor = code ? 'pointer' : ''
  }
}
function onPointerMove(e) {
  const r = el.value.getBoundingClientRect()
  ndc.set(((e.clientX - r.left) / r.width) * 2 - 1, -((e.clientY - r.top) / r.height) * 2 + 1)
  pointerIn = true
  updatePick()
}
function onPointerLeave() {
  pointerIn = false
  updatePick()
}
function onClick(e) {
  onPointerMove(e)
  if (pointHover.value) emit('select', pointHover.value)
}
function onDblClick(e) {
  onPointerMove(e)
  if (pointHover.value) {
    const m = props.mines.find((x) => x.code === pointHover.value)
    emit('drill-mine', pointHover.value, m?.name || '')
  }
}

function render(t) {
  clock = t
  if (view) { moveCamera(t); updateAnchors(); updatePick() }
  for (const f of animStatic) f(t)
  for (const f of anim) f(t)
  alertFrame(t)
  if (LITE) renderer.render(scene, camera) // 低功耗模式：不走后处理（没有辉光）
  else composer.render()
}

onMounted(async () => {
  W = el.value.clientWidth
  H = el.value.clientHeight
  dpr = LITE ? 1 : 2 // 至少按 2 倍分辨率画：后处理缓冲没有多重采样，靠超采样去锯齿（领导的显卡画 4K 没压力）；低功耗模式 1 倍
  renderer = new THREE.WebGLRenderer({ antialias: true, powerPreference: 'high-performance' })
  renderer.setPixelRatio(dpr)
  renderer.setSize(W, H)
  el.value.appendChild(renderer.domElement)
  el.value.addEventListener('pointermove', onPointerMove)
  el.value.addEventListener('pointerleave', onPointerLeave)
  el.value.addEventListener('click', onClick)
  el.value.addEventListener('dblclick', onDblClick)

  scene = new THREE.Scene()
  scene.background = backgroundTexture()
  camera = new THREE.PerspectiveCamera(ST.cam.fov, W / H, 0.5, 800)

  // 低功耗模式（?lite=1）不建后处理，render() 里直接画到屏幕上（没有辉光）
  if (!LITE) {
    // 用默认的缓冲（半精度浮点，辉光要用到超过 1 的颜色）。自己传多重采样的缓冲（samples: 4）进去，这台 Mac 上整张图只剩背景，
    // 所以抗锯齿靠按 2 倍分辨率画（见 dpr）
    composer = new EffectComposer(renderer)
    composer.setPixelRatio(dpr)
    composer.setSize(W, H)
    composer.addPass(new RenderPass(scene, camera))
    // 双保险：辉光之前把"非数字"（NaN）、无穷大清成 0，再限在半精度能表示的范围内。2026-12-08 查到的黑块闪烁，根子是
    // 着色器里负数的乘方（见 PILLAR_FS），已经修掉；这一道是防以后哪个着色器又算出 NaN，被辉光扩散成一闪一闪的大黑块
    composer.addPass(new ShaderPass({
      uniforms: { tDiffuse: { value: null } },
      vertexShader: 'varying vec2 vUv; void main() { vUv = uv; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }',
      fragmentShader: `uniform sampler2D tDiffuse; varying vec2 vUv;
        void main() {
          vec4 c = texture2D(tDiffuse, vUv);
          if (any(isnan(c)) || any(isinf(c))) c = vec4(0.0, 0.0, 0.0, 1.0);
          gl_FragColor = clamp(c, 0.0, 60000.0);
        }`,
    }))
    const bloom = new UnrealBloomPass(new THREE.Vector2(W, H), FX.bloom, ST.bloom.radius, 1) // 阈值 1：只有颜色超过 1 的发光体才泛光
    // 门槛保持默认（0.01，亮度过 1 就出光）。12-08 曾改成 0.4 的软过渡想治海岸线"眨眼"，结果没用，
    // 反而让海岸线（1.05）的光晕几乎没了、有矿省份外轮廓（1.3）弱了两成，已改回
    composer.addPass(bloom)
    composer.addPass(new OutputPass())
  }

  const [full, relief] = await Promise.all([loadChinaGeo(), loadRelief().catch(() => null)])
  const geo = buildProvinces(full, relief)
  view = fitView(geo)
  probe = camera.clone()
  buildDynamic()
  fxGroup = new THREE.Group()
  scene.add(fxGroup)
  // 先摆到全景、让标牌画出来（要量它们多宽），再定巡视位置
  setCamera(view.yaw, view.pitch, view.dist, view.target)
  updateAnchors()
  await nextTick()
  patrolTo(props.focus)

  if (STILL) render(AT ?? 2.2 + INTRO)
  built = true
  emit('ready')
  if (props.go) start()
})

// 渲染循环：入场开始（go）才起步，开场推近、慢漂的钟都从这一刻算（数据比地图晚到时，镜头也等数据）。
// 在这之前画布还没画过（是黑的），LayoutA 的入场 CSS 让它先藏着、到时淡入
let built = false
let started = false
let liteTimer
let t0 = 0
let loopFn = null
function start() {
  if (STILL || !built || started) return
  started = true
  t0 = performance.now()
  // 低功耗模式：约 30 帧/秒（笔记本屏幕 120Hz 时平时每秒画 120 帧）。下一帧用定时器约，不能每帧都要 requestAnimationFrame
  // 再跳过——只要每帧都约了，浏览器每帧都要走一遍样式、布局、合成（12-09 实测：这样限帧后显卡轻了，CPU 一点没少）
  loopFn = (now) => {
    if (props.suspended) return
    if (LITE) liteTimer = setTimeout(() => (!props.suspended && (raf = requestAnimationFrame(loopFn))), Math.max(0, 1000 / 30 - 4 - (performance.now() - now)))
    else raf = requestAnimationFrame(loopFn)
    render((now - t0) / 1000)
  }
  if (!props.suspended) raf = requestAnimationFrame(loopFn)
}
watch(() => props.go, (g) => g && start())
watch(() => props.suspended, (s) => {
  if (!started || STILL) return
  if (s) {
    cancelAnimationFrame(raf)
    clearTimeout(liteTimer)
  } else if (loopFn) {
    raf = requestAnimationFrame(loopFn)
  }
})

watch(() => props.focus, patrolTo)
// 有矿的状态变了，标牌宽窄跟着变：等标牌重画完，按新宽度再核一次巡视位置（没变就不动）
watch(() => props.mines.map((m) => `${m.status}${m.alarmNow || 0}/${m.faultNow || 0}`).join(), () => nextTick(() => {
  patrolTo(props.focus)
  if (STILL && renderer && view) render(AT ?? 2.2 + INTRO)
}))
watch(() => [props.mines, props.focus], () => { buildDynamic(); if (STILL && renderer && view) render(AT ?? 2.2 + INTRO) }, { deep: true })

// 报警时刻（④）：效果按 fx.key 放一次；镜头跟着横幅——横幅在（而且用户没在操作，或点了"定位查看"）就推近停着，横幅退了就退回
watch(() => props.fx && props.fx.key, () => props.fx && startFx(props.fx))
watch(() => props.cam && `${props.cam.key}:${props.cam.code}`, (k) => {
  if (k) alarmFocus(props.cam.code, { hold: 3600 })
  else alarmRelease()
})

onBeforeUnmount(() => {
  cancelAnimationFrame(raf)
  clearTimeout(liteTimer)
  pickers.forEach((m) => m.geometry.dispose())
  composer && composer.dispose && composer.dispose()
  renderer && renderer.dispose()
})
</script>

<style scoped>
.stage { position: absolute; inset: 0; }
.gl { position: absolute; inset: 0; }
.gl :deep(canvas) { display: block; }
</style>
