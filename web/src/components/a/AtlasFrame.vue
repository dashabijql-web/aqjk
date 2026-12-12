<template>
  <div class="survey" aria-hidden="true">
    <svg viewBox="0 0 1920 1080" width="1920" height="1080" fill="none">
      <defs>
        <pattern id="graticule" width="48" height="48" patternUnits="userSpaceOnUse">
          <path d="M48 0H0V48" stroke="#4099d9" stroke-opacity=".15"/>
          <path d="M0 0h3M0 0v3M48 48h-3M48 48v-3" stroke="#61bdff" stroke-opacity=".36"/>
        </pattern>
        <linearGradient id="crest" x2="0" y2="1">
          <stop stop-color="#123d72" stop-opacity=".2"/><stop offset="1" stop-color="#167ced" stop-opacity=".45"/>
        </linearGradient>
        <linearGradient id="edge">
          <stop stop-color="#2266b9" stop-opacity=".12"/><stop offset=".65" stop-color="#399cff"/><stop offset="1" stop-color="#79f7ff"/>
        </linearGradient>
        <g id="flank">
          <path d="M0 52H480L508 67H574L601 84H760L780 75H960" stroke="url(#edge)" opacity=".55"/>
          <path d="M324 0H960V73H614L561 39H496L460 19Z" fill="url(#crest)"/>
          <path d="M0 61H493L514 50H563L606 76H960" stroke="url(#edge)" stroke-width="2"/>
          <path d="M0 67H447L459 61H489" stroke="#2c80cc"/>
          <path d="M535 55H564L591 72H561Z" fill="#1c89f2" opacity=".45"/>
          <path v-for="i in 4" :key="i" :transform="`translate(${588+i*11} 37)`" d="M0 0h6l13 17h-6Z" fill="#63ecff" :opacity="i*.22"/>
          <path d="M493 12L521 28H570L612 55" stroke="url(#edge)" opacity=".6"/>
        </g>
      </defs>
      <rect width="1920" height="1080" fill="url(#graticule)"/>
      <g transform="translate(952 545)" stroke="#61baff">
        <circle r="356" opacity=".13"/><circle r="370" opacity=".08"/>
        <circle r="449" opacity=".18" stroke-dasharray="1 8"/>
        <path v-for="i in 180" :key="i" :transform="`rotate(${i*2})`" :d="i%5 ? 'M0 -361v-4' : 'M0 -361v-11'" :opacity="i%5 ? .23 : .54"/>
        <path d="M-516 0H516M0 -335V335" stroke-dasharray="4 9" opacity=".3"/>
      </g>
      <g stroke="#2473ac" opacity=".18">
        <path v-for="i in 28" :key="i" :transform="`translate(0 ${i * 7})`" d="M290 465C455 582 346 665 519 690S620 744 744 757 847 847 1084 817 1277 756 1433 660 1518 569 1713 621"/>
      </g>
      <use href="#flank"/><use href="#flank" transform="translate(1920 0) scale(-1 1)"/>
    </svg>
  </div>
  <div class="map-tools">
    <button type="button" :aria-pressed="routes" @click="routes = !routes" title="显示或隐藏各矿到调度中心的连线">
      <svg viewBox="0 0 24 24"><circle cx="5" cy="16" r="2.6"/><circle cx="19" cy="7" r="2.6"/><path d="M5 13C5 5 10 4 16 6m-8 11q10 3 11-7"/></svg>联网线路
    </button>
    <button v-if="canExpand" type="button" @click="expand" :title="expanded ? '退出全屏' : '全屏展示'">
      <svg viewBox="0 0 24 24"><path :d="expanded ? 'M3 9h6V3M15 3v6h6M3 15h6v6M15 21v-6h6' : 'M3 9V3h6M15 3h6v6M3 15v6h6M15 21h6v-6'"/></svg>{{ expanded ? '退出全屏' : '全屏' }}
    </button>
  </div>
</template>

<script setup>
import { ref, onBeforeUnmount } from 'vue'
const routes = defineModel('routes', { type: Boolean, required: true })
const canExpand = ref(document.fullscreenEnabled)
const expanded = ref(!!document.fullscreenElement)
const sync = () => { expanded.value = !!document.fullscreenElement }
document.addEventListener('fullscreenchange', sync)
onBeforeUnmount(() => document.removeEventListener('fullscreenchange', sync))
async function expand() {
  try {
    if (expanded.value) await document.exitFullscreen()
    else await document.documentElement.requestFullscreen()
  } catch { canExpand.value = false }
}
</script>

<style scoped>
.survey { position: absolute; inset: 0; pointer-events: none; }
.map-tools { position: absolute; left: 456px; top: 219px; z-index: 2; display: flex; gap: 10px; }
button { display: flex; align-items: center; gap: 8px; height: 32px; padding: 0 12px; font: 14px var(--cn); background: #071e38cf; color: #a8c9e8; border: 1px solid #306096; border-radius: 4px; cursor: pointer; }
button[aria-pressed=true], button:hover { color: #83efff; background: #0d355c; border-color: #3288be; }
button svg { width: 18px; stroke: currentColor; stroke-width: 1.7; fill: none; stroke-linecap: round; }
</style>
