<template>
  <div class="seg" :class="{ sm: size === 'sm' }" role="tablist">
    <button
      v-for="item in items"
      :key="item.value"
      type="button"
      class="seg-btn"
      :class="{ active: item.value === modelValue }"
      role="tab"
      :aria-selected="item.value === modelValue"
      :title="item.title || null"
      @click="$emit('update:modelValue', item.value)"
    >
      <span v-if="item.dot" class="seg-dot" :style="{ background: item.dot }" />
      <span>{{ item.label }}</span>
      <span v-if="item.count != null" class="seg-cnt num" :class="item.countTone">{{ item.count }}</span>
    </button>
  </div>
</template>

<script setup>
defineProps({
  modelValue: { type: [String, Number], required: true },
  items: { type: Array, required: true }, // [{ value, label, count?, countTone?, dot?, title? }]
  size: { type: String, default: 'md' },
})
defineEmits(['update:modelValue'])
</script>

<style scoped>
.seg {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  background: rgba(3, 12, 26, 0.85);
  border: 1px solid var(--deck-border);
  border-radius: 3px;
}
.seg-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 11px;
  font-family: var(--cn);
  font-size: 13px;
  color: var(--ink-3);
  background: transparent;
  border: 1px solid transparent;
  border-radius: 2px;
  cursor: pointer;
  white-space: nowrap;
  transition: color 0.18s, background 0.18s, border-color 0.18s, box-shadow 0.18s;
}
.seg.sm .seg-btn { height: 22px; padding: 0 9px; font-size: 12px; }
.seg-btn:hover:not(.active) { color: var(--ink-1); background: rgba(34, 228, 255, 0.07); }
.seg-btn.active {
  color: #ffffff;
  font-weight: 500;
  background: linear-gradient(180deg, rgba(34, 228, 255, 0.24), rgba(18, 120, 210, 0.16));
  border-color: rgba(79, 216, 255, 0.62);
  box-shadow: inset 0 1px 0 rgba(190, 244, 255, 0.35), 0 0 12px rgba(34, 228, 255, 0.16);
}
.seg-dot { width: 6px; height: 6px; border-radius: 50%; }
.seg-cnt {
  padding: 0 5px;
  font-size: 12px;
  line-height: 16px;
  border-radius: 2px;
  color: var(--st-cyan-soft);
  background: rgba(34, 228, 255, 0.14);
}
.seg-cnt.alarm { color: #ffb3bd; background: rgba(255, 61, 87, 0.24); }
.seg-cnt.fault { color: #ffc47e; background: rgba(255, 154, 46, 0.22); }
</style>
