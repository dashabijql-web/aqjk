<template>
  <div class="cards">
    <div v-for="m in sorted" :key="m.code" class="card" :class="m.status" @click="$emit('select', m.code)">
      <div class="top">
        <i class="dot" />
        <span class="name">{{ m.name }}</span>
        <span class="region">{{ REGIONS[m.region].short }}</span>
      </div>
      <template v-if="m.status !== 'offline'">
        <div class="grid">
          <span class="k">测点</span><span class="v num">{{ m.sensors }}</span>
          <span class="k">报警</span><span class="v num" :class="{ red: m.alarmNow > 0 }">{{ m.alarmNow }}</span>
          <span class="k">CH₄</span><span class="v num" :class="{ red: m.ch4Max >= GAS.ch4.alarm }">{{ m.ch4Max?.toFixed(2) }}<small>%</small></span>
          <span class="k">CO</span><span class="v num" :class="{ red: m.coMax >= GAS.co.alarm }">{{ m.coMax }}<small>ppm</small></span>
        </div>
        <div class="foot">更新 {{ ago(m.lastTime, now) }}</div>
      </template>
      <template v-else>
        <div class="off">数据中断</div>
        <div class="foot">已 {{ ago(m.lastTime, now).replace('前', '') }}未上传</div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { REGIONS } from '../config/mines'
import { GAS } from '../config/dict'
import { ago } from '../utils/format'
import { useNow } from '../composables/useNow'

const props = defineProps({ mines: { type: Array, required: true } })
defineEmits(['select'])
const now = useNow()

// 有问题的排前面：报警 > 故障 > 正常 > 离线
const ORDER = { alarm: 0, fault: 1, normal: 2, offline: 3 }
const sorted = computed(() => [...props.mines].sort((a, b) => ORDER[a.status] - ORDER[b.status]))
</script>

<style scoped>
.cards {
  height: 100%;
  padding: 10px 12px 12px;
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  grid-template-rows: repeat(2, 1fr);
  gap: 10px;
}
.card {
  position: relative;
  padding: 8px 8px 6px 11px;
  display: flex;
  flex-direction: column;
  background: linear-gradient(160deg, rgba(20, 70, 130, 0.45), rgba(6, 26, 56, 0.55));
  border: 1px solid rgba(64, 160, 255, 0.28);
  cursor: pointer;
  transition: transform 0.2s, border-color 0.2s;
}
.card:hover { transform: translateY(-2px); border-color: var(--cyan); }
.card::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
  background: var(--cyan);
  box-shadow: 0 0 8px var(--cyan);
}
.top { display: flex; align-items: center; gap: 6px; }
.dot { width: 8px; height: 8px; border-radius: 50%; background: var(--cyan); box-shadow: 0 0 8px var(--cyan); flex: none; }
.name { font-size: 16px; font-weight: 600; color: #eaf6ff; white-space: nowrap; }
.region {
  margin-left: auto;
  padding: 0 5px;
  font-size: 12px;
  line-height: 18px;
  color: var(--text-dim);
  border: 1px solid rgba(127, 155, 189, 0.35);
}
.grid {
  margin-top: 6px;
  display: grid;
  grid-template-columns: auto 1fr auto 1fr;
  column-gap: 5px;
  row-gap: 2px;
  align-items: baseline;
}
.k { font-size: 12px; color: var(--text-dim); white-space: nowrap; }
.v { font-size: 17px; font-weight: 600; color: #dff3ff; white-space: nowrap; }
.v small { font-size: 11px; color: var(--text-dim); margin-left: 1px; font-weight: 500; }
.v.red { color: var(--alarm); text-shadow: 0 0 8px rgba(255, 61, 87, 0.7); }
.foot { margin-top: auto; font-size: 12px; color: var(--text-faint); }

.card.alarm {
  border-color: var(--alarm);
  background: linear-gradient(160deg, rgba(130, 18, 40, 0.6), rgba(50, 8, 20, 0.6));
  animation: alarm-pulse 1.6s ease-in-out infinite;
}
.card.alarm::before { background: var(--alarm); box-shadow: 0 0 8px var(--alarm); }
.card.alarm .dot { background: var(--alarm); box-shadow: 0 0 8px var(--alarm); animation: blink 0.8s step-end infinite; }

.card.fault { border-color: rgba(255, 154, 46, 0.7); }
.card.fault::before { background: var(--fault); box-shadow: 0 0 8px var(--fault); }
.card.fault .dot { background: var(--fault); box-shadow: 0 0 8px var(--fault); }

.card.offline { filter: grayscale(1); opacity: 0.75; background: rgba(30, 38, 52, 0.55); border-color: rgba(93, 109, 134, 0.5); }
.card.offline::before { background: var(--offline); box-shadow: none; }
.card.offline .dot { background: var(--offline); box-shadow: none; }
.off { margin-top: 10px; font-size: 18px; color: #9aa8bd; letter-spacing: 2px; }
</style>
