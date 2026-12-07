<template>
  <div class="kpis">
    <div v-for="k in items" :key="k.key" class="kpi" :class="k.cls">
      <div class="icon" v-html="k.icon" />
      <div class="info">
        <div class="label">{{ k.label }}</div>
        <div class="value">
          <CountUp :value="k.value" />
          <span v-if="k.total != null" class="total num">/{{ k.total }}</span>
          <span class="unit">{{ k.unit }}</span>
        </div>
      </div>
      <i class="bar" />
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import CountUp from './CountUp.vue'

const props = defineProps({ kpi: { type: Object, required: true } })

const ICON = {
  mine: '<svg viewBox="0 0 32 32"><path d="M4 26h24M7 26V14l9-7 9 7v12M12 26v-7h8v7" fill="none" stroke="currentColor" stroke-width="2"/></svg>',
  sensor: '<svg viewBox="0 0 32 32"><circle cx="16" cy="16" r="3" fill="currentColor"/><path d="M10 10a8.5 8.5 0 0 0 0 12M22 10a8.5 8.5 0 0 1 0 12M6 6a14 14 0 0 0 0 20M26 6a14 14 0 0 1 0 20" fill="none" stroke="currentColor" stroke-width="2"/></svg>',
  station: '<svg viewBox="0 0 32 32"><rect x="6" y="5" width="20" height="9" fill="none" stroke="currentColor" stroke-width="2"/><rect x="6" y="18" width="20" height="9" fill="none" stroke="currentColor" stroke-width="2"/><circle cx="11" cy="9.5" r="1.6" fill="currentColor"/><circle cx="11" cy="22.5" r="1.6" fill="currentColor"/></svg>',
  alarm: '<svg viewBox="0 0 32 32"><path d="M16 4a8 8 0 0 0-8 8v7l-3 4h22l-3-4v-7a8 8 0 0 0-8-8zM13 26a3 3 0 0 0 6 0" fill="none" stroke="currentColor" stroke-width="2"/></svg>',
  today: '<svg viewBox="0 0 32 32"><rect x="5" y="7" width="22" height="20" fill="none" stroke="currentColor" stroke-width="2"/><path d="M5 13h22M11 4v6M21 4v6M10 18h4M18 18h4M10 22h4" stroke="currentColor" stroke-width="2"/></svg>',
  fault: '<svg viewBox="0 0 32 32"><path d="M13 19l-3 3a4 4 0 0 1-6-6l3-3M19 13l3-3a4 4 0 0 1 6 6l-3 3M12 6l1 4M6 12l4 1M20 26l-1-4M26 20l-4-1" fill="none" stroke="currentColor" stroke-width="2"/></svg>',
}

const items = computed(() => {
  const k = props.kpi
  return [
    { key: 'mines', label: '在线矿井', value: k.minesOnline, total: k.minesTotal, unit: '座', icon: ICON.mine,
      cls: k.minesOnline < k.minesTotal ? 'dim-warn' : '' },
    { key: 'sensors', label: '监测测点', value: k.sensors, unit: '个', icon: ICON.sensor },
    { key: 'stations', label: '监控分站', value: k.stations, unit: '台', icon: ICON.station },
    { key: 'alarmNow', label: '当前报警', value: k.alarmNow, unit: '条', icon: ICON.alarm, cls: k.alarmNow > 0 ? 'hot' : '' },
    { key: 'alarmToday', label: '今日报警', value: k.alarmToday, unit: '次', icon: ICON.today },
    { key: 'faultToday', label: '今日故障', value: k.faultToday, unit: '次', icon: ICON.fault },
  ]
})
</script>

<style scoped>
.kpis {
  height: 104px;
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 10px;
}
.kpi {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 8px 0 12px;
  background:
    radial-gradient(ellipse at 50% 120%, rgba(34, 228, 255, 0.22), transparent 65%),
    linear-gradient(180deg, rgba(14, 54, 108, 0.55), rgba(6, 24, 52, 0.35));
  border: 1px solid var(--line);
  overflow: hidden;
}
.icon {
  flex: none;
  width: 34px;
  height: 34px;
  padding: 6px;
  color: var(--cyan);
  border: 1px solid rgba(34, 228, 255, 0.4);
  transform: rotate(45deg);
  background: rgba(34, 228, 255, 0.08);
  box-shadow: inset 0 0 10px rgba(34, 228, 255, 0.25);
}
.icon :deep(svg) { width: 100%; height: 100%; transform: rotate(-45deg); }
.info { min-width: 0; }
.label { font-size: 15px; color: var(--text-dim); letter-spacing: 1px; white-space: nowrap; }
.value {
  margin-top: 2px;
  display: flex;
  align-items: baseline;
  white-space: nowrap;
}
.value :deep(.num) {
  font-size: 34px;
  font-weight: 700;
  line-height: 1;
  color: #f2fbff;
  text-shadow: 0 0 14px rgba(34, 228, 255, 0.6);
}
.total { font-size: 20px !important; color: var(--text-dim) !important; text-shadow: none !important; margin-left: 1px; }
.unit { margin-left: 3px; font-size: 13px; color: var(--text-dim); }
.bar {
  position: absolute;
  left: 15%;
  right: 15%;
  bottom: 0;
  height: 2px;
  background: linear-gradient(90deg, transparent, var(--cyan), transparent);
  box-shadow: 0 0 10px var(--cyan);
}

.kpi.hot {
  border-color: rgba(255, 61, 87, 0.8);
  background:
    radial-gradient(ellipse at 50% 120%, rgba(255, 61, 87, 0.35), transparent 65%),
    linear-gradient(180deg, rgba(90, 16, 36, 0.6), rgba(40, 8, 20, 0.4));
  animation: alarm-pulse 1.6s ease-in-out infinite;
}
.kpi.hot .icon { color: var(--alarm); border-color: rgba(255, 61, 87, 0.7); background: rgba(255, 61, 87, 0.12); box-shadow: inset 0 0 10px rgba(255, 61, 87, 0.4); }
.kpi.hot .value :deep(.num) { color: #ffe3e7; text-shadow: 0 0 14px rgba(255, 61, 87, 0.9); }
.kpi.hot .bar { background: linear-gradient(90deg, transparent, var(--alarm), transparent); box-shadow: 0 0 10px var(--alarm); }
.kpi.hot .label { color: #ffb3bd; }
.kpi.dim-warn .total { color: var(--fault) !important; }
</style>
