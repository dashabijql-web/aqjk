<template>
  <svg viewBox="0 0 40 40" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round">
    <g v-if="kind === 'temp'"><path d="M15 22V9a5 5 0 0 1 10 0v13a8 8 0 1 1-10 0ZM20 14v14M29 9h4m-4 5h2m-2 5h4"/><circle cx="20" cy="28" r="3" fill="currentColor"/></g>
    <g v-else-if="kind === 'onoff'"><rect x="4" y="11" width="32" height="18" rx="9"/><circle cx="26.5" cy="20" r="5" fill="currentColor" fill-opacity=".3"/><path d="M11 18v4"/></g>
    <g v-else-if="kind.startsWith('fan')"><circle cx="20" cy="20" r="16"/><circle cx="20" cy="20" r="2.6"/><path v-for="i in blades" :key="i" d="M18 18Q11 10 20 8Q27 7 24 12L21 17" :transform="`rotate(${i*360/blades} 20 20)`" fill="currentColor" fill-opacity=".27"/></g>
    <g v-else><path d="M20 2 36 11V29L20 38 4 29V11Z"/><text x="20" y="26" fill="currentColor" stroke="none" font-size="17" text-anchor="middle" font-weight="600" font-family="var(--num)">{{ kind === 'ch4' ? 'CH' : kind === 'co' ? 'CO' : 'O' }}<tspan dy="3" font-size="12">{{ kind === 'ch4' ? 4 : kind === 'o2' ? 2 : '' }}</tspan></text></g>
  </svg>
</template>
<script setup>
import { computed } from 'vue'
const props = defineProps({ kind: { type: String, required: true } })
const blades = computed(() => props.kind === 'fanMain' ? 5 : 3)
</script>
