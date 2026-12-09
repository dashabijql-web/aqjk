<template>
  <!-- 登录页（2026-12-09 样稿，A1a 接后端）：和首页同一张地图、同一个顶栏，风格一致。
       登录前不露任何数据：地图只当背景（不显示矿名、状态、数字），左下只写平台介绍里的固定内容 -->
  <div class="login" :class="{ ready: mapReady, leaving, still: STILL, lite: LITE }">
    <MapStage class="map" decor :mines="decorMines" @ready="mapReady = true" />
    <div class="curtain l" /><div class="curtain r" /><div class="curtain t" /><div class="curtain b" />

    <TopBar class="bar" bare />

    <section class="brand">
      <div class="kicker"><i class="mark" />集团调度中心 · 统一监管</div>
      <h2>安全监控<span class="dot">·</span>实时联网</h2>
      <div class="facts">
        <span><b class="num">11</b>座矿井</span><i class="sep" />
        <span><b class="num">4</b>个片区</span><i class="sep" />
        <span>甲烷 · 一氧化碳 · 通风<br><em>全天候在线监测</em></span>
      </div>
      <p class="regions">新疆片区　陕甘片区　徐州片区　托管矿井</p>
    </section>

    <!-- 真的表单（不是只用 JS 提交）：浏览器的"记住密码"才认得出来（web.dev 登录表单做法） -->
    <form class="card" method="post" action="login" novalidate @submit.prevent="submit">
      <i class="corner tl" /><i class="corner tr" /><i class="corner bl" /><i class="corner br" />
      <i class="scan" />
      <WingTitle title="账号登录" sub="集团内网专用" />

      <label class="field" for="username">
        <span class="lab">账号</span>
        <span class="box" :class="{ bad: bad === 'user' }">
          <svg viewBox="0 0 24 24" class="ico"><circle cx="12" cy="8" r="4" /><path d="M4 21c0-4.4 3.6-8 8-8s8 3.6 8 8" /></svg>
          <input id="username" ref="userEl" v-model="username" name="username" autocomplete="username" placeholder="请输入账号" spellcheck="false" autocapitalize="off" />
        </span>
      </label>

      <label class="field" for="current-password">
        <span class="lab">密码</span>
        <span class="box" :class="{ bad: bad === 'pass' }">
          <svg viewBox="0 0 24 24" class="ico"><rect x="4.5" y="10.5" width="15" height="10" rx="1.5" /><path d="M8 10.5V7.5a4 4 0 0 1 8 0v3" /></svg>
          <input id="current-password" v-model="password" :type="showPass ? 'text' : 'password'" name="password" autocomplete="current-password" placeholder="请输入密码"
            @keydown="caps" @keyup="caps" @blur="capsOn = false" />
          <button type="button" class="eye" :class="{ on: showPass }" :title="showPass ? '隐藏密码' : '显示密码'" :aria-label="showPass ? '隐藏密码' : '显示密码'" @click="showPass = !showPass">
            <svg viewBox="0 0 24 24"><path d="M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12z" /><circle cx="12" cy="12" r="3" /><path v-if="!showPass" d="M4 4l16 16" /></svg>
          </button>
        </span>
      </label>

      <label class="remember">
        <input v-model="remember" type="checkbox" name="remember-me" />
        <i class="tick" />记住我<span class="dim">　30 天内这台电脑免登录</span>
      </label>

      <!-- 提示行固定占一行高，出提示时表单不跳 -->
      <p class="msg" :class="msg.kind" role="alert">{{ msg.text }}</p>

      <button class="go" type="submit" :disabled="busy"><span>{{ busy ? '正在登录' : '登　录' }}</span></button>
      <p class="help">没有账号或忘了密码，请联系系统管理员</p>
    </form>

    <footer class="foot">徐矿集团安全监控联网平台　·　仅限集团内网使用　·　建议使用 Edge 浏览器</footer>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import MapStage from '../components/a/MapStage.vue'
import TopBar from '../components/a/TopBar.vue'
import WingTitle from '../components/a/WingTitle.vue'
import { MINES } from '../config/mines'
import { LITE } from '../config/lite'

const q = new URLSearchParams(location.search)
const STILL = q.has('still')
// 样稿阶段还没有后端：?login=err / lock / caps 直接显示这几种提示，截图、评审用
const DEMO = q.get('login') || ''

// 地图背景：11 个矿都画成"正常"、光柱一样高——登录前不透露哪个矿在报警、测点多少
const decorMines = MINES.map((m) => ({ code: m.code, name: m.name, status: 'normal', sensors: 1 }))
const mapReady = ref(false)

const username = ref(DEMO === 'err' || DEMO === 'lock' ? 'xkjt' : '')
const password = ref(DEMO === 'err' || DEMO === 'lock' || DEMO === 'caps' ? '12345678' : '')
const remember = ref(true) // 默认勾上（第八轮评审再定）
const showPass = ref(false)
const capsOn = ref(DEMO === 'caps')
const busy = ref(false)
const err = ref(DEMO === 'err' ? { kind: 'bad', text: '账号或密码不对，还可以再试 4 次' } : DEMO === 'lock' ? { kind: 'lock', text: '连续输错 5 次，这个账号锁定 15 分钟，22:31 以后再试' } : null)
const bad = ref(DEMO === 'err' ? 'pass' : '')
const leaving = ref(false)
const userEl = ref(null)

const msg = computed(() => err.value || (capsOn.value ? { kind: 'caps', text: '大写锁定已打开' } : { kind: '', text: '' }))
function caps(e) {
  capsOn.value = !!e.getModifierState?.('CapsLock')
}

async function submit() {
  if (!username.value.trim()) { err.value = { kind: 'bad', text: '请输入账号' }; bad.value = 'user'; return }
  if (!password.value) { err.value = { kind: 'bad', text: '请输入密码' }; bad.value = 'pass'; return }
  err.value = null
  bad.value = ''
  busy.value = true
  // 样稿：还没有后端，等 0.6 秒当作登录成功，进首页（A1a 换成真的提交）
  await new Promise((r) => setTimeout(r, 600))
  busy.value = false
  leaving.value = true
  setTimeout(() => { location.href = './' }, 900)
}

onMounted(() => { if (!DEMO) userEl.value?.focus() })
</script>

<style scoped>
.login { position: absolute; inset: 0; overflow: hidden; --ease-enter: cubic-bezier(0.05, 0.7, 0.1, 1); }
.map { position: absolute; inset: 0; opacity: 0; transform-origin: 50% 55%; }
.ready .map { animation: fadeIn 1s ease-out both, zoomIn 1.3s var(--ease-enter) both; opacity: 1; }

/* 暗幕：左边轻一点（地图多露出来），右边压暗给登录框，上下和首页一样 */
.curtain { position: absolute; pointer-events: none; z-index: 1; }
.curtain.l { left: 0; top: 0; bottom: 0; width: 560px; background: linear-gradient(90deg, rgba(3, 9, 22, 0.9) 0%, rgba(3, 9, 22, 0.6) 60%, rgba(3, 9, 22, 0) 100%); }
.curtain.r { right: 0; top: 0; bottom: 0; width: 820px; background: linear-gradient(270deg, rgba(3, 9, 22, 0.92) 0%, rgba(3, 9, 22, 0.8) 48%, rgba(3, 9, 22, 0) 100%); }
.curtain.t { left: 0; right: 0; top: 0; height: 190px; background: linear-gradient(180deg, rgba(3, 9, 22, 0.9) 0%, rgba(3, 9, 22, 0.55) 55%, rgba(3, 9, 22, 0) 100%); }
.curtain.b { left: 0; right: 0; bottom: 0; height: 200px; background: linear-gradient(0deg, rgba(3, 9, 22, 0.9) 0%, rgba(3, 9, 22, 0) 100%); }

/* 顶栏：和首页同一套入场（顶光、光轴先亮，标题字距收拢） */
.bar :deep(.beam) { animation: fadeIn 0.8s ease-out 0.3s both; }
.bar :deep(.axis) { animation: axisIn 0.9s var(--ease-enter) 0.3s both; }
.bar :deep(h1) { animation: fadeIn 0.8s ease-out 0.5s both, titleIn 1s var(--ease-enter) 0.5s both; }
.bar :deep(.side) { animation: fadeIn 0.6s ease-out 0.65s both; }

/* 左下：平台介绍（固定内容，不是实时数据） */
.brand { position: absolute; z-index: 2; left: 76px; bottom: 150px; animation: fadeIn 0.8s ease-out 1.1s both, upIn 0.9s var(--ease-enter) 1.1s both; }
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
.facts em { font-style: normal; color: #6f8fb3; font-size: 14px; }
.facts .num { font-family: var(--num); font-size: 40px; font-weight: 500; color: #eaf6ff; line-height: 40px; }
.sep { width: 1px; height: 34px; background: linear-gradient(180deg, rgba(120, 200, 255, 0), rgba(120, 200, 255, 0.5), rgba(120, 200, 255, 0)); }
.regions { margin-top: 18px; padding-top: 14px; font-size: 14px; letter-spacing: 2px; color: #6f8fb3; border-top: 1px solid; border-image: linear-gradient(90deg, rgba(120, 220, 255, 0.4), rgba(120, 220, 255, 0)) 1; }

/* 登录框：右边（首页右翼的位置），深色半透玻璃 + 四角青色角标 */
.card {
  position: absolute;
  z-index: 3;
  right: 150px;
  top: 282px;
  width: 448px;
  padding: 30px 38px 24px;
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
/* 扫描光：入场后从上往下扫一遍，之后每 9 秒一遍（很淡） */
.scan { position: absolute; left: 0; right: 0; top: 0; height: 80px; pointer-events: none; opacity: 0;
  background: linear-gradient(180deg, rgba(79, 216, 255, 0), rgba(79, 216, 255, 0.09) 85%, rgba(160, 240, 255, 0.35) 100%);
  animation: scan 9s ease-in-out 1.6s infinite; }
.still .scan, .lite .scan { display: none; }

.field { display: block; margin-top: 18px; }
.lab { display: block; margin-bottom: 8px; font-size: 14px; letter-spacing: 2px; color: #8fb0d2; }
.box { display: flex; align-items: center; gap: 12px; height: 52px; padding: 0 14px; background: rgba(2, 12, 30, 0.7); border: 1px solid rgba(80, 150, 220, 0.34); transition: border-color 0.2s, box-shadow 0.2s; }
.box:focus-within { border-color: rgba(79, 216, 255, 0.9); box-shadow: 0 0 0 3px rgba(34, 200, 255, 0.12), inset 0 0 18px rgba(34, 200, 255, 0.1); }
.box.bad { border-color: rgba(255, 107, 127, 0.8); box-shadow: 0 0 0 3px rgba(255, 61, 87, 0.12); }
.ico { width: 20px; height: 20px; flex: none; fill: none; stroke: #4fd8ff; stroke-width: 1.6; opacity: 0.85; }
input:not([type='checkbox']) { flex: 1; min-width: 0; height: 100%; background: transparent; border: none; outline: none; color: #eaf6ff; font-size: 18px; font-family: var(--cn); letter-spacing: 1px; }
input::placeholder { color: #4f6a8c; letter-spacing: 1px; }
/* 浏览器自动填的账号密码别变成白底黄底 */
input:-webkit-autofill { -webkit-text-fill-color: #eaf6ff; -webkit-box-shadow: 0 0 0 1000px #04112a inset; caret-color: #eaf6ff; }
.eye { flex: none; width: 30px; height: 30px; padding: 4px; background: none; border: none; cursor: pointer; }
.eye svg { width: 22px; height: 22px; fill: none; stroke: #6f8fb3; stroke-width: 1.6; }
.eye:hover svg, .eye.on svg { stroke: #9fe9ff; }

.remember { display: flex; align-items: center; margin-top: 18px; font-size: 15px; color: #c6dcf2; cursor: pointer; user-select: none; }
.remember input { position: absolute; opacity: 0; pointer-events: none; }
.tick { position: relative; width: 16px; height: 16px; margin-right: 10px; border: 1px solid rgba(120, 190, 255, 0.6); background: rgba(2, 12, 30, 0.7); }
.remember input:checked + .tick { border-color: #4fd8ff; background: rgba(34, 200, 255, 0.2); box-shadow: 0 0 8px rgba(79, 216, 255, 0.45); }
.remember input:checked + .tick::after { content: ''; position: absolute; left: 4px; top: 1px; width: 5px; height: 9px; border: solid #bff4ff; border-width: 0 2px 2px 0; transform: rotate(45deg); }
.remember input:focus-visible + .tick { outline: 2px solid #4fd8ff; outline-offset: 2px; }
.dim { color: #6f8fb3; font-size: 13px; }

.msg { height: 22px; margin: 12px 0 6px; font-size: 14px; line-height: 22px; }
.msg.bad, .msg.lock { color: #ff8a99; }
.msg.bad::before, .msg.lock::before { content: '◆ '; color: #ff4d64; font-size: 10px; vertical-align: 2px; }
.msg.caps { color: #ffb066; }
.msg.caps::before { content: '⇪ '; }

.go {
  position: relative;
  width: 100%;
  height: 54px;
  overflow: hidden;
  border: 1px solid rgba(130, 230, 255, 0.75);
  background: linear-gradient(180deg, rgba(34, 176, 255, 0.62), rgba(18, 104, 216, 0.62));
  box-shadow: 0 0 26px rgba(34, 180, 255, 0.28), inset 0 1px 0 rgba(255, 255, 255, 0.3);
  color: #fff;
  font-family: var(--title);
  font-size: 21px;
  cursor: pointer;
  transition: filter 0.2s, transform 0.1s;
}
.go span { position: relative; z-index: 1; letter-spacing: 6px; text-shadow: 0 1px 6px rgba(0, 40, 90, 0.6); }
/* 一道斜光从左往右扫过（悬停时、入场后每 6 秒一次） */
.go::after { content: ''; position: absolute; top: 0; bottom: 0; left: -40%; width: 30%; transform: skewX(-20deg);
  background: linear-gradient(90deg, rgba(255, 255, 255, 0), rgba(255, 255, 255, 0.35), rgba(255, 255, 255, 0));
  animation: sweep 6s ease-in-out 2s infinite; }
.go:hover { filter: brightness(1.15); }
.go:active { transform: translateY(1px); }
.go:disabled { cursor: wait; filter: saturate(0.6); }
.go:focus-visible { outline: 2px solid #bff4ff; outline-offset: 3px; }
.still .go::after, .lite .go::after { animation: none; display: none; }
.help { margin-top: 16px; text-align: center; font-size: 13px; color: #5f7fa3; }

.foot { position: absolute; z-index: 2; left: 0; right: 0; bottom: 26px; text-align: center; font-size: 13px; letter-spacing: 1px; color: #4f6a8c; animation: fadeIn 0.8s ease-out 1.3s both; }

/* 登录成功：登录框往右淡出，地图轻轻推近、提亮，然后进首页（首页自己再放入场动画） */
.leaving .card { animation: leaveCard 0.6s ease-in both; }
.leaving .brand, .leaving .foot { animation: leaveFade 0.5s ease-in both; }
.leaving .map { animation: leaveMap 0.9s ease-in both; }

.still *, .still .map { animation: none !important; }
.still .map { opacity: 1; }

@keyframes fadeIn { from { opacity: 0; } }
@keyframes zoomIn { from { transform: scale(0.95); } }
@keyframes axisIn { from { opacity: 0; transform: translateX(-50%) scaleX(0); } to { opacity: 1; transform: translateX(-50%) scaleX(1); } }
@keyframes titleIn { from { letter-spacing: 22px; transform: translateY(-6px); } }
@keyframes upIn { from { transform: translateY(14px); } }
@keyframes fromRight { from { transform: translateX(36px); } }
@keyframes scan { 0% { top: -80px; opacity: 0; } 8% { opacity: 1; } 30% { top: 100%; opacity: 0.6; } 31%, 100% { top: 100%; opacity: 0; } }
@keyframes sweep { 0% { left: -40%; } 22%, 100% { left: 130%; } }
@keyframes leaveCard { to { opacity: 0; transform: translateX(40px); } }
@keyframes leaveFade { to { opacity: 0; } }
@keyframes leaveMap { to { opacity: 0.3; transform: scale(1.04); filter: brightness(1.3); } }
</style>
