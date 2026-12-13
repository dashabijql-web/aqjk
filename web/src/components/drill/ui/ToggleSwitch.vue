<template>
  <button
    type="button"
    class="t-sw"
    :class="[tone, { on: modelValue, disabled }]"
    role="switch"
    :aria-checked="modelValue"
    :disabled="disabled"
    :title="title"
    @click="!disabled && $emit('update:modelValue', !modelValue)"
  >
    <span class="track"><i class="knob" /></span>
    <span v-if="label" class="lbl">{{ label }}</span>
  </button>
</template>

<script setup>
defineProps({
  modelValue: Boolean,
  label: { type: String, default: '' },
  tone: { type: String, default: 'cyan' }, // cyan | emerald | amber
  disabled: Boolean,
  title: { type: String, default: '' },
})
defineEmits(['update:modelValue'])
</script>

<style scoped>
.t-sw {
  --sw-c: var(--st-cyan);
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 28px;
  padding: 0 8px 0 6px;
  font-family: var(--cn);
  font-size: 12.5px;
  color: var(--ink-3);
  background: rgba(6, 20, 42, 0.65);
  border: 1px solid var(--deck-border-subtle);
  border-radius: 2px;
  cursor: pointer;
  white-space: nowrap;
  transition: color 0.18s, border-color 0.18s, background 0.18s;
}
.t-sw.emerald { --sw-c: var(--st-ok); }
.t-sw.amber { --sw-c: var(--st-fault); }
.t-sw:hover:not(:disabled) { color: var(--ink-1); border-color: var(--deck-border); }
.t-sw.on {
  color: var(--ink-1);
  border-color: rgba(79, 216, 255, 0.42);
  background: rgba(12, 34, 68, 0.72);
}
.t-sw.emerald.on { border-color: var(--st-ok-bd); }
.t-sw.amber.on { border-color: var(--st-fault-bd); }
.t-sw:disabled { opacity: 0.42; cursor: not-allowed; }

.track {
  position: relative;
  width: 28px;
  height: 15px;
  border-radius: 8px;
  background: rgba(96, 132, 176, 0.25);
  border: 1px solid rgba(120, 170, 230, 0.3);
  transition: background 0.2s, border-color 0.2s, box-shadow 0.2s;
}
.t-sw.on .track {
  background: color-mix(in srgb, var(--sw-c) 32%, transparent);
  border-color: var(--sw-c);
  box-shadow: 0 0 10px color-mix(in srgb, var(--sw-c) 45%, transparent);
}
.knob {
  position: absolute;
  top: 1px;
  left: 1px;
  width: 11px;
  height: 11px;
  border-radius: 50%;
  background: #8aa5c4;
  transition: transform 0.22s var(--ease-snappy), background 0.2s, box-shadow 0.2s;
}
.t-sw.on .knob {
  transform: translateX(13px);
  background: var(--sw-c);
  box-shadow: 0 0 8px var(--sw-c);
}
</style>
