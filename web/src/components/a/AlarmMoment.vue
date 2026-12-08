<template>
  <!-- 报警时刻（④）：只给甲烷、CO 超限。四边红晕 + 顶部横幅；地图、顶光、名册、实时报警的联动在各自组件里，按 fx.key 重放。
       三种样子 ?alert=1/2/3（第三轮评审第一部分第 1 条），用户选定后删掉另外两种 -->
  <div class="am">
    <i v-if="fx && fx.style !== 3" :key="fx.key" class="edge" :class="{ light: fx.light }" />

    <Transition name="bn">
      <div v-if="moment && alarm" :key="moment.key" class="banner" :class="'s' + fx.style" @mouseenter="$emit('hover', true)" @mouseleave="$emit('hover', false)">
        <svg v-if="fx.style === 2" class="ico" viewBox="0 0 24 24"><path d="M12 3 L22 20 H2 Z" /><path d="M12 9 V14 M12 16.6 V17" /></svg>
        <span class="chip">{{ gasName }}超限</span>
        <span class="mine">{{ alarm.mineName }}</span>
        <span v-if="fx.style !== 3" class="addr" :title="alarm.address">{{ place }}</span>
        <span class="val"><b class="num">{{ alarm.value }}</b>{{ unit }}</span>
        <span class="lim">报警值 <b class="num">{{ alarm.alarmValue }}</b>{{ unit }}</span>
        <span class="t num">{{ hhmmss(alarm.start) }}</span>
        <button v-if="others.length" class="cap" :title="others.map((a) => a.mineName + ' ' + a.address).join('\n')" @click="$emit('switch', others[0].id)">
          另有 {{ others.length }} 矿超限（{{ others.map((a) => a.mineName).join('、') }}）
        </button>
        <button v-if="!moment.steal" class="loc" @click="$emit('locate')">定位查看</button>
        <button class="x" title="关闭" @click="$emit('close')">×</button>
      </div>
    </Transition>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { GAS_SENSOR } from '../../config/dict'
import { hhmmss } from '../../utils/format'

const props = defineProps({
  fx: { type: Object, default: null }, // { key, style, light }：这一次的效果（横幅退了它还留一会儿，让动画放完）
  moment: { type: Object, default: null }, // 横幅在不在、抢没抢镜头
  alarm: { type: Object, default: null }, // 横幅上那条报警（每次刷新带最新读数）
  others: { type: Array, default: () => [] },
})
defineEmits(['close', 'locate', 'switch', 'hover'])

const gasName = computed(() => (GAS_SENSOR[props.alarm?.sensorType] === 'co' ? 'CO' : '甲烷'))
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
  box-shadow: inset 0 0 64px rgba(255, 45, 75, 0.36), inset 0 0 180px rgba(255, 45, 75, 0.12);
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
}
.s1 { height: 44px; min-width: 680px; padding: 0 8px 0 14px; }
.s2 { height: 48px; min-width: 920px; padding: 0 10px 0 16px; justify-content: center; }
.s3 { height: 38px; min-width: 580px; padding: 0 6px 0 12px; gap: 10px; }

.chip {
  padding: 3px 8px;
  font-size: 14px;
  color: #ffd0d6;
  background: rgba(255, 61, 87, 0.28);
  border: 1px solid rgba(255, 61, 87, 0.6);
  border-radius: 2px;
}
.mine { font-family: var(--title); font-size: 20px; letter-spacing: 2px; color: #fff; }
.addr { max-width: 280px; overflow: hidden; text-overflow: ellipsis; font-size: 15px; color: #f2d9de; }
.val { margin-left: auto; font-size: 14px; color: #ff9aa8; }
.val b { font-family: var(--num); font-size: 28px; font-weight: 700; color: #ff6b7f; margin-right: 2px; text-shadow: 0 0 12px rgba(255, 61, 87, 0.55); }
.lim { font-size: 13px; color: #c9a0a8; }
.lim b { font-family: var(--num); font-size: 15px; font-weight: 500; color: #ffd0d6; }
.t { font-family: var(--num); font-size: 15px; color: #c9a0a8; }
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
.x { width: 26px; height: 26px; font-size: 20px; line-height: 24px; color: #c9a0a8; }
.x:hover { color: #fff; }

/* 方案 2「警示通带」：横幅更宽，两头各伸出一道渐隐的红光线，左边一个脉动的三角。
   光线只伸 70 像素：横幅 920 宽时两头离两翼（412、1488）只剩约 88 像素，再长会压到两翼的字上 */
.s2::before, .s2::after {
  content: '';
  position: absolute;
  top: 50%;
  width: 70px;
  height: 1px;
}
.s2::before { right: 100%; background: linear-gradient(90deg, rgba(255, 61, 87, 0), rgba(255, 90, 110, 0.9)); }
.s2::after { left: 100%; background: linear-gradient(270deg, rgba(255, 61, 87, 0), rgba(255, 90, 110, 0.9)); }
.s2 .mine { font-size: 22px; }
.s2 .val b { font-size: 30px; }
.ico { width: 24px; height: 24px; fill: none; stroke: #ff6b7f; stroke-width: 1.8; stroke-linejoin: round; stroke-linecap: round; filter: drop-shadow(0 0 6px rgba(255, 61, 87, 0.9)); animation: pulse 1.2s ease-in-out infinite; }
@keyframes pulse { 50% { opacity: 0.35; } }

/* 方案 3「极简」：窄横幅，不写位置（地图标牌临时展开读数） */
.s3 .mine { font-size: 18px; }
.s3 .val b { font-size: 24px; }

/* 进出：往下滑入 0.35 秒，往上滑出 0.45 秒 */
.bn-enter-active { transition: opacity 0.35s ease-out, transform 0.35s ease-out; }
.bn-leave-active { transition: opacity 0.45s ease-in, transform 0.45s ease-in; }
.bn-enter-from, .bn-leave-to { opacity: 0; transform: translate(-50%, -14px); }
</style>
