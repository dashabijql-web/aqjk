<template>
  <div class="layout-a" :class="{ 'is-3d': V3D }">
    <!-- 底层：全屏地图（默认 2D；?v=3d 是 B 版 3D 地图，外围共用） -->
    <component :is="V3D ? MapStage3D : MapStage" class="map" :mines="data ? data.mines : []" :focus="focus" :paused="paused"
      :fx="fx" :fx-text="fxText" :cam="cam" @select="select" @hover="(on) => (hoverMap = on)" />
    <!-- 暗幕：两侧和顶部压暗，保证文字清楚；地图在下面自然隐去 -->
    <div class="curtain l" /><div class="curtain r" /><div class="curtain t" /><div class="curtain b" />

    <TopBar :mock="mock" :sound="sound" :fx="fx" :update-time="data?.updateTime" :refresh-seconds="refreshSeconds" @toggle-sound="$emit('toggle-sound')" />

    <template v-if="data">
      <KpiRow class="kpi" :kpi="data.kpi" :regions="data.regions" />

      <!-- 左翼：片区概况、近 24 小时趋势、巡视卡 -->
      <aside class="wing left">
        <section>
          <WingTitle title="片区概况" />
          <RegionRows :regions="data.regions" />
        </section>
        <section>
          <WingTitle title="近 24 小时报警" sub="超限、断电、馈电异常" />
          <TrendChart :trend="data.trend24h" />
        </section>
        <PatrolCard class="patrol" :mine="focusMine" :index="focusIndex" :total="data.mines.length" :paused="paused" :period="PATROL_MS"
          @mouseenter="hoverCard = true" @mouseleave="hoverCard = false" />
      </aside>

      <!-- 右翼：实时报警、11 矿名册 -->
      <aside class="wing right">
        <section>
          <WingTitle title="实时报警" :sub="liveSub" />
          <AlarmFeed :alarms="data.alarms" :fresh="fx && fx.id" />
        </section>
        <section @mouseenter="hoverRoster = true" @mouseleave="hoverRoster = false">
          <WingTitle :title="`${data.mines.length} 座矿井`" :sub="paused ? '巡视已暂停' : `自动巡视 ${focusIndex + 1}/${data.mines.length}`" />
          <MineRoster :mines="data.mines" :focus="focus" :fx="fx" @select="select" />
        </section>
      </aside>
    </template>

    <!-- 报警时刻（④）：四边红晕 + 横幅（只给甲烷、CO 超限） -->
    <AlarmMoment :fx="fx" :moment="am.moment.value" :alarm="am.alarm.value" :others="am.others.value"
      @close="am.close" @locate="locate" @switch="am.switchTo" @hover="am.hover" />
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount, defineAsyncComponent } from 'vue'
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
import AlarmMoment from '../components/a/AlarmMoment.vue'
import { useAlarmMoment } from '../composables/useAlarmMoment'
import { GAS_SENSOR } from '../config/dict'
import { chime } from '../utils/sound'

const props = defineProps({
  data: { type: Object, default: null },
  mock: Boolean,
  sound: Boolean,
  refreshSeconds: { type: Number, default: 10 },
})
defineEmits(['toggle-sound'])

const liveSub = computed(() => {
  const k = props.data?.kpi
  if (!k) return ''
  return k.alarmNow + k.faultNow ? `进行中 报警 ${k.alarmNow} · 故障 ${k.faultNow}` : '当前无进行中的报警'
})

// ---- 自动巡视：每 15 秒轮到下一个矿；鼠标放在名册、巡视卡、地图矿点上时暂停；点哪个矿就看哪个 ----
const PATROL_MS = 15000
const focus = ref(null)
const hoverMap = ref(false)
const hoverCard = ref(false)
const hoverRoster = ref(false)
const holdUntil = ref(0) // 手动点了某个矿：停 30 秒
const lockUntil = ref(0) // 报警时刻：巡视停在报警的矿上
const paused = computed(() => hoverMap.value || hoverCard.value || hoverRoster.value)
const focusIndex = computed(() => Math.max(0, props.data?.mines.findIndex((m) => m.code === focus.value) ?? 0))
const focusMine = computed(() => props.data?.mines.find((m) => m.code === focus.value) || null)

// 截图用：?focus=矿名或编码 指定先看哪个矿；?still=1 不自动轮换
const Q = new URLSearchParams(location.search)
const STILL = Q.has('still')
watch(() => props.data, (d) => {
  if (!d || focus.value) return
  const want = Q.get('focus')
  focus.value = (want && d.mines.find((m) => m.name === want || m.code === want)?.code) || d.mines[0].code
}, { immediate: true })

function next() {
  const ms = props.data?.mines
  if (!ms || STILL || paused.value || Date.now() < Math.max(holdUntil.value, lockUntil.value)) return
  const i = ms.findIndex((m) => m.code === focus.value)
  focus.value = ms[(i + 1) % ms.length].code
}
function select(code) {
  focus.value = code
  holdUntil.value = Date.now() + 30000 // 手动点选后停 30 秒再继续巡视
  restart()
}
let timer
function restart() { clearInterval(timer); timer = setInterval(next, PATROL_MS) }
onMounted(restart)
onBeforeUnmount(() => { clearInterval(timer); clearTimeout(fxTimer) })

// ---- 报警时刻（④）：只给甲烷、CO 超限。规则在 useAlarmMoment 里；三种样子 ?alert=1/2/3（用户选定后删掉另外两种） ----
const ALERT = [1, 2, 3].includes(Number(Q.get('alert'))) ? Number(Q.get('alert')) : 1
const BANNER_S = { 1: 8, 2: 8, 3: 6 }[ALERT] // 横幅停几秒（3D 镜头推近后停到横幅退场再退回）
const FX_KEEP_MS = 11000 // 各处一次性的动画最长 10 秒（方案 3 标牌展开读数），放完再清掉
const fx = ref(null) // 这一次的效果：{ key, id, code, style, light }
let fxTimer
const data = computed(() => props.data)
// 用户正在操作：鼠标停在地图、名册、巡视卡上，或刚点过某个矿（30 秒内）——这时不抢巡视和镜头
const operating = () => paused.value || Date.now() < holdUntil.value
const am = useAlarmMoment(data, {
  seconds: () => BANNER_S,
  operating,
  onStart(m) {
    fx.value = { key: m.key, id: m.id, code: m.code, style: ALERT, light: m.light }
    clearTimeout(fxTimer)
    fxTimer = setTimeout(() => (fx.value = null), FX_KEEP_MS)
    if (m.steal) lockOn(m.code)
    if (props.sound) chime()
  },
})
// 巡视停在该矿：横幅在的时候不换，退场后再走一个完整的 15 秒
function lockOn(code) {
  focus.value = code
  lockUntil.value = Date.now() + (BANNER_S + 2) * 1000
  restart()
}
// 横幅上的"定位查看"（用户在操作时没抢）：当成用户点了这个矿
function locate() {
  const m = am.moment.value
  if (!m) return
  am.locate()
  select(m.code)
}
// 3D 镜头推近：横幅在、而且抢了镜头（或点了定位查看）
const cam = computed(() => {
  const m = am.moment.value
  return m && m.steal ? { key: m.key, code: m.code } : null
})
// 方案 3：地图标牌临时多一行读数
const fxText = computed(() => {
  const a = am.alarm.value || props.data?.alarms.find((x) => x.id === fx.value?.id)
  if (!a || typeof a.value !== 'number') return ''
  const u = a.unit === '%CH4' ? '%' : a.unit
  return `${GAS_SENSOR[a.sensorType] === 'co' ? 'CO' : '甲烷'} ${a.value}${u} / 报警值 ${a.alarmValue}${u}`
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
/* 左翼三块均匀排开（原来巡视卡贴底、上面空一大截） */
.wing.left { justify-content: space-between; gap: 0; }
</style>
