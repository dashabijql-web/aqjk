import { reactive, provide, inject, watch, onBeforeUnmount } from 'vue'

// ---- 入场动画（⑥，2026-12-09）----
// 打开页面那几秒：顶光和标题先亮，地图到了再开场——地图出来，4 个大数字逐个上浮并滚动，最后两翼从两边依次滑入。
// 第 0 秒 = "地图准备好（2D 底图画完 / 3D 场景建好）+ 数据到了"：内网第一次打开时晕渲图（3.2MB）可能要一两秒，
// 以它为起点，外围就不会先出来、地图后到。这之前只有顶光和标题（第五轮评审改的；原来整屏只有深色底）。
// 下面的秒数是唯一的时间表：LayoutA 把它写成 CSS 变量（--t-xxx）给各块的 CSS 动画用，CountUp、图表重画也按它算。
export const T = {
  map: 0, // 2D：地图淡入 1.0 秒 + 从 0.95 倍轻推近到原大 1.3 秒；3D：画布淡入 0.6 秒，镜头推近 2.6 秒（MapStage3D 的 INTRO）
  glow: 0.3, // 顶光亮起、水平光轴从中间往两头展开 ┐ 这两项从页面挂载算起，不等地图（第五轮评审：内网第一次打开要等地图
  title: 0.5, // 标题：字距收拢 + 淡入              ┘ 1～2 秒，先亮标题，免得整屏黑着像卡住）；加载快时和开场几乎同时
  side: 0.65, // 顶栏两边的小字（数据更新时间、日期时钟）
  tags2d: 0.7, // 2D 地图标牌、南海小框、图例（地图基本落定后）
  tags3d: 1.1, // 3D 同上：镜头推近到八成以后再出，免得标牌跟着镜头大幅滑动
  kpi: 0.75, kpiStep: 0.08, // 4 个大数字逐个上浮，各自上浮后 0.1 秒开始滚动（滚 1.2 秒）
  wing: 1.2, wingStep: 0.12, // 两翼同时从两边滑入，各翼里从上到下错开
  done: 2.8, // 入场结束：去掉入场用的动画（3D 镜头 2.6 秒到位）
}
// 第五轮评审（2026-12-09，用户定照 Gemini 收紧）：3D 推近 3.2→2.6 秒、done 3.4→2.8、3D 标牌 1.5→1.1、大数字 0.9→0.75（间隔 0.1→0.08）、
// 顶栏小字 0.8→0.65；2D 地图原来从 1.05 倍缩回原大，其实是"拉远"，改成 0.95 倍放大（和 3D 推近同向）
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
