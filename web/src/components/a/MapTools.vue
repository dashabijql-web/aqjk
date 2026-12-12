<template>
  <!-- 融合版：地图左上角的开关（第十六轮，从 GPT 那版拿来；它背景上的格网、雷达圈、梯形顶栏都不要） -->
  <button class="map-tool" type="button" :aria-pressed="routes" title="显示或隐藏各矿到调度中心的连线" @click="routes = !routes">
    <svg viewBox="0 0 24 24"><circle cx="5" cy="16" r="2.6" /><circle cx="19" cy="7" r="2.6" /><path d="M6.5 13.5C8 8 12 6 16.3 6.6" /></svg>联网线路
  </button>
</template>

<script setup>
const routes = defineModel('routes', { type: Boolean, required: true })
</script>

<style scoped>
.map-tool { position: absolute; left: 456px; top: 212px; z-index: 3; display: flex; align-items: center; gap: 7px; height: 28px; padding: 0 11px; font: 13px var(--cn); color: #7f9cbd; background: rgba(8, 26, 52, 0.4); border: 1px solid rgba(120, 170, 230, 0.22); border-radius: 2px; cursor: pointer; transition: color 0.2s, border-color 0.2s; }
.map-tool[aria-pressed='true'] { color: #bfe9ff; border-color: rgba(79, 216, 255, 0.45); }
.map-tool:hover { color: #eaf8ff; border-color: rgba(79, 216, 255, 0.75); }
.map-tool svg { width: 17px; fill: none; stroke: currentColor; stroke-width: 1.7; stroke-linecap: round; }
</style>
