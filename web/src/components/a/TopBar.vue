<template>
  <header class="top">
    <!-- 不画几何线框：一束顶光托起标题，下面一条中心亮、两头渐隐的水平光轴（第二轮评审后用户选「深空顶光」，2026-12-07） -->
    <i class="beam" :key="'b' + (fx ? fx.key : 0)" :class="{ dim: fx }" /><i class="axis" />
    <!-- 报警时刻（④）：顶光转暗红，4.4 秒后退回冷青 -->
    <i v-if="fx" :key="'r' + fx.key" class="beam red" />

    <!-- bare（登录页用）：只留标题和日期时钟，不显示数据更新时间、声音 -->
    <div class="side left">
      <template v-if="!bare">
      <span v-if="mock" class="demo">演示数据</span>
      <!-- 数据新鲜度（A5，第十二轮第 6 题 1）：全部正常时和原来一样（绿点）；刚开机载入时青点慢闪；有库滞后 / 中断、或和后端连不上时，
           点变成靛紫空心脉冲，时间后面挂一个靛紫虚线胶囊（悬停列出各库的实时、报警、曲线），全恢复了就收起 -->
      <!-- 各库详情卡挂在"数据更新"和胶囊两处的悬停下（第十三轮 #14：全都正常时也能看，对账久未成功的灰注才看得到） -->
      <span class="dqbox" :tabindex="dbs.length ? 0 : null">
        <span class="upd" :class="dotCls" :title="`每 ${refreshSeconds} 秒自动刷新，悬停查看各库连接状态`"><i class="dot" />数据更新 <b class="num">{{ updateTime ? updateTime.slice(11) : '--:--:--' }}</b></span>
        <span v-if="health && health.state === 'loading' && !link" class="loading">{{ health.text }}</span>
        <span v-else-if="health && !link" class="dq">{{ health.text }}</span>
        <span v-if="dbs.length" class="dcard">
          <span v-for="d in dbs" :key="d.key" class="db" :class="d.state">
            <b>{{ restricted ? '数据' : d.name }}</b>
            <span class="r"><i>实时</i><em :class="d.rt">{{ d.rtText }}</em></span>
            <span class="r"><i>报警</i><em :class="d.al">{{ d.alText }}</em></span>
            <span class="r"><i>曲线</i><em :class="d.stats === 'ok' ? 'ok' : d.stats === 'loading' ? 'loading' : 'stale'">{{ d.statsText }}</em></span>
            <!-- 对账久没成功：只在这个库别的都正常时提一句（库已经断了就不用再说） -->
            <span v-if="d.recon && d.state === 'ok'" class="r note">报警对账久未成功（不影响页面上的数）</span>
          </span>
          <span class="foot">每 {{ refreshSeconds }} 秒自动刷新 · 时间按平台时钟 · 滞后 90 秒起、中断 5 分钟起</span>
        </span>
      </span>
      <!-- 账号（A1a）：放左边——右边日期、时钟、声音提示已经快挤到标题了。点开看账号、退出登录 -->
      <span v-if="user" ref="acctEl" class="acct">
        <button class="who" :class="{ open: menu }" :title="'当前账号：' + user.username" @click="menu = !menu">
          <svg viewBox="0 0 24 24"><circle cx="12" cy="8.5" r="3.6" /><path d="M5 20c0-3.9 3.1-7 7-7s7 3.1 7 7" /></svg>{{ user.displayName }}<i class="caret" />
        </button>
        <Transition name="menu">
          <span v-if="menu" class="menu" role="menu">
            <span class="mrow"><b>{{ user.username }}</b>　{{ user.roleLabel }} · {{ user.scope === 'ALL' ? '全部矿井' : user.mines.length + ' 座矿井' }}</span>
            <button class="mitem" role="menuitem" @click="menu = false; $emit('start-tour')">操作引导（30秒上手）</button>
            <button class="out" role="menuitem" @click="menu = false; $emit('logout')">退出登录</button>
          </span>
        </Transition>
      </span>
      <!-- 下钻快捷入口：报警中心 / 风机同停 / 每日简报（深空青微光风格，与账号区自然衔接） -->
      <span class="nav-acts" data-tour="nav">
        <button type="button" class="nav-btn" :class="{ hot: deckOpen && liveAlarmsCount > 0 }" title="打开全集团报警中心与统计分析" @click="$emit('open-alarms')">
          <i v-if="deckOpen && liveAlarmsCount > 0" class="al-dot" />报警中心
        </button>
        <button
          type="button"
          class="nav-btn"
          :class="{ hot: liveDualStopCount > 0, warm: liveDualStopCount === 0 && recentDualStopCount > 0 }"
          title="查看全集团 55 组主备局扇/主扇实时状态与同停记录"
          @click="$emit('open-fans')"
        >
          <i v-if="liveDualStopCount > 0" class="al-dot" />风机同停<b v-if="liveDualStopCount > 0" class="nav-cnt num">{{ liveDualStopCount }}</b><b v-else-if="recentDualStopCount > 0" class="nav-cnt recent num">{{ recentDualStopCount }}</b>
        </button>
        <button type="button" class="nav-btn" title="查看每日 07:30 安全简报" @click="$emit('open-brief')">
          每日简报<i v-if="briefUnread" class="un-dot" />
        </button>
      </span>
      </template>
    </div>

    <div class="title">
      <h1>徐矿集团安全监控智能管理平台</h1>
    </div>

    <div class="side right">
      <span class="date">{{ dateText }}</span>
      <b class="time num">{{ timeText }}</b>
      <!-- 声音（2026-12-09）：有超限在响时给"静音 10 分钟"；都静音着时写还剩几分钟；总开关关着又有超限，开关变红；浏览器还不让出声时提示点一下 -->
      <template v-if="!bare">
      <span v-if="sound && !audioReady" class="hint">点一下页面才能出声</span>
      <!-- 还没解锁时本来就没出声，不放"静音"（第七轮评审） -->
      <button v-if="sound && audioReady && ringing" class="mute" title="当前在响的气体报警静音 10 分钟，期间新来的照常响" @click="$emit('snooze')">静音 10 分钟</button>
      <span v-else-if="sound && snoozeLeft" class="muted">静音中 · {{ Math.ceil(snoozeLeft / 60000) }} 分后恢复</span>
      <button class="btn" :class="{ on: sound, warn: !sound && (ringing || snoozeLeft) }" :title="!sound && (ringing || snoozeLeft) ? '有甲烷 / CO 报警没结束，声音关着' : sound && !voiceReady ? '这台电脑没有中文语音，报警时只响提示音、不念' : sound ? '语音：' + voiceName() : ''" @click="$emit('toggle-sound')">{{ sound ? '声音 开' : '声音 关' }}</button>
      <span v-if="!hideTourBtn" class="tour-wrap">
        <button
          type="button"
          class="tour-q"
          :class="{ fresh: tourBubble }"
          title="操作引导（30 秒看懂大屏功能）"
          aria-label="操作引导"
          @click="$emit('start-tour')"
        >?</button>
        <Transition name="menu">
          <div v-if="tourBubble" class="tour-bub" role="status">
            <div class="tb-t">首次使用？30 秒看懂大屏交互</div>
            <div class="tb-acts">
              <button type="button" class="tb-go" @click="$emit('start-tour')">开始引导</button>
              <button type="button" class="tb-ok" @click="$emit('dismiss-tour-bubble', { hideBtn: false })">我已熟练</button>
              <button type="button" class="tb-x" title="关闭提示" @click="$emit('dismiss-tour-bubble', { hideBtn: false })">×</button>
            </div>
          </div>
        </Transition>
      </span>
      </template>
    </div>
  </header>
</template>

<script setup>
import { computed, ref, watch, onBeforeUnmount } from 'vue'
import { useNow } from '../../composables/useNow'
import { voiceName } from '../../utils/sound'

const props = defineProps({
  mock: Boolean, sound: Boolean, bare: Boolean, updateTime: String, refreshSeconds: Number, fx: { type: Object, default: null },
  ringing: { type: Number, default: 0 }, // 在响的超限条数
  snoozeLeft: { type: Number, default: 0 }, // 都静音着时还剩多久（毫秒）
  audioReady: { type: Boolean, default: true },
  voiceReady: { type: Boolean, default: true }, // 这台电脑有没有中文语音（没有就只响提示音）
  user: { type: Object, default: null }, // 登录的账号（/api/auth/me 的 user）；没有就不显示
  health: { type: Object, default: null }, // 数据新鲜度总入口（useDataHealth 的 top）：全部正常是 null
  dbs: { type: Array, default: () => [] }, // 各库的状态（详情卡）
  restricted: Boolean, // 受限账号：不写库名
  link: { type: Object, default: null }, // 和后端连不上
  deckOpen: Boolean, // 指挥舱浮层打开中
  briefUnread: Boolean, // 今日简报尚未阅读：轻呼吸青点提醒
  liveAlarmsCount: { type: Number, default: 0 }, // 进行中报警数（浮层内红点提醒）
  liveDualStopCount: { type: Number, default: 0 }, // 当前正在同停的风机组数（红点常亮）
  recentDualStopCount: { type: Number, default: 0 }, // 近 24h 内发生过的风机同停条数
  tourBubble: Boolean, // 首次登录 10 秒温和提示气泡
  hideTourBtn: Boolean, // 熟练用户隐藏顶栏 ? 按钮
})
defineEmits(['toggle-sound', 'snooze', 'logout', 'open-alarms', 'open-fans', 'open-brief', 'start-tour', 'dismiss-tour-bubble'])

// 账号菜单：点外面、按 Esc 收起
const menu = ref(false)
const acctEl = ref(null)
const close = (e) => {
  if (e.type === 'keydown' ? e.key === 'Escape' : !acctEl.value?.contains(e.target)) menu.value = false
}
watch(menu, (open) => {
  const act = open ? 'addEventListener' : 'removeEventListener'
  window[act]('pointerdown', close, true)
  window[act]('keydown', close, true)
})
onBeforeUnmount(() => {
  window.removeEventListener('pointerdown', close, true)
  window.removeEventListener('keydown', close, true)
})

const dotCls = computed(() => (props.link || (props.health && props.health.state !== 'loading') ? 'bad' : props.health ? 'loading' : ''))

const now = useNow()
const p = (n) => String(n).padStart(2, '0')
const WEEK = '日一二三四五六'
const dateText = computed(() => {
  const d = new Date(now.value)
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} 星期${WEEK[d.getDay()]}`
})
const timeText = computed(() => {
  const d = new Date(now.value)
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
})
</script>

<style scoped>
.top {
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  height: 64px;
  z-index: 4;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 36px;
}
.beam {
  position: absolute;
  left: 50%;
  top: -30px;
  width: 560px;
  height: 120px;
  transform: translateX(-50%);
  pointer-events: none;
  background: radial-gradient(ellipse 50% 50% at 50% 40%, rgba(56, 196, 255, 0.28), rgba(56, 196, 255, 0) 100%);
}
.axis {
  position: absolute;
  left: 50%;
  top: 58px;
  width: 1100px;
  height: 1px;
  transform: translateX(-50%);
  pointer-events: none;
  background: linear-gradient(90deg, rgba(120, 220, 255, 0), rgba(200, 245, 255, 0.75) 50%, rgba(120, 220, 255, 0));
}
/* 报警时刻：顶光 0.4 秒转暗红，停到 4.4 秒，0.8 秒退回冷青（和四边红晕同一个节奏） */
.beam.dim { animation: beamDim 5.2s ease-in-out both; }
@keyframes beamDim { 0% { opacity: 1; } 8% { opacity: 0.1; } 85% { opacity: 0.1; } 100% { opacity: 1; } }
.beam.red {
  opacity: 0;
  background: radial-gradient(ellipse 50% 50% at 50% 40%, rgba(255, 61, 87, 0.34), rgba(255, 61, 87, 0) 100%);
  animation: beamRed 5.2s ease-in-out both;
}
@keyframes beamRed { 0% { opacity: 0; } 8% { opacity: 1; } 85% { opacity: 1; } 100% { opacity: 0; } }
.title {
  position: absolute;
  left: 50%;
  top: 8px;
  transform: translateX(-50%);
  width: 660px;
  text-align: center;
  pointer-events: none;
  z-index: 1;
}
h1 {
  font-family: var(--title);
  font-weight: normal;
  font-size: 36px;
  line-height: 44px;
  letter-spacing: 8px;
  padding-left: 8px;
  background: linear-gradient(180deg, #ffffff 40%, #d8f3ff 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
  filter: drop-shadow(0 2px 4px rgba(0, 10, 30, 0.8));
}
.side { position: relative; z-index: 2; display: flex; align-items: center; gap: 14px; font-size: 14px; color: #8fb0d2; }
.side.left { gap: 10px; }
/* "演示数据"保留框：那是声明，要看得见 */
.demo {
  padding: 2px 10px;
  border: 1px solid rgba(160, 190, 220, 0.4);
  color: #a9c2dc;
  font-size: 13px;
  letter-spacing: 2px;
}
.dqbox { position: relative; display: flex; align-items: center; gap: 14px; outline: none; }
.upd { display: flex; align-items: center; gap: 6px; cursor: default; }
.upd b { color: #d8ecff; font-weight: 500; font-size: 16px; }
.dot { width: 7px; height: 7px; border-radius: 50%; background: #3ee8a0; box-shadow: 0 0 6px #3ee8a0; }
/* 数据新鲜度（A5）：载入中青点慢闪；滞后 / 中断、连不上后端：靛紫空心脉冲 */
.upd.loading .dot { background: var(--cyan); box-shadow: 0 0 6px var(--cyan); animation: blink 1.6s ease-in-out infinite; }
.upd.bad .dot { width: 9px; height: 9px; background: transparent; border: 1.5px solid var(--data); box-shadow: none; animation: dpulse 1.6s ease-in-out infinite; }
.upd.bad b { color: var(--data-light); }
@keyframes blink { 50% { opacity: 0.3; } }
@keyframes dpulse { 50% { box-shadow: 0 0 0 4px rgba(149, 158, 255, 0.2); opacity: 0.6; } }
.loading { color: #9fe9ff; font-size: 13px; }
.dq {
  padding: 1px 10px;
  font-size: 13px;
  letter-spacing: 1px;
  white-space: nowrap;
  color: var(--data-light);
  background: rgba(18, 22, 52, 0.7);
  border: 1px dashed var(--data-border);
  border-radius: 10px;
  cursor: default;
  outline: none;
}
.dcard {
  display: none;
  position: absolute;
  left: 0;
  top: calc(100% + 8px);
  z-index: 30;
  min-width: 250px;
  padding: 10px 14px 8px;
  flex-direction: column;
  gap: 8px;
  letter-spacing: 0;
  color: #cfe0f4;
  background: rgba(10, 14, 36, 0.96);
  border: 1px solid var(--data-border);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.5);
  cursor: default;
}
.dqbox:hover .dcard, .dqbox:focus .dcard { display: flex; }
.db { display: flex; flex-direction: column; gap: 2px; }
.db b { font-size: 14px; font-weight: 500; color: #eaf4ff; }
.db .r { display: flex; justify-content: space-between; gap: 16px; font-size: 13px; }
.db .r i { font-style: normal; color: #7f9cbd; }
.db .r em { font-style: normal; color: #9fe9ff; }
.db .r em.stale, .db .r em.down { color: var(--data-light); }
.db .r em.loading { color: #9fe9ff; }
.db .r.note { color: #7d8ba0; font-size: 12px; }
.dcard .foot { padding-top: 6px; border-top: 1px solid rgba(149, 158, 255, 0.2); font-size: 12px; color: #6f7fa0; }
.time { font-size: 28px; font-weight: 500; color: #f4faff; letter-spacing: 1px; }
.btn {
  margin-left: 6px;
  padding: 3px 0;
  font-size: 13px;
  color: #7f9cbd;
  background: transparent;
  border: none;
  cursor: pointer;
  font-family: inherit;
}
.btn::before { content: '◇ '; color: #4fd8ff; }
.btn.on { color: #dff8ff; }
.btn.on::before { content: '◆ '; }
.btn.warn { color: #ff8a99; }
.btn.warn::before { color: #ff4d64; }
.hint { font-size: 13px; color: #ffb066; animation: hintPulse 1.6s ease-in-out infinite; }
@keyframes hintPulse { 50% { opacity: 0.45; } }
/* 半透红底 + 细边，和实时报警卡、横幅一个样子（第七轮评审：原来实心粉块太跳） */
.mute { padding: 2px 8px; font-size: 13px; font-family: inherit; color: #ffd6dc; background: rgba(255, 61, 87, 0.24); border: 1px solid rgba(255, 107, 127, 0.75); border-radius: 2px; cursor: pointer; }
.mute:hover { background: rgba(255, 61, 87, 0.36); color: #fff; }
.muted { font-size: 13px; color: #c9a0a8; }

/* 账号：和"数据更新"同一档的小字，不抢眼；点开是一张和浮框同风格的小卡 */
.acct { position: relative; margin-left: 4px; }
.who {
  display: flex; align-items: center; gap: 6px; padding: 2px 8px 2px 6px;
  font: inherit; font-size: 13px; color: #8fb0d2; background: transparent; border: 1px solid transparent; border-radius: 2px; cursor: pointer;
  transition: color 0.2s, border-color 0.2s, background 0.2s;
}
.who svg { width: 15px; height: 15px; fill: none; stroke: #4fd8ff; stroke-width: 1.6; }
.who:hover, .who.open { color: #dff8ff; border-color: rgba(79, 216, 255, 0.35); background: rgba(10, 40, 80, 0.35); }
.caret { width: 0; height: 0; margin-left: 2px; border: 4px solid transparent; border-top-color: currentColor; transform: translateY(2px); opacity: 0.7; }
.who.open .caret { transform: translateY(-2px) rotate(180deg); }
.menu {
  position: absolute; left: 0; top: calc(100% + 8px); z-index: 30; display: flex; flex-direction: column; gap: 8px; min-width: 230px; padding: 12px 14px;
  background: rgba(4, 16, 36, 0.94); border: 1px solid rgba(79, 216, 255, 0.35);
  box-shadow: 0 8px 28px rgba(0, 0, 0, 0.5), 0 0 18px rgba(34, 180, 255, 0.12); white-space: nowrap;
}
.menu::before { content: ''; position: absolute; left: 0; right: 0; top: -1px; height: 1px; background: linear-gradient(90deg, rgba(120, 220, 255, 0), rgba(200, 245, 255, 0.9) 50%, rgba(120, 220, 255, 0)); }
.mrow { font-size: 13px; color: #a9c2dc; }
.mrow b { color: #eaf6ff; font-weight: 500; }
.mrow.dim { color: #7b9abb; }
.mitem {
  height: 30px;
  padding: 0 10px;
  text-align: left;
  font: inherit;
  font-size: 13px;
  color: #cfe9ff;
  background: rgba(16, 48, 88, 0.42);
  border: 1px solid rgba(79, 216, 255, 0.3);
  border-radius: 2px;
  cursor: pointer;
}
.mitem:hover { background: rgba(24, 72, 128, 0.65); border-color: rgba(79, 216, 255, 0.65); color: #ffffff; }
.out {
  margin-top: 2px; height: 32px; font: inherit; font-size: 14px; letter-spacing: 2px; color: #ffd6dc; cursor: pointer;
  background: rgba(255, 61, 87, 0.14); border: 1px solid rgba(255, 107, 127, 0.55); border-radius: 2px;
}
.out:hover { background: rgba(255, 61, 87, 0.28); color: #fff; }
.menu-enter-active, .menu-leave-active { transition: opacity 0.15s, transform 0.15s; }
.menu-enter-from, .menu-leave-to { opacity: 0; transform: translateY(-4px); }

/* 顶栏下钻入口：报警中心 / 风机同停 / 每日简报 */
.nav-acts { display: inline-flex; align-items: center; gap: 6px; margin-left: 2px; }
.nav-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  font-family: inherit;
  font-size: 13px;
  color: #a9cce8;
  background: rgba(10, 34, 68, 0.42);
  border: 1px solid rgba(79, 216, 255, 0.28);
  border-radius: 2px;
  cursor: pointer;
  white-space: nowrap;
  transition: color 0.18s, border-color 0.18s, background 0.18s, box-shadow 0.18s;
}
.nav-btn:hover {
  color: #ffffff;
  border-color: rgba(79, 216, 255, 0.72);
  background: rgba(20, 62, 114, 0.65);
  box-shadow: 0 0 12px rgba(34, 228, 255, 0.22);
}
.nav-btn.hot { border-color: rgba(255, 80, 102, 0.78); color: #ffd6dc; background: rgba(88, 18, 34, 0.52); }
.nav-btn.warm { border-color: rgba(255, 166, 77, 0.56); color: #ffe1bd; }
.nav-cnt {
  padding: 0 4px;
  font-size: 11px;
  line-height: 15px;
  font-weight: 600;
  color: #fff;
  background: rgba(255, 61, 87, 0.78);
  border-radius: 8px;
}
.nav-cnt.recent {
  color: #ffe3c2;
  background: rgba(255, 154, 46, 0.34);
  border: 1px solid rgba(255, 154, 46, 0.55);
}
.al-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #ff3d57;
  box-shadow: 0 0 7px #ff3d57;
  animation: navPulse 1.4s ease-in-out infinite;
}
.un-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #22e4ff;
  box-shadow: 0 0 7px #22e4ff;
  animation: navPulse 2.2s ease-in-out infinite;
}
@keyframes navPulse { 50% { opacity: 0.35; } }

/* 右上角极简操作引导 ? 图标（熟练后零打扰，首次访问 10 秒轻气泡） */
.tour-wrap { position: relative; display: inline-flex; align-items: center; }
.tour-q {
  width: 22px;
  height: 22px;
  padding: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-family: var(--num);
  font-size: 13px;
  font-weight: 600;
  color: #8fb0d2;
  background: rgba(10, 34, 68, 0.34);
  border: 1px solid rgba(79, 216, 255, 0.3);
  border-radius: 50%;
  cursor: pointer;
  opacity: 0.72;
  transition: opacity 0.18s, color 0.18s, border-color 0.18s, background 0.18s, box-shadow 0.18s;
}
.tour-q:hover,
.tour-q.fresh {
  opacity: 1;
  color: #dff8ff;
  border-color: rgba(79, 216, 255, 0.75);
  background: rgba(20, 62, 114, 0.62);
  box-shadow: 0 0 10px rgba(34, 228, 255, 0.28);
}
.tour-bub {
  position: absolute;
  right: 0;
  top: calc(100% + 10px);
  z-index: 30;
  width: 232px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  background: rgba(5, 18, 42, 0.96);
  border: 1px solid rgba(79, 216, 255, 0.52);
  border-radius: 3px;
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.62), 0 0 16px rgba(34, 228, 255, 0.16);
}
.tour-bub::before {
  content: '';
  position: absolute;
  right: 7px;
  top: -5px;
  width: 8px;
  height: 8px;
  background: rgba(5, 18, 42, 0.96);
  border-left: 1px solid rgba(79, 216, 255, 0.52);
  border-top: 1px solid rgba(79, 216, 255, 0.52);
  transform: rotate(45deg);
}
.tb-t { font-size: 13px; color: #e4f3ff; line-height: 1.4; }
.tb-acts { display: flex; align-items: center; gap: 6px; }
.tb-go {
  height: 24px;
  padding: 0 10px;
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  color: #031324;
  background: linear-gradient(135deg, #4beeff, #1ac7f5);
  border: 1px solid #6df2ff;
  border-radius: 2px;
  cursor: pointer;
}
.tb-go:hover { filter: brightness(1.08); }
.tb-ok {
  height: 24px;
  padding: 0 8px;
  font-family: inherit;
  font-size: 12px;
  color: #a9cce8;
  background: rgba(12, 34, 68, 0.6);
  border: 1px solid rgba(79, 216, 255, 0.28);
  border-radius: 2px;
  cursor: pointer;
}
.tb-ok:hover { color: #ffffff; border-color: rgba(79, 216, 255, 0.62); }
.tb-x {
  margin-left: auto;
  width: 22px;
  height: 22px;
  padding: 0;
  border: none;
  background: none;
  color: #7f9cbd;
  font-size: 16px;
  line-height: 1;
  cursor: pointer;
}
.tb-x:hover { color: #ffffff; }
</style>
