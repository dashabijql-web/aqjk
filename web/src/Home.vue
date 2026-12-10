<template>
  <!-- 首页（登录后才加载：打包在 assets/app/ 里，后端要登录才给；演示数据也在这一包里）。
       12-10 A1a 从 App.vue 搬出来：App 只管登录、缩放，这里管取数、声音 -->
  <!-- 方案甲（2026-12-07 用户选定）；?v=3d 换 3D 地图。12-07 的第一版旧布局（?layout=old）12-10 删了 -->
  <LayoutA :data="data" :mock="USE_MOCK" :sound="sound" :refresh-seconds="REFRESH / 1000" :from-login="fromLogin"
    :user="user" @toggle-sound="sound = !sound" @logout="$emit('logout')" />

  <div class="error" v-if="error">{{ error }}，{{ REFRESH / 1000 }} 秒后重试</div>
</template>

<script setup>
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { fetchScreen, USE_MOCK, AuthLost } from './api'
import { state, Offline } from './api/auth'
import { MOCK_FIRE_AT } from './mock/screen'
import { stopSpeak } from './utils/sound'
import LayoutA from './layouts/LayoutA.vue'

const props = defineProps({
  fromLogin: Boolean, // 从登录页切过来（不刷新页面）：顶栏标题不重放入场
  user: { type: Object, default: null }, // 登录的账号（顶栏显示、退出）；本机开发没起后端时是 null
  auth: Boolean, // 有登录（后端在）：演示数据阶段每次刷新顺带问一下会话还在不在
})
// lost：会话没了（原因码），App 回登录页；logout：顶栏点了退出
const emit = defineEmits(['lost', 'logout'])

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
// 只给甲烷、CO 超限响（composables/useAlarmSound）
// 演示数据和真实数据分开记（第七轮评审：演示时嫌吵关了，上真数据后不能跟着一直关着）
const SOUND_KEY = USE_MOCK ? 'aqjk-sound-demo' : 'aqjk-sound'
const sound = ref(localStorage.getItem(SOUND_KEY) !== 'off')
watch(sound, (on) => {
  localStorage.setItem(SOUND_KEY, on ? 'on' : 'off')
  if (!on) stopSpeak()
})
onMounted(() => {
  load()
  timer = setInterval(load, REFRESH)
  // 演示数据 ?fire=8：到点多取一次数，报警时刻不用等 10 秒一次的刷新（见 mock/screen.js）
  if (USE_MOCK) fireTimers = MOCK_FIRE_AT.map((s) => setTimeout(load, s * 1000 + 50))
})
// 卸载（退出、回登录页）后不再取数：不然到点的定时器还会问一次登录状态、拿到 401 又报一次"被退回"（第十轮 6-5）
onBeforeUnmount(() => {
  lost = true
  clearInterval(timer)
  fireTimers.forEach(clearTimeout)
  stopSpeak()
})
</script>

<style scoped>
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
