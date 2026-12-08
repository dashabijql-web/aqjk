<template>
  <header class="top">
    <!-- 不画几何线框：一束顶光托起标题，下面一条中心亮、两头渐隐的水平光轴（第二轮评审后用户选「深空顶光」，2026-12-07） -->
    <i class="beam" :key="'b' + (fx ? fx.key : 0)" :class="{ dim: fx && fx.style !== 3 }" /><i class="axis" />
    <!-- 报警时刻（④）：方案 1、2 顶光转暗红 4.4 秒后退回；方案 3 光轴转红、从中间往两头各扫两道红光 -->
    <i v-if="fx && fx.style !== 3" :key="'r' + fx.key" class="beam red" />
    <i v-if="fx && fx.style === 3" :key="'s' + fx.key" class="axis red"><b class="l" /><b class="r" /></i>

    <div class="side left">
      <span v-if="mock" class="demo">演示数据</span>
      <span class="upd"><i class="dot" />数据更新 <b class="num">{{ updateTime ? updateTime.slice(11) : '--:--:--' }}</b> · 每 {{ refreshSeconds }} 秒刷新</span>
    </div>

    <div class="title">
      <h1>徐矿集团安全监控联网平台</h1>
    </div>

    <div class="side right">
      <span class="date">{{ dateText }}</span>
      <b class="time num">{{ timeText }}</b>
      <button class="btn" :class="{ on: sound }" @click="$emit('toggle-sound')">{{ sound ? '声音 开' : '声音 关' }}</button>
    </div>
  </header>
</template>

<script setup>
import { computed } from 'vue'
import { useNow } from '../../composables/useNow'

defineProps({ mock: Boolean, sound: Boolean, updateTime: String, refreshSeconds: Number, fx: { type: Object, default: null } })
defineEmits(['toggle-sound'])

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
/* 方案 3：光轴转正红 3.6 秒，两道红光从中间往两头扫（扫两遍） */
.axis.red {
  overflow: visible;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0), rgba(255, 120, 135, 0.95) 50%, rgba(255, 61, 87, 0));
  animation: axisRed 3.6s ease-in-out both;
}
@keyframes axisRed { 0% { opacity: 0; } 8% { opacity: 1; } 80% { opacity: 1; } 100% { opacity: 0; } }
.axis.red b {
  position: absolute;
  top: -1px;
  left: 50%;
  width: 160px;
  height: 3px;
  margin-left: -80px;
  border-radius: 2px;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0), #ffd0d6 50%, rgba(255, 61, 87, 0));
  box-shadow: 0 0 10px rgba(255, 61, 87, 0.9);
  opacity: 0;
  animation: 1.8s cubic-bezier(0.3, 0, 0.6, 1) 2 both;
}
.axis.red b.l { animation-name: sweepL; }
.axis.red b.r { animation-name: sweepR; }
@keyframes sweepL { 0% { transform: translateX(0); opacity: 0; } 15% { opacity: 1; } 100% { transform: translateX(-520px); opacity: 0; } }
@keyframes sweepR { 0% { transform: translateX(0); opacity: 0; } 15% { opacity: 1; } 100% { transform: translateX(520px); opacity: 0; } }
.title {
  position: absolute;
  left: 50%;
  top: 8px;
  transform: translateX(-50%);
  width: 900px;
  text-align: center;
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
.side { display: flex; align-items: center; gap: 14px; font-size: 14px; color: #8fb0d2; }
/* "演示数据"保留框：那是声明，要看得见 */
.demo {
  padding: 2px 10px;
  border: 1px solid rgba(160, 190, 220, 0.4);
  color: #a9c2dc;
  font-size: 13px;
  letter-spacing: 2px;
}
.upd { display: flex; align-items: center; gap: 6px; }
.upd b { color: #d8ecff; font-weight: 500; font-size: 16px; }
.dot { width: 7px; height: 7px; border-radius: 50%; background: #3ee8a0; box-shadow: 0 0 6px #3ee8a0; }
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
</style>
