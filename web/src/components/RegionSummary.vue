<template>
  <div class="regions">
    <div v-for="r in regions" :key="r.key" class="row">
      <div class="ring">
        <svg viewBox="0 0 80 80">
          <circle cx="40" cy="40" r="34" class="track" />
          <circle cx="40" cy="40" r="34" class="arc" :class="{ part: r.online < r.total }"
            :stroke-dasharray="`${(r.online / r.total) * C} ${C}`" />
          <circle cx="40" cy="40" r="27" class="inner" />
        </svg>
        <div class="ratio"><b class="num">{{ r.online }}</b><span class="num">/{{ r.total }}</span></div>
      </div>
      <div class="info">
        <div class="name">{{ r.name }} <small>在线 / 接入</small></div>
        <div class="stats">
          <div><span class="k">测点</span><span class="v num">{{ r.sensors.toLocaleString() }}</span></div>
          <div><span class="k">当前报警</span><span class="v num" :class="{ red: r.alarmNow > 0 }">{{ r.alarmNow }}</span></div>
          <div><span class="k">今日报警</span><span class="v num">{{ r.alarmToday }}</span></div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
defineProps({ regions: { type: Array, required: true } })
const C = 2 * Math.PI * 34
</script>

<style scoped>
.regions { height: 100%; padding: 6px 14px 10px; display: flex; flex-direction: column; justify-content: space-around; }
.row { display: flex; align-items: center; gap: 16px; }
.ring { position: relative; width: 70px; height: 70px; flex: none; }
.ring svg { width: 100%; height: 100%; transform: rotate(-90deg); }
.track { fill: none; stroke: rgba(64, 160, 255, 0.15); stroke-width: 5; }
.arc { fill: none; stroke: var(--cyan); stroke-width: 5; stroke-linecap: round; filter: drop-shadow(0 0 4px var(--cyan)); transition: stroke-dasharray 1s; }
.arc.part { stroke: var(--fault); filter: drop-shadow(0 0 4px var(--fault)); }
.inner { fill: rgba(34, 228, 255, 0.06); stroke: rgba(34, 228, 255, 0.25); stroke-dasharray: 2 4; }
.ratio { position: absolute; inset: 0; display: flex; align-items: baseline; justify-content: center; padding-top: 20px; }
.ratio b { font-size: 26px; color: #f2fbff; line-height: 1; }
.ratio span { font-size: 15px; color: var(--text-dim); }
.info { flex: 1; min-width: 0; }
.name { font-size: 17px; font-weight: 600; color: #eaf6ff; letter-spacing: 1px; }
.name small { font-size: 12px; font-weight: 400; color: var(--text-faint); margin-left: 6px; }
.stats {
  margin-top: 6px;
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
}
.stats > div {
  padding: 3px 8px;
  background: rgba(34, 228, 255, 0.06);
  border-left: 2px solid rgba(34, 228, 255, 0.5);
}
.k { display: block; font-size: 12px; color: var(--text-dim); }
.v { font-size: 20px; font-weight: 600; color: #dff3ff; line-height: 1.1; }
.v.red { color: var(--alarm); text-shadow: 0 0 8px rgba(255, 61, 87, 0.7); }
</style>
