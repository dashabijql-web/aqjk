<template>
  <!-- 首页（登录后才加载：打包在 assets/app/ 里，后端要登录才给；演示数据也在这一包里）。
       12-10 A1a 从 App.vue 搬出来：App 只管登录、缩放，这里管取数、声音、两种布局 -->
  <!-- 方案甲（2026-12-07 用户选定，默认）；旧布局（12-07 的第一版）加 ?layout=old 还能看，用户 12-10 定可以删（3D 版不删）-->
  <LayoutA v-if="LAYOUT !== 'old'" :data="data" :mock="USE_MOCK" :sound="sound" :refresh-seconds="REFRESH / 1000" :from-login="fromLogin"
    :user="user" @toggle-sound="sound = !sound" @logout="$emit('logout')" />
  <template v-else>
  <div class="bg" />
  <ScreenHeader :mock="USE_MOCK" :sound="sound" :refresh-seconds="REFRESH / 1000" @toggle-sound="sound = !sound" />

  <main class="body" v-if="data">
    <section class="col side">
      <Panel title="片区联网概况" class="h300"><RegionSummary :regions="data.regions" /></Panel>
      <Panel title="各矿关键气体最高值" class="h300">
        <template #extra>
          <div class="tabs">
            <span v-for="k in ['ch4', 'co']" :key="k" :class="{ on: gasKind === k }" @click="setGas(k)">{{ GAS[k].name }}</span>
          </div>
        </template>
        <GasTop :mines="data.mines" :kind="gasKind" />
      </Panel>
      <Panel title="监测测点构成" class="grow"><SensorMix :mix="data.sensorMix" :total="data.kpi.sensors" /></Panel>
    </section>

    <section class="col center">
      <KpiBar :kpi="data.kpi" />
      <div class="map"><MapView :mines="data.mines" /></div>
      <Panel title="矿井运行状态" sub="有报警、故障的排在前面" class="h290"><MineCards :mines="data.mines" /></Panel>
    </section>

    <section class="col side">
      <Panel title="实时报警" class="h420"><AlarmTicker :alarms="data.alarms" :today="data.kpi.alarmToday" /></Panel>
      <Panel title="近 24 小时报警趋势" class="h250"><AlarmTrend :trend="data.trend24h" /></Panel>
      <Panel title="近 30 天报警分析" class="grow"><AlarmAnalysis :stat="data.alarm30d" /></Panel>
    </section>
  </main>
  </template>

  <div class="error" v-if="error">{{ error }}，{{ REFRESH / 1000 }} 秒后重试</div>
</template>

<script setup>
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { fetchScreen, USE_MOCK, AuthLost } from './api'
import { state, Offline } from './api/auth'
import { MOCK_FIRE_AT } from './mock/screen'
import { GAS } from './config/dict'
import { beep, stopSpeak } from './utils/sound'
import ScreenHeader from './components/ScreenHeader.vue'
import Panel from './components/Panel.vue'
import KpiBar from './components/KpiBar.vue'
import MapView from './components/MapView.vue'
import MineCards from './components/MineCards.vue'
import RegionSummary from './components/RegionSummary.vue'
import GasTop from './components/GasTop.vue'
import SensorMix from './components/SensorMix.vue'
import AlarmTicker from './components/AlarmTicker.vue'
import AlarmTrend from './components/AlarmTrend.vue'
import AlarmAnalysis from './components/AlarmAnalysis.vue'
import LayoutA from './layouts/LayoutA.vue'

const props = defineProps({
  fromLogin: Boolean, // 从登录页切过来（不刷新页面）：顶栏标题不重放入场
  user: { type: Object, default: null }, // 登录的账号（顶栏显示、退出）；本机开发没起后端时是 null
  auth: Boolean, // 有登录（后端在）：演示数据阶段每次刷新顺带问一下会话还在不在
})
// lost：会话没了（原因码），App 回登录页；logout：顶栏点了退出
const emit = defineEmits(['lost', 'logout'])

// 布局：默认方案甲；网址里加 ?layout=old 看旧布局（用户 12-10 定可以删，3D 版不删）
const LAYOUT = new URLSearchParams(location.search).get('layout') || 'a'
const REFRESH = 10000 // 协议规定实时数据最多 20 秒传一次，10 秒刷新足够

// ---- 数据 ----
const data = ref(null)
const error = ref('')
let timer
let fireTimers = []
let lost = false
async function load() {
  if (lost) return
  try {
    // 演示数据在浏览器里生成，不经过后端：另外问一下会话还在不在（GET /api/auth/state，后端不算"在用"）。
    // 接真数据后 /api/screen 本身回 401，不用另问
    if (props.auth && USE_MOCK) {
      const code = await state()
      if (code) return goLost(code)
    }
    data.value = await fetchScreen()
    error.value = ''
  } catch (e) {
    if (e instanceof AuthLost) return goLost(e.code)
    // 网络断了、服务在重启：不退出登录，提示连接中断，10 秒后接着试（第八轮第 4 题）
    error.value = e instanceof Offline ? '和服务器的连接中断' : `数据获取失败：${e.message}`
  }
}
function goLost(code) {
  lost = true
  clearInterval(timer)
  stopSpeak()
  emit('lost', code)
}

// ---- 声音总开关（2026-12-09 用户：默认开）：记住上次的选择；浏览器拦着不让出声时，第一次点页面就解锁（顶栏有提示） ----
// 方案甲只给甲烷、CO 超限响（composables/useAlarmSound）；下面的 beep 只管旧布局
// 演示数据和真实数据分开记（第七轮评审：演示时嫌吵关了，上真数据后不能跟着一直关着）
const SOUND_KEY = USE_MOCK ? 'aqjk-sound-demo' : 'aqjk-sound'
const sound = ref(localStorage.getItem(SOUND_KEY) !== 'off')
watch(sound, (on) => {
  localStorage.setItem(SOUND_KEY, on ? 'on' : 'off')
  if (!on) stopSpeak()
})
const seen = new Set()
watch(data, (d) => {
  if (!d || LAYOUT !== 'old') return
  const fresh = d.alarms.filter((a) => a.ongoing && a.level === 'alarm' && !seen.has(a.id))
  fresh.forEach((a) => seen.add(a.id))
  if (fresh.length && sound.value && seen.size > fresh.length) beep()
})

// ---- 气体图在甲烷和 CO 之间自动轮换（旧布局） ----
const gasKind = ref('ch4')
let gasTimer
function setGas(k) {
  gasKind.value = k
  clearInterval(gasTimer)
  gasTimer = setInterval(() => (gasKind.value = gasKind.value === 'ch4' ? 'co' : 'ch4'), 12000)
}

onMounted(() => {
  load()
  timer = setInterval(load, REFRESH)
  // 演示数据 ?fire=8：到点多取一次数，报警时刻不用等 10 秒一次的刷新（见 mock/screen.js）
  if (USE_MOCK) fireTimers = MOCK_FIRE_AT.map((s) => setTimeout(load, s * 1000 + 50))
  setGas('ch4')
})
// 卸载（退出、回登录页）后不再取数：不然到点的定时器还会问一次登录状态、拿到 401 又报一次"被退回"（第十轮 6-5）
onBeforeUnmount(() => {
  lost = true
  clearInterval(timer)
  fireTimers.forEach(clearTimeout)
  clearInterval(gasTimer)
  stopSpeak()
})
</script>

<style scoped>
.bg {
  position: absolute;
  inset: 0;
  z-index: -1;
  background:
    radial-gradient(ellipse 60% 50% at 50% 42%, rgba(24, 92, 180, 0.32), transparent 70%),
    radial-gradient(ellipse 30% 40% at 0% 100%, rgba(34, 228, 255, 0.08), transparent 70%),
    radial-gradient(ellipse 30% 40% at 100% 100%, rgba(34, 228, 255, 0.08), transparent 70%),
    linear-gradient(rgba(60, 140, 240, 0.05) 1px, transparent 1px) 0 0 / 48px 48px,
    linear-gradient(90deg, rgba(60, 140, 240, 0.05) 1px, transparent 1px) 0 0 / 48px 48px,
    linear-gradient(180deg, #031030 0%, #020a1c 60%, #01060f 100%);
}
.body {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 450px minmax(0, 1fr) 450px;
  gap: 14px;
  padding: 6px 16px 16px;
}
.col { display: flex; flex-direction: column; gap: 12px; min-height: 0; }
.h300 { height: 300px; flex: none; }
.h420 { height: 420px; flex: none; }
.h250 { height: 250px; flex: none; }
.h290 { height: 290px; flex: none; }
.grow { flex: 1; min-height: 0; }
.map { flex: 1; min-height: 0; }

.tabs { display: flex; gap: 2px; }
.tabs span {
  padding: 2px 10px;
  font-size: 13px;
  color: var(--text-dim);
  border: 1px solid var(--line);
  cursor: pointer;
}
.tabs span.on { color: #021022; background: var(--cyan); border-color: var(--cyan); box-shadow: 0 0 8px rgba(34, 228, 255, 0.6); }

.error {
  position: absolute;
  left: 50%;
  top: 100px;
  transform: translateX(-50%);
  padding: 6px 16px;
  color: #fff;
  background: rgba(255, 61, 87, 0.85);
  font-size: 15px;
  z-index: 20;
}
</style>
