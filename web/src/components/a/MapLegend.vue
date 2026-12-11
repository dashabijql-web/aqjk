<template>
  <!-- 地图图例（2D、3D 两版共用） -->
  <div class="legend">
    <span v-for="s in legend" :key="s.key"><i :style="{ background: s.color }" />{{ s.name }}</span>
    <!-- 有库的数据滞后 / 中断时才多一项（A5，第十二轮第 6 题 9），全恢复了收起 -->
    <span v-if="dataBad"><i class="dq" />数据滞后 / 中断</span>
    <span><i class="hq" />集团调度中心</span>
  </div>
</template>

<script setup>
import { STATUS } from '../../config/dict'
defineProps({ dataBad: Boolean })
const legend = Object.entries(STATUS).filter(([key]) => key !== 'unknown').map(([key, v]) => ({ key, ...v }))
</script>

<style scoped>
.legend {
  position: absolute;
  left: 890px; /* 和下方的"重点传感器在线"板块居中对齐（板块 432～1348，第七轮评审：原来 760 歪在左边） */
  bottom: 14px;
  transform: translateX(-50%);
  display: flex;
  gap: 22px;
  font-size: 13px;
  color: #8fb0d2;
  text-shadow: 0 0 3px #020812, 0 0 6px #020812; /* 下面还露着一段沿海的亮线，字压在上面要看得清（第七轮评审后板块下移） */
  pointer-events: none;
  z-index: 2;
}
.legend span { display: flex; align-items: center; gap: 7px; }
.legend i { width: 8px; height: 8px; border-radius: 50%; }
.legend i.dq { box-sizing: border-box; background: transparent; border: 1.5px dashed var(--data); }
.legend i.hq { width: 8px; height: 8px; border-radius: 0; background: #fff; transform: rotate(45deg); }
</style>
