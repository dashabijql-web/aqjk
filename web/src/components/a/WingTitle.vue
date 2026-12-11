<template>
  <!-- 轻标题，不画线框：标题前一颗发光菱形 + 一条上亮下暗、从左往右淡出的光带（「深空顶光」，2026-12-07 用户选定） -->
  <div class="wt">
    <i class="mark" />
    <span class="t">{{ title }}</span>
    <span v-if="sub || $slots.sub" class="s" :class="subClass" :title="subTitle || null"><slot name="sub">{{ sub }}</slot></span>
  </div>
</template>

<script setup>
defineProps({ title: String, sub: String, subClass: { type: String, default: '' }, subTitle: { type: String, default: '' } }) // subClass = data：副标题用靛紫（数据没算全，A5）
</script>

<style scoped>
.wt {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  height: 34px;
  margin-bottom: 12px;
  padding-left: 6px;
}
/* 顶边一道渐隐细线 */
.wt::before {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  height: 1px;
  pointer-events: none;
  background: linear-gradient(90deg, rgba(120, 220, 255, 0.5), rgba(120, 220, 255, 0) 70%);
}
/* 光带：上亮下暗，同时从左往右淡出（用遮罩，免得把右边的小字也遮掉） */
.wt::after {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: linear-gradient(180deg, rgba(34, 200, 255, 0.16), rgba(34, 200, 255, 0));
  -webkit-mask-image: linear-gradient(90deg, #000 30%, transparent 95%);
  mask-image: linear-gradient(90deg, #000 30%, transparent 95%);
}
.mark { width: 7px; height: 7px; background: #4fd8ff; transform: rotate(45deg); box-shadow: 0 0 8px #4fd8ff; }
.t { position: relative; font-family: var(--title); font-size: 19px; letter-spacing: 2px; color: #eaf6ff; }
.s { position: relative; margin-left: auto; font-size: 13px; color: #7f9cbd; }
.s.data { color: var(--data-light); }
</style>
