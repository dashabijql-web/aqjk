import { reactive, provide, inject, watch, onBeforeUnmount } from 'vue'

// ---- 入场动画（⑥，2026-12-09）----
// 打开页面那几秒：先地图，再顶栏标题，再 4 个大数字逐个上浮并滚动，最后两翼从两边依次滑入。
// 第 0 秒 = "地图准备好（2D 底图画完 / 3D 场景建好）+ 数据到了"：内网第一次打开时晕渲图（3.2MB）可能要一两秒，
// 以它为起点，外围就不会先出来、地图后到。这之前整屏只有深色底。
// 下面的秒数是唯一的时间表：LayoutA 把它写成 CSS 变量（--t-xxx）给各块的 CSS 动画用，CountUp、图表重画也按它算。
export const T = {
  map: 0, // 2D：地图淡入 1.0 秒 + 轻推近 1.6 秒；3D：画布淡入 0.6 秒，镜头推近 3.2 秒（MapStage3D 的 INTRO）
  glow: 0.3, // 顶光亮起、水平光轴从中间往两头展开
  title: 0.5, // 标题：字距收拢 + 淡入
  side: 0.8, // 顶栏两边的小字（数据更新时间、日期时钟）
  tags2d: 0.7, // 2D 地图标牌、南海小框、图例（地图基本落定后）
  tags3d: 1.5, // 3D 同上：镜头推近到八成五以后再出，免得标牌跟着镜头大幅滑动
  kpi: 0.9, kpiStep: 0.1, // 4 个大数字逐个上浮，各自上浮后 0.1 秒开始滚动（滚 1.2 秒）
  wing: 1.2, wingStep: 0.12, // 两翼同时从两边滑入，各翼里从上到下错开
  done: 3.4, // 入场结束：去掉入场用的动画（3D 镜头 3.2 秒到位）
}
// 数据或地图迟迟不来（接口出错、晕渲图卡住）：最多等这么久就照样开场，不让屏幕一直黑着
const WAIT_MAX_MS = 6000

// LayoutA 里调用：phase 'wait'（等地图和数据）→ 'go'（入场中）→ 'done'；?still=1（截图）直接 'done'
export function provideIntro({ still, onGo } = {}) {
  const intro = reactive({ phase: still ? 'done' : 'wait', t0: 0 })
  provide('intro', intro)
  const timers = []
  function go() {
    if (intro.phase !== 'wait') return
    intro.t0 = performance.now()
    intro.phase = 'go'
    timers.push(setTimeout(() => (intro.phase = 'done'), T.done * 1000))
    onGo && onGo()
  }
  if (!still) timers.push(setTimeout(go, WAIT_MAX_MS))
  onBeforeUnmount(() => timers.forEach(clearTimeout))
  return { intro, go }
}

// 各组件里调用：入场第 sec 秒执行 fn。没有入场（旧布局、?still=1、组件是入场之后才挂上的）就不执行
export function onIntroAt(sec, fn) {
  const intro = inject('intro', null)
  if (!intro || intro.phase === 'done') return
  let timer
  const fire = () => { timer = setTimeout(fn, Math.max(0, sec * 1000 - (performance.now() - intro.t0))) }
  if (intro.phase === 'go') fire()
  else {
    const stop = watch(() => intro.phase, (p) => { if (p !== 'wait') { stop(); if (p === 'go') fire() } })
    onBeforeUnmount(stop)
  }
  onBeforeUnmount(() => clearTimeout(timer))
}

// 现在是否还在等开场（CountUp 用：等的时候数字停在 0）
export function useIntroState() {
  return inject('intro', null)
}

// 写给 LayoutA 根元素的 CSS 变量
export const introVars = Object.fromEntries(Object.entries(T).map(([k, v]) => [`--t-${k.replace(/[A-Z]/g, (c) => '-' + c.toLowerCase())}`, `${v}s`]))
