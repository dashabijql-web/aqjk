<template>
  <div class="empty-box" :class="{ compact }">
    <svg class="emblem" viewBox="0 0 56 56">
      <circle cx="28" cy="28" r="24" class="ring" />
      <circle cx="28" cy="28" r="16" class="inner" />
      <path v-if="kind === 'calm'" d="M20 28.5 L25.5 34 L36.5 22.5" class="mark ok" />
      <path v-else d="M18 28 H38 M28 18 V38" class="mark" />
    </svg>
    <div class="ttl">{{ title }}</div>
    <div v-if="sub" class="sub">{{ sub }}</div>
  </div>
</template>

<script setup>
defineProps({
  title: { type: String, default: '暂无匹配记录' },
  sub: { type: String, default: '' },
  kind: { type: String, default: 'empty' }, // calm | empty
  compact: Boolean,
})
</script>

<style scoped>
.empty-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 36px 20px;
  text-align: center;
}
.empty-box.compact { padding: 20px 14px; gap: 6px; }
.emblem { width: 46px; height: 46px; fill: none; }
.empty-box.compact .emblem { width: 36px; height: 36px; }
.ring { stroke: rgba(79, 216, 255, 0.25); stroke-width: 1.2; stroke-dasharray: 3 4; }
.inner { stroke: rgba(79, 216, 255, 0.42); stroke-width: 1.2; }
.mark { stroke: var(--st-cyan-soft); stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round; opacity: 0.72; }
.mark.ok { stroke: var(--st-ok); opacity: 1; filter: drop-shadow(0 0 6px rgba(46, 232, 165, 0.5)); }
.ttl { font-size: 14px; color: var(--ink-2); letter-spacing: 0.6px; }
.sub { font-size: 12.5px; color: var(--ink-3); max-width: 380px; line-height: 19px; }
</style>
