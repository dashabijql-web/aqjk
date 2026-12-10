<template>
  <!-- 登录页（2026-12-09 样稿，12-09 晚按第八轮评审改；A1a 接后端）：和首页同一张地图、同一个顶栏，风格一致。
       登录前不露任何数据：地图只当背景（不显示矿名、状态、数字），左下只写平台介绍里的固定内容 -->
  <div class="login" :class="{ ready: mapReady, leaving, still: STILL, lite: LITE }">
    <!-- 背景层：地图、暗幕、顶栏，按 1920×1080 设计，和首页一样整体等比缩放 -->
    <div class="back" :style="backStyle">
      <MapStage class="map" decor :center="MAP_CENTER" :mines="decorMines" @ready="mapReady = true" />
      <div class="curtain l" /><div class="curtain r" /><div class="curtain t" /><div class="curtain b" />
      <TopBar class="bar" bare />
    </div>

    <!-- 前景层：介绍、登录框、页脚按真实像素画，窗口小了也不跟着缩（1366×768 下字不会缩到 9 像素）；
         占满整个窗口（不跟着地图那块区域：浏览器没全屏时地图两边有黑边，登录框贴窗口右边，不往地图中间挤）；
         窗口窄于 1800 或矮于 900 时用末尾 @media 里收紧的尺寸 -->
    <div class="front" :style="frontStyle">
      <section class="brand">
        <div class="kicker"><i class="mark" />集团安全监控 · 智能管理平台</div>
        <h2>全域感知<span class="dot">·</span>实时预警</h2>
        <div class="facts">
          <span><b class="num">11</b>座矿井</span><i class="sep" />
          <span><b class="num">4</b>个片区</span><i class="sep" />
          <span>甲烷 · 一氧化碳 · 通风<br><em>全天候在线监测</em></span>
        </div>
        <p class="regions">新疆片区　陕甘片区　徐州片区　托管矿井</p>
      </section>

      <!-- 真的表单（不是只用 JS 提交）：浏览器的"记住密码"才认得出来（web.dev 登录表单做法） -->
      <form v-if="mode === 'login'" ref="cardEl" class="card" method="post" action="api/auth/login" novalidate @submit.prevent="submit">
        <i class="corner tl" /><i class="corner tr" /><i class="corner bl" /><i class="corner br" />
        <i class="scan" />
        <WingTitle title="账号登录" sub="集团内网专用" />

        <label class="field" for="username">
          <span class="lab">账号</span>
          <span class="box" :class="{ bad: bad === 'user' || bad === 'both' }">
            <svg viewBox="0 0 24 24" class="ico"><circle cx="12" cy="8" r="4" /><path d="M4 21c0-4.4 3.6-8 8-8s8 3.6 8 8" /></svg>
            <input id="username" ref="userEl" v-model="username" name="username" autocomplete="username" placeholder="请输入账号" spellcheck="false" autocapitalize="off"
              @input="bad = ''; err = ''" @keydown="caps" @keyup="caps" />
          </span>
        </label>

        <label class="field" for="current-password">
          <span class="lab">密码</span>
          <span class="box" :class="{ bad: bad === 'pass' || bad === 'both' }">
            <svg viewBox="0 0 24 24" class="ico"><rect x="4.5" y="10.5" width="15" height="10" rx="1.5" /><path d="M8 10.5V7.5a4 4 0 0 1 8 0v3" /></svg>
            <input id="current-password" ref="passEl" v-model="password" :type="showPass ? 'text' : 'password'" name="password" autocomplete="current-password" placeholder="请输入密码"
              @input="bad = ''; err = ''" @keydown="caps" @keyup="caps" @pointerdown="caps" @blur="capsOn = false" />
            <!-- 大写锁定：密码框里眼睛左边一个小徽标（不占提示行，和报错不会互相盖住） -->
            <Transition name="caps"><span v-if="capsOn" class="capsb" title="大写锁定已打开">CAPS</span></Transition>
            <button type="button" class="eye" :class="{ on: showPass }" :title="showPass ? '隐藏密码' : '显示密码'" :aria-label="showPass ? '隐藏密码' : '显示密码'" @click="showPass = !showPass">
              <svg viewBox="0 0 24 24"><path d="M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12z" /><circle cx="12" cy="12" r="3" /><path v-if="!showPass" d="M4 4l16 16" /></svg>
            </button>
          </span>
        </label>

        <!-- 记住我（第八轮定）：默认不勾，防矿上公用电脑留下免登录；领导电脑第一次登录时勾上。连续 7 天没用才失效（每用一次续 7 天）；管理员、审计员账号后端不认 -->
        <label class="remember" title="公用电脑请勿勾选；管理员账号不可使用">
          <input v-model="remember" type="checkbox" name="remember-me" />
          <i class="tick" />记住我<span class="dim">　7 天内本机免登录</span>
        </label>
        <p class="rtip">大屏长时间展示请勾选</p>

        <!-- 提示行固定占一行高，出提示时表单不跳 -->
        <p class="msg" :class="msg.kind" role="alert">{{ msg.text }}</p>

        <button class="go" :class="{ locked }" type="submit" :disabled="busy || locked">
          <span v-if="locked">已锁定 <b class="num">({{ lockLeft }})</b></span>
          <span v-else>{{ busy ? '正在登录' : '登　录' }}</span>
        </button>
        <p class="help">没有账号或忘了密码，请联系系统管理员</p>
      </form>

      <!-- 改密码（个人账号密码到期、被管理员重置后，登录时回 PWD_EXPIRED 就切到这一屏；通用账号不会到这里） -->
      <form v-else ref="cardEl" class="card change" novalidate @submit.prevent="submitChange">
        <i class="corner tl" /><i class="corner tr" /><i class="corner bl" /><i class="corner br" />
        <i class="scan" />
        <WingTitle title="修改密码" :sub="username.trim()" />
        <!-- 给浏览器的密码管理器认账号用，不显示 -->
        <input class="hide" name="username" autocomplete="username" :value="username.trim()" readonly tabindex="-1" aria-hidden="true" />

        <label class="field" for="new-password">
          <span class="lab">新密码</span>
          <span class="box" :class="{ bad: bad === 'new' }">
            <svg viewBox="0 0 24 24" class="ico"><rect x="4.5" y="10.5" width="15" height="10" rx="1.5" /><path d="M8 10.5V7.5a4 4 0 0 1 8 0v3" /></svg>
            <input id="new-password" ref="newEl" v-model="newPass" :type="showPass ? 'text' : 'password'" name="new-password" autocomplete="new-password" placeholder="请输入新密码"
              @input="bad = ''; err = ''" @keydown="caps" @keyup="caps" @blur="capsOn = false" />
            <Transition name="caps"><span v-if="capsOn" class="capsb" title="大写锁定已打开">CAPS</span></Transition>
            <button type="button" class="eye" :class="{ on: showPass }" :title="showPass ? '隐藏密码' : '显示密码'" :aria-label="showPass ? '隐藏密码' : '显示密码'" @click="showPass = !showPass">
              <svg viewBox="0 0 24 24"><path d="M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12z" /><circle cx="12" cy="12" r="3" /><path v-if="!showPass" d="M4 4l16 16" /></svg>
            </button>
          </span>
        </label>

        <label class="field" for="new-password2">
          <span class="lab">再输一次</span>
          <span class="box" :class="{ bad: bad === 'new2' }">
            <svg viewBox="0 0 24 24" class="ico"><path d="M5 12.5l4.5 4.5L19 7.5" /></svg>
            <input id="new-password2" ref="new2El" v-model="newPass2" :type="showPass ? 'text' : 'password'" autocomplete="new-password" placeholder="再输一次新密码"
              @input="bad = ''; err = ''" @keydown="caps" @keyup="caps" @blur="capsOn = false" />
          </span>
        </label>
        <p class="rule">10～64 位；大写、小写、数字、符号至少 3 类<br>不能含账号名，不能和最近 3 次一样</p>

        <p class="msg multi" :class="msg.kind" role="alert">{{ msg.text }}</p>

        <button class="go" :class="{ locked }" type="submit" :disabled="busy || locked">
          <span v-if="locked">已锁定 <b class="num">({{ lockLeft }})</b></span>
          <span v-else>{{ busy ? '正在修改' : '确认修改' }}</span>
        </button>
        <p class="help"><a href="#" @click.prevent="toLogin()">返回登录</a></p>
      </form>

      <footer class="foot">徐矿集团安全监控智能管理平台　·　仅限集团内网使用　·　建议使用 Edge 浏览器</footer>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, nextTick, onMounted, onBeforeUnmount } from 'vue'
import MapStage from '../components/a/MapStage.vue'
import TopBar from '../components/a/TopBar.vue'
import WingTitle from '../components/a/WingTitle.vue'
import { MINES } from '../config/mines'
import { LITE } from '../config/lite'
import * as auth from '../api/auth'

const props = defineProps({
  fit: { type: Object, default: () => ({ s: 1, x: 0, y: 0 }) }, // App 算好的整屏缩放（s 倍数，x、y 居中留的边）
  demo: Boolean, // 本机没起后端时看样子（见下面 DEMO）
  reason: { type: String, default: '' }, // 被退回登录页的原因码（SESSION_EXPIRED / KICKED_OUT / ACCOUNT_CHANGED）
  offline: Boolean, // 连不上服务器（App 10 秒后再试）
})
// login(me)：账号密码对了（App 记下账号、预先拉首页那一包）；done：退场动画放完，切到首页
const emit = defineEmits(['login', 'done'])

const q = new URLSearchParams(location.search)
const STILL = q.has('still')
// 本机开发没起后端时（App 传 demo），用网址参数看几种状态（截图、评审用）：
//   ?login=err   刚输错一次的样子；之后每点一次登录都算输错，再错 4 次锁定
//   ?login=lock  这个账号已锁定，按钮上倒计时；账号改成别的就能点
//   ?login=caps  大写锁定
//   ?login=pwd   密码到期、改密码那一屏
//   &reason=expired / kicked  从首页被退回登录页时的提示
//   不带这些：随便输个账号密码就当登录成功
// 有后端时这些参数都不管用，一律真提交
const DEMO = props.demo ? q.get('login') || '' : ''
const MAX_TRIES = 5
const LOCK_MIN = 15
// 后端原因码 → 登录框上的话（提示行一行放得下的长度）
const CODE_TEXT = {
  DISABLED: '账号已停用，请联系系统管理员',
  EXPIRED: '账号已到期，请联系系统管理员',
  CLI_ONLY: '管理员、审计员账号请在服务器本机操作',
  NOT_ALLOWED: '通用账号不能自己改密码，请联系管理员',
}

// ---- 两层的位置：背景层和首页一样等比缩放；前景层占满窗口，窗口比 1920×1080 小时不缩（按真实像素），比它大时跟着放大 ----
const W = 1920, H = 1080
const backStyle = computed(() => ({ transform: `translate(${props.fit.x}px, ${props.fit.y}px) scale(${props.fit.s})` }))
const frontStyle = computed(() => {
  const { s, x, y } = props.fit
  const k = Math.max(1, s)
  const vw = W * s + 2 * x // 窗口大小（fit 就是按它算的）
  const vh = H * s + 2 * y
  return { width: `${vw / k}px`, height: `${vh / k}px`, transform: k > 1 ? `scale(${k})` : 'none' }
})

// 地图背景：11 个矿都画成"正常"、光柱一样高——登录前不透露哪个矿在报警、测点多少。
// 地图中心比首页（50%, 55%）往左挪，登录框和徐州调度中心拉开距离（第八轮评审）
const MAP_CENTER = ['42%', '54%']
const decorMines = MINES.map((m) => ({ code: m.code, name: m.name, status: 'normal', sensors: 1 }))
const mapReady = ref(false)

const username = ref(DEMO === 'err' || DEMO === 'lock' || DEMO === 'pwd' ? 'xkjt' : '')
const password = ref(DEMO === 'caps' ? '12345678' : '')
const remember = ref(false)
const showPass = ref(false)
const capsOn = ref(DEMO === 'caps')
const busy = ref(false)
const leaving = ref(false)
const err = ref(DEMO === 'err' ? `账号或密码不对，还可以再试 ${MAX_TRIES - 1} 次` : '')
const bad = ref(DEMO === 'err' ? 'both' : '') // 哪个框标红：user / pass / both；一输入就清掉
const triesLeft = ref(DEMO === 'err' ? MAX_TRIES - 1 : MAX_TRIES) // 样稿用：还能输错几次（A1a 以服务端返回的为准）
const reason = ref(auth.REASON_TEXT[props.reason] || '')
const ok = ref('') // 绿色提示（改完密码）
const userEl = ref(null)
const passEl = ref(null)
const cardEl = ref(null)

// 改密码那一屏（个人账号到期 / 被重置）：旧密码就是刚才登录框里输对的那个
const mode = ref(DEMO === 'pwd' ? 'change' : 'login')
const oldPass = ref('')
const newPass = ref('')
const newPass2 = ref('')
const newEl = ref(null)
const new2El = ref(null)
if (DEMO === 'pwd') err.value = '密码已用满 90 天，请先改密码'

// ---- 锁定：按服务端给的解封时间倒计时（样稿就是从现在起 15 分钟）；账号改成别的就不算锁定 ----
const lock = ref(DEMO === 'lock' ? { user: 'xkjt', until: Date.now() + LOCK_MIN * 60000 } : null)
const now = ref(Date.now())
let tick
function startTick() {
  clearInterval(tick)
  if (STILL) return // 截图用：倒计时停在 15:00
  tick = setInterval(() => {
    now.value = Date.now()
    if (lock.value && now.value >= lock.value.until) {
      lock.value = null
      clearInterval(tick)
    }
  }, 1000)
}
// 账号名不分大小写（后端按小写记锁）
const locked = computed(() => !!lock.value && username.value.trim().toLowerCase() === lock.value.user && now.value < lock.value.until)
const p2 = (n) => String(n).padStart(2, '0')
const lockLeft = computed(() => {
  const sec = lock.value ? Math.max(0, Math.ceil((lock.value.until - now.value) / 1000)) : 0
  return `${p2(Math.floor(sec / 60))}:${p2(sec % 60)}`
})

// 提示行：锁定 > 输错 > 连不上服务器 > 被退回来的原因（橙色）> 改好密码（绿色）
const msg = computed(() =>
  locked.value ? { kind: 'lock', text: '输错次数太多，这个账号暂时锁定' }
  : err.value ? { kind: 'bad', text: err.value }
  : props.offline ? { kind: 'warn', text: '连不上服务器，稍后自动重试' }
  : reason.value ? { kind: 'warn', text: reason.value }
  : ok.value ? { kind: 'ok', text: ok.value }
  : { kind: '', text: '' })

function caps(e) {
  capsOn.value = !!e.getModifierState?.('CapsLock')
}

// 卡片轻轻左右抖一下（320 毫秒）；用 Web Animations，连续输错每次都能重新抖，也不和入场动画抢 transform
function shake() {
  if (STILL || !cardEl.value?.animate) return
  cardEl.value.animate(
    [{ transform: 'translateX(0)' }, { transform: 'translateX(-6px)', offset: 0.2 }, { transform: 'translateX(6px)', offset: 0.4 },
      { transform: 'translateX(-6px)', offset: 0.6 }, { transform: 'translateX(6px)', offset: 0.8 }, { transform: 'translateX(0)' }],
    { duration: 320, easing: 'ease-in-out' },
  )
}

function need(text, which, el) {
  err.value = text
  bad.value = which
  el.value?.focus()
}

function lockFor(seconds) {
  lock.value = { user: username.value.trim().toLowerCase(), until: Date.now() + seconds * 1000 }
  now.value = Date.now()
  startTick()
}

// 登录成功：不整页刷新（第八轮评审）。登录框往右退、地图滑到首页的位置并暗下去，450 毫秒后切到首页；
// App 同时预先拉首页那一包。声音在点"登录"（或按回车）的那一下已经解锁了（utils/sound 的 initAudio），进首页不用再点
let leaveTimer
function leave(me) {
  emit('login', me)
  leaving.value = true
  leaveTimer = setTimeout(() => emit('done'), STILL ? 0 : 450)
}

async function submit() {
  if (busy.value || locked.value || leaving.value) return
  reason.value = ''
  ok.value = ''
  if (!username.value.trim()) return need('请输入账号', 'user', userEl)
  if (!password.value) return need('请输入密码', 'pass', passEl)
  err.value = ''
  bad.value = ''
  busy.value = true
  if (DEMO) return demoSubmit()
  if (props.demo) {
    // 没后端、不带演示参数：随便输就当登录成功
    await new Promise((r) => setTimeout(r, 600))
    busy.value = false
    return leave(null)
  }
  let r
  try {
    r = await auth.login(username.value.trim(), password.value, remember.value)
  } catch {
    busy.value = false
    err.value = '连不上服务器，请稍后再试'
    return
  }
  busy.value = false
  if (r.ok) return leave(r.me)
  if (r.code === 'BAD_CREDENTIALS') {
    // 输错：两个框都标红、卡片抖一下、清空密码、光标回到密码框；剩几次以服务端为准
    password.value = ''
    shake()
    err.value = r.left > 0 ? `账号或密码不对，还可以再试 ${r.left} 次` : '账号或密码不对'
    bad.value = 'both'
    nextTick(() => passEl.value?.focus())
  } else if (r.code === 'LOCKED') {
    password.value = ''
    shake()
    lockFor(r.retryAfter || LOCK_MIN * 60)
  } else if (r.code === 'PWD_EXPIRED') {
    // 密码对了但该改了：切到改密码那一屏，刚输对的密码当旧密码
    oldPass.value = password.value
    password.value = ''
    err.value = r.message || '密码已到期，请先改密码'
    mode.value = 'change'
    nextTick(() => newEl.value?.focus())
  } else {
    password.value = ''
    err.value = CODE_TEXT[r.code] || r.message || '登录没成功，请稍后再试'
  }
}

// 本机没后端时 ?login=err：每点一次都算输错，5 次锁定
async function demoSubmit() {
  await new Promise((r) => setTimeout(r, 600))
  busy.value = false
  if (DEMO !== 'err') return leave(null)
  password.value = ''
  triesLeft.value -= 1
  shake()
  if (triesLeft.value <= 0) {
    triesLeft.value = MAX_TRIES
    return lockFor(LOCK_MIN * 60)
  }
  err.value = `账号或密码不对，还可以再试 ${triesLeft.value} 次`
  bad.value = 'both'
  nextTick(() => passEl.value?.focus())
}

async function submitChange() {
  if (busy.value || locked.value) return
  ok.value = ''
  if (!newPass.value) return need('请输入新密码', 'new', newEl)
  if (newPass.value !== newPass2.value) {
    newPass2.value = ''
    return need('两次输入的新密码不一样', 'new2', new2El)
  }
  err.value = ''
  bad.value = ''
  busy.value = true
  if (props.demo) {
    await new Promise((r) => setTimeout(r, 600))
    busy.value = false
    return toLogin('密码改好了，请用新密码登录')
  }
  let r
  try {
    r = await auth.changePassword(username.value.trim(), oldPass.value, newPass.value)
  } catch {
    busy.value = false
    err.value = '连不上服务器，请稍后再试'
    return
  }
  busy.value = false
  if (r.ok) return toLogin('密码改好了，请用新密码登录')
  if (r.code === 'WEAK_PASSWORD') {
    err.value = '新密码' + (r.problems?.length ? r.problems.join('；') : '不合要求')
    bad.value = 'new'
    shake()
    nextTick(() => newEl.value?.focus())
  } else if (r.code === 'LOCKED') {
    lockFor(r.retryAfter || LOCK_MIN * 60)
  } else if (r.code === 'BAD_CREDENTIALS') {
    toLogin()
    err.value = '旧密码不对，请重新登录'
  } else {
    err.value = CODE_TEXT[r.code] || r.message || '没改成，请稍后再试'
  }
}

// 回到登录那一屏（改好密码、或点"返回登录"）
function toLogin(okText = '') {
  mode.value = 'login'
  oldPass.value = newPass.value = newPass2.value = password.value = ''
  err.value = ''
  bad.value = ''
  ok.value = okText
  nextTick(() => passEl.value?.focus())
}

onMounted(() => {
  if (lock.value) startTick()
  if (DEMO === 'err') passEl.value?.focus()
  else if (DEMO === 'pwd') newEl.value?.focus()
  else if (!DEMO) userEl.value?.focus()
})
// 退场那 450 毫秒里被别的标签页退回（登录页重新挂）：旧的定时器不能再把页面切到首页（第十轮 6-5）
onBeforeUnmount(() => {
  clearInterval(tick)
  clearTimeout(leaveTimer)
})
</script>

<style scoped>
.login { position: absolute; inset: 0; overflow: hidden; --ease-enter: cubic-bezier(0.05, 0.7, 0.1, 1); }
.back { position: absolute; left: 0; top: 0; width: 1920px; height: 1080px; transform-origin: 0 0; overflow: hidden; }
.front { position: absolute; left: 0; top: 0; transform-origin: 0 0; }

/* --mx：窗口小时地图再往左挪一点（南海小框跟着走），给按真实像素画的登录框让位；挪多少写在末尾 @media 里 */
.login { --mx: 0px; }
.map { position: absolute; inset: 0; opacity: 0; transform-origin: 42% 54%; translate: var(--mx) 0; }
.ready .map { animation: fadeIn 1s ease-out both, zoomIn 1.3s var(--ease-enter) both; opacity: 1; }
/* 南海诸岛小框：首页在 (1366, 872)；登录页地图左移了，跟着挪到右下（尺寸不变） */
.map :deep(.scs) { left: auto; top: auto; right: 560px; bottom: 52px; }

/* 暗幕：左边轻一点（地图多露出来），右边压暗给登录框，上下和首页一样 */
.curtain { position: absolute; pointer-events: none; z-index: 1; }
.curtain.l { left: 0; top: 0; bottom: 0; width: 560px; background: linear-gradient(90deg, rgba(3, 9, 22, 0.9) 0%, rgba(3, 9, 22, 0.6) 60%, rgba(3, 9, 22, 0) 100%); }
.curtain.r { right: 0; top: 0; bottom: 0; width: 660px; background: linear-gradient(270deg, rgba(3, 9, 22, 0.92) 0%, rgba(3, 9, 22, 0.72) 45%, rgba(3, 9, 22, 0) 100%); }
.curtain.t { left: 0; right: 0; top: 0; height: 190px; background: linear-gradient(180deg, rgba(3, 9, 22, 0.9) 0%, rgba(3, 9, 22, 0.55) 55%, rgba(3, 9, 22, 0) 100%); }
.curtain.b { left: 0; right: 0; bottom: 0; height: 200px; background: linear-gradient(0deg, rgba(3, 9, 22, 0.9) 0%, rgba(3, 9, 22, 0) 100%); }

/* 顶栏：和首页同一套入场（顶光、光轴先亮，标题字距收拢） */
.bar :deep(.beam) { animation: fadeIn 0.8s ease-out 0.3s both; }
.bar :deep(.axis) { animation: axisIn 0.9s var(--ease-enter) 0.3s both; }
.bar :deep(h1) { animation: fadeIn 0.8s ease-out 0.5s both, titleIn 1s var(--ease-enter) 0.5s both; }
.bar :deep(.side) { animation: fadeIn 0.6s ease-out 0.65s both; }

/* 左下：平台介绍（固定内容，不是实时数据） */
.brand { position: absolute; left: 76px; bottom: 150px; animation: fadeIn 0.8s ease-out 1.1s both, upIn 0.9s var(--ease-enter) 1.1s both; }
.kicker { display: flex; align-items: center; gap: 10px; font-size: 15px; letter-spacing: 4px; color: #7fd8ff; }
.mark { width: 7px; height: 7px; background: #4fd8ff; transform: rotate(45deg); box-shadow: 0 0 8px #4fd8ff; }
h2 {
  margin: 14px 0 0;
  font-family: var(--title);
  font-weight: normal;
  font-size: 50px;
  line-height: 60px;
  letter-spacing: 8px;
  background: linear-gradient(180deg, #ffffff 35%, #bfe9ff 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
  filter: drop-shadow(0 2px 6px rgba(0, 10, 30, 0.9));
}
.dot { margin: 0 2px 0 -4px; color: #7fd8ff; -webkit-text-fill-color: #7fd8ff; }
.facts { display: flex; align-items: center; gap: 22px; margin-top: 22px; font-size: 16px; color: #9fbad8; }
.facts span { display: flex; align-items: baseline; gap: 6px; line-height: 20px; }
.facts span:last-child { display: block; }
.facts em { font-style: normal; color: #84a4c7; font-size: 14px; }
.facts .num { font-family: var(--num); font-size: 40px; font-weight: 500; color: #eaf6ff; line-height: 40px; }
.sep { width: 1px; height: 34px; background: linear-gradient(180deg, rgba(120, 200, 255, 0), rgba(120, 200, 255, 0.5), rgba(120, 200, 255, 0)); }
.regions { margin-top: 18px; padding-top: 14px; font-size: 14px; letter-spacing: 2px; color: #84a4c7; border-top: 1px solid; border-image: linear-gradient(90deg, rgba(120, 220, 255, 0.4), rgba(120, 220, 255, 0)) 1; }

/* 登录框：右边，深色半透玻璃 + 四角青色角标 */
.card {
  position: absolute;
  right: 96px;
  top: 268px;
  width: 428px;
  padding: 28px 34px 22px;
  background: linear-gradient(180deg, rgba(10, 32, 66, 0.72), rgba(4, 14, 34, 0.84));
  border: 1px solid rgba(64, 160, 255, 0.26);
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.55), inset 0 0 60px rgba(34, 160, 255, 0.07);
  backdrop-filter: blur(10px);
  animation: fadeIn 0.7s ease-out 0.8s both, fromRight 1s var(--ease-enter) 0.8s both;
}
.lite .card { backdrop-filter: none; background: rgba(5, 17, 38, 0.94); }
/* 顶边一道中间亮的光 */
.card::before { content: ''; position: absolute; left: 0; right: 0; top: -1px; height: 1px; background: linear-gradient(90deg, rgba(120, 220, 255, 0), rgba(200, 245, 255, 0.9) 50%, rgba(120, 220, 255, 0)); }
.corner { position: absolute; width: 16px; height: 16px; border: 0 solid #4fd8ff; filter: drop-shadow(0 0 4px rgba(79, 216, 255, 0.8)); }
.corner.tl { left: -1px; top: -1px; border-width: 2px 0 0 2px; }
.corner.tr { right: -1px; top: -1px; border-width: 2px 2px 0 0; }
.corner.bl { left: -1px; bottom: -1px; border-width: 0 0 2px 2px; }
.corner.br { right: -1px; bottom: -1px; border-width: 0 2px 2px 0; }
/* 扫描光：入场后从上往下扫一遍，之后每 12 秒一遍（很淡；扫一遍本身还是约 2.7 秒）。光带停在框里，不扫出下边 */
.scan { position: absolute; left: 0; right: 0; top: 0; height: 80px; pointer-events: none; opacity: 0;
  background: linear-gradient(180deg, rgba(79, 216, 255, 0), rgba(79, 216, 255, 0.07) 85%, rgba(160, 240, 255, 0.24) 100%);
  animation: scan 12s ease-in-out 1.6s infinite; }
.still .scan, .lite .scan { display: none; }

.field { display: block; margin-top: 18px; }
.lab { display: block; margin-bottom: 8px; font-size: 14px; letter-spacing: 2px; color: #8fb0d2; }
.box { display: flex; align-items: center; gap: 12px; height: 52px; padding: 0 14px; background: rgba(2, 12, 30, 0.7); border: 1px solid rgba(80, 150, 220, 0.34); transition: border-color 0.2s, box-shadow 0.2s; }
.box:focus-within { border-color: rgba(79, 216, 255, 0.9); box-shadow: 0 0 0 3px rgba(34, 200, 255, 0.12), inset 0 0 18px rgba(34, 200, 255, 0.1); }
.box.bad { border-color: rgba(255, 107, 127, 0.85); box-shadow: 0 0 0 3px rgba(255, 61, 87, 0.12); }
.ico { width: 20px; height: 20px; flex: none; fill: none; stroke: #4fd8ff; stroke-width: 1.6; opacity: 0.85; }
input:not([type='checkbox']) { flex: 1; min-width: 0; height: 100%; background: transparent; border: none; outline: none; color: #eaf6ff; font-size: 18px; font-family: var(--cn); letter-spacing: 1px; }
input::placeholder { color: #4f6a8c; letter-spacing: 1px; }
/* 浏览器自动填的账号密码：别换底色（Edge 会铺一层浅色底，用很长的过渡把它拖住，框里还是透明的） */
input:-webkit-autofill, input:-webkit-autofill:hover, input:-webkit-autofill:focus { -webkit-text-fill-color: #eaf6ff; caret-color: #eaf6ff; transition: background-color 600000s 0s, color 600000s 0s; }
.eye { flex: none; width: 30px; height: 30px; padding: 4px; background: none; border: none; cursor: pointer; }
.eye svg { width: 22px; height: 22px; fill: none; stroke: #6f8fb3; stroke-width: 1.6; }
.eye:hover svg, .eye.on svg { stroke: #9fe9ff; }
/* 大写锁定徽标：和眼睛隔 4px（框里元素本来隔 12px） */
.capsb { flex: none; height: 22px; margin-right: -8px; padding: 0 6px; font-family: var(--num); font-size: 12px; font-weight: 600; line-height: 20px; letter-spacing: 1px;
  color: #ffb066; background: rgba(255, 176, 102, 0.14); border: 1px solid rgba(255, 176, 102, 0.5); }
.caps-enter-active, .caps-leave-active { transition: opacity 150ms; }
.caps-enter-from, .caps-leave-to { opacity: 0; }

.remember { display: flex; align-items: center; margin-top: 18px; font-size: 15px; color: #c6dcf2; cursor: pointer; user-select: none; }
.remember input { position: absolute; opacity: 0; pointer-events: none; }
.tick { position: relative; width: 16px; height: 16px; margin-right: 10px; border: 1px solid rgba(120, 190, 255, 0.6); background: rgba(2, 12, 30, 0.7); }
.remember input:checked + .tick { border-color: #4fd8ff; background: rgba(34, 200, 255, 0.2); box-shadow: 0 0 8px rgba(79, 216, 255, 0.45); }
.remember input:checked + .tick::after { content: ''; position: absolute; left: 4px; top: 1px; width: 5px; height: 9px; border: solid #bff4ff; border-width: 0 2px 2px 0; transform: rotate(45deg); }
.remember input:focus-visible + .tick { outline: 2px solid #4fd8ff; outline-offset: 2px; }
.dim { color: #89a8cb; font-size: 13px; }
/* 第二行提示和"记住我"三个字对齐（勾选框 16 + 间距 10） */
.rtip { margin: 4px 0 0 26px; font-size: 13px; line-height: 18px; color: #89a8cb; }

.msg { height: 22px; margin: 12px 0 6px; font-size: 14px; line-height: 22px; white-space: nowrap; }
.msg.bad, .msg.lock { color: #ff8a99; }
.msg.bad::before, .msg.lock::before { content: '◆ '; color: #ff4d64; font-size: 10px; vertical-align: 2px; }
.msg.warn { color: #ffb066; }
.msg.warn::before { content: '◆ '; color: #ff9a3d; font-size: 10px; vertical-align: 2px; }
.msg.ok { color: #7fe8c0; }
.msg.ok::before { content: '◆ '; color: #3ee8a0; font-size: 10px; vertical-align: 2px; }
/* 改密码那一屏：新密码不合要求时原因可能两三条，提示行可以折行 */
.msg.multi { height: auto; min-height: 22px; white-space: normal; }
.rule { margin: 10px 0 0; font-size: 13px; line-height: 19px; color: #89a8cb; }
.hide { position: absolute; width: 1px; height: 1px; opacity: 0; pointer-events: none; }
.help a { color: #9fd8ff; text-decoration: none; }
.help a:hover { color: #dff8ff; text-decoration: underline; }

.go {
  position: relative;
  width: 100%;
  height: 54px;
  overflow: hidden;
  border: 1px solid rgba(110, 226, 255, 0.85);
  background: linear-gradient(180deg, rgba(40, 188, 255, 0.52), rgba(14, 114, 214, 0.68));
  box-shadow: 0 0 26px rgba(34, 180, 255, 0.28), inset 0 1px 0 rgba(255, 255, 255, 0.3);
  color: #fff;
  font-family: var(--title);
  font-size: 21px;
  cursor: pointer;
  transition: filter 0.2s, box-shadow 0.2s, transform 0.1s;
}
.go span { position: relative; z-index: 1; letter-spacing: 6px; text-shadow: 0 1px 6px rgba(0, 40, 90, 0.6); }
/* 一道斜光从左往右扫过（入场后每 6 秒一次） */
.go::after { content: ''; position: absolute; top: 0; bottom: 0; left: -40%; width: 30%; transform: skewX(-20deg);
  background: linear-gradient(90deg, rgba(255, 255, 255, 0), rgba(255, 255, 255, 0.26), rgba(255, 255, 255, 0));
  animation: sweep 6s ease-in-out 2s infinite; }
.go:not(:disabled):hover { filter: brightness(1.1); box-shadow: 0 0 32px rgba(56, 204, 255, 0.42), inset 0 1px 0 rgba(255, 255, 255, 0.45); }
.go:not(:disabled):active { transform: translateY(1px); }
.go:disabled { cursor: wait; filter: saturate(0.6); }
.go:focus-visible { outline: 2px solid #bff4ff; outline-offset: 3px; }
.still .go::after, .lite .go::after { animation: none; display: none; }
/* 锁定：暗红、不能点、没有扫光，按钮上倒计时 */
.go.locked { cursor: not-allowed; filter: none; background: rgba(92, 34, 46, 0.55); border: 1px solid rgba(255, 107, 127, 0.45); box-shadow: none; color: #cfa5ac; }
.go.locked::after { display: none; }
.go.locked span { letter-spacing: 3px; text-shadow: none; }
.go.locked .num { font-family: var(--num); font-weight: 500; letter-spacing: 1px; font-variant-numeric: tabular-nums; }
.help { margin-top: 16px; text-align: center; font-size: 13px; color: #7b9abb; }

.foot { position: absolute; left: 0; right: 0; bottom: 26px; text-align: center; font-size: 13px; letter-spacing: 1px; color: #6b88ab; animation: fadeIn 0.8s ease-out 1.3s both; }

/* 登录成功（共 450 毫秒）：登录框往右退，介绍、页脚、顶栏两边小字淡出，地图滑到首页的位置（中心 42%,54% → 50%,55%，再抵掉 --mx）同时暗下去；
   切到首页后首页自己放入场动画（地图淡入），顶栏标题不动 */
.leaving .card { animation: leaveCard 380ms cubic-bezier(0.4, 0, 1, 1) both; }
.leaving .brand, .leaving .foot, .leaving .bar :deep(.side) { animation: leaveFade 280ms ease-in both; }
.leaving .map { animation: leaveMap 450ms ease-in both; }

.still *, .still .map { animation: none !important; }
.still .map { opacity: 1; }

/* 窗口小（1366×768 笔记本、Windows 125% 缩放的 1920 屏、或浏览器窗口没最大化）：登录框靠右、上下居中，字收紧但表单里不小于 13 像素。
   第八轮评审说的是窄于 1600 才收紧；实算 1600～1800 宽时登录框会压到南海小框，所以放宽到 1800 */
@media (max-width: 1799px), (max-height: 899px) {
  .login { --mx: -96px; }
  .card { right: 48px; top: 50%; translate: 0 -48%; width: 396px; padding: 24px 30px 20px; }
  .field { margin-top: 14px; }
  .lab { margin-bottom: 6px; font-size: 13px; }
  .box { height: 44px; }
  input:not([type='checkbox']) { font-size: 16px; }
  .remember { margin-top: 14px; font-size: 14px; }
  .msg { margin: 10px 0 4px; font-size: 13px; }
  .go { height: 46px; font-size: 18px; }
  .help { margin-top: 12px; }
  .brand { left: 48px; bottom: 84px; }
  .kicker { font-size: 13px; letter-spacing: 3px; }
  h2 { margin-top: 10px; font-size: 36px; line-height: 44px; letter-spacing: 5px; }
  .facts { gap: 16px; margin-top: 16px; font-size: 14px; }
  .facts em { font-size: 13px; }
  .facts .num { font-size: 32px; line-height: 32px; }
  .sep { height: 28px; }
  .regions { margin-top: 14px; padding-top: 10px; font-size: 13px; }
  /* 页脚靠左放在介绍下面（居中时会贴着往左挪过的南海小框） */
  .foot { left: 48px; right: auto; bottom: 12px; text-align: left; }
}

@keyframes fadeIn { from { opacity: 0; } }
@keyframes zoomIn { from { transform: scale(0.95); } }
@keyframes axisIn { from { opacity: 0; transform: translateX(-50%) scaleX(0); } to { opacity: 1; transform: translateX(-50%) scaleX(1); } }
@keyframes titleIn { from { letter-spacing: 22px; transform: translateY(-6px); } }
@keyframes upIn { from { transform: translateY(14px); } }
@keyframes fromRight { from { transform: translateX(36px); } }
@keyframes scan { 0% { top: 0; opacity: 0; } 5% { opacity: 1; } 21% { top: calc(100% - 80px); opacity: 0.6; } 23%, 100% { top: calc(100% - 80px); opacity: 0; } }
@keyframes sweep { 0% { left: -40%; } 22%, 100% { left: 130%; } }
@keyframes leaveCard { to { opacity: 0; transform: translateX(36px); } }
@keyframes leaveFade { to { opacity: 0; } }
@keyframes leaveMap { to { opacity: 0; transform: translate(calc(153.6px - var(--mx)), 10.8px); } }
</style>
