<template>
  <div class="roster">
    <div class="head">
      <span>矿井</span>
      <span :title="GAS_TIP">甲烷 %</span>
      <span :title="GAS_TIP">CO ppm</span>
      <span>今日报警</span>
      <span>状态</span>
    </div>
    <template v-for="g in groups" :key="g.key">
      <div class="group">{{ g.name }}</div>
      <div v-for="m in g.mines" :key="m.code" class="row" :class="[m.status, { focus: m.code === focus }]" @click="$emit('select', m.code)">
        <i v-if="fx && fx.code === m.code" :key="fx.key" class="flash" />
        <span class="name"><i class="dot" />{{ m.name }}</span>
        <span class="num" :class="{ over: over(m.ch4At), zero: !m.ch4At?.value }">{{ m.ch4At ? m.ch4At.value.toFixed(2) : '—' }}</span>
        <span class="num" :class="{ over: over(m.coAt), zero: !m.coAt?.value }">{{ m.coAt ? m.coAt.value : '—' }}</span>
        <span class="num today" :class="{ zero: !m.alarmToday }">{{ m.alarmToday }}</span>
        <span class="st">{{ stText(m) }}</span>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { REGIONS } from '../../config/mines'

const props = defineProps({ mines: { type: Array, required: true }, focus: String, fx: { type: Object, default: null } })
defineEmits(['select'])
const GAS_TIP = '井下环境测点此刻的最高值（不含抽采管道、正在标校和故障的测点）；超过该测点自己的报警值才变红'

// 名册顺序固定（按片区），不随状态跳来跳去，领导找自己关心的矿位置不变；出问题的行靠颜色区分
const groups = computed(() => Object.entries(REGIONS).map(([key, r]) => ({ key, name: r.name, mines: props.mines.filter((m) => m.region === key) })))
const over = (g) => g && g.alarm != null && g.value >= g.alarm
function stText(m) {
  if (m.status === 'offline') return '离线'
  if (m.status === 'alarm') return `报警 ${m.alarmNow}`
  if (m.status === 'fault') return `故障 ${m.faultNow}`
  return '正常'
}
</script>

<style scoped>
.roster { display: flex; flex-direction: column; }
.head, .row {
  display: grid;
  grid-template-columns: 1fr 68px 68px 76px 70px;
  align-items: center;
  text-align: right;
}
.head { font-size: 13px; color: #7f9cbd; padding: 0 10px 4px 12px; }
.head span:first-child { text-align: left; }
.group { margin-top: 4px; padding-left: 12px; height: 18px; line-height: 18px; font-size: 13px; color: #5f7d9e; letter-spacing: 2px; }
.row {
  position: relative;
  height: 32px;
  padding: 0 10px 0 12px;
  cursor: pointer;
  border-bottom: 1px solid rgba(120, 170, 230, 0.07);
  transition: background 0.4s;
}
.row:hover { background: rgba(80, 160, 240, 0.08); }
.row.focus { background: linear-gradient(90deg, rgba(34, 228, 255, 0.16), rgba(34, 228, 255, 0.02)); }
.row.focus::before { content: ''; position: absolute; left: 0; top: 5px; bottom: 5px; width: 2px; background: #22e4ff; box-shadow: 0 0 6px #22e4ff; }
.name { text-align: left; display: flex; align-items: center; gap: 9px; font-size: 15px; color: #dcecfb; }
.dot { width: 7px; height: 7px; border-radius: 50%; background: var(--cyan); box-shadow: 0 0 5px var(--cyan); }
.alarm .dot { background: var(--alarm); box-shadow: 0 0 8px var(--alarm); }
.fault .dot { background: var(--fault); box-shadow: 0 0 8px var(--fault); }
.offline .dot { background: var(--offline); box-shadow: none; }
.num { font-family: var(--num); font-size: 19px; font-weight: 500; color: #eaf4ff; font-variant-numeric: tabular-nums; }
.num.today { color: #b9d3ec; }
.num.zero { color: #56718f; } /* 0 值压暗：平时甲烷、CO 大多是 0，满屏亮白的 0 太吵 */
.num.over { color: #ff6b7f; font-weight: 700; }
.st { font-size: 14px; color: #56718f; }
.alarm .st { color: #ff6b7f; }
.fault .st { color: #ffa24a; }
.offline .st, .offline .name { color: #7d8ba0; }
/* 报警时刻（④）：这一行底色泛红两次（0.8 秒一次） */
.flash {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0.42), rgba(255, 61, 87, 0.08));
  opacity: 0;
  animation: flash 0.8s ease-in-out 2 both;
}
@keyframes flash { 50% { opacity: 1; } }
</style>
