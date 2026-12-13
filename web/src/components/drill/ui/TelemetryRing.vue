<template>
  <div class="t-ring" :style="{ width: size + 'px', height: size + 'px' }">
    <svg :viewBox="`0 0 ${VB} ${VB}`" class="ring-svg">
      <defs>
        <linearGradient :id="gradId" x1="0%" y1="0%" x2="100%" y2="100%">
          <stop offset="0%" :stop-color="strokeA" />
          <stop offset="100%" :stop-color="strokeB" />
        </linearGradient>
      </defs>
      <!-- 外圈精密刻度环 -->
      <circle :cx="C" :cy="C" :r="R + 8" class="dial-outer" />
      <!-- 底槽 -->
      <circle :cx="C" :cy="C" :r="R" class="track" />
      <!-- 进度发光弧 -->
      <circle
        :cx="C"
        :cy="C"
        :r="R"
        class="arc"
        :stroke="`url(#${gradId})`"
        :stroke-dasharray="CIRC"
        :stroke-dashoffset="dashOffset"
      />
    </svg>
    <div class="center">
      <div class="pct num" :style="{ color: valueColor }">{{ valueText }}<small>%</small></div>
      <div class="sub">{{ label }}</div>
    </div>
  </div>
</template>

<script setup>
import { computed, useId } from 'vue'

const gradId = `tr-grad-${useId()}`

const props = defineProps({
  rate: { type: Number, default: 100 }, // 0..100
  label: { type: String, default: '在线率' },
  status: { type: String, default: 'normal' }, // normal | alarm | fault | offline
  size: { type: Number, default: 112 },
})

const VB = 120
const C = 60
const R = 44
const CIRC = 2 * Math.PI * R

const clamped = computed(() => (props.rate == null || Number.isNaN(props.rate) ? 0 : Math.max(0, Math.min(100, props.rate))))
const dashOffset = computed(() => CIRC * (1 - clamped.value / 100))
const valueText = computed(() => (props.rate == null ? '—' : clamped.value.toFixed(1)))

const palette = computed(() => {
  if (props.status === 'offline') return ['#6e829e', '#4c5c75', '#9aaec8']
  if (props.status === 'alarm') return ['#ff6b7f', '#ff3d57', '#ff8091']
  if (props.status === 'fault' || clamped.value < 95) return ['#ffc47e', '#ff9a2e', '#ffc47e']
  return ['#5cf5ff', '#2ee8a5', '#f4faff']
})
const strokeA = computed(() => palette.value[0])
const strokeB = computed(() => palette.value[1])
const valueColor = computed(() => palette.value[2])
</script>

<style scoped>
.t-ring { position: relative; flex: none; display: flex; align-items: center; justify-content: center; }
.ring-svg { width: 100%; height: 100%; transform: rotate(-90deg); overflow: visible; }
.dial-outer {
  fill: none;
  stroke: rgba(79, 216, 255, 0.24);
  stroke-width: 1.5;
  stroke-dasharray: 2 5.4;
}
.track {
  fill: none;
  stroke: rgba(46, 98, 158, 0.25);
  stroke-width: 6.5;
}
.arc {
  fill: none;
  stroke-width: 6.5;
  stroke-linecap: round;
  filter: drop-shadow(0 0 6px rgba(34, 228, 255, 0.45));
  transition: stroke-dashoffset 0.75s var(--ease-deck);
}
.center { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; pointer-events: none; }
.pct { font-size: 23px; font-weight: 600; line-height: 24px; letter-spacing: 0.4px; }
.pct small { font-size: 12px; font-weight: 500; color: var(--ink-3); margin-left: 1px; }
.sub { margin-top: 3px; font-size: 11px; letter-spacing: 1px; color: var(--ink-3); }
</style>
