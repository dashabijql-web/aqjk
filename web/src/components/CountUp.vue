<template>
  <span class="num">{{ text }}</span>
</template>

<script setup>
import { ref, watch, onMounted, computed } from 'vue'

// 数字变化时滚动过去，而不是直接跳
const props = defineProps({
  value: { type: Number, default: 0 },
  digits: { type: Number, default: 0 },
  duration: { type: Number, default: 1200 },
  separator: { type: Boolean, default: true },
})
const shown = ref(0)
let raf = 0
// 截图用：网址带 ?still=1 时数字直接显示终值，不滚动
const STILL = new URLSearchParams(location.search).has('still')

function animate(from, to) {
  cancelAnimationFrame(raf)
  if (STILL) { shown.value = to; return }
  const t0 = performance.now()
  const step = (t) => {
    const p = Math.min(1, (t - t0) / props.duration)
    const e = 1 - Math.pow(1 - p, 3)
    shown.value = from + (to - from) * e
    if (p < 1) raf = requestAnimationFrame(step)
  }
  raf = requestAnimationFrame(step)
}

onMounted(() => animate(0, props.value || 0))
watch(() => props.value, (v, old) => animate(old || 0, v || 0))

const text = computed(() => {
  const v = shown.value.toFixed(props.digits)
  if (!props.separator) return v
  const [i, d] = v.split('.')
  return i.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (d ? '.' + d : '')
})
</script>
