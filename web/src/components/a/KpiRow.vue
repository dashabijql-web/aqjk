<template>
  <!-- 每项 = 细圆环线性图标 + 左对齐的大字（「深空顶光」，2026-12-07 用户选定） -->
  <div class="kpis">
    <!-- 有矿离线：数字和图标变故障橙，和片区概况"在线"一列一样（第三轮评审第四部分） -->
    <div class="k" :class="{ off: kpi.minesOnline < kpi.minesTotal }">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><path d="M7 20 L12 6 L17 20 M9.2 14 H14.8 M12 6 V20" /><circle cx="12" cy="5" r="1.8" /></g></svg>
      <div class="body">
        <div class="label">在线矿井</div>
        <div class="v"><CountUp :value="kpi.minesOnline" :delay="roll(0)" /><span class="of num">/ {{ kpi.minesTotal }}</span><small>座</small></div>
        <div class="sub">{{ regionText }}</div>
      </div>
    </div>
    <div class="k">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><circle cx="12" cy="16" r="1.4" /><path d="M8.6 12.6 a4.8 4.8 0 0 1 6.8 0 M5.8 9.8 a8.8 8.8 0 0 1 12.4 0" /></g></svg>
      <div class="body">
        <div class="label">测点在线率</div>
        <div class="v"><CountUp :value="onlineRate" :digits="1" :delay="roll(1)" /><small>%</small></div>
        <div class="sub"><span class="num">{{ fmt(kpi.sensorsOnline) }} / {{ fmt(kpi.sensors) }}</span> 个测点有数据</div>
      </div>
    </div>
    <!-- 第九轮评审：有进行中的就能点——点整块列出全部进行中的报警和故障，点"另有故障 N 条"直接看故障 -->
    <div class="k" :class="{ hot: kpi.alarmNow > 0, link: live }" :data-pop-trigger="live ? '' : null" :title="live ? '点击列出全部进行中的报警和故障' : null" @click="live && $emit('open-alarms', 'all')">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><path d="M12 5 L19.5 18.5 H4.5 Z M12 10 V13.6 M12 15.6 V16" /></g></svg>
      <div class="body">
        <div class="label">当前报警</div>
        <div class="v"><CountUp :value="kpi.alarmNow" :delay="roll(2)" /><small>条</small></div>
        <div class="sub" :class="{ link: kpi.faultNow > 0 }" @click.stop="kpi.faultNow > 0 ? $emit('open-alarms', 'fault') : live && $emit('open-alarms', 'all')">另有故障 <span class="num">{{ kpi.faultNow }}</span> 条进行中</div>
      </div>
    </div>
    <div class="k">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><circle cx="12" cy="12" r="7" /><path d="M12 8 V12 L14.8 13.8" /></g></svg>
      <div class="body">
        <div class="label">今日报警</div>
        <div class="v"><CountUp :value="kpi.alarmToday" :delay="roll(3)" /><small>次</small></div>
        <div class="sub">
          <template v-if="diff != null">较昨日同时 <span class="num">{{ diff > 0 ? '↑' : diff < 0 ? '↓' : '' }}{{ Math.abs(diff) }}%</span> · </template>
          故障 <span class="num">{{ kpi.faultToday }}</span> 次
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import CountUp from '../CountUp.vue'
import { T } from '../../composables/useIntro'

const props = defineProps({ kpi: { type: Object, required: true }, regions: { type: Array, default: () => [] } })
defineEmits(['open-alarms'])
const live = computed(() => props.kpi.alarmNow + props.kpi.faultNow > 0)
// 入场（⑥）：第 i 项上浮出来后 0.1 秒开始滚（上浮的时间表在 LayoutA 的 CSS 里，同一个 T）
const roll = (i) => T.kpi + i * T.kpiStep + 0.1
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
.kpis { display: flex; align-items: stretch; gap: 18px; }
.k { position: relative; width: 206px; display: flex; align-items: center; gap: 10px; text-align: left; }
.ico {
  flex: none;
  width: 34px;
  height: 34px;
  margin-top: 4px;
  fill: none;
  stroke: #8fe9ff;
  stroke-width: 1.3;
  stroke-linecap: round;
  stroke-linejoin: round;
  filter: drop-shadow(0 0 4px rgba(34, 228, 255, 0.6));
}
.ico .ring { stroke: rgba(79, 216, 255, 0.45); stroke-width: 1; }
.body { min-width: 0; }
.label { font-size: 14px; letter-spacing: 2px; color: #8fb0d2; }
.v {
  margin-top: 2px;
  font-size: 46px;
  line-height: 52px;
  color: #f4faff;
  font-weight: 600;
  display: flex;
  align-items: baseline;
  justify-content: flex-start;
}
.v :deep(.num) { font-family: var(--num); font-variant-numeric: tabular-nums; }
.v .of { font-size: 26px; font-weight: 500; color: #a9c2dc; margin-left: 4px; }
.v small { font-size: 15px; font-weight: normal; color: #8fb0d2; margin-left: 4px; }
/* 副行从图标下方起排，免得比文字区宽、往右冲出去 */
.sub { margin-top: 2px; margin-left: -44px; font-size: 13px; color: #7f9cbd; white-space: nowrap; }
.sub .num { font-family: var(--num); font-size: 15px; color: #b9d3ec; }
/* 有报警：数字正红（原来的 #ff8091 偏粉），图标一起变红 */
.k.hot .v { color: #ff4d64; text-shadow: 0 0 14px rgba(255, 61, 87, 0.45); }
.k.hot .label { color: #ffb3bd; }
.k.hot .ico { stroke: #ff8a99; filter: drop-shadow(0 0 4px rgba(255, 61, 87, 0.7)); }
.k.hot .ico .ring { stroke: rgba(255, 77, 100, 0.5); }
/* 能点的"当前报警"：悬停微微提亮 */
.k.link { cursor: pointer; }
.k.link:hover .v { filter: brightness(1.15); }
.k.link:hover .label { text-decoration: underline; text-underline-offset: 4px; }
.sub.link:hover { color: #ffc47e; }
.k.off .v { color: #ffb066; text-shadow: 0 0 14px rgba(255, 154, 46, 0.35); }
.k.off .v .of { color: #c9a37c; }
.k.off .label { color: #ffcf9e; }
.k.off .ico { stroke: #ffc47e; filter: drop-shadow(0 0 4px rgba(255, 154, 46, 0.65)); }
.k.off .ico .ring { stroke: rgba(255, 154, 46, 0.5); }
</style>
