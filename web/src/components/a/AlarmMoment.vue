<template>
  <!-- 报警时刻（④）：只给井下甲烷、CO 的超限、断电、馈电异常（断电、馈电异常 12-10 用户定加上）。四边红晕 + 顶部横幅；地图、顶光、名册、实时报警的联动在各自组件里，按 fx.key 重放。
       三种做法录屏对比后定了「顶光红晕 + 细边横幅」（2026-12-09，第四轮评审 Claude 和 Gemini 都选它；录屏在 docs/报警时刻/） -->
  <div class="am">
    <i v-if="fx" :key="fx.key" class="edge" :class="{ light: fx.light }" />

    <Transition name="bn">
      <div v-if="moment && alarm" :key="moment.key" class="banner" @mouseenter="$emit('hover', true)" @mouseleave="$emit('hover', false)">
        <!-- 断电、馈电异常也出（12-10 用户定）：小标按真实类型写，一起报的连着写"甲烷超限·断电"（第十二轮 #21） -->
        <span class="chip">{{ gasName }}{{ typeText(alarm) }}</span>
        <span class="mine">{{ alarm.mineName }}</span>
        <span class="addr" :title="alarm.address">{{ place }}</span>
        <!-- 没有读数、报警值是空的或 0：不写，免得出现孤零零的"%""报警值 %" -->
        <span v-if="typeof alarm.value === 'number'" class="val"><b class="num">{{ alarm.value }}</b>{{ unit }}</span>
        <span class="lim"><template v-if="alarm.alarmValue > 0">报警值 <b class="num">{{ alarm.alarmValue }}</b>{{ unit }}<i class="sep">·</i></template><span class="t num">{{ hhmmss(alarm.start) }}</span></span>
        <!-- 只写数，矿名放悬停：长地址 + 几个按钮一起出现时横幅会超过两翼之间的宽度（第七轮评审） -->
        <button v-if="others.length" class="cap" :title="others.map((a) => a.mineName + ' ' + a.address).join('\n')" @click="$emit('switch', others[0].id)">
          另有 {{ others.length }} 矿报警
        </button>
        <button v-if="muteable" class="mute" title="当前在响的气体报警静音 10 分钟，期间新来的照常响；到时还没恢复就接着响" @click="$emit('snooze')">静音 10 分钟</button>
        <button v-if="!moment.steal" class="loc" @click="$emit('locate')">定位查看</button>
        <button class="x" title="关闭" @click="$emit('close')">×</button>
      </div>
    </Transition>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { gasOf } from '../../config/dict'
import { typeText } from '../../utils/alarmText'
import { hhmmss } from '../../utils/format'

const props = defineProps({
  fx: { type: Object, default: null }, // { key, light }：这一次的效果（横幅退了它还留一会儿，让动画放完）
  moment: { type: Object, default: null }, // 横幅在不在、抢没抢镜头
  alarm: { type: Object, default: null }, // 横幅上那条报警（每次刷新带最新读数）
  others: { type: Array, default: () => [] },
  muteable: Boolean, // 这条在响：给"静音 10 分钟"
})
defineEmits(['close', 'locate', 'switch', 'hover', 'snooze'])

const gasName = computed(() => (props.alarm && gasOf(props.alarm) === 'co' ? 'CO' : '甲烷'))
const unit = computed(() => (props.alarm?.unit === '%CH4' ? '%' : props.alarm?.unit || ''))
// 测点位置名末尾常带着"一氧化碳""CO""甲烷"，前面的小标已经写了，去掉
const place = computed(() => (props.alarm?.address || '').replace(/(一氧化碳|CO|甲烷|激光甲烷)$/, ''))
</script>

<style scoped>
.am { position: absolute; inset: 0; pointer-events: none; z-index: 6; }

/* 四边红晕：呼吸两次（1.8 秒一次）后留一点余光，4.4 秒起 0.8 秒退掉。每秒远不到 3 次，大面积的红也只是慢慢明暗（WCAG 2.3.1） */
.edge {
  position: absolute;
  inset: 0;
  opacity: 0;
  box-shadow: inset 0 0 76px rgba(255, 45, 75, 0.44), inset 0 0 180px rgba(255, 45, 75, 0.16); /* 第四轮评审：比原来 64px/0.36 加强一档 */
  animation: edge 5.2s ease-in-out both;
}
@keyframes edge {
  0% { opacity: 0; }
  17.3% { opacity: 1; }
  34.6% { opacity: 0.3; }
  51.9% { opacity: 1; }
  69.2% { opacity: 0.45; }
  84.6% { opacity: 0.45; }
  100% { opacity: 0; }
}
/* 15 秒以后又来一条：只轻轻再呼吸一次 */
.edge.light { animation: edgeLight 2.6s ease-in-out both; }
@keyframes edgeLight {
  0% { opacity: 0; }
  35% { opacity: 0.7; }
  100% { opacity: 0; }
}

/* 横幅：KPI 副行（底边 y≈182）下面、地图北边的空档里；2D、3D 都量过（2026-12-08）。和地图标牌一样的「细边色条」 */
.banner {
  position: absolute;
  top: 194px;
  left: 50%;
  transform: translateX(-50%);
  display: flex;
  align-items: center;
  gap: 12px;
  white-space: nowrap;
  pointer-events: auto;
  background: rgba(38, 6, 14, 0.9);
  border: 1px solid rgba(255, 61, 87, 0.65);
  border-left: 3px solid #ff3d57;
  border-radius: 2px;
  box-shadow: 0 0 24px rgba(255, 61, 87, 0.25), 0 6px 24px rgba(0, 0, 0, 0.5);
  backdrop-filter: blur(6px);
  /* 内容多宽就多宽，最窄 580（原来 680，位置和读数之间空一大截；第四轮评审）。有"另有 N 矿超限""定位查看"时会更宽，两翼之间放得下 */
  height: 44px;
  min-width: 580px;
  padding: 0 8px 0 14px;
  max-width: 1040px; /* 两翼之间 1076px（第七轮评审） */
}

.chip {
  padding: 3px 8px;
  font-size: 14px;
  color: #ffd0d6;
  background: rgba(255, 61, 87, 0.28);
  border: 1px solid rgba(255, 61, 87, 0.6);
  border-radius: 2px;
}
.mine { font-family: var(--title); font-size: 20px; letter-spacing: 2px; color: #fff; }
.addr { flex: 0 1 220px; max-width: 220px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; font-size: 15px; color: #f2d9de; }
.val { margin-left: auto; font-size: 14px; color: #ff9aa8; }
.val b { font-family: var(--num); font-size: 28px; font-weight: 700; color: #ff6b7f; margin-right: 2px; text-shadow: 0 0 12px rgba(255, 61, 87, 0.55); }
.lim { font-size: 13px; color: #c9a0a8; }
.lim b { font-family: var(--num); font-size: 15px; font-weight: 500; color: #ffd0d6; }
.t { font-family: var(--num); font-size: 15px; color: #c9a0a8; }
.sep { font-style: normal; margin: 0 6px; color: #8a6870; }
button { font-family: inherit; cursor: pointer; background: transparent; border: none; }
.cap {
  padding: 3px 9px;
  font-size: 13px;
  color: #ffd0d6;
  border: 1px solid rgba(255, 61, 87, 0.45);
  border-radius: 12px;
  background: rgba(255, 61, 87, 0.12);
}
.cap:hover { background: rgba(255, 61, 87, 0.26); }
.loc { padding: 3px 9px; font-size: 13px; color: #021022; background: #ff8a99; border-radius: 2px; }
.mute { padding: 2px 8px; font-size: 13px; color: #ffb3bd; background: transparent; border: 1px solid rgba(255, 138, 153, 0.6); border-radius: 2px; }
.mute:hover { color: #fff; border-color: #ff8a99; }
.x { width: 26px; height: 26px; font-size: 20px; line-height: 24px; color: #c9a0a8; }
.x:hover { color: #fff; }

/* 进出：往下滑入 0.35 秒，往上滑出 0.45 秒 */
.bn-enter-active { transition: opacity 0.35s ease-out, transform 0.35s ease-out; }
.bn-leave-active { transition: opacity 0.45s ease-in, transform 0.45s ease-in; }
.bn-enter-from, .bn-leave-to { opacity: 0; transform: translate(-50%, -14px); }
</style>
