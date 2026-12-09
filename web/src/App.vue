<template>
  <div class="viewport">
    <!-- 登录页样稿（2026-12-09）：?login 打开；A1a 接后端后改成没登录时显示它。
         它不放在下面的 .screen 里：地图背景自己按 1920×1080 等比缩放，登录框和文字按真实像素画，
         1366×768 下字不会被缩到 9 像素（第八轮评审）。登录成功不刷新页面，直接切到首页（声音不用再点一下才解锁） -->
    <LoginView v-if="showLogin" :fit="fitBox" @login="startData" @done="enterHome" />
    <div v-else class="screen" :style="screenStyle">
      <!-- 方案甲（2026-12-07 用户选定，默认）；旧布局加 ?layout=old 还能看，甲上线确认后删掉 -->
      <LayoutA v-if="LAYOUT !== 'old'" :data="data" :mock="USE_MOCK" :sound="sound" :refresh-seconds="REFRESH / 1000" :from-login="fromLogin" @toggle-sound="sound = !sound" />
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

      <div class="error" v-if="error">数据获取失败：{{ error }}，{{ REFRESH / 1000 }} 秒后重试</div>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, provide, onMounted, onBeforeUnmount, watch } from 'vue'
import { fetchScreen, USE_MOCK } from './api'
import { MOCK_FIRE_AT } from './mock/screen'
import { GAS } from './config/dict'
import { beep, initAudio, stopSpeak } from './utils/sound'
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
import LoginView from './views/LoginView.vue'

// 布局：默认方案甲；网址里加 ?layout=old 看旧布局（甲上线确认后删掉旧布局）
const LAYOUT = new URLSearchParams(location.search).get('layout') || 'a'
const LOGIN = new URLSearchParams(location.search).has('login')

const REFRESH = 10000 // 协议规定实时数据最多 20 秒传一次，10 秒刷新足够

// ---- 按 1920×1080 设计，整体等比缩放到当前窗口 ----
const W = 1920, H = 1080
const scale = ref(1)
const offset = reactive({ x: 0, y: 0 })
function fit() {
  const s = Math.min(window.innerWidth / W, window.innerHeight / H)
  scale.value = s
  offset.x = (window.innerWidth - W * s) / 2
  offset.y = (window.innerHeight - H * s) / 2
}
fit()
provide('screenScale', scale)
const screenStyle = computed(() => ({ transform: `translate(${offset.x}px, ${offset.y}px) scale(${scale.value})` }))
const fitBox = computed(() => ({ s: scale.value, x: offset.x, y: offset.y }))

// ---- 登录页（样稿）→ 首页：不整页刷新 ----
const showLogin = ref(LOGIN)
const fromLogin = ref(false) // 从登录页切过来的：首页顶栏标题已经亮着，不再重放入场
function enterHome() {
  fromLogin.value = true
  showLogin.value = false
}

// ---- 数据 ----
const data = ref(null)
const error = ref('')
let timer
async function load() {
  try {
    data.value = await fetchScreen()
    error.value = ''
  } catch (e) {
    error.value = e.message
  }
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
initAudio()
const seen = new Set()
watch(data, (d) => {
  if (!d || LAYOUT !== 'old') return
  const fresh = d.alarms.filter((a) => a.ongoing && a.level === 'alarm' && !seen.has(a.id))
  fresh.forEach((a) => seen.add(a.id))
  if (fresh.length && sound.value && seen.size > fresh.length) beep()
})

// ---- 气体图在甲烷和 CO 之间自动轮换 ----
const gasKind = ref('ch4')
let gasTimer
function setGas(k) {
  gasKind.value = k
  clearInterval(gasTimer)
  gasTimer = setInterval(() => (gasKind.value = gasKind.value === 'ch4' ? 'co' : 'ch4'), 12000)
}

// 开始取数：直接打开首页时页面一挂载就取；从登录页进来时，点登录成功那一刻就取（登录框退场的同时把首屏数据取回来）
let started = false
function startData() {
  if (started) return
  started = true
  load()
  timer = setInterval(load, REFRESH)
  // 演示数据 ?fire=8：到点多取一次数，报警时刻不用等 10 秒一次的刷新（见 mock/screen.js）
  if (USE_MOCK) MOCK_FIRE_AT.forEach((s) => setTimeout(load, s * 1000 + 50))
  setGas('ch4')
}

onMounted(() => {
  window.addEventListener('resize', fit)
  if (!showLogin.value) startData() // 登录页不取数据（登录前不露数据）
})
onBeforeUnmount(() => {
  clearInterval(timer)
  clearInterval(gasTimer)
  window.removeEventListener('resize', fit)
})
</script>

<style scoped>
.viewport { position: fixed; inset: 0; overflow: hidden; background: #020a1c; }
.screen {
  position: absolute;
  left: 0;
  top: 0;
  width: 1920px;
  height: 1080px;
  transform-origin: 0 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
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
}
</style>
