<template>
  <div class="layout-a" :class="{ 'is-3d': V3D }">
    <!-- 底层：全屏地图（默认 2D；?v=3d 是 B 版 3D 地图，外围共用） -->
    <component :is="V3D ? MapStage3D : MapStage" class="map" :mines="data ? data.mines : []" :focus="focus" :paused="hovering"
      :fx="fx" :cam="cam" @select="select" @hover="(on) => (hoverMap = on)" />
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
        <PatrolCard class="patrol" :mine="focusMine" :index="focusIndex" :total="data.mines.length" :paused="paused" :period="wait" :cycle="cycle"
          @mouseenter="hoverCard = true" @mouseleave="hoverCard = false" />
      </aside>

      <!-- 右翼：实时报警、11 矿名册 -->
      <aside class="wing right">
        <section>
          <WingTitle title="实时报警" :sub="liveSub" />
          <AlarmFeed :alarms="data.alarms" :fresh="fx && fx.id" @select="select" />
        </section>
        <section @mouseenter="hoverRoster = true" @mouseleave="hoverRoster = false">
          <WingTitle :title="`${data.mines.length} 座矿井`">
            <!-- 点一下暂停 / 继续自动巡视（第三轮评审第二部分第 3 条）；鼠标停在名册上本来就会临时暂停，所以平时写"点击暂停" -->
            <template #sub>
              <button class="patrol-btn" :class="{ on: userPaused }" :title="userPaused ? '点击继续自动巡视' : '点击暂停自动巡视（鼠标移开也不再轮换）'" @click="userPaused = !userPaused">
                {{ userPaused ? '巡视已暂停' : '自动巡视' }} {{ focusIndex + 1 }}/{{ data.mines.length }} · {{ userPaused ? '点击继续' : '点击暂停' }}
              </button>
            </template>
          </WingTitle>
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
import { ref, computed, watch, onBeforeUnmount, defineAsyncComponent } from 'vue'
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
const hovering = computed(() => hoverMap.value || hoverCard.value || hoverRoster.value)
const paused = computed(() => hovering.value || userPaused.value)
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

const wait = ref(PATROL_MS.other) // 这一轮要停多久（毫秒），巡视卡进度条用
const cycle = ref(0) // 每重新计时一次 +1，巡视卡进度条从头走
let timer
function schedule() {
  clearTimeout(timer)
  cycle.value++
  if (STILL || paused.value || !focusMine.value) return
  const now = Date.now()
  wait.value = Math.max(focusMine.value.status === 'alarm' ? PATROL_MS.alarm : PATROL_MS.other, holdUntil.value - now, lockUntil.value - now)
  timer = setTimeout(next, wait.value)
}
function next() {
  const ms = props.data?.mines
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
onBeforeUnmount(() => { clearTimeout(timer); clearTimeout(fxTimer) })

// ---- 报警时刻（④）：只给甲烷、CO 超限。规则在 useAlarmMoment 里；三种做法录屏对比后定了「顶光红晕 + 细边横幅」（2026-12-09） ----
const BANNER_S = 8 // 横幅停几秒（地图聚焦、3D 镜头推近都停到横幅退场）
const FX_KEEP_MS = 10000 // 各处一次性的动画最长 8 秒，放完再清掉
const fx = ref(null) // 这一次的效果：{ key, id, code, light }
let fxTimer
const data = computed(() => props.data)
// 用户正在操作：鼠标停在地图、名册、巡视卡上，点了"暂停巡视"，或刚点过某个矿（30 秒内）——这时不抢巡视和镜头
const operating = () => paused.value || Date.now() < holdUntil.value
const am = useAlarmMoment(data, {
  seconds: () => BANNER_S,
  operating,
  onStart(m) {
    fx.value = { key: m.key, id: m.id, code: m.code, light: m.light }
    clearTimeout(fxTimer)
    fxTimer = setTimeout(() => (fx.value = null), FX_KEEP_MS)
    if (m.steal) lockOn(m.code)
    if (props.sound) chime()
  },
})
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
  am.locate()
  select(m.code)
}
// 3D 镜头推近：横幅在、而且抢了镜头（或点了定位查看）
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
/* 名册右上"自动巡视 7/11 · 点击暂停" */
.patrol-btn { padding: 0; font: inherit; color: inherit; background: none; border: none; cursor: pointer; }
.patrol-btn:hover { color: #cfe6ff; }
.patrol-btn.on { color: #ffc47e; }
</style>
