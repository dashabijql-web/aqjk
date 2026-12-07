<template>
  <!-- 南海诸岛小框：主图只画到海南岛，南海部分放这里，保证版图完整。2D、3D 两版共用（3D 版也用这块 2D 画布，版图端正） -->
  <div class="scs">
    <canvas ref="el" class="scs-chart" />
    <span>南海诸岛</span>
  </div>
</template>

<script setup>
import { ref, onMounted, inject } from 'vue'
import { loadChinaGeo, prepareGeo, drawBase, ASPECT, MINE_PROVINCES } from './baseMap'

const el = ref(null)
const scale = inject('screenScale', { value: 1 })

onMounted(async () => {
  const full = await loadChinaGeo()
  const dpr = Math.min(3, (window.devicePixelRatio || 1) * Math.max(1, scale.value || 1))
  // 和主图同样的画法，缩小版（不画晕渲，那一带图上没有）
  const sw = el.value.clientWidth
  const sh = el.value.clientHeight
  const box = [[105.6, 24.6], [124.4, 2.6]] // 经纬度范围：左上、右下
  const sx = Math.min(sw / ((box[1][0] - box[0][0]) * ASPECT), sh / (box[0][1] - box[1][1]))
  const ox = (sw - (box[1][0] - box[0][0]) * ASPECT * sx) / 2
  const oy = (sh - (box[0][1] - box[1][1]) * sx) / 2
  const proj = ([lon, lat]) => [ox + (lon - box[0][0]) * ASPECT * sx, oy + (box[0][1] - lat) * sx]
  drawBase(el.value, { geo: prepareGeo(full, MINE_PROVINCES), relief: null, proj, W: sw, H: sh, dpr, small: true })
})
</script>

<style scoped>
.scs {
  position: absolute;
  left: 1366px; /* 不能再往左：台湾在 x≈1325～1350 */
  top: 872px;
  width: 96px; /* 右边到 1462，离右翼（x=1488）留 26px */
  height: 158px;
  border: 1px solid rgba(110, 190, 250, 0.4);
  background: rgba(4, 16, 36, 0.6);
  z-index: 2;
}
.scs-chart { position: absolute; left: 4px; top: 4px; width: calc(100% - 8px); height: calc(100% - 26px); }
.scs span {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 3px;
  text-align: center;
  font-size: 13px;
  color: #8fb0d2;
}
</style>
