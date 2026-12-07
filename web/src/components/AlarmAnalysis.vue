<template>
  <div class="ana">
    <div class="mix">
      <div class="mh">
        <span>报警类型构成</span>
        <span class="tot">共 <b class="num">{{ total.toLocaleString() }}</b> 次</span>
      </div>
      <div class="stack">
        <i v-for="t in types" :key="t.name" :style="{ width: t.pct + '%', background: t.color, boxShadow: `0 0 8px ${t.color}` }" :title="`${t.name} ${t.value}`" />
      </div>
      <div class="chips">
        <span v-for="t in types.slice(0, 6)" :key="t.name"><i :style="{ background: t.color }" />{{ t.name }}<b class="num">{{ t.pct.toFixed(1) }}%</b></span>
      </div>
    </div>
    <div class="rank">
      <div class="mh"><span>各矿报警次数</span></div>
      <div class="rows">
        <div v-for="(m, i) in top" :key="m.name" class="r">
          <span class="i num" :class="'n' + i">{{ i + 1 }}</span>
          <span class="n">{{ m.name }}</span>
          <span class="bar"><i :style="{ width: (m.value / top[0].value) * 100 + '%' }" /></span>
          <span class="v num">{{ m.value.toLocaleString() }}</span>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { ALARM_TYPES } from '../config/dict'

const props = defineProps({ stat: { type: Object, required: true } })
const total = computed(() => props.stat.byType.reduce((s, x) => s + x.value, 0))
const top = computed(() => props.stat.byMine.filter((m) => m.value > 0).slice(0, 6))

const levelOf = Object.fromEntries(Object.values(ALARM_TYPES).map((t) => [t.name, t.level]))
// 同一级别的几种类型用深浅区分：红=超限/断电/馈电异常，橙=断线/基站不通/超量程，蓝=标校
const SHADE = { alarm: ['#ff3d57', '#ff7a8c', '#c22a40'], fault: ['#ff9a2e', '#ffc06e', '#c9701a'], info: ['#4da3ff'], warn: ['#ffd23f'] }
const types = computed(() => {
  const used = {}
  return props.stat.byType.map((x) => {
    const lv = levelOf[x.name] || 'info'
    const n = (used[lv] = (used[lv] ?? -1) + 1)
    return { ...x, pct: (x.value / total.value) * 100, color: SHADE[lv][n % SHADE[lv].length] }
  })
})
</script>

<style scoped>
.ana { height: 100%; display: flex; flex-direction: column; padding: 10px 14px 12px; gap: 12px; }
.mh { display: flex; justify-content: space-between; align-items: baseline; font-size: 14px; color: var(--text-dim); }
.tot b { font-size: 20px; color: #f2fbff; margin: 0 2px; }
.stack {
  margin-top: 8px;
  height: 12px;
  display: flex;
  gap: 2px;
  background: rgba(64, 160, 255, 0.1);
}
.stack i { display: block; height: 100%; min-width: 2px; transition: width 1s; }
.chips { margin-top: 8px; display: grid; grid-template-columns: repeat(3, 1fr); gap: 4px 10px; font-size: 13px; color: #b9d2ee; }
.chips span { display: flex; align-items: center; gap: 6px; white-space: nowrap; }
.chips i { width: 8px; height: 8px; flex: none; }
.chips b { margin-left: auto; font-size: 15px; color: #eaf6ff; }

.rank { flex: 1; min-height: 0; display: flex; flex-direction: column; }
.rows { margin-top: 6px; flex: 1; display: grid; grid-template-columns: 1fr 1fr; grid-auto-rows: 1fr; column-gap: 18px; align-content: space-around; }
.r { display: grid; grid-template-columns: 20px 58px 1fr 42px; align-items: center; gap: 6px; }
.i { font-size: 13px; font-weight: 700; text-align: center; line-height: 18px; color: #cfe6ff; background: rgba(64, 160, 255, 0.18); }
.i.n0 { background: #ff3d57; color: #fff; }
.i.n1 { background: #ff9a2e; color: #fff; }
.i.n2 { background: #e8b923; color: #1a1300; }
.n { font-size: 14px; color: #c4dcf5; white-space: nowrap; overflow: hidden; }
.bar { height: 5px; background: rgba(64, 160, 255, 0.12); border-radius: 3px; overflow: hidden; }
.bar i { display: block; height: 100%; background: linear-gradient(90deg, #1c6dff, #22e4ff); box-shadow: 0 0 6px #22e4ff; border-radius: 3px; transition: width 1s; }
.v { font-size: 15px; font-weight: 600; color: #eaf6ff; text-align: right; }
</style>
