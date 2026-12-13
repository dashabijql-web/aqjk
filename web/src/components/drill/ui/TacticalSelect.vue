<template>
  <div ref="rootEl" class="t-sel" :class="{ open, disabled, sm: size === 'sm' }">
    <button
      type="button"
      class="t-sel-btn"
      :disabled="disabled"
      :aria-expanded="open"
      @click="toggle"
    >
      <span v-if="prefix" class="t-sel-pre">{{ prefix }}</span>
      <span class="t-sel-val" :class="{ placeholder: !selectedOption }">{{ displayLabel }}</span>
      <svg class="t-sel-caret" viewBox="0 0 12 12"><path d="M2.5 4.2 L6 7.8 L9.5 4.2" /></svg>
    </button>
    <Transition name="tsel">
      <div v-if="open" class="t-sel-pop deck-scroll" :style="{ minWidth: popWidth }" role="listbox">
        <button
          v-for="opt in normalizedOptions"
          :key="String(opt.value)"
          type="button"
          class="t-sel-opt"
          :class="{ active: opt.value === modelValue }"
          role="option"
          :aria-selected="opt.value === modelValue"
          @click="pick(opt.value)"
        >
          <span v-if="opt.dot" class="opt-dot" :style="{ background: opt.dot, boxShadow: `0 0 6px ${opt.dot}` }" />
          <span class="opt-lbl">{{ opt.label }}</span>
          <span v-if="opt.badge != null" class="opt-bd num">{{ opt.badge }}</span>
        </button>
      </div>
    </Transition>
  </div>
</template>

<script setup>
import { ref, computed, watch, onBeforeUnmount } from 'vue'

const props = defineProps({
  modelValue: { type: [String, Number], default: '' },
  options: { type: Array, default: () => [] },
  placeholder: { type: String, default: '请选择' },
  prefix: { type: String, default: '' },
  disabled: Boolean,
  size: { type: String, default: 'md' },
  popWidth: { type: String, default: '100%' },
})
const emit = defineEmits(['update:modelValue', 'change'])

const open = ref(false)
const rootEl = ref(null)

const normalizedOptions = computed(() =>
  props.options.map((o) => (typeof o === 'object' && o !== null ? o : { value: o, label: String(o) }))
)
const selectedOption = computed(() => normalizedOptions.value.find((o) => o.value === props.modelValue))
const displayLabel = computed(() => (selectedOption.value ? selectedOption.value.label : props.placeholder))

function toggle() {
  if (!props.disabled) open.value = !open.value
}
function pick(val) {
  open.value = false
  if (val !== props.modelValue) {
    emit('update:modelValue', val)
    emit('change', val)
  }
}

function onOutside(e) {
  if (e.type === 'keydown') {
    if (e.key === 'Escape') {
      e.stopPropagation()
      open.value = false
    }
    return
  }
  if (!rootEl.value?.contains(e.target)) open.value = false
}

watch(open, (v) => {
  const act = v ? 'addEventListener' : 'removeEventListener'
  window[act]('pointerdown', onOutside, true)
  window[act]('keydown', onOutside, true)
})

onBeforeUnmount(() => {
  window.removeEventListener('pointerdown', onOutside, true)
  window.removeEventListener('keydown', onOutside, true)
})
</script>

<style scoped>
.t-sel { position: relative; display: inline-flex; min-width: 112px; }
.t-sel-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  height: 30px;
  padding: 0 9px 0 10px;
  font-family: var(--cn);
  font-size: 13px;
  color: var(--ink-1);
  background: rgba(5, 18, 38, 0.86);
  border: 1px solid var(--deck-border);
  border-radius: 2px;
  cursor: pointer;
  transition: border-color 0.18s, background 0.18s, box-shadow 0.18s;
}
.t-sel.sm .t-sel-btn { height: 26px; font-size: 12px; padding: 0 8px; }
.t-sel-btn:hover:not(:disabled),
.t-sel.open .t-sel-btn {
  border-color: var(--deck-border-hi);
  background: rgba(10, 32, 66, 0.92);
  box-shadow: 0 0 12px rgba(34, 228, 255, 0.16);
}
.t-sel-btn:disabled { opacity: 0.45; cursor: not-allowed; }
.t-sel-pre { color: var(--ink-3); font-size: 12px; flex: none; }
.t-sel-val { flex: 1; text-align: left; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.t-sel-val.placeholder { color: var(--ink-4); }
.t-sel-caret {
  width: 11px;
  height: 11px;
  flex: none;
  fill: none;
  stroke: var(--st-cyan-soft);
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
  transition: transform 0.2s var(--ease-snappy);
}
.t-sel.open .t-sel-caret { transform: rotate(180deg); }

.t-sel-pop {
  position: absolute;
  left: 0;
  top: calc(100% + 5px);
  z-index: 40;
  max-height: 272px;
  overflow-y: auto;
  padding: 4px;
  background: rgba(4, 15, 34, 0.98);
  border: 1px solid var(--deck-border-hi);
  border-radius: 2px;
  box-shadow: 0 14px 36px rgba(0, 0, 0, 0.72), 0 0 18px rgba(34, 228, 255, 0.16);
}
.t-sel-pop::before {
  content: '';
  position: absolute;
  left: 12%;
  right: 12%;
  top: -1px;
  height: 1px;
  background: linear-gradient(90deg, transparent, #8fe9ff 50%, transparent);
}
.t-sel-opt {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 6px 9px;
  font-family: var(--cn);
  font-size: 13px;
  color: var(--ink-2);
  background: transparent;
  border: none;
  border-left: 2px solid transparent;
  border-radius: 2px;
  cursor: pointer;
  text-align: left;
  white-space: nowrap;
  transition: background 0.14s, color 0.14s, border-color 0.14s;
}
.t-sel-opt:hover { background: rgba(34, 228, 255, 0.1); color: #fff; }
.t-sel-opt.active {
  color: #fff;
  background: rgba(34, 228, 255, 0.16);
  border-left-color: var(--st-cyan);
}
.opt-dot { width: 6px; height: 6px; border-radius: 50%; flex: none; }
.opt-lbl { flex: 1; overflow: hidden; text-overflow: ellipsis; }
.opt-bd { font-size: 12px; color: var(--ink-3); }

.tsel-enter-active, .tsel-leave-active { transition: opacity 0.14s ease-out, transform 0.14s var(--ease-snappy); }
.tsel-enter-from, .tsel-leave-to { opacity: 0; transform: translateY(-4px); }
</style>
