<template>
  <div class="st-mat">
    <div class="mat-hd">
      <div class="mat-ttl">
        <span class="bar" />
        <span>井下分站遥测矩阵</span>
        <span class="mat-stat num">
          共 <b>{{ stations.length }}</b> 台 ·
          <i class="ok">{{ okCount }} 正常</i>
          <template v-if="warnCount"> · <i class="warn">{{ warnCount }} 备电/告警</i></template>
          <template v-if="downCount"> · <i class="down">{{ downCount }} 中断/断电</i></template>
        </span>
      </div>
      <div class="mat-acts">
        <button v-if="modelValue" type="button" class="tac-btn active" style="height:24px;font-size:12px" @click="$emit('update:modelValue', '')">
          清除分站筛选 ×
        </button>
      </div>
    </div>

    <div class="mat-grid deck-scroll">
      <button
        v-for="s in stations"
        :key="s.code"
        type="button"
        class="st-tile"
        :class="[s.state, { selected: modelValue === s.code, hot: s.alarmCount > 0 }]"
        :title="`${s.address}\n通讯：${s.commName} · 供电：${s.powerName}\n在线测点：${s.onlineCount}/${s.sensorCount}${s.alarmCount ? ` · 报警 ${s.alarmCount} 条` : ''}`"
        @click="$emit('update:modelValue', modelValue === s.code ? '' : s.code)"
      >
        <div class="t-r1">
          <i class="led" :class="s.state" />
          <span v-if="splitStation(s).num" class="st-no num">{{ splitStation(s).num }}</span>
          <span class="addr">{{ splitStation(s).loc }}</span>
          <span v-if="s.alarmCount" class="al-tag num">{{ s.alarmCount }}报</span>
        </div>
        <div class="t-r2">
          <span class="pwr" :class="pwrCls(s)">{{ pwrShort(s) }}</span>
          <span class="cnt num">{{ s.onlineCount }}/{{ s.sensorCount }}</span>
        </div>
        <div class="t-bar"><i :style="{ width: pct(s) + '%' }" :class="s.state" /></div>
      </button>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  stations: { type: Array, default: () => [] },
  modelValue: { type: String, default: '' },
})
defineEmits(['update:modelValue'])

const okCount = computed(() => props.stations.filter((s) => s.state === 'ok').length)
const warnCount = computed(() => props.stations.filter((s) => s.state === 'warn').length)
const downCount = computed(() => props.stations.filter((s) => s.state === 'down').length)

function pct(s) {
  return s.sensorCount ? Math.round((s.onlineCount / s.sensorCount) * 100) : 0
}
function splitStation(s) {
  const m = String(s.address || '').match(/^(.*?)\s*(\d+#分站|\d+#)$/)
  if (m) return { num: m[2].replace('分站', ''), loc: m[1] || s.address }
  return { num: '', loc: s.address || s.code }
}
function pwrShort(s) {
  if (s.commStatus && s.commStatus !== '0') return s.commName || '通讯中断'
  if (s.powerStatus === '2') return '直流备电'
  if (s.powerStatus === '0') return '电源故障'
  return '交流供电'
}
function pwrCls(s) {
  if ((s.commStatus && s.commStatus !== '0') || s.powerStatus === '0') return 'down'
  if (s.powerStatus === '2') return 'dc'
  return 'ac'
}
</script>

<style scoped>
.st-mat {
  padding: 10px 14px 11px;
  background: linear-gradient(180deg, rgba(8, 24, 48, 0.72), rgba(4, 14, 30, 0.65));
  border: 1px solid var(--deck-border);
  border-radius: 3px;
}
.mat-hd { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; }
.mat-ttl { display: flex; align-items: center; gap: 8px; font-size: 13px; color: var(--ink-1); font-weight: 500; }
.mat-ttl .bar { width: 3px; height: 12px; background: var(--st-cyan); box-shadow: 0 0 8px var(--st-cyan); }
.mat-stat { font-size: 12px; color: var(--ink-3); margin-left: 6px; font-weight: 400; }
.mat-stat b { color: var(--ink-1); font-weight: 600; }
.mat-stat i { font-style: normal; }
.mat-stat .ok { color: var(--st-ok); }
.mat-stat .warn { color: var(--st-fault-soft); }
.mat-stat .down { color: var(--st-alarm-soft); }

.mat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(176px, 1fr));
  gap: 7px;
  max-height: 112px;
  overflow-y: auto;
  padding-right: 2px;
}
.st-tile {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 6px 9px 7px;
  text-align: left;
  font-family: var(--cn);
  background: rgba(7, 22, 44, 0.74);
  border: 1px solid rgba(79, 216, 255, 0.16);
  border-left: 2px solid var(--st-ok);
  border-radius: 2px;
  cursor: pointer;
  transition: background 0.16s, border-color 0.16s, transform 0.14s, box-shadow 0.16s;
}
.st-tile.warn { border-left-color: var(--st-fault); }
.st-tile.down { border-left-color: var(--st-alarm); background: rgba(42, 10, 22, 0.56); }
.st-tile.hot { border-color: rgba(255, 61, 87, 0.45); border-left-color: var(--st-alarm); }
.st-tile:hover {
  background: rgba(16, 44, 84, 0.85);
  border-color: rgba(79, 216, 255, 0.48);
  transform: translateY(-1px);
}
.st-tile.selected {
  background: rgba(20, 68, 120, 0.75);
  border-color: var(--st-cyan);
  box-shadow: 0 0 14px rgba(34, 228, 255, 0.28);
}

.t-r1 { display: flex; align-items: center; gap: 6px; }
.led { width: 6px; height: 6px; border-radius: 50%; flex: none; background: var(--st-ok); box-shadow: 0 0 6px var(--st-ok); }
.led.warn { background: var(--st-fault); box-shadow: 0 0 6px var(--st-fault); }
.led.down { background: var(--st-alarm); box-shadow: 0 0 8px var(--st-alarm); }
.st-no {
  flex: none;
  padding: 0 4px;
  font-size: 11px;
  line-height: 15px;
  color: var(--st-cyan-soft);
  background: rgba(34, 228, 255, 0.12);
  border: 1px solid rgba(79, 216, 255, 0.3);
  border-radius: 2px;
}
.addr { flex: 1; min-width: 0; font-size: 12.5px; color: var(--ink-1); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.al-tag {
  flex: none;
  padding: 0 4px;
  font-size: 11px;
  line-height: 15px;
  color: #ffb3bd;
  background: rgba(255, 61, 87, 0.26);
  border: 1px solid rgba(255, 61, 87, 0.55);
  border-radius: 2px;
}

.t-r2 { display: flex; align-items: center; justify-content: space-between; font-size: 11.5px; }
.pwr { color: var(--ink-3); }
.pwr.dc { color: var(--st-fault-soft); }
.pwr.down { color: var(--st-alarm-soft); }
.cnt { color: var(--ink-2); font-size: 12px; }

.t-bar { height: 2px; background: rgba(120, 170, 230, 0.14); border-radius: 1px; overflow: hidden; }
.t-bar i { display: block; height: 100%; background: var(--st-ok); transition: width 0.4s var(--ease-deck); }
.t-bar i.warn { background: var(--st-fault); }
.t-bar i.down { background: var(--st-alarm); }
</style>
