<template>
  <!-- B 版 3D 地图（⑤，网址 ?v=3d）。对外接口和 MapStage.vue 一样，外围不动。
       标牌、南海诸岛小框、图例和 2D 版共用同一套网页元素：3D 坐标投影成屏幕像素传给 MapTags -->
  <div class="stage">
    <div ref="el" class="gl" />
    <MapTags :mines="mines" :anchors="anchors" :pad="8" @select="(c) => emit('select', c)" @hover="(on) => emit('hover', on)" />
    <ScsInset />
    <MapLegend />
  </div>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount, watch, inject } from 'vue'
import * as THREE from 'three'
import { EffectComposer } from 'three/addons/postprocessing/EffectComposer.js'
import { RenderPass } from 'three/addons/postprocessing/RenderPass.js'
import { UnrealBloomPass } from 'three/addons/postprocessing/UnrealBloomPass.js'
import { OutputPass } from 'three/addons/postprocessing/OutputPass.js'
import { Line2 } from 'three/addons/lines/Line2.js'
import { LineMaterial } from 'three/addons/lines/LineMaterial.js'
import { LineGeometry } from 'three/addons/lines/LineGeometry.js'
import { MINES, HQ } from '../../config/mines'
import { STATUS } from '../../config/dict'
import { loadChinaGeo, mainGeo, prepareGeo, loadRelief, drawBase, drawGround, ASPECT, MINE_PROVINCES, RELIEF } from './baseMap'
import MapTags from './MapTags.vue'
import ScsInset from './ScsInset.vue'
import MapLegend from './MapLegend.vue'

const Q = new URLSearchParams(location.search)
const STILL = Q.has('still') // 截图用：不推近、不漂移，画面停在固定的一帧
const AT = Q.has('at') ? Number(Q.get('at')) : null // 截图用：配合 ?still=1，画出开场后第几秒的样子（看推近、漂移）

const props = defineProps({
  mines: { type: Array, required: true },
  focus: { type: String, default: null },
})
const emit = defineEmits(['select', 'hover'])
const el = ref(null)
const anchors = ref(null)
const scale = inject('screenScale', { value: 1 })

// ---------- 三种视觉方向（⑤d，?3d=1/2/3 切换，用户选定后只留一种） ----------
// 起点是 Gemini 第三轮评审给的参数（docs/布局评审-Gemini-第三轮.md 第三部分），按截图调过。
// 高度单位：1 = 1 个纬度（中国东西宽约 51）。
const STYLES = {
  // 1 深空浮雕：有矿的省份高出一截（"聚光"变成台阶），沿有矿省份外轮廓立一圈矮光墙
  1: {
    cam: { fov: 34, pitch: 46, yaw: -4 },
    hOther: 1.0, hMine: 1.9,
    sides: { mine: ['#06203f', '#2a8fd6'], other: ['#030e1f', '#113c69'] },
    outline: 1.05, mineOutline: 1.3,
    wall: { on: 'mine', h: 1.1, alpha: 0.3, color: '#3fd8ff', scan: 0 },
    ground: 1, pillar: 1,
    bloom: { strength: 0.5, radius: 0.45 },
  },
  // 2 冰晶厚墙：全国统一的厚台、亮青侧壁，国界外一圈高光墙带慢慢往上走的扫光，光柱更高
  2: {
    cam: { fov: 38, pitch: 38, yaw: 0 },
    hOther: 2.3, hMine: 2.3,
    sides: { mine: ['#0a3563', [0.42, 1.05, 1.25]], other: ['#071f3d', [0.22, 0.62, 0.86]] }, // 顶边超过 1：侧壁上沿泛光
    outline: 1.25, mineOutline: 1.35,
    wall: { on: 'all', h: 3.2, alpha: 0.26, color: '#5fe4ff', scan: 0.12 },
    ground: 0.45, pillar: 1.7,
    bloom: { strength: 0.62, radius: 0.55 },
  },
  // 3 暗域微光：俯视更高、厚度更薄、整体压暗；不立光墙，辉光最弱；顶面上每隔几秒斜着扫过一道很淡的光。
  // （Gemini 原来的设想是受光材质打出真实山脉明暗。试过拿地形图当凹凸贴图，只多了一层细碎噪点——那张图是"照过光的明暗"，
  //   不是高程。要真山脉得另下高程数据，2026-12-08 先不做，留作以后的选项）
  3: {
    cam: { fov: 30, pitch: 54, yaw: 0 },
    hOther: 0.7, hMine: 1.15,
    sides: { mine: ['#061a33', '#1b5d92'], other: ['#030c1b', '#0c2c4f'] },
    outline: 1.0, mineOutline: 1.15,
    wall: null,
    ground: 0.8, pillar: 0.85,
    tint: '#b9c9da', // 顶面整体压暗一点
    sweep: { color: [0.045, 0.13, 0.22], every: 9, width: 1.1 }, // 扫光：颜色、几秒一趟、光带宽度（世界单位）
    bloom: { strength: 0.32, radius: 0.4 },
  },
}
const STYLE_NO = [1, 2, 3].includes(Number(Q.get('3d'))) ? Number(Q.get('3d')) : 1
const ST = STYLES[STYLE_NO]
const H_MINE = ST.hMine

// 世界坐标：1 = 1 个纬度；经度方向乘 ASPECT（和 2D 版一样的线性投影，点位、标牌和 2D 版一一对应）
const LON0 = 104
const LAT0 = 36
const ICE = '#dff9ff'
// 地图在屏幕上的位置和大小，和 2D 版差不多（中心、宽、高，单位像素）
const FRAME = { cx: 960, cy: 588, w: 1060, h: 720 }
const INTRO = 3.2 // 开场推近几秒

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

// ---------- 扫光（方案 3）：一道斜光带从西北往东南慢慢扫过顶面 ----------
function addSweep(mat, { color, every, width }) {
  const u = { uTime: { value: 0 }, uSweep: { value: new THREE.Vector3(...color) } }
  mat.onBeforeCompile = (sh) => {
    Object.assign(sh.uniforms, u)
    sh.vertexShader = sh.vertexShader
      .replace('void main() {', 'varying vec3 vWorldPos;\nvoid main() {')
      .replace('#include <project_vertex>', '#include <project_vertex>\n  vWorldPos = (modelMatrix * vec4(transformed, 1.0)).xyz;')
    sh.fragmentShader = sh.fragmentShader
      .replace('void main() {', `uniform float uTime; uniform vec3 uSweep; varying vec3 vWorldPos;\nvoid main() {`)
      .replace('#include <opaque_fragment>', `
  float sweepS = dot(vWorldPos.xz, normalize(vec2(1.0, 0.55)));          // 沿西北→东南方向的位置
  float sweepC = mod(uTime / ${every.toFixed(1)}, 1.0) * 80.0 - 40.0;    // 光带中心，每 ${every} 秒扫过一趟
  outgoingLight += uSweep * exp(-pow((sweepS - sweepC) / ${width.toFixed(1)}, 2.0));
#include <opaque_fragment>`)
  }
  animStatic.push((t) => { u.uTime.value = t })
}

// ---------- 光墙、边界流光 ----------
const WALL_VS = `varying vec2 vUv; void main() { vUv = uv; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`
const WALL_FS = `
uniform vec3 uColor; uniform float uAlpha; uniform float uTime; uniform float uScan;
varying vec2 vUv;
void main() {
  float a = pow(1.0 - vUv.y, 1.8) * uAlpha;                 // 下亮上淡
  float s = 0.0;
  if (uScan > 0.0) s = smoothstep(0.1, 0.0, abs(vUv.y - fract(uTime * uScan))) * 0.55 * (1.0 - vUv.y); // 一道亮带慢慢往上走
  gl_FragColor = vec4(uColor * (a + s), a + s * 0.6);
}`
// 沿着一组折线立一圈竖墙：uv.x = 走过的距离，uv.y = 0 底 / 1 顶
function wall(rings, h0, h1, { color, alpha, scan }) {
  const pos = []
  const uv = []
  const idx = []
  let base = 0
  for (const r of rings) {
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
    uniforms: { uColor: { value: hdr(color, 1.6) }, uAlpha: { value: alpha }, uTime: { value: 0 }, uScan: { value: scan } },
    vertexShader: WALL_VS, fragmentShader: WALL_FS,
    transparent: true, depthWrite: false, side: THREE.DoubleSide, blending: THREE.AdditiveBlending, ...FRONT,
  })
  if (scan) animStatic.push((t) => { m.uniforms.uTime.value = t })
  return new THREE.Mesh(g, m)
}

// 边界流光：粗线的虚线功能改成"一段光沿线走、尾巴渐隐"（和 2D 版一样每秒约 2.5 个单位，大圈一圈约 1 分钟）
const DASH_LINE = 'if ( mod( vLineDistance + dashOffset, dashSize + gapSize ) > dashSize ) discard; // todo - FIX'
function flowLine(r, h, color, width) {
  const pts = r.map(([lon, lat]) => toWorld(lon, lat, h))
  let L = 0
  for (let i = 1; i < pts.length; i++) L += pts[i].distanceTo(pts[i - 1])
  if (L < 3) return null
  const n = L > 60 ? 2 : 1 // 大圈两道光、小圈一道
  const period = L / n
  const dash = Math.min(6, period * 0.18)
  const g = new LineGeometry()
  g.setPositions(pts.flatMap((v) => [v.x, v.y, v.z]))
  const m = new LineMaterial({ color, linewidth: width * dpr, dashed: true, dashSize: dash, gapSize: period - dash, toneMapped: false, transparent: true, depthWrite: false, ...FRONT })
  m.onBeforeCompile = (sh) => {
    sh.fragmentShader = sh.fragmentShader.replace(DASH_LINE, 'float dashF = mod( vLineDistance + dashOffset, dashSize + gapSize ); if ( dashF > dashSize ) discard; alpha *= pow( dashF / dashSize, 1.8 );')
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
  const capMat = new THREE.MeshBasicMaterial({ map: topTex, color: ST.tint || '#ffffff' })
  if (ST.sweep) addSweep(capMat, ST.sweep)
  const sideMine = new THREE.MeshBasicMaterial({ vertexColors: true, toneMapped: false })
  const sideOther = new THREE.MeshBasicMaterial({ vertexColors: true, toneMapped: false })

  const group = new THREE.Group()
  group.rotation.x = -Math.PI / 2 // 形状画在 xy 平面、往 z 挤出；转过来后 z 朝上、北在远处
  for (const f of geoMain.features) {
    if (String(f.properties.adcode) === '100000_JD') continue
    const mine = MINE_PROVINCES.includes(f.properties.name)
    const h = mine ? ST.hMine : ST.hOther
    const shapes = shapesOf(f)
    if (!shapes.length) continue
    const geom = new THREE.ExtrudeGeometry(shapes, { depth: h, bevelEnabled: false, curveSegments: 1 })
    paintSides(geom, h, mine ? ST.sides.mine : ST.sides.other)
    group.add(new THREE.Mesh(geom, [capMat, mine ? sideMine : sideOther]))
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
    for (const r of rings) {
      if (r.length < 2) continue
      const g = new LineGeometry()
      g.setPositions(r.flatMap(([lon, lat]) => { const v = toWorld(lon, lat, h); return [v.x, v.y, v.z] }))
      scene.add(new Line2(g, new LineMaterial({ color, linewidth: width * dpr, toneMapped: false, ...FRONT })))
    }
  }
  line(geo.outline, 0.02, hdr('#22e4ff', ST.outline), 1.2)
  line(geo.mineOutline, ST.hMine + 0.015, hdr('#8eefff', ST.mineOutline), 1.4)
  for (const r of geo.mineOutline) {
    const f = flowLine(r, ST.hMine + 0.03, hdr('#bff4ff', 1.9), 2)
    if (f) scene.add(f)
  }

  // 光墙
  if (ST.wall) {
    const w = ST.wall
    scene.add(w.on === 'mine' ? wall(geo.mineOutline, ST.hMine, ST.hMine + w.h, w) : wall(geo.outline, 0, w.h, w))
  }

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
const PILLAR_FS = `uniform vec3 uColor; varying float vY; void main() { float a = pow(1.0 - vY, 1.6); gl_FragColor = vec4(uColor * a, a); }`
const FLOW_VS = `varying vec2 vUv; void main() { vUv = uv; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`
const FLOW_FS = `
uniform vec3 uBase; uniform vec3 uHead; uniform float uTime; uniform float uPhase; uniform float uBaseA;
varying vec2 vUv;
void main() {
  float p = fract(uTime * 0.2 + uPhase);      // 光点走到哪了（5 秒走一趟，和 2D 一样）
  float d = p - vUv.x;                          // 在光点后面多远
  float head = d >= 0.0 && d < 0.22 ? pow(1.0 - d / 0.22, 2.2) : 0.0;
  // 两头淡出：十几条线都汇到调度中心，不淡出的话那里叠成一大团白光
  float ends = smoothstep(0.0, 0.05, vUv.x) * (1.0 - smoothstep(0.86, 1.0, vUv.x));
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
function ripple(pos, color, { scale, period, number = 1, r = 0.42, max = 0.7 }) {
  for (let k = 0; k < number; k++) {
    const m = flatRing(r * 0.88, r, color, 1)
    m.position.copy(pos)
    dyn.add(m)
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
    const h = (1.2 + (m.sensors / maxSensors) * 2.4) * ST.pillar
    const pillar = new THREE.Mesh(
      new THREE.CylinderGeometry(0.045, 0.045, h, 12, 1, true),
      new THREE.ShaderMaterial({ uniforms: { uColor: { value: hdr(c, 2.4) } }, vertexShader: PILLAR_VS, fragmentShader: PILLAR_FS, transparent: true, depthWrite: false, blending: THREE.AdditiveBlending }),
    )
    pillar.position.copy(base).add(new THREE.Vector3(0, h / 2, 0))
    dyn.add(pillar)
    if (s !== 'offline') {
      const cap = new THREE.Mesh(new THREE.SphereGeometry(0.07, 12, 8), new THREE.MeshBasicMaterial({ color: hdr(c, 2.2), toneMapped: false, transparent: true, opacity: 0.85 }))
      cap.position.copy(base).add(new THREE.Vector3(0, h * 0.72, 0)) // 光柱上面已经淡得看不见了，光点放在还看得清的位置
      dyn.add(cap)
    }
    // 贴地光圈：一个淡色圆面 + 一圈亮边；平时慢慢扩散，报警、故障扩得快、两圈
    const disc = new THREE.Mesh(new THREE.CircleGeometry(0.4, 48), new THREE.MeshBasicMaterial({ color: c, transparent: true, opacity: 0.16, depthWrite: false }))
    disc.rotation.x = -Math.PI / 2
    disc.position.copy(base)
    dyn.add(disc)
    const ring = flatRing(0.37, 0.42, hdr(c, 1.3), 0.9)
    ring.position.copy(base)
    dyn.add(ring)
    if (s !== 'offline') ripple(base, hdr(c, 1.2), s === 'alarm' ? { scale: 3, period: 1.6, number: 2 } : s === 'fault' ? { scale: 2.6, period: 2.4, number: 2 } : { scale: 1.9, period: 4, max: 0.5 })
    // 飞线：各矿 → 集团调度中心（离线的不画），有报警的那条变红
    if (s !== 'offline') {
      const a = base.clone()
      const mid = a.clone().add(hq).multiplyScalar(0.5)
      mid.y += a.distanceTo(hq) * 0.2
      const mat = new THREE.ShaderMaterial({
        uniforms: {
          uBase: { value: new THREE.Color(s === 'alarm' ? STATUS.alarm.color : STATUS.normal.color) },
          uHead: { value: hdr(s === 'alarm' ? '#ffb3bd' : ICE, 2.6) },
          uBaseA: { value: s === 'alarm' ? 0.55 : 0.32 },
          uTime: { value: 0 },
          uPhase: { value: (cfg.lon * 0.37) % 1 },
        },
        vertexShader: FLOW_VS, fragmentShader: FLOW_FS, transparent: true, depthWrite: false, blending: THREE.AdditiveBlending,
      })
      flowMats.push(mat)
      dyn.add(new THREE.Mesh(new THREE.TubeGeometry(new THREE.QuadraticBezierCurve3(a, mid, hq), 120, 0.028, 6, false), mat))
    }
  }

  // 巡视到的矿：外面套一个冰白圈
  const fp = points.find((p) => p.m.code === props.focus)
  if (fp) {
    const pos = toWorld(fp.cfg.lon, fp.cfg.lat, H_MINE + 0.05)
    const fr = flatRing(0.8, 0.88, hdr(ICE, 1.4), 0.95)
    fr.position.copy(pos)
    dyn.add(fr)
    ripple(pos, hdr(ICE, 1.1), { scale: 1.6, period: 2.4, r: 0.88 })
  }

  // 集团调度中心：冰白菱形 + 冰白光圈
  const dia = new THREE.Mesh(new THREE.OctahedronGeometry(0.26), new THREE.MeshBasicMaterial({ color: hdr('#ffffff', 1.6), toneMapped: false }))
  dia.position.copy(hq).add(new THREE.Vector3(0, 0.45, 0))
  dia.scale.set(1, 1.4, 1)
  dyn.add(dia)
  anim.push((t) => { dia.rotation.y = t * 0.8 })
  const hr = flatRing(0.56, 0.62, hdr(ICE, 1.05), 0.8)
  hr.position.copy(hq)
  dyn.add(hr)
  ripple(hq, new THREE.Color(ICE), { scale: 2, period: 3, number: 2, r: 0.62 })

  scene.add(dyn)
}

// ---------- 镜头 ----------
function setCamera(yaw, pitch, dist, target) {
  const p = deg(pitch)
  const y = deg(yaw)
  camera.position.set(target.x + dist * Math.cos(p) * Math.sin(y), target.y + dist * Math.sin(p), target.z + dist * Math.cos(p) * Math.cos(y))
  camera.lookAt(target)
  camera.updateMatrixWorld()
}
const toScreen = (v) => { const q = v.clone().project(camera); return [((q.x + 1) / 2) * W, ((1 - q.y) / 2) * H] }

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

// 开场：从高处、远处推近（3.2 秒，先快后慢）；之后极慢地漂：方位 ±1.8°、俯仰 ±0.6°（周期 40 秒、52 秒），让人看得出是立体的又不晕
const ease = (x) => 1 - Math.pow(1 - x, 3)
function moveCamera(t) {
  const v = view
  if (STILL && AT == null) return setCamera(v.yaw, v.pitch, v.dist, v.target)
  if (t < INTRO) {
    const k = ease(t / INTRO)
    return setCamera(v.yaw - 14 * (1 - k), v.pitch + (78 - v.pitch) * (1 - k), v.dist * (1 + 0.75 * (1 - k)), v.target)
  }
  const s = t - INTRO
  setCamera(v.yaw + 1.8 * Math.sin((2 * Math.PI * s) / 40), v.pitch + 0.6 * Math.sin((2 * Math.PI * s) / 52), v.dist, v.target)
}

let lastKey = ''
function updateAnchors() {
  const a = {
    ...Object.fromEntries(MINES.map((m) => [m.code, toScreen(toWorld(m.lon, m.lat, H_MINE + 0.1))])),
    hq: toScreen(toWorld(HQ.lon, HQ.lat, H_MINE + 0.1)),
  }
  const key = Object.values(a).map(([x, y]) => `${x.toFixed(1)},${y.toFixed(1)}`).join('|') // 没变就不更新，省得标牌层每帧重排
  if (key !== lastKey) { lastKey = key; anchors.value = a }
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

function render(t) {
  if (view) { moveCamera(t); updateAnchors() }
  for (const f of animStatic) f(t)
  for (const f of anim) f(t)
  for (const m of flowMats) m.uniforms.uTime.value = t
  composer.render()
}

onMounted(async () => {
  W = el.value.clientWidth
  H = el.value.clientHeight
  dpr = 2 // 至少按 2 倍分辨率画：后处理缓冲没有多重采样，靠超采样去锯齿（领导的显卡画 4K 没压力）
  renderer = new THREE.WebGLRenderer({ antialias: true, powerPreference: 'high-performance' })
  renderer.setPixelRatio(dpr)
  renderer.setSize(W, H)
  el.value.appendChild(renderer.domElement)

  scene = new THREE.Scene()
  scene.background = backgroundTexture()
  camera = new THREE.PerspectiveCamera(ST.cam.fov, W / H, 0.5, 800)

  // 用默认的缓冲（半精度浮点，辉光要用到超过 1 的颜色）。自己传多重采样的缓冲（samples: 4）进去，这台 Mac 上整张图只剩背景，
  // 所以抗锯齿靠按 2 倍分辨率画（见 dpr）
  composer = new EffectComposer(renderer)
  composer.setPixelRatio(dpr)
  composer.setSize(W, H)
  composer.addPass(new RenderPass(scene, camera))
  const bloom = new UnrealBloomPass(new THREE.Vector2(W, H), ST.bloom.strength, ST.bloom.radius, 1) // 阈值 1：只有颜色超过 1 的发光体才泛光
  // 门槛做成软过渡（亮度 1.0～1.4 之间渐渐出光）。默认 0.01 几乎是一刀切：亮度刚过 1 的细线（比如海岸线）
  // 镜头一漂、覆盖的像素一变，光晕就忽有忽无，看着像在眨（2026-12-08 查闪烁时发现）
  bloom.highPassUniforms.smoothWidth.value = 0.4
  composer.addPass(bloom)
  composer.addPass(new OutputPass())

  const [full, relief] = await Promise.all([loadChinaGeo(), loadRelief().catch(() => null)])
  const geo = buildProvinces(full, relief)
  view = fitView(geo)
  buildDynamic()

  if (STILL) render(AT ?? 2.2 + INTRO)
  else {
    const t0 = performance.now()
    const loop = (now) => { render((now - t0) / 1000); raf = requestAnimationFrame(loop) }
    raf = requestAnimationFrame(loop)
  }
})

watch(() => [props.mines, props.focus], () => { buildDynamic(); if (STILL && composer && view) render(AT ?? 2.2 + INTRO) }, { deep: true })

onBeforeUnmount(() => {
  cancelAnimationFrame(raf)
  composer && composer.dispose && composer.dispose()
  renderer && renderer.dispose()
})
</script>

<style scoped>
.stage { position: absolute; inset: 0; }
.gl { position: absolute; inset: 0; }
.gl :deep(canvas) { display: block; }
</style>
