<template>
  <section ref="dialog" tabindex="-1" class="overview" role="dialog" :aria-label="fan ? '风机同停监控' : target ? `测点历史 · ${target.address}` : center ? '报警中心' : `${mine.name}单矿概览`">
    <header v-if="fan" class="trail"><button @click="$emit('close')">← 全国大屏</button><strong>风机同停监控</strong><button class="prev" @click="$emit('close')">返回</button></header>
    <header v-else-if="target || center" class="trail">
      <button @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m11 5-7 7 7 7m-7-7h16" /></svg>全国大屏</button><i/>
      <button v-if="center && target" @click="$emit('back')">报警中心</button>
      <button v-else-if="center && mine" @click="$emit('back-center')">报警中心</button>
      <strong v-else-if="center">报警中心</strong>
      <button v-else @click="$emit('overview')">{{ mine.fullName }}</button>
      <template v-if="pointsKind !== null"><i/><button @click="$emit('back')">全矿测点</button></template><template v-if="target"><i/><strong>测点历史</strong></template>
      <button class="prev" @click="$emit(target ? 'back' : center && mine ? 'back-center' : 'close')"><svg viewBox="0 0 24 24"><path d="m9 5-6 6 6 6m-6-6h12q6 0 6 8"/></svg>返回</button>
      <button class="close" :aria-label="target ? '关闭测点历史' : '关闭报警中心'" @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m5 5 14 14M5 19 19 5"/></svg></button>
    </header>
    <header v-else>
      <button class="back" @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m11 5-7 7 7 7m-7-7h16" /></svg>全国大屏</button>
      <nav aria-label="切换矿井">
        <button v-for="m in data.mines" :key="m.code" :aria-pressed="m.code === mine.code" @click="$emit('change', m.code)">
          <i class="dot" :class="link || m.dq ? 'unknown' : m.status" />{{ m.name }}
        </button>
      </nav>
      <button class="fan-shortcut" @click="$emit('fan')">主备风机 ›</button><button class="close" aria-label="关闭单矿概览" @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m5 5 14 14M5 19 19 5" /></svg></button>
    </header>

    <FanDualStop v-if="fan" :mock="mock" :mine="mine?.code" :region="mine?.region" :initial-kind="fanKind" @history="$emit('history',$event)" @lost="$emit('lost',$event)" />
    <PointHistory v-else-if="target" :key="target.key" :target="target" :mine="mine" :data="data" :link="link" :mock="mock" @lost="$emit('lost',$event)" />
    <AlarmCenter v-else-if="center" v-show="!target && !mine" :paused="!!target || !!mine" :mode="center" :hour-target="alarmHour" :data="data" :link="link" :mock="mock"
      @history="$emit('alarm', $event)" @mine="$emit('mine', $event)" @lost="$emit('lost', $event)" />
    <MineOverview v-else-if="!fan" :target="target" :mock="mock" :points-kind="pointsKind" :mine="mine" :data="data" :link="link" :db="db"
      @alarm="$emit('alarm', $event)" @history="$emit('history', $event)" @points="$emit('points', $event)" @lost="$emit('lost', $event)" />
  </section>
</template>
<script setup>
import { onMounted, ref } from 'vue'
import PointHistory from './PointHistory.vue'
import MineOverview from './MineOverview.vue'
import AlarmCenter from './AlarmCenter.vue'
import FanDualStop from './FanDualStop.vue'
defineProps({ target: Object, alarmHour: Object, mock: Boolean, mine: Object, data: Object, db: Object, link: Object, fan: Boolean, fanKind: { type: String, default: 'ALL' },
  center: String, pointsKind: { type: String, default: null } })
defineEmits(['change', 'close', 'points', 'lost', 'history', 'alarm', 'mine', 'back', 'back-center', 'overview', 'fan'])
const dialog = ref(null)
onMounted(() => dialog.value.focus({ preventScroll: true }))
</script>
<style scoped>
.overview {
  outline:none; position: absolute; inset: 66px 0 0; z-index: 4;
  display: grid; grid-template: 64px minmax(0, 1fr) / minmax(0, 1fr) 562px; gap: 22px 46px;
  color: #daebff; font-size: 18px; background: radial-gradient(ellipse at 38% 0%, #0a203b, transparent 53%), #030c1b;
  padding: 0 44px 24px; font-variant-numeric: tabular-nums;
  --rule: #19314b; --ink: #ecf6ff; --secondary: #96b3d0; --ice: #7be6ff;
}
header, nav, button { display: flex; align-items: center; }
button { color: #acc4e1; cursor: pointer; font: inherit; border: 0; background: none; justify-content: center; gap: 11px; }
button:hover { color: #fff; background: #0d2640; }
button:focus-visible { outline: 2px solid var(--cyan); outline-offset: -2px; }
svg:not(.sensor) { width: 23px; height: 23px; fill: none; stroke: currentColor; stroke-width: 1.8; stroke-linejoin: round; }
header { grid-column: 1/-1; border-block: 1px solid #183552; background:#071527; margin:0 -44px; padding:0 44px; }
.trail i { width:9px; height:9px; border:solid #42617e; border-width:1px 1px 0 0; transform:rotate(45deg); }
.overview :deep(:focus-visible) { outline:2px solid var(--ice); outline-offset:-2px; }
.overview :deep(button) { transition:background-color .16s, color .16s, box-shadow .16s; }
.overview :deep(button:enabled:active) { background-color:#18405e; }
.overview :deep(input), .overview :deep(select) { color-scheme:dark; accent-color:var(--ice); }
.back { padding: 0 26px 0 4px; color: #c6e7fc; border-right: 1px solid #325374; }
.back svg { color: var(--cyan); }
.close { width: 52px; height: 45px; }
nav { flex: 1; height: 100%; padding: 0 32px; }
nav button { position:relative; height: 100%; flex: 1; max-width: 178px; letter-spacing: 1px; font-size: 19px; }
nav button[aria-pressed=true] { color: #8ceeff; background: linear-gradient(0deg, #1296db38, transparent); box-shadow: inset 0 -2px #45e8ff; font-weight: 600; }
.dot { display: inline-block; width: 7px; height: 7px; background: currentColor; border-radius: 50%; box-shadow: 0 0 7px currentColor; }
.normal { color: #46dbde; } .alarm { color: #ff637a; } .fault, .warn { color: #ffb261; }
.offline, .muted { color: #839ab6; } .unknown { color: var(--data-light); } .dim { opacity: .65; }
.trail { gap: 13px; color:#6188ad; }
.trail button,.trail strong { padding: 7px 12px; font-size:19px; }.trail strong {color:#dcf4ff}.trail .prev {margin-left:auto;color:#75eafa}.trail .close {font-size:29px}
.trail strong { max-width: 950px; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
</style>
