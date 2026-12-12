// 地图底图：自己在画布上画（地形晕渲、省份、厚度、发光边、边界流光），ECharts 只负责上面的点、线、标签。
// 做法是第 4 项对比后用户选的「聚光」（2026-12-07）：全国有地形明暗，没矿的省份压暗，光集中在有矿的一条带上。
// 对比图和另外两种做法（均匀晕渲、点阵）的截图在 docs/地图质感/。
//
// 投影：ECharts 的 geo 不设 projection 时，经度→横坐标、纬度→纵坐标都是线性的，
// 所以用 convertToPixel 取两个点就能算出系数，底图和 ECharts 的点线完全对齐。
// 晕渲图是经纬度直角投影（每度等宽），同样是线性的，按四个角的经纬度直接贴上去即可。

// 晕渲图的经纬度范围（见 public/geo/README.md，改图要一起改）
export const RELIEF = { src: './geo/relief-china.jpg', lon0: 72, lon1: 136, lat0: 54, lat1: 16 }

const JD = '100000_JD' // 九段线

// 2D、3D 两版共用：横向压缩系数（和 ECharts geo 的 aspectScale 一样）、有矿的省份（含徐州所在的江苏）
export const ASPECT = 0.82
export const MINE_PROVINCES = ['新疆维吾尔自治区', '甘肃省', '陕西省', '山西省', '江苏省']

let geoPromise = null
export function loadChinaGeo() {
  if (!geoPromise) geoPromise = fetch('./geo/china.json').then((r) => r.json())
  return geoPromise
}

// 主图用的地图数据：海南省只留海南岛一带，九段线只留台湾以东、北纬 18° 以北的几段（南海部分在南海诸岛小框里）
export function mainGeo(full) {
  const keepNorth = (minLat) => (poly) => Math.min(...poly[0].map((p) => p[1])) >= minLat
  return {
    ...full,
    features: full.features.map((f) => {
      const code = String(f.properties.adcode)
      if (code !== '460000' && code !== JD) return f
      const parts = f.geometry.coordinates.filter(keepNorth(code === '460000' ? 17.5 : 17.9))
      return { ...f, geometry: { ...f.geometry, coordinates: parts } }
    }),
  }
}

// ---------- 几何 ----------

function ringsOf(f) {
  const g = f.geometry
  const polys = g.type === 'Polygon' ? [g.coordinates] : g.coordinates
  return polys.flat()
}

const ptKey = (p) => p[0].toFixed(5) + ',' + p[1].toFixed(5)
const edgeKey = (a, b) => {
  const ka = ptKey(a)
  const kb = ptKey(b)
  return ka < kb ? ka + '|' + kb : kb + '|' + ka
}

// 一组省份的外轮廓：只出现一次的边（两个省共用的边会出现两次，已核实这份数据的公共边坐标完全一致）。
// 先按环的顺序切成一段段，再首尾相接连成尽量长的折线（流光要沿着一整圈走）。
export function outlineOf(features) {
  // 按省计数：同一条边在一个省里出现几次都只算一次（江苏的数据里有原地折返的小毛刺）
  const cnt = new Map()
  for (const f of features) {
    const own = new Set()
    for (const r of ringsOf(f)) for (let i = 0; i < r.length - 1; i++) own.add(edgeKey(r[i], r[i + 1]))
    for (const k of own) cnt.set(k, (cnt.get(k) || 0) + 1)
  }
  const rings = features.flatMap(ringsOf)
  const runs = []
  for (const r of rings) {
    const n = r.length - 1
    const once = (i) => cnt.get(edgeKey(r[i], r[i + 1])) === 1
    let start = 0
    while (start < n && once(start)) start++
    if (start === n) { runs.push(r.slice()); continue } // 整个环都是外轮廓（岛、飞地）
    let cur = null
    for (let j = 1; j <= n; j++) {
      const i = (start + j) % n
      if (once(i)) {
        if (!cur) cur = [r[i]]
        cur.push(r[i + 1])
      } else if (cur) { runs.push(cur); cur = null }
    }
    if (cur) runs.push(cur)
  }
  return chain(runs)
}

// 把首尾相同的折线连起来（必要时把一段倒过来）
function chain(runs) {
  const left = new Set(runs.map((_, i) => i))
  const byEnd = new Map()
  const add = (k, i) => { if (!byEnd.has(k)) byEnd.set(k, []); byEnd.get(k).push(i) }
  runs.forEach((r, i) => { add(ptKey(r[0]), i); add(ptKey(r[r.length - 1]), i) })
  const take = (k) => {
    const list = byEnd.get(k) || []
    const i = list.find((x) => left.has(x))
    if (i === undefined) return null
    left.delete(i)
    const r = runs[i]
    return ptKey(r[0]) === k ? r : r.slice().reverse()
  }
  const out = []
  for (const i of runs.keys()) {
    if (!left.has(i)) continue
    left.delete(i)
    let line = runs[i].slice()
    for (let next; (next = take(ptKey(line[line.length - 1]))); ) line = line.concat(next.slice(1))
    // take() 给的是从 line[0] 出发的一段，倒过来就是"走到 line[0]"的一段，接在前面
    for (let prev; (prev = take(ptKey(line[0]))); ) line = prev.slice().reverse().concat(line.slice(1))
    out.push(line)
  }
  return out
}

export function prepareGeo(geo, mineProvinces) {
  const provinces = geo.features.filter((f) => String(f.properties.adcode) !== JD)
  const mines = provinces.filter((f) => mineProvinces.includes(f.properties.name))
  return {
    provinces: provinces.map((f) => ({ name: f.properties.name, mine: mineProvinces.includes(f.properties.name), rings: ringsOf(f) })),
    jd: geo.features.filter((f) => String(f.properties.adcode) === JD).flatMap(ringsOf),
    outline: outlineOf(provinces), // 国界 + 海岸线
    mineOutline: outlineOf(mines), // 有矿省份合起来的外轮廓
  }
}

// ---------- 晕渲 ----------

let reliefPromise = null
export function loadRelief() {
  if (!reliefPromise) {
    reliefPromise = new Promise((resolve, reject) => {
      const img = new Image()
      img.onload = () => resolve(img)
      img.onerror = reject
      img.src = RELIEF.src
    })
  }
  return reliefPromise
}

// 把灰度晕渲按投影画到和画布一样大的图上，取出每个像素的"明暗偏移"：
// 平地是 0，迎光坡为正（0～1），背光坡为负（-1～0）。
function reliefField(img, proj, W, H) {
  const [x0, y0] = proj([RELIEF.lon0, RELIEF.lat0])
  const [x1, y1] = proj([RELIEF.lon1, RELIEF.lat1])
  const c = document.createElement('canvas')
  c.width = W
  c.height = H
  const ctx = c.getContext('2d', { willReadFrequently: true })
  ctx.imageSmoothingEnabled = true
  ctx.imageSmoothingQuality = 'high'
  ctx.drawImage(img, x0, y0, x1 - x0, y1 - y0)
  const px = ctx.getImageData(0, 0, W, H).data
  // 平地的灰度 = 直方图的众数；亮、暗两头各取 0.5% 分位做满刻度
  const hist = new Uint32Array(256)
  for (let i = 0; i < px.length; i += 4) if (px[i + 3]) hist[px[i]]++
  let flat = 0
  for (let v = 1; v < 256; v++) if (hist[v] > hist[flat]) flat = v
  const total = hist.reduce((a, b) => a + b, 0)
  const pct = (p) => { let s = 0; for (let v = 0; v < 256; v++) { s += hist[v]; if (s >= total * p) return v } return 255 }
  const lo = Math.min(flat - 1, pct(0.005))
  const hi = Math.max(flat + 1, pct(0.995))
  const f = new Float32Array(W * H)
  for (let i = 0, j = 0; j < f.length; i += 4, j++) {
    const v = px[i]
    f[j] = !px[i + 3] ? 0 : v >= flat ? Math.min(1, (v - flat) / (hi - flat)) : -Math.min(1, (flat - v) / (flat - lo))
  }
  return f
}

// 明暗偏移 → 一张半透明的明暗层：迎光坡叠浅色，背光坡叠深色
function reliefLayer(field, W, H, o) {
  const c = document.createElement('canvas')
  c.width = W
  c.height = H
  const ctx = c.getContext('2d')
  const im = ctx.createImageData(W, H)
  const d = im.data
  const [lr, lg, lb] = o.light
  const [sr, sg, sb] = o.shadow
  for (let j = 0, i = 0; j < field.length; j++, i += 4) {
    const v = field[j]
    if (v > 0) { d[i] = lr; d[i + 1] = lg; d[i + 2] = lb; d[i + 3] = 255 * o.lightA * Math.pow(v, o.gamma) }
    else if (v < 0) { d[i] = sr; d[i + 1] = sg; d[i + 2] = sb; d[i + 3] = 255 * o.shadowA * Math.pow(-v, o.gamma) }
  }
  ctx.putImageData(im, 0, 0)
  return c
}

// ---------- 画底图 ----------

function pathOf(rings, proj, closed = true) {
  const p = new Path2D()
  for (const r of rings) {
    r.forEach((pt, i) => { const [x, y] = proj(pt); i ? p.lineTo(x, y) : p.moveTo(x, y) })
    if (closed) p.closePath()
  }
  return p
}

const vgrad = (ctx, y0, y1, stops) => {
  const g = ctx.createLinearGradient(0, y0, 0, y1)
  stops.forEach(([o, c]) => g.addColorStop(o, c))
  return g
}

// 把一张和画布一样大的图层，按 clip 路径贴上去
function blit(ctx, layer, clip) {
  ctx.save()
  if (clip) ctx.clip(clip)
  ctx.setTransform(1, 0, 0, 1, 0, 0)
  ctx.drawImage(layer, 0, 0)
  ctx.restore()
}

/**
 * 画底图。
 * @param canvas  画布（CSS 尺寸 W×H，实际像素乘 dpr）
 * @param proj    [lon,lat] → [x,y]（CSS 像素）
 * @param small   南海诸岛小框用：厚度、发光都缩小，不画境外地形和聚光
 * @param flat    3D 版顶面贴图用：只画顶面（不画境外地形、不画厚度），其余和 2D 一样
 */
export function drawBase(canvas, { geo, relief, proj, W, H, dpr, small = false, flat = false, atlas = false }) {
  canvas.width = Math.round(W * dpr)
  canvas.height = Math.round(H * dpr)
  const ctx = canvas.getContext('2d')
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  ctx.clearRect(0, 0, W, H)
  ctx.lineJoin = 'round'
  const k = small ? 0.35 : 1 // 厚度、发光的缩放

  const all = pathOf(geo.provinces.flatMap((p) => p.rings), proj)
  const mine = pathOf(geo.provinces.filter((p) => p.mine).flatMap((p) => p.rings), proj)
  const others = pathOf(geo.provinces.filter((p) => !p.mine).flatMap((p) => p.rings), proj)
  const prov = geo.provinces.map((p) => ({ ...p, path: pathOf(p.rings, proj) }))
  const outline = pathOf(geo.outline, proj, false)
  const mineOutline = pathOf(geo.mineOutline, proj, false)
  const [, top] = proj([100, 54])
  const [, bottom] = proj([100, 17])

  const Wd = canvas.width
  const Hd = canvas.height
  const field = relief ? reliefField(relief, (pt) => proj(pt).map((v) => v * dpr), Wd, Hd) : null

  // 0. 境外：只垫一层很淡的地形明暗，让地图"落在地面上"；不画国界以外的任何线
  if (field && !small && !flat && !atlas) {
    blit(ctx, reliefLayer(field, Wd, Hd, { light: [90, 150, 210], shadow: [0, 0, 0], lightA: 0.1, shadowA: 0.16, gamma: 0.9 }))
  }

  // 1. 厚度：整块往下错开叠 10 层，最底下一圈青色亮边 + 外发光
  const D = flat ? 0 : Math.max(2, Math.round((atlas ? 14 : 10) * k))
  if (D) {
    ctx.save()
    ctx.translate(0, D + 1.4 * k)
    ctx.shadowColor = 'rgba(34, 228, 255, 0.55)'
    ctx.shadowBlur = 26 * k * dpr
    ctx.shadowOffsetY = 6 * k * dpr
    ctx.fillStyle = 'rgba(70, 225, 255, 0.95)'
    ctx.fill(all)
    ctx.restore()
  }
  for (let i = D; i >= 1; i--) {
    const t = 1 - i / D // 0 = 最底层，1 = 贴着顶面
    ctx.save()
    ctx.translate(0, i)
    ctx.fillStyle = atlas ? `hsl(214, 86%, ${14 + 22 * t + (i === 4 ? 13 : 0)}%)` : `rgb(${Math.round(4 + 12 * t)}, ${Math.round(22 + 48 * t)}, ${Math.round(50 + 70 * t)})`
    ctx.fill(all)
    ctx.restore()
  }

  // 2. 顶面：有矿的省份亮一档
  ctx.fillStyle = vgrad(ctx, top, bottom, atlas ? [[0, '#124783'], [0.5, '#123970'], [1, '#0a2550']] : [[0, '#0c2e5e'], [1, '#081f45']])
  ctx.fill(all)
  ctx.fillStyle = vgrad(ctx, top, bottom, atlas ? [[0, '#208cca'], [0.52, '#125997'], [1, '#103270']] : [[0, '#17518f'], [1, '#0e3a72']])
  ctx.fill(mine)

  // 3. 地形明暗：全国一层，有矿的省份再提亮一层
  if (field) {
    blit(ctx, reliefLayer(field, Wd, Hd, { light: [150, 214, 255], shadow: [0, 6, 20], lightA: 0.36, shadowA: 0.54, gamma: 0.85 }), all)
    blit(ctx, reliefLayer(field, Wd, Hd, { light: [170, 235, 255], shadow: [0, 10, 28], lightA: 0.28, shadowA: 0.18, gamma: 0.9 }), mine)
  }

  // 4. 聚光：没矿的省份压暗；有矿的一条带（新疆 → 徐州）上方一团光，用"滤色"叠加，只提亮不盖色
  ctx.fillStyle = `rgba(2, 8, 22, ${small ? 0.3 : atlas ? 0.15 : 0.62})` // 南海小框里全是没矿的省份，压得轻一点，免得看不清
  ctx.fill(others)
  if (!small && !atlas) {
    ctx.save()
    ctx.clip(mine)
    ctx.globalCompositeOperation = 'screen'
    const [cx, cy] = proj([100, 41])
    const g = ctx.createRadialGradient(cx, cy, 0, cx, cy, 760)
    g.addColorStop(0, 'rgba(40, 110, 190, 0.38)')
    g.addColorStop(1, 'rgba(40, 110, 190, 0)')
    ctx.fillStyle = g
    ctx.fillRect(0, 0, W, H)
    ctx.restore()
  }

  if (atlas) {
    // 沿海岸和边境的内侧打出一圈冰蓝色的立体亮边，只绘制一次。
    ctx.save()
    ctx.clip(all)
    ctx.strokeStyle = 'rgba(71, 185, 255, .26)'
    ctx.shadowColor = '#40c3ff'
    ctx.shadowBlur = 13 * dpr
    ctx.lineWidth = 6
    ctx.stroke(outline)
    ctx.restore()
  }

  // 5. 省界：细线；有矿的省份亮一些
  ctx.lineWidth = 0.7
  ctx.strokeStyle = atlas ? '#58a3dd' : 'rgba(110, 185, 245, 0.3)'
  for (const p of prov) if (!p.mine) ctx.stroke(p.path)
  ctx.lineWidth = 0.8
  ctx.strokeStyle = 'rgba(140, 220, 255, 0.45)'
  for (const p of prov) if (p.mine) ctx.stroke(p.path)

  // 6. 有矿省份合起来的外轮廓：亮青 + 发光
  ctx.save()
  ctx.shadowColor = 'rgba(60, 220, 255, 0.9)'
  ctx.shadowBlur = 12 * k * dpr
  ctx.lineWidth = 1.6
  ctx.strokeStyle = 'rgba(150, 236, 255, 0.95)'
  ctx.stroke(mineOutline)
  ctx.restore()

  // 7. 国界、海岸线：青色亮线 + 外发光
  ctx.save()
  ctx.shadowColor = 'rgba(34, 228, 255, 0.8)'
  ctx.shadowBlur = 10 * k * dpr
  ctx.lineWidth = small ? 1 : 1.4
  ctx.strokeStyle = 'rgba(90, 220, 255, 0.85)'
  ctx.stroke(outline)
  ctx.restore()

  // 8. 九段线：数据里是很细的长条多边形，只填色在小框里看不见，再描一道边
  const jd = pathOf(geo.jd, proj)
  ctx.fillStyle = 'rgba(130, 215, 255, 0.95)'
  ctx.fill(jd)
  ctx.lineWidth = 1.1
  ctx.strokeStyle = 'rgba(130, 215, 255, 0.95)'
  ctx.stroke(jd)
}

/**
 * 3D 版：地图外面的"地面"贴图——整张晕渲图范围（经纬度直角投影）只画一层很淡的地形明暗，四边淡出。
 */
export function drawGround(canvas, { relief, W, H }) {
  canvas.width = W
  canvas.height = H
  const ctx = canvas.getContext('2d')
  const proj = ([lon, lat]) => [((lon - RELIEF.lon0) / (RELIEF.lon1 - RELIEF.lon0)) * W, ((RELIEF.lat0 - lat) / (RELIEF.lat0 - RELIEF.lat1)) * H]
  const field = reliefField(relief, proj, W, H)
  ctx.drawImage(reliefLayer(field, W, H, { light: [90, 150, 210], shadow: [0, 0, 0], lightA: 0.16, shadowA: 0.3, gamma: 0.9 }), 0, 0)
  // 四边淡出成椭圆，免得看出贴图的方边
  ctx.globalCompositeOperation = 'destination-in'
  ctx.setTransform(W / 2, 0, 0, H / 2, W / 2, H / 2)
  const g = ctx.createRadialGradient(0, 0, 0, 0, 0, 1)
  g.addColorStop(0.55, 'rgba(0,0,0,1)')
  g.addColorStop(1, 'rgba(0,0,0,0)')
  ctx.fillStyle = g
  ctx.fillRect(-1, -1, 2, 2)
}

// ---------- 边界流光 ----------

/**
 * 沿有矿省份的外轮廓，很慢地走几道光（每圈一到两道，带渐隐的尾巴）。
 * 返回 stop()。still = true 时只画一帧（截图用）。
 */
export function startBorderFlow(canvas, { lines, proj, W, H, dpr, still = false, fps = 30 }) {
  canvas.width = Math.round(W * dpr)
  canvas.height = Math.round(H * dpr)
  const ctx = canvas.getContext('2d')
  // 折线 → 像素坐标 + 累计长度；太短的（小岛、飞地）不走光
  const tracks = lines.map((line) => {
    const pts = line.map(proj)
    const len = [0]
    for (let i = 1; i < pts.length; i++) len.push(len[i - 1] + Math.hypot(pts[i][0] - pts[i - 1][0], pts[i][1] - pts[i - 1][1]))
    return { pts, len, total: len[len.length - 1] }
  }).filter((t) => t.total > 200)

  const SPEED = 70 // 像素/秒：一圈大轮廓（约 3000 像素）要 40 多秒
  const TAIL = 220 // 尾巴长度
  const at = (t, s) => { // 轨道上第 s 像素处的点（s 可以超过一圈，按圈取余）
    s = ((s % t.total) + t.total) % t.total
    let lo = 0
    let hi = t.len.length - 1
    while (hi - lo > 1) { const m = (lo + hi) >> 1; if (t.len[m] <= s) lo = m; else hi = m }
    const u = (s - t.len[lo]) / (t.len[hi] - t.len[lo] || 1)
    return [t.pts[lo][0] + (t.pts[hi][0] - t.pts[lo][0]) * u, t.pts[lo][1] + (t.pts[hi][1] - t.pts[lo][1]) * u]
  }
  // 省性能的画法（笔记本上也要跑）：不用 shadowBlur，发光 = 先画一道宽而淡的线、再画细亮线；
  // 每帧只擦上一帧画过的小块区域，不擦整张画布；最多约 30 帧/秒。
  let dirty = []
  const streak = (t, head) => {
    // 尾巴切成 10 小段，越靠头越亮、越粗；每段按 3 像素取点，拐角处不会抄近路
    const N = 10
    let x0 = Infinity
    let y0 = Infinity
    let x1 = -Infinity
    let y1 = -Infinity
    for (let n = 0; n < N; n++) {
      const s0 = head - TAIL + (TAIL * n) / N
      const s1 = s0 + TAIL / N
      const a = ((n + 1) / N) ** 1.6
      ctx.beginPath()
      for (let s = s0; ; s = Math.min(s1, s + 3)) {
        const p = at(t, s)
        s === s0 ? ctx.moveTo(p[0], p[1]) : ctx.lineTo(p[0], p[1])
        if (p[0] < x0) x0 = p[0]
        if (p[1] < y0) y0 = p[1]
        if (p[0] > x1) x1 = p[0]
        if (p[1] > y1) y1 = p[1]
        if (s >= s1) break
      }
      ctx.strokeStyle = `rgba(80, 220, 255, ${0.28 * a})`
      ctx.lineWidth = 4 + 6 * a
      ctx.stroke()
      ctx.strokeStyle = `rgba(200, 250, 255, ${a})`
      ctx.lineWidth = 1.2 + 2 * a
      ctx.stroke()
    }
    // 光头：白色亮点 + 一圈柔光
    const h = at(t, head)
    const g = ctx.createRadialGradient(h[0], h[1], 0, h[0], h[1], 16)
    g.addColorStop(0, 'rgba(200, 250, 255, 0.6)')
    g.addColorStop(1, 'rgba(80, 220, 255, 0)')
    ctx.fillStyle = g
    ctx.fillRect(h[0] - 16, h[1] - 16, 32, 32)
    ctx.beginPath()
    ctx.arc(h[0], h[1], 2.6, 0, Math.PI * 2)
    ctx.fillStyle = '#fff'
    ctx.fill()
    const pad = 18
    dirty.push([Math.floor((Math.min(x0, h[0]) - pad) * dpr), Math.floor((Math.min(y0, h[1]) - pad) * dpr), Math.ceil((Math.max(x1, h[0]) - Math.min(x0, h[0]) + pad * 2) * dpr), Math.ceil((Math.max(y1, h[1]) - Math.min(y0, h[1]) + pad * 2) * dpr)])
  }

  let raf = 0
  let timer = 0
  let last = -1e9
  const t0 = performance.now()
  // 最多约 fps 帧/秒。平时（30）每帧都约 requestAnimationFrame、不到时间就跳过（地图上 ECharts 的光点本来就每帧在动，多约一次不费事）；
  // 低功耗模式（?lite=1，15）地图上别的都不动了，下一帧改用定时器约——每帧都约的话浏览器每帧都要走一遍样式、布局、合成
  const lazy = fps < 30
  const frame = (now) => {
    if (!still) {
      if (lazy) timer = setTimeout(() => (raf = requestAnimationFrame(frame)), 1000 / fps - 4)
      else raf = requestAnimationFrame(frame)
    }
    if (!lazy && now - last < 1000 / fps - 3) return
    last = now
    const sec = still ? 6 : (now - t0) / 1000
    ctx.setTransform(1, 0, 0, 1, 0, 0)
    for (const r of dirty) ctx.clearRect(r[0], r[1], r[2], r[3])
    dirty = []
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
    ctx.lineCap = 'round'
    ctx.lineJoin = 'round'
    ctx.globalCompositeOperation = 'lighter'
    tracks.forEach((t, i) => {
      // 大轮廓走两道光（相隔半圈），小的走一道
      const n = t.total > 1500 ? 2 : 1
      for (let j = 0; j < n; j++) streak(t, sec * SPEED + (t.total * j) / n + i * 400)
    })
  }
  raf = requestAnimationFrame(frame)
  return () => { cancelAnimationFrame(raf); clearTimeout(timer) }
}
