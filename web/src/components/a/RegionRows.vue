<template>
  <div class="rows">
    <div class="head">
      <span />
      <span>在线</span>
      <span>测点在线率</span>
      <span>当前报警</span>
      <span>今日报警</span>
    </div>
    <div v-for="r in regions" :key="r.key" class="row">
      <span class="name">{{ r.name }}</span>
      <span class="num" :class="{ warn: r.online < r.total }">{{ r.online }}<i>/{{ r.total }}</i></span>
      <span class="num">{{ rate(r) }}<i>%</i></span>
      <span class="num" :class="{ red: r.alarmNow > 0 }">{{ r.alarmNow }}<em v-if="r.faultNow" class="f" title="进行中的设备故障（断线、基站断电等），不算在报警里">故障 {{ r.faultNow }}</em></span>
      <span class="num">{{ r.alarmToday }}</span>
    </div>
  </div>
</template>

<script setup>
defineProps({ regions: { type: Array, required: true } })
const rate = (r) => (r.sensors ? ((r.sensorsOnline / r.sensors) * 100).toFixed(1) : '—')
</script>

<style scoped>
.rows { display: flex; flex-direction: column; }
.head, .row {
  display: grid;
  grid-template-columns: 96px 56px 1fr 78px 72px;
  align-items: baseline;
  text-align: right;
}
.head { font-size: 13px; color: #7f9cbd; padding-bottom: 6px; }
.row { height: 50px; align-items: center; border-bottom: 1px solid rgba(120, 170, 230, 0.1); }
.name { text-align: left; font-size: 16px; color: #dcecfb; letter-spacing: 1px; }
.row .num { font-family: var(--num); font-size: 24px; font-weight: 600; color: #f4faff; font-variant-numeric: tabular-nums; }
.row .num i { font-style: normal; font-size: 14px; font-weight: 500; color: #7f9cbd; margin-left: 1px; }
.row .num.red { color: #ff6b7f; }
.row .num.warn { color: #ffb066; }
.row .num .f {
  font-family: system-ui, sans-serif;
  font-style: normal;
  font-weight: normal;
  font-size: 13px;
  line-height: 18px;
  padding: 0 5px;
  margin-left: 5px;
  vertical-align: 3px;
  color: #ffb066;
  border: 1px solid rgba(255, 154, 46, 0.45);
  border-radius: 2px;
}
</style>
