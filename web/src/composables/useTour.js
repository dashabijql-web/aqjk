import { ref, computed } from 'vue'

/**
 * 大屏新手操作引导状态机（静默待命 + 主动触发 + 遇高危报警自动让路 + 熟练用户零打扰）。
 *
 * 持久化按账号保存在 localStorage：
 * - done: 用户已完成或主动跳过引导（永不再弹首次小气泡）
 * - bubbleShown: 已展示过 1 次首次轻提示气泡（即便用户没点，下次刷新也不反复打扰）
 * - hideBtn: 熟练用户主动选择隐藏顶栏「?」图标（仍可随时从左上角账号菜单重新打开引导）
 */
const STORAGE_PREFIX = 'aqjk.tour.v1:'

export const TOUR_STEPS = [
  {
    id: 'nav',
    selector: '[data-tour="nav"]',
    pad: 8,
    placement: 'bottom',
    badge: '顶栏快捷入口',
    title: '顶部三大核心工具',
    body: '「报警中心」查全集团历史报警与统计图表；「风机同停」专盯 55 组主备局扇/主扇实时状态与同停记录；「每日简报」看每天 07:30 自动汇总的安全报告。',
    tip: '发生风机同停或有未读简报时，对应按钮会自动亮角标提醒',
  },
  {
    id: 'feed',
    selector: '[data-tour="feed"]',
    pad: 10,
    placement: 'left',
    badge: '报警直达曲线',
    title: '实时报警 · 点哪条查哪条曲线',
    body: '正在报警或刚刚恢复的记录，点任意一条就能直接打开当时前后时段的传感器曲线；点右上角计数可展开全部进行中弹窗，弹窗里同样每条都能直查曲线。',
    tip: '左侧「近 24 小时报警」折线也能点任意小时直接筛出该小时报警',
  },
  {
    id: 'patrol',
    selector: '[data-tour="patrol"]',
    pad: 10,
    placement: 'right',
    badge: '单矿快览与查点',
    title: '左下巡视卡 · 点曲线直看测点',
    body: '可切换甲烷或 CO 24 小时曲线，鼠标放上去会显示当时是哪个测点，点击曲线或右上角峰值直接看该测点波形；点右下角「全矿详情」进入整矿全景。',
    tip: '鼠标停在巡视卡上会自动暂停轮换，移开后继续自动巡视',
  },
  {
    id: 'roster',
    selector: '[data-tour="roster"]',
    pad: 10,
    placement: 'left',
    badge: '矿井定位与下钻',
    title: '11 座矿井 · 单击定位，双击进矿',
    body: '单击矿名可在地图与左下角巡视卡立刻切到该矿；双击矿名（或直接双击地图上的矿点）进入该矿详情页。想停在某个矿慢慢看，点右上角可一键暂停自动巡视。',
    tip: '进入单矿页后，顶部矿井条同样可以一键切换其他矿井',
  },
  {
    id: 'fans',
    selector: '[data-tour="fans"]',
    pad: 8,
    placement: 'top',
    badge: '主备风机监控',
    title: '重点传感器 · 点风机查主备同停',
    body: '悬停任意一类传感器可看各矿在线明细；直接点击「局部通风机」或「主通风机」，就能进入主备风机同停专页，查看各台风机实时开停与历史同停记录。',
    tip: '正常单台主备切换已自动过滤，但专页里随时可以核查已过滤记录',
  },
  {
    id: 'magnifier',
    selector: null,
    pad: 0,
    placement: 'center',
    badge: '大屏看细节神器',
    title: '右键随时打开圆形光学放大镜',
    body: '投屏字小看不清时，在大屏任意空白处点一下鼠标右键，即可呼出圆形光学放大镜实时放大局部细节；滚动鼠标滚轮可自由调倍数，再点右键或按 Esc 关闭。',
    tip: '熟练后可在下方勾选隐藏顶栏「?」图标，以后随时从左上角账号菜单重新打开',
  },
]

function readState(storage, key) {
  if (!storage) return { done: false, bubbleShown: false, hideBtn: false }
  try {
    const raw = storage.getItem(key)
    if (!raw) return { done: false, bubbleShown: false, hideBtn: false }
    const obj = JSON.parse(raw)
    return {
      done: !!obj.done,
      bubbleShown: !!obj.bubbleShown,
      hideBtn: !!obj.hideBtn,
    }
  } catch {
    return { done: false, bubbleShown: false, hideBtn: false }
  }
}

function writeState(storage, key, state) {
  if (!storage) return
  try {
    storage.setItem(key, JSON.stringify(state))
  } catch { /* 无痕模式或存储受限时静默忽略 */ }
}

export function useTour(opts = {}) {
  const storage = opts.storage !== undefined ? opts.storage : (typeof localStorage !== 'undefined' ? localStorage : null)
  const getUserKey = opts.userKey || (() => 'anon')
  const bubbleDurationMs = opts.bubbleDurationMs ?? 10000

  const active = ref(false)
  const stepIndex = ref(0)
  const bubbleVisible = ref(false)
  const hideTopBtn = ref(false)
  const done = ref(false)

  let loadedKey = null
  let bubbleTimer = null

  function storageKey() {
    return STORAGE_PREFIX + (getUserKey() || 'anon')
  }

  function syncFromStorage() {
    const key = storageKey()
    loadedKey = key
    const st = readState(storage, key)
    done.value = st.done
    hideTopBtn.value = st.hideBtn
    return st
  }

  function persist(patch) {
    const key = loadedKey || storageKey()
    const cur = readState(storage, key)
    const next = { ...cur, ...patch }
    done.value = next.done
    hideTopBtn.value = next.hideBtn
    writeState(storage, key, next)
    return next
  }

  function clearBubbleTimer() {
    if (bubbleTimer) {
      clearTimeout(bubbleTimer)
      bubbleTimer = null
    }
  }

  const currentStep = computed(() => TOUR_STEPS[stepIndex.value] || TOUR_STEPS[0])
  const totalSteps = TOUR_STEPS.length
  const isFirst = computed(() => stepIndex.value <= 0)
  const isLast = computed(() => stepIndex.value >= totalSteps - 1)

  /**
   * 首页入场动画结束后调用：
   * - force=true（如 URL 带 ?tour=1）直接启动分步引导；
   * - quiet=true（如大屏无人值守 / 已有弹窗或指挥舱打开 / 正在报警）保持彻底静默；
   * - 首次访问且未看过时，仅在右上角 ? 旁展示 10 秒轻气泡（绝不强弹全屏遮罩）。
   */
  function onStageReady({ force = false, quiet = false } = {}) {
    const st = syncFromStorage()
    if (force) {
      start()
      return
    }
    if (quiet || st.done || st.bubbleShown || st.hideBtn) return
    bubbleVisible.value = true
    persist({ bubbleShown: true })
    clearBubbleTimer()
    bubbleTimer = setTimeout(() => {
      bubbleVisible.value = false
      bubbleTimer = null
    }, bubbleDurationMs)
  }

  function start() {
    syncFromStorage()
    clearBubbleTimer()
    bubbleVisible.value = false
    stepIndex.value = 0
    active.value = true
  }

  function next() {
    if (!active.value) return
    if (stepIndex.value < totalSteps - 1) {
      stepIndex.value++
    } else {
      finish()
    }
  }

  function prev() {
    if (!active.value) return
    if (stepIndex.value > 0) stepIndex.value--
  }

  function goTo(idx) {
    if (!active.value) return
    if (idx >= 0 && idx < totalSteps) stepIndex.value = idx
  }

  function finish({ hideBtn } = {}) {
    clearBubbleTimer()
    bubbleVisible.value = false
    active.value = false
    const patch = { done: true, bubbleShown: true }
    if (typeof hideBtn === 'boolean') patch.hideBtn = hideBtn
    persist(patch)
  }

  function dismissBubble({ hideBtn = false } = {}) {
    clearBubbleTimer()
    bubbleVisible.value = false
    persist({ done: true, bubbleShown: true, ...(hideBtn ? { hideBtn: true } : {}) })
  }

  /** 高危报警到来时无条件让路：立刻关闭引导与气泡，不修改用户已完成状态之外的偏好。 */
  function interruptForAlarm() {
    clearBubbleTimer()
    bubbleVisible.value = false
    active.value = false
  }

  function setHideTopBtn(hide) {
    persist({ hideBtn: !!hide })
  }

  function dispose() {
    clearBubbleTimer()
  }

  // 初始化时读一次当前状态，避免顶栏按钮闪一下再消失
  syncFromStorage()

  return {
    steps: TOUR_STEPS,
    totalSteps,
    active,
    stepIndex,
    currentStep,
    isFirst,
    isLast,
    bubbleVisible,
    hideTopBtn,
    done,
    syncFromStorage,
    onStageReady,
    start,
    next,
    prev,
    goTo,
    finish,
    dismissBubble,
    interruptForAlarm,
    setHideTopBtn,
    dispose,
  }
}
