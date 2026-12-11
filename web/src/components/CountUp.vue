<template>
  <span class="num">{{ text }}</span>
</template>

<script setup>
import { ref, watch, onMounted, onBeforeUnmount, computed } from 'vue'
import { onIntroAt, useIntroState } from '../composables/useIntro'

// 数字变化时滚动过去，而不是直接跳。value 是 null（没取到，A6）时显示"—"，不滚成 0
const props = defineProps({
  value: { type: Number, default: null },
  digits: { type: Number, default: 0 },
  duration: { type: Number, default: 1200 },
  separator: { type: Boolean, default: true },
  delay: { type: Number, default: 0 }, // 入场动画（⑥）：开场后第几秒才开始滚，之前停在 0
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

// 入场中（方案甲开页那 3 秒）：等到自己出场的时刻再从 0 滚上去；没有入场就挂载时直接滚
const intro = useIntroState()
let held = !!intro && intro.phase !== 'done'
if (held) onIntroAt(props.delay, () => { held = false; animate(0, props.value || 0) })
onMounted(() => held || animate(0, props.value || 0))
// 变成 null（没取到）时停掉正在滚的动画，显示"—"；卸载时也停掉（第十三轮 #14）
watch(() => props.value, (v, old) => {
  if (v == null) return cancelAnimationFrame(raf)
  held || animate(old || 0, v)
})
onBeforeUnmount(() => cancelAnimationFrame(raf))

const text = computed(() => {
  if (props.value == null) return '—'
  const v = shown.value.toFixed(props.digits)
  if (!props.separator) return v
  const [i, d] = v.split('.')
  return i.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (d ? '.' + d : '')
})
</script>
