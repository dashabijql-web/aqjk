<template>
  <div class="viewport">
    <!-- 登录页（A1a 接后端）：没登录时显示。它不放在下面的 .screen 里：地图背景自己按 1920×1080 等比缩放，登录框和文字按真实像素画，
         1366×768 下字不会被缩到 9 像素（第八轮评审）。登录成功不刷新页面，直接切到首页（声音不用再点一下才解锁） -->
    <LoginView v-if="phase === 'login'" :key="loginKey" :fit="fitBox" :demo="demoLogin" :reason="reason" :offline="offline"
      @login="onLogin" @done="enterHome" />
    <div v-else-if="phase === 'home'" class="screen" :style="screenStyle">
      <!-- 首页和演示数据在单独一包（assets/app/），登录后才向后端要 -->
      <Home :key="homeKey" :from-login="fromLogin" :user="user" :auth="authOn" @lost="onLost" @logout="doLogout" />
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, provide, onMounted, onBeforeUnmount, defineAsyncComponent } from 'vue'
import * as auth from './api/auth'
import { initAudio, stopSpeak, stopTone, loadVoicePack } from './utils/sound'
import LoginView from './views/LoginView.vue'

const Q = new URLSearchParams(location.search)
// 被挤下线、账号变了时按 F5，后端跳回 /?reason=kicked|changed：记下原因，从地址栏去掉（再刷新不重复提示）
const URL_REASON = auth.URL_REASON[Q.get('reason')] || ''
if (Q.has('reason')) {
  const u = new URL(location.href)
  u.searchParams.delete('reason')
  history.replaceState(history.state, '', u.pathname + u.search + u.hash)
}
const loadHome = () => import('./Home.vue')
// 首页那一包要登录才给：万一下载时会话刚好没了（401）或网络抖了，重试两次，还不行就重新问登录状态（没登录就回登录页）。
// 还登录着的话换个 key 重新挂一次（失败过的异步组件不会自己再下载，第十轮 6-4），不留空白屏
let homeFailed = false
const Home = defineAsyncComponent({
  loader: loadHome,
  onError(err, retry, fail, attempts) {
    if (attempts <= 2) return setTimeout(retry, 1000)
    fail()
    homeFailed = true
    boot()
  },
})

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

// ---- 登录状态 ----
// boot：开页正在问后端"登录没有"（一般几十毫秒，这时只有底色）；login：登录页；home：首页
const phase = ref('boot')
const user = ref(null) // 登录的账号（/api/auth/me 的 user）
const authOn = ref(false) // 有后端、要登录（本机开发只开了 vite 时是 false）
const demoLogin = ref(false) // 本机没后端时 ?login 看登录页样子（?login=err / lock / caps、&reason=expired / kicked）
const reason = ref('') // 被退回登录页的原因码（SESSION_EXPIRED / KICKED_OUT / ACCOUNT_CHANGED）
const offline = ref(false) // 连不上服务器
const loginKey = ref(0) // 每次回登录页都重新挂一个（入场动画、表单状态从头来）
const fromLogin = ref(false) // 从登录页切过来的：首页顶栏标题已经亮着，不再重放入场
const homeKey = ref(0) // 首页那一包下载失败、恢复后加一，重新挂
let cfg = { touchSeconds: 300, idleTimeoutSeconds: 1800 }
let retry
let loggingOut = false

async function boot() {
  clearTimeout(retry)
  try {
    const m = await auth.me()
    authOn.value = true
    offline.value = false
    if (m.idleTimeoutSeconds) cfg = m
    if (m.authenticated) {
      user.value = m.user
      if (homeFailed) {
        homeFailed = false
        homeKey.value++
      }
      phase.value = 'home'
      startActivity()
      loadVoicePack()
    } else if (phase.value === 'home') {
      backToLogin(m.reason || 'UNAUTHORIZED')
    } else {
      // 开页就没登录：后端跳回来带的原因、或被挤下线后第一次问到的原因，登录框上提示
      if (!reason.value) reason.value = URL_REASON || m.reason || ''
      phase.value = 'login'
    }
  } catch (e) {
    if (!(e instanceof auth.Offline)) throw e
    if (import.meta.env.DEV && phase.value === 'boot') {
      // 本机开发只开了 vite、没起后端：照旧直接进首页看演示数据；?login 看登录页样子（截图、评审用）
      authOn.value = false
      if (Q.has('login')) {
        demoLogin.value = true
        reason.value = { expired: 'SESSION_EXPIRED', kicked: 'KICKED_OUT' }[Q.get('reason')] || ''
        phase.value = 'login'
      } else {
        phase.value = 'home'
        loadVoicePack()
      }
      return
    }
    // 正式环境页面就是后端给的，连不上 = 服务在重启或网断了：登录页上提示，10 秒后再问
    offline.value = true
    if (phase.value === 'boot') phase.value = 'login'
    retry = setTimeout(boot, 10000)
  }
}

// 账号密码对了（登录框开始退场）：记下账号、预先拉首页那一包，450 毫秒后 done 再切过去
function onLogin(me) {
  if (me) {
    cfg = me
    user.value = me.user
    startActivity()
    channel?.postMessage({ type: 'login' })
  }
  reason.value = ''
  loadHome()
  loadVoicePack() // 登录了才给语音包：现在取（演示模式没后端时也取，开发服务器直接给）
}
function enterHome() {
  fromLogin.value = true
  phase.value = 'home'
}

// 会话没了（超时、被挤掉、账号变了）：停声音、回登录页并写原因；同一浏览器开着的别的标签页一起退（第八轮第 4 题）
function backToLogin(code) {
  stopActivity()
  stopSpeak()
  stopTone()
  homeFailed = false
  user.value = null
  fromLogin.value = false
  reason.value = code || ''
  loginKey.value++
  phase.value = 'login'
}
function onLost(code) {
  if (loggingOut) return // 正在退出：退出请求和轮询前后脚到，轮询回的 401 不算"被退回"
  backToLogin(code)
  channel?.postMessage({ type: 'lost', code })
}
// 退出：先停声音、通知别的标签页（它们马上停声音回登录页），等服务器回话再回登录页（第十轮 6-3）。
// 没送到（网断了）：服务器上的会话和记住我都还在，公用电脑上刷新又会进来——登录页上明说
async function doLogout() {
  if (loggingOut) return
  loggingOut = true
  stopSpeak()
  stopTone()
  channel?.postMessage({ type: 'logout' })
  try {
    const ok = await auth.logout()
    backToLogin(ok ? '' : 'LOGOUT_FAILED')
  } finally {
    loggingOut = false
  }
}

const channel = 'BroadcastChannel' in window ? new BroadcastChannel('aqjk-auth') : null
if (channel) {
  channel.onmessage = (e) => {
    const m = e.data || {}
    if (!authOn.value) return
    if ((m.type === 'lost' || m.type === 'logout') && phase.value === 'home') backToLogin(m.type === 'lost' ? m.code : '')
    // 别的标签页登录了：同一浏览器共用一个会话 Cookie。这里停在登录页的话，问一下后端直接进首页；
    // 在首页的话也重新问一下"我是谁"（别的标签页可能换了账号，顶栏要跟着换）
    if (m.type === 'login' && phase.value !== 'boot') boot()
  }
}

// ---- 报"在用"：动了鼠标键盘，最多每 5 分钟告诉后端一次（30 分钟都没报就退出；10 秒一次的取数不算在用） ----
// 间隔不超过空闲时长的 1/3（本机测试把空闲调短时也不会动着鼠标被退出）；报上了才算，没报上 10 秒后动了再报（第十轮 6-2）
const ACT_EVENTS = ['pointermove', 'pointerdown', 'keydown', 'wheel', 'touchstart']
let nextTouchAt = 0
let touching = false
const touchGap = () => Math.min(cfg.touchSeconds || 300, Math.floor((cfg.idleTimeoutSeconds || 1800) / 3)) * 1000
function onActivity() {
  if (touching || Date.now() < nextTouchAt) return
  touching = true
  auth.touch()
    .then((code) => {
      if (code) phase.value === 'home' && onLost(code)
      else nextTouchAt = Date.now() + touchGap()
    })
    .catch(() => (nextTouchAt = Date.now() + 10000))
    .finally(() => (touching = false))
}
function startActivity() {
  nextTouchAt = Date.now() + touchGap() // 刚登录 / 刚开页，后端已经算过一次"在用"
  ACT_EVENTS.forEach((ev) => window.addEventListener(ev, onActivity, { capture: true, passive: true }))
}
function stopActivity() {
  ACT_EVENTS.forEach((ev) => window.removeEventListener(ev, onActivity, { capture: true }))
}

// 声音：页面一打开就挂"第一次点击 / 按键就解锁"——点登录本身就解锁了，进首页不用再点
initAudio()

onMounted(() => {
  window.addEventListener('resize', fit)
  boot()
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', fit)
  stopActivity()
  clearTimeout(retry)
  channel?.close()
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
</style>
