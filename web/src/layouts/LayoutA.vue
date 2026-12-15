<template>
  <!-- 入场动画（⑥）：intro = 入场中（各块的 CSS 动画在下面"入场编排"一节），wait = 还在等地图和数据（动画停在第一帧，都看不见） -->
  <div ref="rootEl" class="layout-a" :class="{ drilling, clear, 'is-3d': V3D, intro: intro.phase !== 'done', wait: intro.phase === 'wait', 'keep-top': fromLogin }" :style="introVars">
    <!-- 底层：全屏地图（默认 2D；?v=3d 是 B 版 3D 地图，外围共用） -->
    <component :is="V3D ? MapStage3D : MapStage" class="map" v-bind="V3D ? { suspended: drilling || brief.open.value } : {}" :mines="data ? data.mines : []" :alarms="data ? data.alarms : []" :focus="focus" :paused="hovering"
      :fx="fx" :cam="cam" :go="intro.phase !== 'wait'" :suppress-tip="!!pop && pop.pinned" @select="select" @detail="openMine" @hover="(on) => (hoverMap = on)" @ready="mapReady = true" @open-alarms="openFromMap" />
    <!-- 暗幕：两侧和顶部压暗，保证文字清楚；地图在下面自然隐去 -->
    <div class="curtain l" /><div class="curtain r" /><div class="curtain t" /><div class="curtain b" />
    <!-- 地图矿点悬停提示挂在这里（MapTip 用 Teleport 送过来）：压在暗幕上面、两翼下面 -->
    <div id="map-tip-layer" class="tip-layer" />

    <TopBar :brief-new="brief.unread.value" @brief="openBrief" :unread="unread" @center="openCenter()" @fans="openFans" @click="topClick" :mock="mock" :sound="sound" :fx="fx" :update-time="data?.updateTime" :refresh-seconds="refreshSeconds"
      :health="H.top.value" :dbs="H.dbs.value" :restricted="restricted()" :link="link"
      :ringing="snd.ringing.value.length" :snooze-left="snd.snoozeLeft.value" :audio-ready="audioReady && !speechBlocked" :voice-ready="voiceReady" :user="user" :fan-active="fanCounts.active" :fan-recent="fanCounts.recent" @toggle-sound="$emit('toggle-sound')" @snooze="snd.snooze" @logout="$emit('logout')" />

    <!-- 和后端整个连不上（连续 2 次）：顶栏下面一条靛紫虚线细条（第十二轮第 5 题；原来页面中间的红底条去掉了） -->
    <div v-if="link && !drilling" class="link-down" :class="{ stacked: bannerOn }">
      <i />{{ link.kind === 'offline' ? '与平台服务连接中断' : '数据获取失败' }}<template v-if="link.since"> · 数据停留在 {{ link.since.slice(11, 16) }}</template> · 每 {{ refreshSeconds }} 秒重试
    </div>

    <template v-if="data">
      <KpiRow @center="openCenter" class="kpi" :kpi="data.kpi" :regions="data.regions" :mines="data.mines" :rt-out="H.notIn('rt')" :al-out="H.notIn('al')" :live-out="H.notIn('live')" :platform-now="platformNow" @open-alarms="(tab) => popPin('kpi', null, tab)" />

      <!-- 左翼：片区概况、近 24 小时趋势、巡视卡 -->
      <aside class="wing left">
        <section style="--i: 0">
          <WingTitle title="片区概况" />
          <RegionRows :regions="data.regions" />
        </section>
        <section style="--i: 1">
          <WingTitle title="近 24 小时报警" :sub="trendSub.text" :sub-class="trendSub.cls" :sub-title="trendSub.title" />
          <TrendChart :trend="data.trend24h" @hour="alarmHour" />
        </section>
        <PatrolCard @detail="openPoints" @history="pointHistory" class="patrol" style="--i: 2" :mine="focusMine" :alarms="data.alarms" :mines="data.mines" :index="focusIndex" :total="data.mines.length" :paused="paused" :period="wait" :cycle="cycle" :update-time="data.updateTime" :db="focusMine && H.byDb.value[focusMine.db]"
          @mouseenter="hoverCard = true" @mouseleave="hoverCard = false"
          @pop-hover="(ms) => popHover('patrol', focus, ms)" @pop-pin="popPin('patrol', focus)" @pop-leave="popLeave" />
      </aside>

      <!-- 地图下方：传感器在线（2026-12-09 领导要） -->
      <SensorBand :icons="clear" v-if="data.sensorKinds" class="sband" :kinds="data.sensorKinds" :mines="data.mines" @fan="(kind) => openFans(kind)" />

      <!-- 右翼：实时报警、11 矿名册 -->
      <aside class="wing right">
        <section style="--i: 0">
          <WingTitle title="实时报警">
            <!-- 标题右边的计数（第九轮评审）：超过 2 条时悬停 150ms 弹出全部；有进行中就能点（钉住） -->
            <template #sub>
              <button class="live-btn" :class="{ on: liveCount > 0 }" data-pop-trigger :title="liveCount ? '点击列出全部进行中的报警和故障' : ''"
                @mouseenter="liveCount > (clear ? 4 : 2) && popHover('feed', null, 150)" @mouseleave="popLeave" @click="liveCount && popPin('feed')">{{ liveSub }}<span v-if="liveNote" class="dqn">{{ liveNote }}</span></button>
              <button class="all-alarms" @click="openCenter()">全部 ›</button>
            </template>
          </WingTitle>
          <AlarmFeed @history="alarmHistory" :big="clear" :alarms="data.alarms" :mines="data.mines" :fresh="fx && fx.id" :al-out="H.notIn('live')" :restricted="restricted()" @select="select"
            @pop-hover="(ms) => popHover('feed', null, ms)" @pop-pin="popPin('feed')" @pop-leave="popLeave" />
        </section>
        <section style="--i: 1" @mouseenter="hoverRoster = true" @mouseleave="hoverRoster = false">
          <WingTitle :title="`${data.mines.length} 座矿井`">
            <!-- 点一下暂停 / 继续自动巡视（第三轮评审第二部分第 3 条）；鼠标停在名册上本来就会临时暂停，所以平时写"点击暂停"。
                 只看一个矿的账号不巡视（第十二轮 #24） -->
            <template v-if="data.mines.length > 1" #sub>
              <button class="patrol-btn" :class="{ on: userPaused }" :title="userPaused ? '点击继续自动巡视' : '点击暂停自动巡视（鼠标移开也不再轮换）'" @click="userPaused = !userPaused">
                {{ userPaused ? '巡视已暂停' : '自动巡视' }} {{ focusIndex + 1 }}/{{ data.mines.length }} · {{ userPaused ? '点击继续' : '点击暂停' }}
              </button>
            </template>
          </WingTitle>
          <MineRoster @detail="openMine" :mines="data.mines" :alarms="data.alarms" :focus="focus" :fx="fx" @select="select" />
        </section>
      </aside>
    </template>

    <!-- 报警浮框（第九轮评审）：全页只有一个，压在两翼、顶栏上面，报警时刻下面 -->
    <div class="pop-layer">
      <Transition name="apop">
        <AlarmPopover v-if="pop && data" :key="popKey" :alarms="data.alarms" :mines="data.mines" :partial="popPartial" :src="pop.src" :code="pop.code" :pinned="pop.pinned" :tab="pop.tab" :at="pop.at" :top-limit="popupTop"
          @enter="popEnter" @leave="popLeave" @close="popClose" @pin="(on) => (pop.pinned = on)" @select="popSelect" @history="alarmHistory" />
      </Transition>
    </div>

    <DrillFrame v-if="drilling" :center="center" :alarm-hour="alarmHourTarget" :target="historyTarget" :fan="fanPage" :fan-kind="fanKind" @alarm="alarmHistory" @history="pointHistory" @back="backHistory" @overview="historyTarget = null; pointsKind = null" :mine="detailMine" :data="data" :link="link" :db="H.byDb.value[detailMine?.db]"
      :mock="mock" :points-kind="pointsKind" @points="pointsKind = $event" @mine="openAlarmMine" @fan="openFans('ALL', detailMine?.code)" @back-center="detailCode = null" @lost="$emit('lost', $event)"
      @change="changeMine" @close="closeMine" />

    <!-- 报警时刻（④）：四边红晕 + 横幅（只给甲烷、CO 超限） -->
    <DailyBrief v-if="brief.open.value" :mock="mock" @jump="jumpBrief" />
    <AlarmMoment @history="alarmHistory" :in-detail="drilling" :fx="fx" :moment="am.moment.value" :alarm="am.alarm.value" :others="am.others.value"
      :notice="sn.notice.value" @notice-close="sn.close" @notice-pick="(code) => { sn.close(); closeMine(); select(code) }"
      :muteable="sound && audioReady && !!am.alarm.value && snd.isRinging(am.alarm.value.id)"
      @close="am.close" @locate="locate" @switch="am.switchTo" @hover="am.hover" @snooze="snd.snooze" />
  </div>
</template>

<script setup>
import { ref, computed, watch, provide, onBeforeUnmount, defineAsyncComponent } from 'vue'
import DailyBrief from '../components/a/DailyBrief.vue'
import { useBrief } from '../composables/useBrief'
import DrillFrame from '../components/a/DrillFrame.vue'
import '../styles/clear.css'
import { useMagnifier } from '../composables/useMagnifier'
import MapStage from '../components/a/MapStage.vue'
// 3D 版用到 three.js，只在 ?v=3d 时才加载，2D 版不多下载
const MapStage3D = defineAsyncComponent(() => import('../components/a/MapStage3D.vue'))
const V3D = new URLSearchParams(location.search).get('v') === '3d'
import TopBar from '../components/a/TopBar.vue'
import KpiRow from '../components/a/KpiRow.vue'
import WingTitle from '../components/a/WingTitle.vue'
import RegionRows from '../components/a/RegionRows.vue'
import TrendChart from '../components/a/TrendChart.vue'
import AlarmFeed from '../components/a/AlarmFeed.vue'
import MineRoster from '../components/a/MineRoster.vue'
import PatrolCard from '../components/a/PatrolCard.vue'
import SensorBand from '../components/a/SensorBand.vue'
import AlarmMoment from '../components/a/AlarmMoment.vue'
import AlarmPopover from '../components/a/AlarmPopover.vue'
import { liveOf, platformLive } from '../utils/alarmText'
import { useAlarmMoment } from '../composables/useAlarmMoment'
import { useStatNotice } from '../composables/useStatNotice'
import { provideIntro, introVars, T } from '../composables/useIntro'
import { audioReady, voiceReady, speechBlocked } from '../utils/sound'
import { useAlarmSound } from '../composables/useAlarmSound'
import { useDataHealth } from '../composables/useDataHealth'

const Q = new URLSearchParams(location.search)
const POP_Q = Q.get('popover')
const props = defineProps({
  snapshot: { type: Object, default: null },
  link: { type: Object, default: null }, // 和后端连不上（Home 连续失败 2 次才给）：{ kind: offline / error, since: 数据停在哪一刻 }
  mock: Boolean,
  sound: Boolean,
  refreshSeconds: { type: Number, default: 10 },
  fromLogin: Boolean, // 从登录页切过来（不刷新页面）：登录页的顶栏和这里同一个位置、同一个样子，顶光、光轴、标题不再重放入场
  user: { type: Object, default: null }, // 登录的账号（顶栏左边显示、点开能退出）
})
const emit = defineEmits(['toggle-sound', 'logout', 'lost'])

// 首页默认的样子（2026-12-12 用户定）：A 的排布和大地图，不要毛玻璃、底栏和巡视卡不铺底板，读数放大、多列几条报警、底栏图标、
// 地图的线到字底下淡掉、报警红光加强（styles/clear.css）。12-12 以前的老样子网址加 ?layout=a 还能打开
const clear = !V3D && Q.get('layout') !== 'a'

// ---- 数据新鲜度（A5）：按库判滞后 / 中断，给每个矿、片区挂上 dq；页面各处都用 data（加了 dq 的那份） ----
const restricted = () => !!props.user && props.user.scope !== 'ALL' // 受限账号：不直接写库名（第十二轮 #3）
const H = useDataHealth(computed(() => props.snapshot), restricted)
const data = H.view
const brief = useBrief(data, props, emit)
provide('brief', { ...brief, show: openBrief, jump: jumpBrief })
function openBrief() {
  popClose()
  brief.show()
}
function jumpBrief(point, date) {
  if (!data.value?.mines.some(m => m.code === point.mineCode)) return
  brief.close()
  openMine(point.mineCode)
  if (point.sensorCode) {
    historyTarget.value = { key:point.sensorCode + date, code:point.sensorCode, address:'简报测点',
      review:{ start: date + ' 00:30:00', observed: date + ' 23:30:00' } }
  }
}

const liveSub = computed(() => {
  const k = data.value?.kpi
  if (!k) return ''
  if (k.alarmNow == null) return '报警数据未载入'
  if (k.alarmNow + (k.faultNow ?? 0)) return `进行中 报警 ${k.alarmNow} · 故障 ${k.faultNow ?? '—'}`
  // 有片区的进行中没算进来 / 停住：不能说"当前无"，和下面框里"已知矿井无报警"一致（第十三轮 #8）
  return H.notIn('live').length ? '已知矿无进行中报警' : '当前无进行中的报警'
})
// 进行中的报警里，实时读数判出、矿上没有记录的几条（KPI 副行，3.11e）
const platformNow = computed(() => (data.value ? platformLive(data.value.alarms, data.value.mines).length : 0))
const liveCount = computed(() => (data.value ? liveOf(data.value.alarms, data.value.mines).length : 0))
const fanCounts = computed(() => {
  const alarms = data.value?.alarms || []
  const now = data.value?.updateTime ? Date.parse(data.value.updateTime.replace(' ', 'T') + '+08:00') : Date.now()
  let active = 0, recent = 0
  for (const a of alarms) {
    if (!String(a.id || '').startsWith('FAN|')) continue
    if (a.ongoing) active++
    else if (a.end && now - Date.parse(a.end.replace(' ', 'T') + '+08:00') <= 24 * 3600 * 1000) recent++
  }
  return { active, recent }
})
// 有进行中的、同时有库的报警没取到 / 停住：计数旁边一个靛紫小字"· 1库中断"（第十二轮第 6 题 7；没有进行中的由 AlarmFeed 自己写）
const liveNote = computed(() => {
  if (!liveCount.value) return ''
  const bad = H.dbs.value.filter((d) => d.al !== 'ok' && d.al !== 'loading')
  if (!bad.length) return ''
  const word = bad.every((d) => d.al === 'stale') ? '滞后' : bad.every((d) => d.al === 'down') ? '中断' : '异常'
  return restricted() ? ` · 数据${word}` : ` · ${bad.length}库${word}`
})
// 近 24 小时曲线的副标题：有片区的报警没算进来时轻标（第 6 题 4）。
// 一个点都没有（报警全没载入）时曲线自己写"未载入"，副标题照常（第十三轮 #10：原来看 alarmNow，实时没载入时也会误判）
const trendSub = computed(() => {
  const out = H.notIn('al')
  const tr = data.value?.trend24h || []
  if (!out.length || tr.every((t) => t.alarm == null)) return { text: '超限、断电、馈电异常', cls: '', title: '' }
  const item = (x) => (x.empty ? `不含${x.short}` : `${x.short}${x.label}`)
  // 一个片区写出来；两个以上标题放不下（会把"近 24 小时报警"挤成两行），写"N 片区不全"，悬停看
  return { text: out.length === 1 ? item(out[0]) : `${out.length} 片区数据不全`, cls: 'data', title: out.map(item).join('\n') }
})

// 报警浮框底栏（第十三轮 #11）：有片区的进行中没载入写"（不含未载入片区）"，只是停住了写"（含滞后数据）"
const popPartial = computed(() => {
  const out = H.notIn('live')
  return out.some((x) => x.empty) ? 'empty' : out.length ? 'stale' : ''
})

// ---- 报警浮框（第九轮评审，2026-12-10）：全页一个，从哪儿打开都是它 ----
// 悬停打开：停一会儿才弹（右上大卡 300ms，"另有…"一行、标题计数 150ms，巡视卡 150～200ms），离开触发的地方和浮框 220ms 后关；
// 点击打开 = 钉住：鼠标移开不关，点 ×、按 Esc、点外面、再点一下原来的入口才关。钉住时别处的悬停不顶掉它。
// 浮框开着时自动巡视停住（看着某个矿的报警，巡视卡别换走）；切走窗口时悬停弹出的关掉；2 分钟没动鼠标键盘的也关掉，巡视接着走
const pop = ref(null) // { src: feed / kpi / patrol / map, code: 只看哪个矿, pinned, tab: all / alarm / fault, at: 地图上的矿点坐标 }
const popKey = computed(() => pop.value && `${pop.value.src}|${pop.value.code || ''}|${pop.value.tab}`)
const POP_IDLE_MS = 120000
let popTimer
const samePop = (src, code) => !!pop.value && pop.value.src === src && (pop.value.code || null) === (code || null)
function popHover(src, code = null, ms = 150) {
  clearTimeout(popTimer)
  if (pop.value && (pop.value.pinned || samePop(src, code))) return
  popTimer = setTimeout(() => (pop.value = { src, code, pinned: false, tab: 'all', at: null }), ms)
}
function popLeave() {
  clearTimeout(popTimer)
  if (!pop.value || pop.value.pinned) return
  popTimer = setTimeout(() => (pop.value = null), 220)
}
const popEnter = () => clearTimeout(popTimer) // 鼠标进了浮框：不关
function popPin(src, code = null, tab = 'all', at = null) {
  clearTimeout(popTimer)
  if (samePop(src, code) && pop.value.pinned && pop.value.tab === tab) return popClose() // 再点一下原来的入口：关
  pop.value = { src, code, pinned: true, tab, at }
}
function popClose() {
  clearTimeout(popTimer)
  pop.value = null
}
// 点浮框里的一行：定位到这个矿；悬停弹出的随手关掉让出地图，钉住的留着接着点
function popSelect(code) {
  select(code)
  if (pop.value && !pop.value.pinned) popClose()
}
// 地图悬停框里点了"完整明细"：MapTags 先发了 select（定位到这个矿），这里在矿点旁边钉住打开
function openFromMap({ code, at }) {
  popPin('map', code, 'all', at)
}
const rootEl = ref(null)
useMagnifier(rootEl)
let lastAct = Date.now()
const onAct = () => (lastAct = Date.now())
const onKey = (e) => {
  onAct()
  if (e.key !== 'Escape' || e.repeat) return
  if (brief.open.value) brief.close()
  else if (historyTarget.value) historyTarget.value = null
  else if (detailMine.value && pointsKind.value != null) pointsKind.value = null
  else if (drilling.value) closeMine()
  else if (pop.value) popClose()
}
const onDown = (e) => {
  onAct()
  if (e.button === 2) return
  const t = e.target
  if (!pop.value || (t.closest && (t.closest('.apop') || t.closest('[data-pop-trigger]')))) return
  popClose()
}
const onBlur = () => pop.value && !pop.value.pinned && popClose()
const onVis = () => document.hidden && onBlur()
const idleTimer = setInterval(() => pop.value && !POP_Q && Date.now() - lastAct > POP_IDLE_MS && popClose(), 5000)
window.addEventListener('pointermove', onAct, { passive: true })
window.addEventListener('keydown', onKey)
window.addEventListener('pointerdown', onDown, true)
window.addEventListener('blur', onBlur)
document.addEventListener('visibilitychange', onVis)
onBeforeUnmount(() => {
  clearTimeout(popTimer)
  clearInterval(idleTimer)
  window.removeEventListener('pointermove', onAct)
  window.removeEventListener('keydown', onKey)
  window.removeEventListener('pointerdown', onDown, true)
  window.removeEventListener('blur', onBlur)
  document.removeEventListener('visibilitychange', onVis)
})


// ---- 自动巡视：按名册顺序轮流看；鼠标放在名册、巡视卡、地图矿点上时暂停；点哪个矿就看哪个 ----
// 停多久（2026-12-09，第四轮评审方案 B）：有进行中报警的矿 20 秒，其余 12 秒（原来一律 15 秒）；手动点选后至少 30 秒。
// 每换一个矿（或暂停结束）按这个矿重新计时，巡视卡底下的进度条用同一个数，切换的时刻和进度条走满对得上
const PATROL_MS = { alarm: 20000, other: 12000 }
const HOLD_MS = 30000
const focus = ref(null)
const hoverMap = ref(false)
const hoverCard = ref(false)
const hoverRoster = ref(false)
const userPaused = ref(false) // 点了名册右上的"自动巡视"：一直停着，再点才走
const holdUntil = ref(0) // 手动点了某个矿：停 30 秒
const lockUntil = ref(0) // 报警时刻：巡视停在报警的矿上
// 单矿概览只保存编码，每次刷新都从当前账号的快照重新取矿，不能把过期数据留在浮层。
const detailCode = ref(null)
const detailMine = computed(() => detailCode.value && data.value?.mines.find(m => m.code === detailCode.value))
const center = ref(null)
const fanPage = ref(false)
const fanKind = ref('ALL')
const unread = ref(false)
const drilling = computed(() => !!(detailMine.value || (center.value && data.value) || fanPage.value))
function openFans(kind = 'ALL', mineCode = null) {
  popClose(); hoverRoster.value = hoverMap.value = hoverCard.value = false
  center.value = null; historyTarget.value = null; pointsKind.value = null; fanKind.value = kind
  detailCode.value = mineCode && data.value?.mines.some(m => m.code === mineCode) ? mineCode : null
  fanPage.value = true
}
function openCenter(mode = 'default') {
  if (!data.value) return
  popClose()
  hoverRoster.value = hoverMap.value = hoverCard.value = false
  fanPage.value = false
  detailCode.value = historyTarget.value = pointsKind.value = null
  center.value = mode
  unread.value = false
}
const historyTarget = ref(null)
watch(detailMine, m => { if (!m) { detailCode.value = null; historyTarget.value = null } })
function pointHistory(p) {
  const mineCode = p.mineCode || detailCode.value || focus.value
  if (!mineCode || !data.value?.mines.some(m => m.code === mineCode) || !p.code) return
  if (detailCode.value !== mineCode) {
    center.value = null
    pointsKind.value = null
    detailCode.value = mineCode
  }
  historyTarget.value = { code: p.code, address: p.address, at: p.at, key: `${p.code}|${p.at || ''}`, review: p.review }
}
function backHistory() {
  historyTarget.value = null
  // 报警中心下钻后，返回应回到离开时的明细/2×2页签，而不是误落到单矿概览。
  if (center.value) detailCode.value = null
}
function alarmHistory(a) {
  if (brief.open.value) brief.close()
  if (!data.value?.mines.some(m => m.code === a.mineCode)) return
  if (center.value) detailCode.value = a.mineCode
  else if (detailCode.value !== a.mineCode) openMine(a.mineCode)
  unread.value = false
  popClose()
  am.close()
  historyTarget.value = { code:a.sensorCode, address:a.address, alarm:a.alarm || a, key:`${a.mineCode}-${a.id}` }
}
function openAlarmMine(target) {
  const code = typeof target === 'string' ? target : target?.mineCode || data.value?.mines.find(m => m.name === target?.name)?.code
  if (!center.value || !data.value?.mines.some(m => m.code === code)) return
  historyTarget.value = null
  pointsKind.value = null
  detailCode.value = code
}
function alarmHour(hour) {
  if (!hour || hour.alarm == null && hour.fault == null) return
  openCenter('hour')
  alarmHourTarget.value = hour
}
const alarmHourTarget = ref(null)
const pointsKind = ref(null) // null 概览，空串全部，其他为分组
function openPoints(code) {
  openMine(code)
  pointsKind.value = ''
}
function changeMine(code) {
  if (code === detailCode.value) return
  if (pointsKind.value !== null) pointsKind.value = ''
  detailCode.value = code
}
function openMine(code) {
  fanPage.value = false
  center.value = null
  historyTarget.value = null
  pointsKind.value = null
  if (!data.value?.mines.some(m => m.code === code)) return
  popClose()
  hoverRoster.value = hoverMap.value = hoverCard.value = false
  detailCode.value = code
}
function closeMine() {
  if (!drilling.value) return
  const code = detailCode.value || focus.value
  center.value = null
  historyTarget.value = null
  pointsKind.value = null
  fanPage.value = false
  detailCode.value = null
  select(code)
}
function topClick(e) {
  if (!e.target.closest('.side')) closeMine()
}
const hovering = computed(() => brief.open.value || drilling.value || hoverMap.value || hoverCard.value || hoverRoster.value || !!pop.value)
const paused = computed(() => hovering.value || userPaused.value)
const focusIndex = computed(() => Math.max(0, data.value?.mines.findIndex((m) => m.code === focus.value) ?? 0))
const focusMine = computed(() => data.value?.mines.find((m) => m.code === focus.value) || null)

const drillDone = ref(false)
watch(data, current => {
  if (drillDone.value || !current) return
  const raw = Q.get('drill')
  drillDone.value = true
  if (!raw) return
  const [kind, value = ''] = raw.split(':', 2)
  const mine = value && current.mines.find(m => m.code === value || m.name === value || m.fullName === value || m.name?.includes(value))
  if (kind === 'mine' && mine) openMine(mine.code)
  else if (kind === 'points' && mine) openPoints(mine.code)
  else if (kind === 'alarms') openCenter(value === 'analytics' ? 'analytics' : 'default')
  else if (kind === 'brief') openBrief()
  else if (kind === 'history' && value) {
    const owner = current.mines.find(m => value.startsWith(m.code))
    if (owner) { openMine(owner.code); historyTarget.value = { code: value, address: '书签测点', key: `url:${value}` } }
  }
}, { immediate: true })

// 截图用：?focus=矿名或编码 指定先看哪个矿；?still=1 不自动轮换；?popover=all 一打开就钉住全集团的报警浮框，?popover=矿名 钉住这个矿的（从巡视卡打开的位置）
const STILL = Q.has('still')
watch(() => props.snapshot, (d) => {
  if (!d || focus.value) return
  const want = Q.get('focus')
  const pm = POP_Q && POP_Q !== 'all' && d.mines.find((m) => m.name === POP_Q || m.code === POP_Q)
  focus.value = (pm && pm.code) || (want && d.mines.find((m) => m.name === want || m.code === want)?.code) || d.mines[0]?.code || null
  if (props.mock && Q.has('overview') && focus.value) detailCode.value = focus.value
  else if (POP_Q) pop.value = { src: pm ? 'patrol' : 'feed', code: pm ? pm.code : null, pinned: true, tab: 'all', at: null }
}, { immediate: true })

const wait = ref(PATROL_MS.other) // 这一轮要停多久（毫秒），巡视卡进度条用
const cycle = ref(0) // 每重新计时一次 +1，巡视卡进度条从头走
let timer
function schedule() {
  clearTimeout(timer)
  cycle.value++
  if (STILL || paused.value || !focusMine.value || intro.phase === 'wait') return // 入场前不计时，巡视卡滑进来时才开始（见下面入场动画）
  if (data.value.mines.length <= 1) return // 只看一个矿的账号：不巡视（第十二轮 #24）
  const now = Date.now()
  wait.value = Math.max(focusMine.value.status === 'alarm' ? PATROL_MS.alarm : PATROL_MS.other, holdUntil.value - now, lockUntil.value - now)
  timer = setTimeout(next, wait.value)
}
function next() {
  const ms = props.snapshot?.mines
  if (!ms) return
  const i = ms.findIndex((m) => m.code === focus.value)
  focus.value = ms[(i + 1) % ms.length].code
}
// 换了矿、暂停或继续：重新计时
watch([focus, paused], schedule)
function select(code) {
  holdUntil.value = Date.now() + HOLD_MS // 手动点选后停 30 秒再继续巡视
  focus.value = code
  schedule()
}
onBeforeUnmount(() => { clearTimeout(timer); clearTimeout(fxTimer); clearTimeout(introTimer) })

// ---- 入场动画（⑥）：第 0 秒 = 地图准备好 + 数据到了；时间表在 composables/useIntro.js 的 T ----
const mapReady = ref(false)
let introTimer
const { intro, go } = provideIntro({
  still: STILL,
  // 巡视卡滑进来的那一刻才开始计时，进度条从头走（不然露面时已经走了一截）
  onGo: () => { introTimer = setTimeout(schedule, (T.wing + 2 * T.wingStep) * 1000) },
})
watch(() => mapReady.value && !!props.snapshot, (ok) => ok && go(), { immediate: true })

// ---- 报警时刻（④）：只给甲烷、CO 超限。规则在 useAlarmMoment 里；三种做法录屏对比后定了「顶光红晕 + 细边横幅」（2026-12-09） ----
const BANNER_S = 8 // 横幅停几秒（地图聚焦、3D 镜头推近都停到横幅退场）
const FX_KEEP_MS = 10000 // 各处一次性的动画最长 8 秒，放完再清掉
const fx = ref(null) // 这一次的效果：{ key, id, code, light }
let fxTimer
// 用户正在操作：鼠标停在地图、名册、巡视卡上，点了"暂停巡视"，或刚点过某个矿（30 秒内）——这时不抢巡视和镜头
const operating = () => paused.value || Date.now() < holdUntil.value
const am = useAlarmMoment(data, {
  seconds: () => BANNER_S,
  operating,
  onStart(m) {
    unread.value = true
    fx.value = { key: m.key, id: m.id, code: m.code, light: m.light }
    clearTimeout(fxTimer)
    fxTimer = setTimeout(() => (fx.value = null), FX_KEEP_MS)
    if (m.steal) lockOn(m.code)
  },
})
// 报警声音（2026-12-09 改）：不再只在弹横幅时轻响一声，改成没结束就隔 2 分钟再响，见 useAlarmSound
const snd = useAlarmSound(data, () => props.sound, () => props.mock, () => intro.phase === 'done')
// 巡视停在该矿：至少停到横幅退场后 2 秒；该矿此时已是报警状态，按报警矿停 20 秒算
function lockOn(code) {
  lockUntil.value = Date.now() + (BANNER_S + 2) * 1000
  focus.value = code
  schedule()
}
// 横幅上的"定位查看"（用户在操作时没抢）：当成用户点了这个矿
function locate() {
  const m = am.moment.value
  if (!m) return
  closeMine()
  unread.value = false
  am.locate()
  select(m.code)
}
// 3D 镜头推近：横幅在、而且抢了镜头（或点了定位查看）
// 报警时刻的横幅在：右上打开的报警浮框往下让
const momentOn = computed(() => !!(am.moment.value && am.alarm.value))
// 统计判出、矿上没传的甲烷 / CO 超限：念一遍 + 8 秒短横幅（3.11f）
const sn = useStatNotice(data, { seconds: BANNER_S, busy: () => momentOn.value, onNew: (list) => snd.sayOnce(list) })
const bannerOn = computed(() => momentOn.value || !!sn.notice.value)
// 横幅放大后底边为 249，断连提示与横幅同时在场时分两行。
const popupTop = computed(() => bannerOn.value ? (props.link ? 302 : 258) : props.link ? 240 : 194)
const cam = computed(() => {
  const m = am.moment.value
  return m && m.steal ? { key: m.key, code: m.code } : null
})
</script>

<style scoped>
.layout-a {
  position: absolute;
  inset: 0;
  overflow: hidden;
  background:
    radial-gradient(ellipse 55% 50% at 52% 46%, rgba(20, 70, 140, 0.28), transparent 72%),
    linear-gradient(180deg, #050f22 0%, #030916 55%, #02060f 100%);
}
.map { position: absolute; inset: 0; z-index: 0; }

.curtain { position: absolute; pointer-events: none; z-index: 1; }
/* 左侧暗幕 2026-12-07 从 600px 收窄到 460px：原来把新疆的赛尔六矿、夏阔坦压暗了 */
.curtain.l { left: 0; top: 0; bottom: 0; width: 460px; background: linear-gradient(90deg, rgba(3, 9, 22, 0.94) 0%, rgba(3, 9, 22, 0.86) 78%, rgba(3, 9, 22, 0) 100%); }
.curtain.r { right: 0; top: 0; bottom: 0; width: 620px; background: linear-gradient(270deg, rgba(3, 9, 22, 0.94) 0%, rgba(3, 9, 22, 0.82) 56%, rgba(3, 9, 22, 0) 100%); }
.curtain.t { left: 0; right: 0; top: 0; height: 190px; background: linear-gradient(180deg, rgba(3, 9, 22, 0.9) 0%, rgba(3, 9, 22, 0.55) 55%, rgba(3, 9, 22, 0) 100%); }
.curtain.b { left: 0; right: 0; bottom: 0; height: 120px; background: linear-gradient(0deg, rgba(3, 9, 22, 0.7) 0%, rgba(3, 9, 22, 0) 100%); }
/* 3D 版（④b，2026-12-08）：3D 地图比 2D 亮，报警推近东边的矿时新疆的亮边会伸到左翼底下、从趋势图后面透出来 →
   左暗幕核心加深、深色段一直延到左翼右边（412）附近再淡出；右暗幕收窄（评审第三部分第 4 条），少压江苏和调度中心 */
.is-3d .curtain.l { width: 500px; background: linear-gradient(90deg, rgba(3, 9, 22, 0.96) 0%, rgba(3, 9, 22, 0.93) 84%, rgba(3, 9, 22, 0) 100%); }
.is-3d .curtain.r { width: 520px; background: linear-gradient(270deg, rgba(3, 9, 22, 0.94) 0%, rgba(3, 9, 22, 0.9) 75%, rgba(3, 9, 22, 0) 100%); }

.tip-layer { position: absolute; inset: 0; pointer-events: none; z-index: 2; }
.dqn { color: var(--data-light); }
/* 和后端连不上（第十二轮第 5 题）：KPI 副行下面、地图北边的空档（和报警横幅同一条走廊），靛紫虚线细条；连上就没了 */
.link-down {
  position: absolute;
  left: 50%;
  top: 194px;
  transform: translateX(-50%);
  z-index: 4;
  display: flex;
  align-items: center;
  gap: 10px;
  height: 36px;
  padding: 0 18px 0 14px;
  font-size: 15px;
  letter-spacing: 1px;
  color: var(--data-light);
  white-space: nowrap;
  background: rgba(18, 22, 52, 0.92);
  border: 1px dashed rgba(149, 158, 255, 0.65);
  border-left: 3px solid var(--data);
  pointer-events: none;
}
.link-down.stacked { top: 257px; }
.link-down i { width: 9px; height: 9px; border-radius: 50%; border: 1.5px solid var(--data); animation: dpulse 1.6s ease-in-out infinite; }
@keyframes dpulse { 50% { box-shadow: 0 0 0 4px rgba(149, 158, 255, 0.18); opacity: 0.6; } }
/* 报警浮框层（第九轮评审）：两翼、KPI、传感器板块是 3，顶栏 4，报警时刻 6 */
.all-alarms { margin-left: 12px; font: inherit; border: 0; background: none; color: #71dcff; cursor: pointer; padding: 0; }
.all-alarms:hover { color: white; }
.drilling > .top { z-index: 5; cursor: pointer; }
.drilling > .map, .drilling > .wing, .drilling > .kpi, .drilling > .sband { visibility: hidden; }
.layout-a.drilling .am :deep(.banner), .layout-a.drilling .am :deep(.notice) { top: 80px; }
.pop-layer { position: absolute; inset: 0; pointer-events: none; z-index: 5; }
.apop-enter-active, .apop-leave-active { transition: opacity 0.15s ease-out; }
.apop-enter-from, .apop-leave-to { opacity: 0; }
/* 重点传感器在线：两翼之间（左翼右边 412、南海小框左边 1366）；第七轮评审后下移 16px，盖住海南岛底边、让出台湾，底边和南海小框底边对齐 */
.sband { position: absolute; left: 432px; width: 916px; bottom: 44px; z-index: 3; }

.kpi { position: absolute; top: 74px; left: 50%; transform: translateX(-50%); z-index: 3; }

.wing {
  position: absolute;
  top: 92px;
  bottom: 32px;
  z-index: 3;
  display: flex;
  flex-direction: column;
  gap: 30px;
}
.wing.left { left: 36px; width: 376px; }
.wing.right { right: 36px; width: 396px; }
/* 实时报警这块锁高（第九轮评审）：报警 0 / 1 / 2 / 20 条时下面的名册都不上下跳 */
.wing.right > section:first-child { height: 392px; flex: none; }
/* 实时报警标题右边的计数：有进行中时能点 */
.live-btn { padding: 0; font: inherit; color: inherit; background: none; border: none; cursor: default; }
.live-btn.on { color: #ffb3bd; cursor: pointer; }
.live-btn.on:hover { color: #ffe1e5; text-decoration: underline; text-underline-offset: 3px; }
/* 左翼三块均匀排开（原来巡视卡贴底、上面空一大截） */
.wing.left { justify-content: space-between; gap: 0; }
/* 名册右上"自动巡视 7/11 · 点击暂停" */
.patrol-btn { padding: 0; font: inherit; color: inherit; background: none; border: none; cursor: pointer; }
.patrol-btn:hover { color: #cfe6ff; }
.patrol-btn.on { color: #ffc47e; }

/* ---- 入场编排（⑥，2026-12-09）----
   时间表是 composables/useIntro.js 的 T，写成 CSS 变量 --t-xxx（秒）放在根元素上；第 0 秒 = 地图准备好 + 数据到了。
   .intro：入场中，下面这些动画生效（3.4 秒后去掉，各块回到平常的样式，和动画最后一帧一样，不会跳）；
   .wait：还在等地图和数据，动画停在第一帧（看不见；顶光和标题除外，见下面"顶栏"）。动画都带 both：开始前停在第一帧、结束后停在最后一帧。
   会动的块都是两条动画叠着：透明度用 ease-out 慢慢显出来，位移用"强调减速"曲线（Material 3 的 emphasized decelerate：
   起步快、落位前很慢）。只用一条强调减速时透明度头 0.1 秒就到六成，看着是"啪"地冒出来，没有滑入感（录屏看出来的）。
   各块自己有 transform 的（顶栏标题、光轴、KPI 整排用 translateX(-50%) 居中）只动里面的元素，或把 translateX 写进关键帧。
   每块的起步时刻写在 --d 里 */
.layout-a { --intro-play: running; --ease-enter: cubic-bezier(0.05, 0.7, 0.1, 1); }
.layout-a.wait { --intro-play: paused; }

/* 地图：2D 整块从 0.95 倍轻推近到原大、画布淡入；3D 画布淡入（推近是镜头自己做的）。
   （原来写的 1.05→1 其实是在缩小、像镜头拉远，和 3D 的推近方向相反，第五轮评审指出后改成 0.95→1） */
.intro:not(.is-3d) .map { transform-origin: 50% 55%; animation: introZoom 1.3s var(--ease-enter) var(--t-map) both; animation-play-state: var(--intro-play); }
.intro:not(.is-3d) .map :deep(.base),
.intro:not(.is-3d) .map :deep(.chart) { animation: introFade 1s ease-out var(--t-map) both; animation-play-state: var(--intro-play); }
.intro.is-3d .map :deep(.gl) { animation: introFade 0.6s ease-out var(--t-map) both; animation-play-state: var(--intro-play); }
/* 地图上的标牌、南海小框、图例：地图基本落定再出（3D 等镜头推近到八成五） */
.intro .map :deep(.tags),
.intro .map :deep(.scs),
.intro .map :deep(.legend) { animation: introFade 0.6s ease-out var(--t-tags2d) both; animation-play-state: var(--intro-play); }
.intro.is-3d .map :deep(.tags),
.intro.is-3d .map :deep(.scs),
.intro.is-3d .map :deep(.legend) { animation-delay: var(--t-tags3d); }

/* 顶栏：顶光亮起、光轴从中间往两头展开 → 标题字距收拢落位 → 两边小字。
   顶光、光轴、标题不等地图，页面一挂载就播（第五轮评审：内网第一次打开要等地图 1～2 秒，先亮标题免得像卡住），所以不带 --intro-play；
   两边小字（时间等）还是等开场 */
.intro .top :deep(.beam) { animation: introFade 0.8s ease-out var(--t-glow) both; }
.intro .top :deep(.axis) { animation: introAxis 0.9s var(--ease-enter) var(--t-glow) both; }
.intro .top :deep(h1) { --d: var(--t-title); animation: introFade 0.8s ease-out var(--d) both, introTitle 1s var(--ease-enter) var(--d) both; }
.intro .top :deep(.side) { --d: var(--t-side); animation: introFade 0.6s ease-out var(--d) both, introDown 0.7s var(--ease-enter) var(--d) both; animation-play-state: var(--intro-play); }
.keep-top.intro .top :deep(.beam), .keep-top.intro .top :deep(.axis), .keep-top.intro .top :deep(h1) { animation: none; }

/* 4 个大数字：逐个上浮（数字滚动在 KpiRow 里按同一张时间表起步） */
.intro .kpi :deep(.k) { --d: var(--t-kpi); animation: introFade 0.6s ease-out var(--d) both, introUp 0.8s var(--ease-enter) var(--d) both; animation-play-state: var(--intro-play); }
.intro .kpi :deep(.k:nth-child(2)) { --d: calc(var(--t-kpi) + var(--t-kpi-step)); }
.intro .kpi :deep(.k:nth-child(3)) { --d: calc(var(--t-kpi) + 2 * var(--t-kpi-step)); }
.intro .kpi :deep(.k:nth-child(4)) { --d: calc(var(--t-kpi) + 3 * var(--t-kpi-step)); }

/* 两翼：同时从两边滑入，各翼里从上到下错开（每块的序号 --i 写在模板里） */
.intro .wing > * { --d: calc(var(--t-wing) + var(--i, 0) * var(--t-wing-step)); }
.intro .wing.left > * { animation: introFade 0.6s ease-out var(--d) both, introFromLeft 0.9s var(--ease-enter) var(--d) both; animation-play-state: var(--intro-play); }
.intro .wing.right > * { animation: introFade 0.6s ease-out var(--d) both, introFromRight 0.9s var(--ease-enter) var(--d) both; animation-play-state: var(--intro-play); }

/* 传感器在线：和两翼同时，从下往上浮出 */
.intro .sband { --d: calc(var(--t-wing) + var(--t-wing-step)); animation: introFade 0.6s ease-out var(--d) both, introUp 0.9s var(--ease-enter) var(--d) both; animation-play-state: var(--intro-play); }

@keyframes introFade { from { opacity: 0; } }
@keyframes introZoom { from { transform: scale(0.95); } }
@keyframes introAxis { from { opacity: 0; transform: translateX(-50%) scaleX(0); } to { opacity: 1; transform: translateX(-50%) scaleX(1); } }
@keyframes introTitle { from { letter-spacing: 22px; transform: translateY(-6px); } }
@keyframes introDown { from { transform: translateY(-6px); } }
@keyframes introUp { from { transform: translateY(14px); } }
@keyframes introFromLeft { from { transform: translateX(-28px); } }
@keyframes introFromRight { from { transform: translateX(28px); } }
</style>
