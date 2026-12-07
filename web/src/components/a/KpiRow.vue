<template>
  <div class="kpis">
    <div class="k">
      <div class="label">在线矿井</div>
      <div class="v"><CountUp :value="kpi.minesOnline" /><span class="of num">/ {{ kpi.minesTotal }}</span><small>座</small></div>
      <div class="sub">{{ regionText }}</div>
    </div>
    <i class="sep" />
    <div class="k">
      <div class="label">测点在线率</div>
      <div class="v"><CountUp :value="onlineRate" :digits="1" /><small>%</small></div>
      <div class="sub"><span class="num">{{ fmt(kpi.sensorsOnline) }} / {{ fmt(kpi.sensors) }}</span> 个测点有数据</div>
    </div>
    <i class="sep" />
    <div class="k" :class="{ hot: kpi.alarmNow > 0 }">
      <div class="label">当前报警</div>
      <div class="v"><CountUp :value="kpi.alarmNow" /><small>条</small></div>
      <div class="sub">另有故障 <span class="num">{{ kpi.faultNow }}</span> 条进行中</div>
    </div>
    <i class="sep" />
    <div class="k">
      <div class="label">今日报警</div>
      <div class="v"><CountUp :value="kpi.alarmToday" /><small>次</small></div>
      <div class="sub">
        <template v-if="diff != null">较昨日同时 <span class="num">{{ diff > 0 ? '↑' : diff < 0 ? '↓' : '' }}{{ Math.abs(diff) }}%</span> · </template>
        设备故障 <span class="num">{{ kpi.faultToday }}</span> 次
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import CountUp from '../CountUp.vue'

const props = defineProps({ kpi: { type: Object, required: true }, regions: { type: Array, default: () => [] } })
const fmt = (n) => (n ?? 0).toLocaleString('en-US')
const onlineRate = computed(() => (props.kpi.sensors ? (props.kpi.sensorsOnline / props.kpi.sensors) * 100 : 0))
const regionText = computed(() => props.regions.map((r) => `${r.name.replace('片区', '').replace('矿井', '')} ${r.online}`).join(' · '))
// 今日报警和昨天同一时刻比（报警口径相同：只算超限、断电、馈电异常）
const diff = computed(() => {
  const y = props.kpi.alarmYesterday
  if (!y) return null
  return Math.round(((props.kpi.alarmToday - y) / y) * 100)
})
</script>

<style scoped>
.kpis { display: flex; align-items: stretch; gap: 0; }
.k { width: 196px; text-align: center; }
.sep { width: 1px; margin: 6px 0; background: linear-gradient(180deg, transparent, rgba(140, 200, 255, 0.35), transparent); }
.label { font-size: 14px; letter-spacing: 3px; color: #8fb0d2; padding-left: 3px; }
.v {
  margin-top: 2px;
  font-size: 48px;
  line-height: 52px;
  color: #f4faff;
  font-weight: 600;
  display: flex;
  align-items: baseline;
  justify-content: center;
}
.v :deep(.num) { font-family: var(--num); font-variant-numeric: tabular-nums; }
.v .of { font-size: 26px; font-weight: 500; color: #a9c2dc; margin-left: 4px; }
.v small { font-size: 15px; font-weight: normal; color: #8fb0d2; margin-left: 4px; }
.sub { margin-top: 2px; font-size: 13px; color: #7f9cbd; white-space: nowrap; }
.sub .num { font-family: var(--num); font-size: 15px; color: #b9d3ec; }
.k.hot .v { color: #ff8091; text-shadow: 0 0 16px rgba(255, 61, 87, 0.55); }
.k.hot .label { color: #ffb3bd; }
</style>
