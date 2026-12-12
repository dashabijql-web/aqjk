<template>
  <section class="overview" role="dialog" :aria-label="target ? `测点历史 · ${target.address}` : center ? '报警中心' : `${mine.name}单矿概览`">
    <header v-if="target || center" class="trail">
      <button @click="$emit('close')">全国大屏</button> /
      <button v-if="center && target" @click="$emit('back')">报警中心</button>
      <strong v-else-if="center">报警中心</strong>
      <button v-else @click="$emit('overview')">{{ mine.fullName }}</button>
      <template v-if="pointsKind !== null"> / <button @click="$emit('back')">全矿测点</button></template><template v-if="target"> / <strong>{{ target.address || '测点历史' }}</strong></template>
      <button class="prev" @click="$emit(target ? 'back' : 'close')">‹ 返回</button>
      <button ref="closeBtn" class="close" :aria-label="target ? '关闭测点历史' : '关闭报警中心'" @click="$emit('close')">×</button>
    </header>
    <header v-else>
      <button class="back" @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m11 5-7 7 7 7m-7-7h16" /></svg>全国大屏</button>
      <nav aria-label="切换矿井">
        <button v-for="m in data.mines" :key="m.code" :aria-pressed="m.code === mine.code" @click="$emit('change', m.code)">
          <i class="dot" :class="link || m.dq ? 'unknown' : m.status" />{{ m.name }}
        </button>
      </nav>
      <button ref="closeBtn" class="close" aria-label="关闭单矿概览" @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m5 5 14 14M5 19 19 5" /></svg></button>
    </header>

    <PointHistory v-if="target" :key="target.key" :target="target" :mine="mine" :data="data" :link="link" :mock="mock" @lost="$emit('lost',$event)" />
    <AlarmCenter v-if="center" v-show="!target" :paused="!!target" :mode="center" :data="data" :link="link" :mock="mock"
      @history="$emit('alarm', $event)" @lost="$emit('lost', $event)" />
    <MineOverview v-else :target="target" :mock="mock" :points-kind="pointsKind" :mine="mine" :data="data" :link="link" :db="db"
      @alarm="$emit('alarm', $event)" @history="$emit('history', $event)" @points="$emit('points', $event)" @lost="$emit('lost', $event)" />
  </section>
</template>
<script setup>
import { onMounted, ref } from 'vue'
import PointHistory from './PointHistory.vue'
import MineOverview from './MineOverview.vue'
import AlarmCenter from './AlarmCenter.vue'
defineProps({ target: Object, mock: Boolean, mine: Object, data: Object, db: Object, link: Object,
  center: String, pointsKind: { type: String, default: null } })
defineEmits(['change', 'close', 'points', 'lost', 'history', 'alarm', 'back', 'overview'])
const closeBtn = ref(null)
onMounted(() => closeBtn.value.focus({ preventScroll: true }))
</script>
<style scoped>
.overview {
  position: absolute; inset: 78px 48px 34px; z-index: 4;
  display: grid; grid-template: 58px minmax(0, 1fr) / minmax(0, 1fr) 547px; gap: 24px 50px;
  color: #daebff; font-size: 18px; background: rgba(6,15,28,.95); box-shadow: 0 0 24px #0268a41a; outline: 1px solid #173856; padding: 0 16px 8px;
}
header, nav, button, .region, .coverage, .counts, .event-head, .event-body, .empty { display: flex; align-items: center; }
button { color: #acc4e1; cursor: pointer; font: inherit; border: 0; background: none; justify-content: center; gap: 11px; }
button:hover { color: #fff; background: #0d2640; }
button:focus-visible { outline: 2px solid var(--cyan); outline-offset: -2px; }
svg:not(.sensor) { width: 23px; height: 23px; fill: none; stroke: currentColor; stroke-width: 1.8; stroke-linejoin: round; }
header { grid-column: 1/-1; border-bottom: 1px solid #214261; }
.back { padding: 0 26px 0 4px; color: #c6e7fc; border-right: 1px solid #325374; }
.back svg { color: var(--cyan); }
.close { width: 52px; height: 45px; }
nav { flex: 1; height: 100%; padding: 0 32px; }
nav button { height: 100%; flex: 1; max-width: 178px; letter-spacing: 1px; font-size: 19px; }
nav button[aria-pressed=true] { color: #8ceeff; background: linear-gradient(0deg, #1296db38, transparent); box-shadow: inset 0 -3px #45e8ff; font-weight: 600; }
.dot { display: inline-block; width: 7px; height: 7px; background: currentColor; border-radius: 50%; box-shadow: 0 0 10px currentColor; }
.normal { color: #46dbde; } .alarm { color: #ff637a; } .fault, .warn { color: #ffb261; }
.offline, .muted { color: #839ab6; } .unknown { color: var(--data-light); } .dim { opacity: .65; }
.trail { gap: 13px; color:#6188ad; }
.trail button,.trail strong { padding: 7px 12px; font-size:19px; }.trail strong {color:#dcf4ff}.trail .prev {margin-left:auto;color:#75eafa}.trail .close {font-size:29px}
.trail strong { max-width: 950px; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
</style>
