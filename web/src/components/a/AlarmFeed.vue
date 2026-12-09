<template>
  <div class="feed" :class="{ lite: LITE }">
    <!-- 进行中：报警红、故障橙，置顶 -->
    <div v-if="!live.length" class="calm"><i />当前没有进行中的报警和故障</div>
    <!-- 点卡片：地图、巡视卡跳到这个矿（第三轮评审第二部分第 3 条） -->
    <div v-for="a in live.slice(0, MAX_LIVE)" :key="a.id" class="card" :class="[a.level, { sweep: a.id === fresh }]" :title="`点击查看${a.mineName}`" @click="$emit('select', a.mineCode)">
      <div class="l1">
        <span class="chip">{{ a.typeName }}</span>
        <span class="mine">{{ a.mineName }}</span>
        <span class="dur">已持续 <b class="num">{{ duration(liveSeconds(a)) }}</b></span>
      </div>
      <div class="l2">
        <span class="addr" :title="a.address">{{ a.address }}</span>
        <span class="val" v-if="valueText(a)">{{ valueText(a) }}</span>
      </div>
      <div class="l3" v-if="typeof a.value === 'number' && a.alarmValue">报警值 <span class="num">{{ a.alarmValue }}</span>{{ unitText(a.unit) }} · {{ hhmmss(a.start) }} 开始</div>
    </div>

    <!-- 最近恢复：一律冷灰，不再挂红橙标签 -->
    <div class="sub-t">最近恢复</div>
    <TransitionGroup name="row" tag="div" class="ended">
      <div v-for="a in ended" :key="a.id" class="row">
        <span class="t num">{{ hhmmss(a.end).slice(0, 5) }}</span>
        <span class="m">{{ a.mineName }}</span>
        <span class="a" :title="full(a)">{{ what(a) }}<em>{{ a.address }}</em></span>
        <span class="d num">{{ duration(a.seconds) }}</span>
      </div>
    </TransitionGroup>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useNow } from '../../composables/useNow'
import { parseTime, duration, hhmmss } from '../../utils/format'
import { what, full, unitText, valueText, byUrgency } from '../../utils/alarmText'
import { LITE } from '../../config/lite'

const props = defineProps({
  alarms: { type: Array, required: true },
  fresh: { type: String, default: null }, // 报警时刻（④）刚弹出的那条：卡片扫过一道亮光
})
defineEmits(['select'])
const MAX_LIVE = 2
const now = useNow()

// 标校是例行标定，不算报警，这里也不显示
const shown = computed(() => props.alarms.filter((a) => a.level !== 'info'))
// 进行中：甲烷、CO 超限最前（只有它们触发报警时刻），然后是其余报警、故障；同级按开始时间新的在前
const live = computed(() => shown.value.filter((a) => a.ongoing).sort(byUrgency))
const ended = computed(() => shown.value.filter((a) => !a.ongoing).slice(0, live.value.length ? 4 : 7))

const liveSeconds = (a) => Math.max(0, Math.round((now.value - parseTime(a.start)) / 1000))
// "最近恢复"一行用简短说法（局扇停、风筒无风、CO超限，见 utils/alarmText.js），鼠标放上去看完整说法
</script>

<style scoped>
.feed { display: flex; flex-direction: column; }
.calm { display: flex; align-items: center; gap: 8px; height: 44px; font-size: 15px; color: #9fe9ff; }
.calm i { width: 8px; height: 8px; border-radius: 50%; background: #22e4ff; box-shadow: 0 0 8px #22e4ff; }

.card {
  position: relative;
  padding: 7px 12px 7px 14px;
  margin-bottom: 6px;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0.2), rgba(255, 61, 87, 0.04));
  border-left: 3px solid var(--alarm);
}
.card { cursor: pointer; }
.card:hover { filter: brightness(1.18); }
.card.fault { background: linear-gradient(90deg, rgba(255, 154, 46, 0.16), rgba(255, 154, 46, 0.03)); border-left-color: var(--fault); }
.card.alarm { animation: breathe 2.4s ease-in-out infinite; }
@keyframes breathe { 50% { background-color: rgba(255, 61, 87, 0.08); } }
/* 报警时刻（④）：新卡从上面滑进来，扫过一道亮光 */
.card.sweep { overflow: hidden; animation: cardIn 0.5s ease-out both, breathe 2.4s ease-in-out 0.5s infinite; }
@keyframes cardIn { from { opacity: 0; transform: translateY(-10px); } }
/* 低功耗模式（?lite=1）：不呼吸。背景色动画每帧都要重画，整页就一直按屏幕刷新率（笔记本 120Hz）出帧，别处限了帧也白限 */
.lite .card.alarm { animation: none; }
.lite .card.sweep { animation: cardIn 0.5s ease-out both; }
.card.sweep::after {
  content: '';
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  width: 40%;
  pointer-events: none;
  background: linear-gradient(90deg, rgba(255, 120, 140, 0), rgba(255, 160, 175, 0.45), rgba(255, 120, 140, 0));
  transform: translateX(-100%);
  animation: sweep 1.1s ease-in-out 0.3s both;
}
@keyframes sweep { to { transform: translateX(260%); } }
.l1 { display: flex; align-items: center; gap: 8px; }
/* 类型小标：半透底 + 细边（和地图标牌「细边色条」一致；原来是实心色块，第三轮评审第四部分） */
.chip { padding: 0 6px; font-size: 13px; line-height: 18px; color: #ffa3b0; background: rgba(255, 61, 87, 0.22); border: 1px solid rgba(255, 61, 87, 0.55); border-radius: 2px; }
.fault .chip { color: #ffc47e; background: rgba(255, 154, 46, 0.2); border-color: rgba(255, 154, 46, 0.55); }
.mine { font-size: 16px; color: #fff; font-weight: 600; }
.dur { margin-left: auto; font-size: 13px; color: #c9b3b8; }
.fault .dur { color: #d2bfa8; }
.dur b { font-family: var(--num); font-size: 15px; font-weight: 500; color: #ffe1e5; }
.l2 { display: flex; align-items: baseline; gap: 10px; margin-top: 4px; }
.addr { flex: 1; min-width: 0; font-size: 14px; color: #e4eef8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.val { font-family: var(--num); font-size: 20px; font-weight: 600; color: #ff8091; white-space: nowrap; }
.fault .val { color: #ffb066; }
.l3 { margin-top: 2px; font-size: 13px; color: #b79aa0; }
.l3 .num { font-family: var(--num); font-size: 14px; }

.sub-t { margin: 6px 0 2px; font-size: 13px; color: #7f9cbd; letter-spacing: 1px; }
.ended { display: flex; flex-direction: column; }
.row {
  display: grid;
  grid-template-columns: 40px 60px 1fr 58px;
  gap: 6px;
  align-items: baseline;
  height: 30px;
  line-height: 30px;
  font-size: 14px;
  color: #8fa8c4;
  border-bottom: 1px solid rgba(120, 170, 230, 0.08);
}
.row .t { font-family: var(--num); font-size: 15px; color: #7f9cbd; }
.row .m { color: #b4c9de; white-space: nowrap; }
.row .a { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; color: #9db4cc; }
.row .a em { font-style: normal; font-size: 13px; color: #6f8aa8; margin-left: 8px; }
.row .d { text-align: right; font-family: var(--num); font-size: 15px; color: #7f9cbd; }
.row-enter-active { transition: all 0.6s ease; }
.row-enter-from { opacity: 0; transform: translateY(-8px); }
.row-leave-active { display: none; }
</style>
