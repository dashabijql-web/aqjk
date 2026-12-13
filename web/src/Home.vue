<template>
  <!-- 首页（登录后才加载：打包在 assets/app/ 里，后端要登录才给；演示数据也在这一包里）。
       12-10 A1a 从 App.vue 搬出来：App 只管登录、缩放，这里管取数、声音 -->
  <!-- 方案甲（2026-12-07 用户选定）；?v=3d 换 3D 地图。12-07 的第一版旧布局（?layout=old）12-10 删了 -->
  <LayoutA :snapshot="data" :mock="MOCK" :sound="sound" :refresh-seconds="REFRESH / 1000" :from-login="fromLogin"
    :user="user" :link="link" @lost="goLost" @toggle-sound="sound = !sound" @logout="$emit('logout')" />
</template>

<script setup>
import { preference, remember } from './utils/preferences'
import { ref, shallowRef, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { fetchScreen, useMock, mockFireAt, AuthLost } from './api'
import { state, Offline } from './api/auth'
import { stopSpeak } from './utils/sound'
import { parseTime } from './utils/format'
import { clockSkew, linkDown, lastOkAt } from './composables/useNow'
import LayoutA from './layouts/LayoutA.vue'

const props = defineProps({
  fromLogin: Boolean, // 从登录页切过来（不刷新页面）：顶栏标题不重放入场
  user: { type: Object, default: null }, // 登录的账号（顶栏显示、退出）；本机开发没起后端时是 null
  auth: Boolean, // 有登录（后端在）
})
// lost：会话没了（原因码），App 回登录页；logout：顶栏点了退出
const emit = defineEmits(['lost', 'logout'])

const REFRESH = 10000 // 协议规定实时数据最多 20 秒传一次，10 秒刷新足够
// 真接口还是演示数据（A6：运行时定，见 api/index.js）
const MOCK = useMock(props.auth)

// ---- 数据 ----
// 每轮整体替换快照。子组件只读，避免为每个测点、报警和趋势点反复建立响应式代理。
const data = shallowRef(null)
// 和后端连不上（第十二轮第 4、5 题）：第 1 次失败先不吭声（换 jar 重启那几秒），连续失败 2 次、而且离第一次失败已经 8 秒以上
// 才出提示（第十三轮 #9：切回标签页时会马上补取一次，两次失败可能只隔 1 秒，不能就这样算"连不上"）；
// 提示是顶栏下面一条靛紫虚线细条（原来页面中间那条红底条去掉了：红色只留给安全报警）
const fails = ref(0)
let firstFailAt = 0 // 这一串失败里第一次失败的时刻（浏览器的钟）
const down = ref(false)
const failKind = ref('offline') // offline 连不上 / error 别的错
const lastOk = ref(null) // 最后一次取到数据时数据的时刻（serverTime，没有用 updateTime）
const link = computed(() => (down.value ? { kind: failKind.value, since: lastOk.value } : null))
// 连不上时"最后上传""已持续"停住（useNow 的 serverNow）
watch(down, (v) => (linkDown.value = v), { immediate: true })
let timer
let fireTimers = []
let lost = false
let inFlight = false // 上一次还没回来就不再发（防重入：后端慢时请求不叠起来）
async function load() {
  if (lost || inFlight) return
  inFlight = true
  try {
    // 演示数据在浏览器里生成，不经过后端：另外问一下会话还在不在（GET /api/auth/state，后端不算"在用"）。
    // 真接口时 /api/screen 本身回 401，不用另问
    if (props.auth && MOCK) {
      const code = await state()
      if (code) return goLost(code)
    }
    const d = await fetchScreen(MOCK)
    if (lost) return
    data.value = d
    lastOk.value = d.serverTime || d.updateTime || null
    lastOkAt.value = Date.now()
    const server = parseTime(d.serverTime)
    if (Number.isFinite(server)) clockSkew.value = server - lastOkAt.value
    fails.value = 0
    down.value = false
  } catch (e) {
    if (e instanceof AuthLost) return goLost(e.code)
    // 网络断了、服务在重启：不退出登录，提示连接中断，10 秒后接着试（第八轮第 4 题）
    failKind.value = e instanceof Offline ? 'offline' : 'error'
    if (++fails.value === 1) firstFailAt = Date.now()
    if (fails.value >= 2 && Date.now() - firstFailAt >= 8000) down.value = true
    if (!(e instanceof Offline)) console.warn('[首页数据] 获取失败：', e)
  } finally {
    inFlight = false
  }
}
function goLost(code) {
  lost = true
  clearInterval(timer)
  stopSpeak()
  emit('lost', code)
}
// 切回这个标签页：马上取一次（浏览器在后台时会放慢定时器，切回来别让人先看几秒旧数）
const onVis = () => !document.hidden && load()

// ---- 声音总开关（2026-12-09 用户：默认开）：记住上次的选择；浏览器拦着不让出声时，第一次点页面就解锁（顶栏有提示） ----
// 只给井下甲烷、CO 的超限、断电、馈电异常响（composables/useAlarmSound）
// 演示数据和真实数据分开记（第七轮评审：演示时嫌吵关了，上真数据后不能跟着一直关着）
const SOUND_KEY = MOCK ? 'aqjk-sound-demo' : 'aqjk-sound'
const sound = ref(preference(SOUND_KEY) !== 'off')
watch(sound, (on) => {
  remember(SOUND_KEY, on ? 'on' : 'off')
  if (!on) stopSpeak()
})
onMounted(async () => {
  load()
  timer = setInterval(load, REFRESH)
  document.addEventListener('visibilitychange', onVis)
  // 演示数据 ?fire=8：到点多取一次数，报警时刻不用等 10 秒一次的刷新（见 mock/screen.js）
  const at = await mockFireAt(MOCK)
  if (!lost) fireTimers = at.map((s) => setTimeout(load, s * 1000 + 50))
})
// 卸载（退出、回登录页）后不再取数：不然到点的定时器还会问一次登录状态、拿到 401 又报一次"被退回"（第十轮 6-5）
onBeforeUnmount(() => {
  lost = true
  linkDown.value = false
  clearInterval(timer)
  fireTimers.forEach(clearTimeout)
  document.removeEventListener('visibilitychange', onVis)
  stopSpeak()
})
</script>
