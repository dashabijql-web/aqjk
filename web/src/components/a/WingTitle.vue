<template>
  <!-- 轻标题：左边一道短竖标 + 标题 + 向右渐隐的细线，不画框 -->
  <div class="wt">
    <i class="mark" />
    <span class="t">{{ title }}</span>
    <span v-if="sub" class="s">{{ sub }}</span>
  </div>
</template>

<script setup>
defineProps({ title: String, sub: String })
</script>

<style scoped>
.wt {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  height: 34px;
  margin-bottom: 12px;
}
.wt::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 1px;
  background: linear-gradient(90deg, rgba(34, 228, 255, 0.55), rgba(34, 228, 255, 0) 80%);
}
.mark { width: 3px; height: 15px; background: #22e4ff; }
.t { font-family: var(--title); font-size: 19px; letter-spacing: 2px; color: #eaf6ff; }
.s { margin-left: auto; font-size: 13px; color: #7f9cbd; }
</style>
