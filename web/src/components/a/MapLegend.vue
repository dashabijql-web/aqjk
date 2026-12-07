<template>
  <!-- 地图图例（2D、3D 两版共用） -->
  <div class="legend">
    <span v-for="s in legend" :key="s.key"><i :style="{ background: s.color }" />{{ s.name }}</span>
    <span><i class="hq" />集团调度中心</span>
  </div>
</template>

<script setup>
import { STATUS } from '../../config/dict'
const legend = Object.entries(STATUS).map(([key, v]) => ({ key, ...v }))
</script>

<style scoped>
.legend {
  position: absolute;
  left: 760px; /* 不压在海南岛上（海南岛在 x≈1090 一带） */
  bottom: 30px;
  transform: translateX(-50%);
  display: flex;
  gap: 22px;
  font-size: 13px;
  color: #8fb0d2;
  pointer-events: none;
  z-index: 2;
}
.legend span { display: flex; align-items: center; gap: 7px; }
.legend i { width: 8px; height: 8px; border-radius: 50%; }
.legend i.hq { width: 8px; height: 8px; border-radius: 0; background: #fff; transform: rotate(45deg); }
</style>
