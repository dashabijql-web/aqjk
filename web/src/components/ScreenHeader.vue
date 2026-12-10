<template>
  <header class="header">
    <svg class="frame" viewBox="0 0 1920 92" preserveAspectRatio="none">
      <defs>
        <linearGradient id="plate" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stop-color="#1a6fd0" stop-opacity="0.42" />
          <stop offset="1" stop-color="#0a2a5c" stop-opacity="0.08" />
        </linearGradient>
        <linearGradient id="edge" x1="0" y1="0" x2="1" y2="0">
          <stop offset="0" stop-color="#22e4ff" stop-opacity="0" />
          <stop offset="0.5" stop-color="#22e4ff" stop-opacity="1" />
          <stop offset="1" stop-color="#22e4ff" stop-opacity="0" />
        </linearGradient>
        <linearGradient id="wingL" x1="0" y1="0" x2="1" y2="0">
          <stop offset="0" stop-color="#22e4ff" stop-opacity="0.05" />
          <stop offset="1" stop-color="#22e4ff" stop-opacity="0.85" />
        </linearGradient>
        <linearGradient id="wingR" x1="1" y1="0" x2="0" y2="0">
          <stop offset="0" stop-color="#22e4ff" stop-opacity="0.05" />
          <stop offset="1" stop-color="#22e4ff" stop-opacity="0.85" />
        </linearGradient>
        <filter id="glow"><feGaussianBlur stdDeviation="2.4" /><feMerge><feMergeNode /><feMergeNode in="SourceGraphic" /></feMerge></filter>
      </defs>
      <!-- 中间主牌 -->
      <path d="M540 0 H1380 L1326 74 H594 Z" fill="url(#plate)" />
      <path d="M540 0 L594 74 H1326 L1380 0" fill="none" stroke="#22e4ff" stroke-opacity="0.7" stroke-width="1.6" filter="url(#glow)" />
      <path d="M760 74 H1160" stroke="url(#edge)" stroke-width="3" filter="url(#glow)" />
      <!-- 两翼 -->
      <path d="M16 62 H500 L530 74 H594" fill="none" stroke="url(#wingL)" stroke-width="1.4" />
      <path d="M1904 62 H1420 L1390 74 H1326" fill="none" stroke="url(#wingR)" stroke-width="1.4" />
      <path class="run" d="M16 62 H500 L530 74 H594" fill="none" stroke="#bff7ff" stroke-width="2" filter="url(#glow)" />
      <path class="run" d="M1904 62 H1420 L1390 74 H1326" fill="none" stroke="#bff7ff" stroke-width="2" filter="url(#glow)" />
      <!-- 主牌下方的刻度块 -->
      <g fill="#22e4ff">
        <rect v-for="i in 7" :key="'l' + i" :x="610 + i * 14" y="78" width="8" height="4" :opacity="0.15 + i * 0.1" transform="skewX(-30)" style="transform-box: fill-box" />
        <rect v-for="i in 7" :key="'r' + i" :x="1302 - i * 14" y="78" width="8" height="4" :opacity="0.15 + i * 0.1" transform="skewX(30)" style="transform-box: fill-box" />
      </g>
    </svg>

    <div class="left">
      <span class="tag" v-if="mock">演示数据</span>
      <span class="scope">新疆片区 · 陕甘片区 · 徐州片区 · 托管矿井</span>
      <span class="sep" />
      <span class="refresh"><i class="dot" />每 {{ refreshSeconds }} 秒刷新</span>
    </div>

    <h1 class="title">{{ title }}</h1>

    <div class="right">
      <span class="date">{{ dateText }}</span>
      <span class="clock num">{{ timeText }}</span>
      <button class="btn" :class="{ on: sound }" @click="$emit('toggle-sound')" :title="sound ? '报警声音：开' : '报警声音：关'">
        <svg viewBox="0 0 24 24" width="18" height="18"><path d="M4 9v6h4l5 4V5L8 9H4z" fill="currentColor" /><path v-if="sound" d="M16 8.5a5 5 0 0 1 0 7M18.5 6a8.5 8.5 0 0 1 0 12" stroke="currentColor" stroke-width="1.8" fill="none" /><path v-else d="M16 9l5 6M21 9l-5 6" stroke="currentColor" stroke-width="1.8" /></svg>
      </button>
      <button class="btn" @click="toggleFullscreen" title="全屏">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5" /></svg>
      </button>
    </div>
  </header>
</template>

<script setup>
import { computed } from 'vue'
import { useNow } from '../composables/useNow'

defineProps({
  title: { type: String, default: '徐矿集团安全监控智能管理平台' },
  mock: Boolean,
  sound: Boolean,
  refreshSeconds: { type: Number, default: 10 },
})
defineEmits(['toggle-sound'])

const now = useNow()
const WEEK = ['日', '一', '二', '三', '四', '五', '六']
const p = (n) => String(n).padStart(2, '0')
const dateText = computed(() => {
  const d = new Date(now.value)
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} 星期${WEEK[d.getDay()]}`
})
const timeText = computed(() => {
  const d = new Date(now.value)
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
})

function toggleFullscreen() {
  if (document.fullscreenElement) document.exitFullscreen()
  else document.documentElement.requestFullscreen?.()
}
</script>

<style scoped>
.header {
  position: relative;
  height: 92px;
  flex: none;
}
.frame { position: absolute; inset: 0; width: 100%; height: 100%; }
.run {
  stroke-dasharray: 90 1200;
  animation: run 6s linear infinite;
}
@keyframes run { from { stroke-dashoffset: 1290; } to { stroke-dashoffset: 0; } }

.title {
  position: absolute;
  left: 50%;
  top: 12px;
  transform: translateX(-50%);
  font-family: var(--title);
  font-size: 40px;
  font-weight: 700;
  letter-spacing: 10px;
  white-space: nowrap;
  background: linear-gradient(180deg, #ffffff 20%, #9eeeff 70%, #3fb8ff 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
  filter: drop-shadow(0 0 12px rgba(34, 228, 255, 0.55));
}

.left, .right {
  position: absolute;
  top: 18px;
  display: flex;
  align-items: center;
  gap: 14px;
  font-size: 16px;
  color: var(--text-dim);
}
.left { left: 28px; }
.right { right: 28px; }
.tag {
  padding: 2px 8px;
  font-size: 13px;
  color: var(--warn);
  border: 1px solid rgba(255, 210, 63, 0.6);
  background: rgba(255, 210, 63, 0.1);
}
.scope { color: #b9d6f5; letter-spacing: 1px; }
.sep { width: 1px; height: 14px; background: var(--line); }
.refresh { display: flex; align-items: center; gap: 6px; }
.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #20e3a0;
  box-shadow: 0 0 8px #20e3a0;
  animation: blink 2s ease-in-out infinite;
}
.date { color: #b9d6f5; }
.clock { font-size: 28px; font-weight: 600; color: #eaf6ff; letter-spacing: 1px; min-width: 104px; }
.btn {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: var(--text-dim);
  background: rgba(34, 228, 255, 0.06);
  border: 1px solid var(--line);
  cursor: pointer;
  transition: all 0.2s;
}
.btn:hover { color: var(--cyan); border-color: var(--cyan); }
.btn.on { color: var(--cyan); border-color: rgba(34, 228, 255, 0.6); }
</style>
