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

const STILL = new URLSearchParams(location.search).has('still') // 截图用：画面停在固定的一帧

const props = defineProps({
  mines: { type: Array, required: true },
  focus: { type: String, default: null },
})
const emit = defineEmits(['select', 'hover'])
const el = ref(null)
const anchors = ref(null)
const scale = inject('screenScale', { value: 1 })

// ---------- 参数（⑤b 原型：一个固定镜头；⑤d 再做三种方向） ----------
// 世界坐标：1 = 1 个纬度；经度方向乘 ASPECT（和 2D 版一样的线性投影，点位、标牌和 2D 版一一对应）
const LON0 = 104
const LAT0 = 36
const H_OTHER = 1.0 // 没矿的省份挤出高度
const H_MINE = 1.9 // 有矿的省份高一截（"聚光"在 3D 里的台阶）
const CAM = { fov: 34, pitch: 44, yaw: 0, dist: 64, target: [104, 35.6] } // 俯仰角、偏航角（度）、离目标点的距离
const BLOOM = { strength: 0.5, radius: 0.45, threshold: 1 } // 只有颜色超过 1 的发光体才泛光
const ICE = '#dff9ff'

const toWorld = (lon, lat, h = 0) => new THREE.Vector3((lon - LON0) * ASPECT, h, -(lat - LAT0))
const hdr = (hex, k) => new THREE.Color(hex).multiplyScalar(k) // 乘到超过 1，辉光才会挑中它
const deg = (d) => (d * Math.PI) / 180

let renderer, composer, scene, camera, raf, dpr, W, H
let dyn = null // 随数据变的东西（矿点、光柱、飞线、巡视圈），数据一变整组重建
let anim = [] // 每帧要更新的：(t) => void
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

// 侧壁：从下到上的渐变（顶点色）
function paintSides(geom, h, bottom, top) {
  const pos = geom.attributes.position
  const col = new Float32Array(pos.count * 3)
  const c0 = new THREE.Color(bottom)
  const c1 = new THREE.Color(top)
  const c = new THREE.Color()
  for (let i = 0; i < pos.count; i++) {
    c.copy(c0).lerp(c1, Math.pow(pos.getZ(i) / h, 1.4))
    col.set([c.r, c.g, c.b], i * 3)
  }
  geom.setAttribute('color', new THREE.BufferAttribute(col, 3))
}

function buildProvinces(full, relief) {
  const geoMain = mainGeo(full)
  const geo = prepareGeo(geoMain, MINE_PROVINCES)

  // 顶面贴图：和 2D 版同一个画法（晕渲 + 聚光 + 省界 + 发光外轮廓），按经纬度画成一张图
  const lonSpan = RELIEF.lon1 - RELIEF.lon0
  const latSpan = RELIEF.lat0 - RELIEF.lat1
  const TW = 1400
  const TH = Math.round((TW * latSpan) / (lonSpan * ASPECT))
  const tproj = ([lon, lat]) => [((lon - RELIEF.lon0) / lonSpan) * TW, ((RELIEF.lat0 - lat) / latSpan) * TH]
  const topCanvas = document.createElement('canvas')
  drawBase(topCanvas, { geo, relief, proj: tproj, W: TW, H: TH, dpr: 2, flat: true })
  const topTex = new THREE.CanvasTexture(topCanvas)
  topTex.colorSpace = THREE.SRGBColorSpace
  topTex.anisotropy = renderer.capabilities.getMaxAnisotropy()
  // 挤出体顶面的 UV 就是形状平面坐标 (x, y)，换算成晕渲图的经纬度位置
  topTex.repeat.set(1 / (lonSpan * ASPECT), 1 / latSpan)
  topTex.offset.set((LON0 - RELIEF.lon0) / lonSpan, (LAT0 - RELIEF.lat1) / latSpan)
  const capMat = new THREE.MeshBasicMaterial({ map: topTex })
  const sideMine = new THREE.MeshBasicMaterial({ vertexColors: true })
  const sideOther = new THREE.MeshBasicMaterial({ vertexColors: true })

  const group = new THREE.Group()
  group.rotation.x = -Math.PI / 2 // 形状画在 xy 平面、往 z 挤出；转过来后 z 朝上、北在远处
  for (const f of geoMain.features) {
    const code = String(f.properties.adcode)
    if (code === '100000_JD') continue
    const mine = MINE_PROVINCES.includes(f.properties.name)
    const h = mine ? H_MINE : H_OTHER
    const shapes = shapesOf(f)
    if (!shapes.length) continue
    const geom = new THREE.ExtrudeGeometry(shapes, { depth: h, bevelEnabled: false, curveSegments: 1 })
    paintSides(geom, h, mine ? '#06203f' : '#030e1f', mine ? '#2a8fd6' : '#113c69')
    group.add(new THREE.Mesh(geom, [capMat, mine ? sideMine : sideOther]))
  }
  // 九段线（主图里只有台湾以东几小段）：薄薄一层亮色
  const jd = geoMain.features.find((f) => String(f.properties.adcode) === '100000_JD')
  if (jd) {
    const geom = new THREE.ExtrudeGeometry(shapesOf(jd), { depth: 0.15, bevelEnabled: false, curveSegments: 1 })
    group.add(new THREE.Mesh(geom, new THREE.MeshBasicMaterial({ color: '#82d7ff' })))
  }
  scene.add(group)

  // 底边青光：国界、海岸线贴着地面一圈；有矿省份的外轮廓沿顶边一圈亮线
  const line = (rings, h, color, width) => {
    for (const r of rings) {
      if (r.length < 2) continue
      const g = new LineGeometry()
      g.setPositions(r.flatMap(([lon, lat]) => { const v = toWorld(lon, lat, h); return [v.x, v.y, v.z] }))
      scene.add(new Line2(g, new LineMaterial({ color, linewidth: width * dpr, toneMapped: false })))
    }
  }
  line(geo.outline, 0.02, hdr('#22e4ff', 1.05), 1.2) // 全国一圈只微微发光（光集中在有矿的一条带上，延续"聚光"）
  line(geo.mineOutline, H_MINE + 0.015, hdr('#8eefff', 1.3), 1.4)

  // 地图外面的地面：一层很淡的地形，四边淡出
  const groundCanvas = document.createElement('canvas')
  if (relief) drawGround(groundCanvas, { relief, W: 1600, H: Math.round((1600 * latSpan) / (lonSpan * ASPECT)) })
  const groundTex = new THREE.CanvasTexture(groundCanvas)
  groundTex.colorSpace = THREE.SRGBColorSpace
  const ground = new THREE.Mesh(
    new THREE.PlaneGeometry(lonSpan * ASPECT, latSpan),
    new THREE.MeshBasicMaterial({ map: groundTex, transparent: true, depthWrite: false }),
  )
  ground.rotation.x = -Math.PI / 2
  ground.position.copy(toWorld((RELIEF.lon0 + RELIEF.lon1) / 2, (RELIEF.lat0 + RELIEF.lat1) / 2, -0.02))
  ground.renderOrder = -1
  scene.add(ground)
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
// 一圈圈往外扩的光圈
function ripple(pos, color, { scale, period, number = 1, r = 0.5 }) {
  for (let k = 0; k < number; k++) {
    const m = flatRing(r * 0.9, r, color, 1)
    m.position.copy(pos)
    dyn.add(m)
    anim.push((t) => {
      const f = ((t / period + k / number) % 1 + 1) % 1
      m.scale.setScalar(1 + (scale - 1) * f)
      m.material.opacity = 0.9 * (1 - f)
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
    const dot = new THREE.Mesh(new THREE.SphereGeometry(hot ? 0.2 : 0.14, 20, 14), new THREE.MeshBasicMaterial({ color: hdr(c, hot ? 3 : 2), toneMapped: false }))
    dot.position.copy(base).add(new THREE.Vector3(0, 0.08, 0))
    dyn.add(dot)
    // 细光柱：高度表示测点多少
    const h = 1.2 + (m.sensors / maxSensors) * 2.4
    const pillar = new THREE.Mesh(
      new THREE.CylinderGeometry(0.05, 0.05, h, 12, 1, true),
      new THREE.ShaderMaterial({ uniforms: { uColor: { value: hdr(c, 2.4) } }, vertexShader: PILLAR_VS, fragmentShader: PILLAR_FS, transparent: true, depthWrite: false, blending: THREE.AdditiveBlending }),
    )
    pillar.position.copy(base).add(new THREE.Vector3(0, h / 2, 0))
    dyn.add(pillar)
    // 贴地光圈：一个淡色圆面 + 一圈亮边；平时慢慢扩散，报警、故障扩得快、两圈
    const disc = new THREE.Mesh(new THREE.CircleGeometry(0.5, 48), new THREE.MeshBasicMaterial({ color: c, transparent: true, opacity: 0.18, depthWrite: false }))
    disc.rotation.x = -Math.PI / 2
    disc.position.copy(base)
    dyn.add(disc)
    const ring = flatRing(0.46, 0.52, hdr(c, 1.3), 0.95)
    ring.position.copy(base)
    dyn.add(ring)
    if (s !== 'offline') ripple(base, hdr(c, 1.2), s === 'alarm' ? { scale: 4, period: 1.6, number: 2 } : s === 'fault' ? { scale: 3.4, period: 2.4, number: 2 } : { scale: 2.2, period: 4 })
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
    const fr = flatRing(0.92, 1.02, hdr(ICE, 1.4), 0.95)
    fr.position.copy(pos)
    dyn.add(fr)
    ripple(pos, hdr(ICE, 1.1), { scale: 1.7, period: 2.4, r: 1.0 })
  }

  // 集团调度中心：冰白菱形 + 冰白光圈
  const dia = new THREE.Mesh(new THREE.OctahedronGeometry(0.26), new THREE.MeshBasicMaterial({ color: hdr('#ffffff', 1.6), toneMapped: false }))
  dia.position.copy(hq).add(new THREE.Vector3(0, 0.45, 0))
  dia.scale.set(1, 1.4, 1)
  dyn.add(dia)
  anim.push((t) => { dia.rotation.y = t * 0.8 })
  const hr = flatRing(0.6, 0.66, hdr(ICE, 1.05), 0.8)
  hr.position.copy(hq)
  dyn.add(hr)
  ripple(hq, new THREE.Color(ICE), { scale: 2.2, period: 3, number: 2, r: 0.66 })

  scene.add(dyn)
}

// ---------- 镜头、标牌坐标 ----------
function placeCamera() {
  const target = toWorld(CAM.target[0], CAM.target[1], 0)
  const p = deg(CAM.pitch)
  const y = deg(CAM.yaw)
  camera.position.set(target.x + CAM.dist * Math.cos(p) * Math.sin(y), target.y + CAM.dist * Math.sin(p), target.z + CAM.dist * Math.cos(p) * Math.cos(y))
  camera.lookAt(target)
  camera.updateMatrixWorld()
  const px = (v) => { const q = v.clone().project(camera); return [((q.x + 1) / 2) * W, ((1 - q.y) / 2) * H] }
  anchors.value = {
    ...Object.fromEntries(MINES.map((m) => [m.code, px(toWorld(m.lon, m.lat, H_MINE + 0.1))])),
    hq: px(toWorld(HQ.lon, HQ.lat, H_MINE + 0.1)),
  }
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
  camera = new THREE.PerspectiveCamera(CAM.fov, W / H, 0.5, 600)
  placeCamera()

  // 用默认的缓冲（半精度浮点，辉光要用到超过 1 的颜色）。自己传多重采样的缓冲（samples: 4）进去，这台 Mac 上整张图只剩背景，
  // 所以抗锯齿靠按 2 倍分辨率画（见 dpr）
  composer = new EffectComposer(renderer)
  composer.setPixelRatio(dpr)
  composer.setSize(W, H)
  composer.addPass(new RenderPass(scene, camera))
  composer.addPass(new UnrealBloomPass(new THREE.Vector2(W, H), BLOOM.strength, BLOOM.radius, BLOOM.threshold))
  composer.addPass(new OutputPass())

  const [full, relief] = await Promise.all([loadChinaGeo(), loadRelief().catch(() => null)])
  buildProvinces(full, relief)
  buildDynamic()

  if (STILL) render(2.2)
  else {
    const t0 = performance.now()
    const loop = (now) => { render((now - t0) / 1000); raf = requestAnimationFrame(loop) }
    raf = requestAnimationFrame(loop)
  }
})

watch(() => [props.mines, props.focus], () => { buildDynamic(); if (STILL && composer) render(2.2) }, { deep: true })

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
