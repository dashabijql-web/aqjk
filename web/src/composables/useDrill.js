import { ref, computed } from 'vue'

/**
 * 单层全息指挥舱（Command Deck）与每日安全简报（Brief Deck）的统一导航状态机。
 * 严格遵循第六轮评审约定：
 * - 永不叠第二层浮层，所有下钻页面在同一个 1824×968 浮层内以面包屑平滑切换；
 * - 支持多条路径进入（首页双击矿点/名册/巡视卡 → 单矿页；报警卡/横幅 → 测点历史；顶栏/KPI → 报警中心）；
 * - Esc 与「← 返回」逐级回退，退空后回到全国大屏并在最后查看的矿上停留 30 秒巡视保护。
 */
export function useDrill() {
  // 路由栈：每一帧为
  //   { view: 'mine', mineCode, mineName, mode: 'overview' | 'points', tab?: 'ended' | 'anomaly' | 'mutation', filterType?: string }
  //   { view: 'history', mineCode, mineName, sensor, address, from?, to?, focusTime?, focusLabel?, alarmWindow? }
  //   { view: 'alarms', id, mineCode?, region?, tab?: 'list' | 'analytics', level?, status?, from?, to?, ... }
  let frameSeq = 1
  const stack = ref([])
  const briefOpen = ref(false)
  const briefUnread = ref(true)
  const lastMineCode = ref(null)

  const open = computed(() => stack.value.length > 0)
  const current = computed(() => (stack.value.length ? stack.value[stack.value.length - 1] : null))

  function openMine(mineCode, mineName = '', opts = {}) {
    briefOpen.value = false
    lastMineCode.value = mineCode
    const frame = {
      view: 'mine',
      mineCode,
      mineName,
      mode: opts.mode || 'overview',
      tab: opts.tab || 'ended',
      filterType: opts.filterType || 'all',
    }
    stack.value = [frame]
  }

  function switchMine(mineCode, mineName = '') {
    lastMineCode.value = mineCode
    const cur = current.value
    if (cur && cur.view === 'mine') {
      stack.value = [...stack.value.slice(0, -1), { ...cur, mineCode, mineName, filterType: 'all' }]
    } else {
      openMine(mineCode, mineName)
    }
  }

  function setMineMode(mode, filterType = 'all') {
    const cur = current.value
    if (!cur || cur.view !== 'mine') return
    if (cur.mode === mode && cur.filterType === filterType) return
    // 从概览进入「全矿测点」作为同级视图切换，面包屑显示 全国大屏 / 矿名 / 全矿测点
    stack.value = [...stack.value.slice(0, -1), { ...cur, mode, filterType }]
  }

  function openAlarms(opts = {}) {
    briefOpen.value = false
    const frame = {
      id: frameSeq++,
      view: 'alarms',
      mineCode: opts.mineCode || '',
      region: opts.region || '',
      tab: opts.tab || 'list',
      level: opts.level || 'alarm',
      status: opts.status || 'all',
      from: opts.from || '',
      to: opts.to || '',
    }
    stack.value = [frame]
  }

  function openFans(opts = {}) {
    briefOpen.value = false
    const frame = {
      id: frameSeq++,
      view: 'fans',
      mineCode: opts.mineCode || '',
      region: opts.region || '',
      kind: opts.kind || 'all',
      days: opts.days || 7,
      tab: opts.tab || 'history',
    }
    stack.value = [frame]
  }

  function patchCurrent(patch) {
    if (!stack.value.length || !patch) return
    const lastIdx = stack.value.length - 1
    stack.value = [...stack.value.slice(0, lastIdx), { ...stack.value[lastIdx], ...patch }]
  }

  function openHistory(opts) {
    briefOpen.value = false
    if (opts.mineCode) lastMineCode.value = opts.mineCode
    const frame = {
      view: 'history',
      mineCode: opts.mineCode,
      mineName: opts.mineName || '',
      sensor: opts.sensor,
      address: opts.address || opts.sensor,
      from: opts.from || null,
      to: opts.to || null,
      focusTime: opts.focusTime || null,
      focusLabel: opts.focusLabel || null,
      preset: opts.preset || (opts.from && opts.to ? 'custom' : '24h'),
      alarmWindow: !!opts.alarmWindow,
    }
    // 若当前已在浮层内且顶层不是 history，压栈保留上一级便于一键返回；若已在 history 则原地切换测点
    if (stack.value.length && current.value?.view === 'history') {
      stack.value = [...stack.value.slice(0, -1), frame]
    } else if (stack.value.length) {
      stack.value = [...stack.value, frame]
    } else {
      stack.value = [frame]
    }
  }

  function back() {
    if (briefOpen.value) {
      briefOpen.value = false
      return
    }
    const cur = current.value
    if (!cur) return
    if (cur.view === 'mine' && cur.mode === 'points') {
      setMineMode('overview', 'all')
      return
    }
    if (stack.value.length > 1) {
      stack.value = stack.value.slice(0, -1)
    } else {
      stack.value = []
    }
  }

  function goBreadcrumb(index) {
    if (index < 0) {
      close()
      return
    }
    if (index < stack.value.length) {
      const target = stack.value[index]
      if (target.view === 'mine' && target.mode === 'points' && index === stack.value.length - 1) {
        setMineMode('overview', 'all')
      } else {
        stack.value = stack.value.slice(0, index + 1)
      }
    }
  }

  function close() {
    stack.value = []
    briefOpen.value = false
  }

  function openBrief() {
    briefUnread.value = false
    briefOpen.value = true
  }

  function closeBrief() {
    briefOpen.value = false
  }

  return {
    stack,
    open,
    current,
    briefOpen,
    briefUnread,
    lastMineCode,
    openMine,
    switchMine,
    setMineMode,
    openAlarms,
    openFans,
    patchCurrent,
    openHistory,
    back,
    goBreadcrumb,
    close,
    openBrief,
    closeBrief,
  }
}
