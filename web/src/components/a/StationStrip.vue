<template>
  <div class="strip" :class="{ frozen }" @mouseleave="hover = ''">
    <div class="description">
      <b>关联分站 {{ stations?.length ?? '—' }}</b>
      <span v-if="!stations">分站数据未载入</span>
      <span v-else-if="!stations.length">暂无关联分站</span>
      <span v-else-if="preview" :title="describe(preview)">{{ describe(preview) }}</span>
      <template v-else>
        <span class="good">通讯正常且交流供电 {{ totals.good }}</span>
        <span v-if="totals.warn" class="warn">通讯或供电异常 {{ totals.warn }}</span>
        <span v-if="totals.unknown" class="unknown">待确认 {{ totals.unknown }}</span>
      </template>
      <button v-if="selected" class="clear" @click="$emit('select', '')">清除分站筛选 ×</button>
      <span v-else-if="stations?.length" class="hint">点击分站筛选测点</span>
    </div>
    <div v-if="stations?.length" class="bars" aria-label="分站通讯与供电">
      <button v-for="s in stations" :key="s.code" :class="stationLevel(s)" :title="describe(s)" :aria-label="describe(s)" :aria-pressed="selected === s.code"
        @mouseenter="hover = s.code" @focus="hover = s.code" @blur="hover = ''" @click="$emit('select', selected === s.code ? '' : s.code)">{{ s.code }}</button>
    </div>
  </div>
</template>
<script setup>
import { computed, ref } from 'vue'
import { stationLevel } from '../../utils/points'
const props = defineProps({ stations: Array, selected: String, frozen: Boolean })
defineEmits(['select'])
const hover = ref('')
const preview = computed(() => props.stations?.find(s => s.code === (hover.value || props.selected)))
const describe = s => [s.code, s.address, s.note || `${s.communication} · ${s.power}`, s.time].filter(Boolean).join(' · ')
const totals = computed(() => {
  const counts = { good: 0, warn: 0, unknown: 0 }
  for (const s of props.stations || []) counts[stationLevel(s)]++
  return counts
})
</script>
<style scoped>
.strip { margin: 10px 0 2px; font-size: 16px; color: #94aecb; }
.frozen { opacity: .6; }
.description, .bars { display: flex; align-items: center; gap: 19px; min-height: 24px; }
b { font-weight: 500; color: #d4eaff; white-space: nowrap; }
span { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.clear, .hint { flex: none; margin-left: auto; }
button { color: #71eaff; border: 0; background: none; font: inherit; cursor: pointer; }
.bars { gap:5px; margin-top:5px; overflow-x:auto; scrollbar-width:thin; scrollbar-color:#34607d transparent; }
.bars button { min-width:41px; flex:1 0 auto; height:35px; padding:0 2px; font:500 17px var(--num); letter-spacing:.5px; white-space:nowrap; background:#0c2137; border-bottom:2px solid currentColor; }
.bars button:hover,.bars button[aria-pressed=true] { background:#194664; box-shadow:inset 0 0 0 1px currentColor; }
.bars button[aria-pressed=true] { background:#183950; box-shadow:inset 0 0 0 1px white; }
.good { color: #53cddd; }.warn { color: #ffaf54; }.unknown { color: #ab9ce7; }
</style>
