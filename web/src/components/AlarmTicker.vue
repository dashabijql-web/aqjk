<template>
  <div class="ticker">
    <div class="summary">
      <div class="s" :class="{ hot: ongoing.length > 0 }">
        <span class="k">进行中</span><b class="num">{{ ongoing.length }}</b>
      </div>
      <div class="s"><span class="k">今日累计</span><b class="num">{{ today }}</b></div>
      <div class="s"><span class="k">最近一条</span><b class="num small">{{ latest }}</b></div>
    </div>

    <!-- 进行中的报警钉在上面 -->
    <div class="pinned" v-if="ongoing.length">
      <div v-for="a in ongoing.slice(0, 3)" :key="a.id" class="item live" :class="a.level">
        <span class="chip">{{ a.typeName }}</span>
        <div class="main">
          <div class="l1"><span class="mine">{{ a.mineName }}</span><span class="addr">{{ a.address }}</span></div>
          <div class="l2"><span class="num">{{ hhmmss(a.start) }}</span> 起 · 已持续 <span class="num">{{ duration(liveSeconds(a)) }}</span></div>
        </div>
        <span class="val num">{{ valueText(a) }}</span>
      </div>
    </div>

    <!-- 已结束的报警滚动播放，鼠标放上去暂停 -->
    <div class="scroll" :style="{ '--rows': ended.length }">
      <div class="track" :class="{ run: ended.length > visibleRows }" :style="{ animationDuration: ended.length * 3 + 's' }">
        <template v-for="pass in ended.length > visibleRows ? 2 : 1" :key="pass">
          <div v-for="a in ended" :key="pass + a.id" class="item" :class="a.level">
            <span class="chip">{{ a.typeName }}</span>
            <div class="main">
              <div class="l1"><span class="mine">{{ a.mineName }}</span><span class="addr">{{ a.address }}</span></div>
              <div class="l2"><span class="num">{{ hhmmss(a.start) }}</span> · 持续 <span class="num">{{ duration(a.seconds) }}</span> · 已恢复</div>
            </div>
            <span class="val num">{{ valueText(a) }}</span>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { duration, hhmmss, parseTime } from '../utils/format'
import { useNow } from '../composables/useNow'

const props = defineProps({
  alarms: { type: Array, required: true },
  today: { type: Number, default: 0 },
})
const now = useNow()
const visibleRows = 4
const ongoing = computed(() => props.alarms.filter((a) => a.ongoing))
const ended = computed(() => props.alarms.filter((a) => !a.ongoing).slice(0, 20))
const latest = computed(() => hhmmss(props.alarms[0]?.start) || '—')
const liveSeconds = (a) => Math.max(0, Math.round((now.value - parseTime(a.start)) / 1000))
const valueText = (a) => (a.value == null ? '—' : typeof a.value === 'number' ? `${a.value}${a.unit === '%CH4' ? '%' : a.unit}` : a.value)
</script>

<style scoped>
.ticker { height: 100%; display: flex; flex-direction: column; padding: 10px 12px 10px; gap: 8px; }
.summary { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; flex: none; }
.s {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 5px 10px;
  background: rgba(34, 228, 255, 0.06);
  border: 1px solid rgba(64, 160, 255, 0.2);
}
.s .k { font-size: 13px; color: var(--text-dim); white-space: nowrap; margin-right: 6px; }
.s b { font-size: 24px; color: #eaf6ff; line-height: 1; }
.s b.small { font-size: 19px; }
.s.hot { border-color: rgba(255, 61, 87, 0.7); background: rgba(255, 61, 87, 0.12); }
.s.hot b { color: var(--alarm); text-shadow: 0 0 10px rgba(255, 61, 87, 0.8); }

.pinned { display: flex; flex-direction: column; gap: 6px; flex: none; }
.scroll { flex: 1; min-height: 0; overflow: hidden; position: relative; -webkit-mask-image: linear-gradient(180deg, transparent, #000 8%, #000 85%, transparent); mask-image: linear-gradient(180deg, transparent, #000 8%, #000 85%, transparent); }
.track { display: flex; flex-direction: column; gap: 6px; }
.track.run { animation: scroll-up linear infinite; }
.scroll:hover .track { animation-play-state: paused; }
@keyframes scroll-up { from { transform: translateY(0); } to { transform: translateY(calc(-50% - 3px)); } }

.item {
  --c: var(--info);
  display: flex;
  align-items: center;
  gap: 10px;
  height: 52px;
  padding: 0 10px;
  flex: none;
  background: linear-gradient(90deg, rgba(64, 160, 255, 0.1), rgba(64, 160, 255, 0.02));
  border-left: 2px solid var(--c);
}
.item.alarm { --c: var(--alarm); }
.item.fault { --c: var(--fault); }
.item.warn { --c: var(--warn); }
.chip {
  flex: none;
  width: 68px;
  text-align: center;
  font-size: 13px;
  line-height: 22px;
  color: var(--c);
  border: 1px solid var(--c);
  background: color-mix(in srgb, var(--c) 14%, transparent);
}
.main { flex: 1; min-width: 0; }
.l1 { display: flex; gap: 8px; font-size: 15px; white-space: nowrap; }
.mine { color: #eaf6ff; font-weight: 600; flex: none; }
.addr { color: #b9d2ee; overflow: hidden; text-overflow: ellipsis; }
.l2 { font-size: 12px; color: var(--text-faint); margin-top: 2px; }
.l2 .num { font-size: 13px; color: var(--text-dim); }
.val { flex: none; font-size: 18px; font-weight: 600; color: #dff3ff; min-width: 54px; text-align: right; }

.item.live {
  background: linear-gradient(90deg, color-mix(in srgb, var(--c) 30%, transparent), color-mix(in srgb, var(--c) 6%, transparent));
  border: 1px solid color-mix(in srgb, var(--c) 70%, transparent);
  border-left-width: 3px;
}
.item.live.alarm { animation: alarm-pulse 1.6s ease-in-out infinite; }
.item.live .chip { color: #fff; background: var(--c); }
.item.live .l2 { color: color-mix(in srgb, var(--c) 70%, #fff); }
.item.live .val { color: var(--c); text-shadow: 0 0 8px var(--c); }
</style>
