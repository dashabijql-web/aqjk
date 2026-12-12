<template>
  <!-- 每项 = 细圆环线性图标 + 左对齐的大字（「深空顶光」，2026-12-07 用户选定）。
       没取到的数显示"—"（A6）；有库的数没算进来或停住了，在副行用靛紫写哪个片区（A5，第十二轮第 6 题 2：别让人把库断看成矿离线、0 报警） -->
  <div class="kpis">
    <!-- 真有矿离线：数字和图标变故障橙，和片区概况"在线"一列一样（第三轮评审第四部分）；只是库断了看不到（没有离线的）：靛紫 -->
    <div class="k" :class="{ off: offline, data: !offline && rtOut.length }">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><path d="M7 20 L12 6 L17 20 M9.2 14 H14.8 M12 6 V20" /><circle cx="12" cy="5" r="1.8" /></g></svg>
      <div class="body">
        <div class="label">在线矿井</div>
        <div class="v"><CountUp :value="kpi.minesOnline" :delay="roll(0)" /><span class="of num">/ {{ kpi.minesTotal }}</span><small>座</small></div>
        <div class="sub">
          <template v-for="(r, i) in regionParts" :key="r.key"><template v-if="i"> · </template><span :class="{ dq: r.dq }" :title="r.title">{{ r.text }}</span></template>
        </div>
      </div>
    </div>
    <div class="k" :class="{ data: kpi.sensors == null || allOut(rtOut) }">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><circle cx="12" cy="16" r="1.4" /><path d="M8.6 12.6 a4.8 4.8 0 0 1 6.8 0 M5.8 9.8 a8.8 8.8 0 0 1 12.4 0" /></g></svg>
      <div class="body">
        <div class="label">测点在线率</div>
        <div class="v"><CountUp :value="onlineRate" :digits="1" :delay="roll(1)" /><small>%</small></div>
        <div class="sub">
          <template v-if="kpi.sensors == null"><span class="dq">暂无数据</span></template>
          <!-- 有片区没取到 / 停住了：去掉"个测点有数据"几个字，给"不含××""新疆停 10:00"让位（副行宽度有限，第十二轮第 6 题 2、第十三轮 #8） -->
          <template v-else-if="rtNote"><span class="num">{{ fmt(kpi.sensorsOnline) }} / {{ fmt(kpi.sensors) }}</span><span class="dq" :title="rtNote.title"> · {{ rtNote.text }}</span></template>
          <template v-else><span class="num">{{ fmt(kpi.sensorsOnline) }} / {{ fmt(kpi.sensors) }}</span> 个测点有数据</template>
        </div>
      </div>
    </div>
    <!-- 第九轮评审：有进行中的就能点——点整块列出全部进行中的报警和故障，点"另有故障 N 条"直接看故障。
         已知的矿有报警照常标红（不因为别的库断了压掉红色） -->
    <div class="k" :class="{ hot: kpi.alarmNow > 0, link: live, data: kpi.alarmNow == null }" :data-pop-trigger="live ? '' : null" :title="liveTitle" @click="live && $emit('open-alarms', 'all')">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><path d="M12 5 L19.5 18.5 H4.5 Z M12 10 V13.6 M12 15.6 V16" /></g></svg>
      <div class="body">
        <div class="label">当前报警</div>
        <button class="v open-center" title="查看报警中心" @click.stop="$emit('center', 'live')"><CountUp :value="kpi.alarmNow" :delay="roll(2)" /><small>条</small></button>
        <div v-if="kpi.alarmNow == null" class="sub"><span class="dq">报警数据{{ liveLoading ? '载入中' : '连接中断' }}</span></div>
        <div v-else-if="liveOut.length" class="sub" :class="{ link: kpi.faultNow > 0 }" @click.stop="kpi.faultNow > 0 ? $emit('open-alarms', 'fault') : live && $emit('open-alarms', 'all')">故障 <span class="num">{{ kpi.faultNow ?? '—' }}</span> 条<span class="dq" :title="liveOutTitle"> · {{ liveOutText }}</span></div>
        <!-- 有平台判的：副行宽度有限，"另有故障 N 条进行中"缩成"故障 N 条"让位（3.11e） -->
        <div v-else-if="platformNow" class="sub" :class="{ link: kpi.faultNow > 0 }" @click.stop="$emit('open-alarms', kpi.faultNow > 0 ? 'fault' : 'all')">故障 <span class="num">{{ kpi.faultNow }}</span> 条<span class="rt"> · 含实时值 <span class="num">{{ platformNow }}</span> 条</span></div>
        <div v-else class="sub" :class="{ link: kpi.faultNow > 0 }" @click.stop="kpi.faultNow > 0 ? $emit('open-alarms', 'fault') : live && $emit('open-alarms', 'all')">另有故障 <span class="num">{{ kpi.faultNow }}</span> 条进行中</div>
      </div>
    </div>
    <div class="k" :class="{ data: kpi.alarmToday == null || allOut(alOut) }" :title="todayTitle">
      <svg class="ico" viewBox="0 0 32 32"><circle cx="16" cy="16" r="15" class="ring" /><g transform="translate(4 4)"><circle cx="12" cy="12" r="7" /><path d="M12 8 V12 L14.8 13.8" /></g></svg>
      <div class="body">
        <div class="label">今日报警<i v-if="kpi.alarmTodayPlatform > 0" class="rt-dot" /></div>
        <button class="v open-center" title="查看报警中心" @click.stop="$emit('center', 'today')"><CountUp :value="kpi.alarmToday" :delay="roll(3)" /><small>次</small></button>
        <div v-if="kpi.alarmToday == null" class="sub"><span class="dq">报警数据{{ alLoading ? '载入中' : '连接中断' }}</span></div>
        <div v-else class="sub">
          <!-- 有片区的报警没取到或停住了：较昨日的百分比不准，不写，写"不含××""陕甘停 10:00"（第十三轮 #8） -->
          <template v-if="alNote"><span class="dq" :title="alNote.title">{{ alNote.text }}</span> · </template>
          <template v-else-if="diff != null">较昨日同时 <span class="num">{{ diff > 0 ? '↑' : diff < 0 ? '↓' : '' }}{{ Math.abs(diff) }}%</span> · </template>
          故障 <span class="num">{{ kpi.faultToday ?? '—' }}</span> 次
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import CountUp from '../CountUp.vue'
import { T } from '../../composables/useIntro'
import { REGIONS } from '../../config/mines'

const props = defineProps({
  kpi: { type: Object, required: true },
  regions: { type: Array, default: () => [] },
  mines: { type: Array, default: () => [] },
  rtOut: { type: Array, default: () => [] }, // 实时没算进来 / 停住的片区（useDataHealth.notIn('rt')）
  alOut: { type: Array, default: () => [] }, // 报警没算进来 / 停住的片区（今日报警）
  platformNow: { type: Number, default: 0 }, // 进行中的报警里，实时读数判出、矿上没有记录的几条
  liveOut: { type: Array, default: () => [] }, // 进行中的报警没算进来 / 停住的片区（当前报警：实时、报警两张表都要有，notIn('live')）
})
defineEmits(['open-alarms', 'center'])
// 3.11e：平台判出、矿上没有记录的写在副行（当前）、悬停（今日）；短时间反复报的合成一次，悬停写矿上原始报了几条
const liveTitle = computed(() => (live.value ? `点击列出全部进行中的报警和故障${props.platformNow ? `\n其中 ${props.platformNow} 条由实时读数判出，暂未收到矿上的报警记录` : ''}` : null))
const todayTitle = computed(() => {
  const k = props.kpi
  if (k.alarmToday == null || k.alarmTodayRaw == null) return null
  const own = k.alarmTodayPlatform || 0
  return [`报警 ${k.alarmToday} 次（同一测点短时间内反复报的算一次），矿上原始上报 ${k.alarmTodayRaw - own} 条`,
    own ? `另有 ${own} 条由实时读数、5 分钟统计判出，矿上没有报警记录` : null,
    k.faultToday != null && k.faultTodayRaw != null ? `故障 ${k.faultToday} 次，矿上原始上报 ${k.faultTodayRaw} 条` : null].filter(Boolean).join('\n')
})
const live = computed(() => (props.kpi.alarmNow ?? 0) + (props.kpi.faultNow ?? 0) > 0)
// 入场（⑥）：第 i 项上浮出来后 0.1 秒开始滚（上浮的时间表在 LayoutA 的 CSS 里，同一个 T）
const roll = (i) => T.kpi + i * T.kpiStep + 0.1
const fmt = (n) => (n == null ? '—' : n.toLocaleString('en-US'))
const onlineRate = computed(() => (props.kpi.sensors ? (props.kpi.sensorsOnline / props.kpi.sensors) * 100 : props.kpi.sensors === 0 ? 0 : null))
const offline = computed(() => props.mines.some((m) => m.status === 'offline'))
// 副行各片区在线几座：没取到的写"新疆 —"，实时停住的写"新疆 5*"（悬停看停在几点），都用靛紫。只有报警停了不标（在线只看实时）
const regionParts = computed(() => props.regions.map((r) => {
  const short = REGIONS[r.key]?.short || r.name.replace('片区', '').replace('矿井', '')
  const p = r.dq?.rtFrozen ? r.dq.rtP : null
  if (r.online == null) return { key: r.key, text: `${short} —`, dq: true, title: r.dq?.state === 'loading' ? '数据载入中' : '这个片区的数据没取到（连接中断）' }
  if (p) return { key: r.key, text: `${short} ${r.online}*`, dq: true, title: p.state === 'stale' ? `实时数据${p.label}` : `实时数据停在 ${p.stop}` }
  return { key: r.key, text: `${short} ${r.online}`, dq: false, title: null }
}))
const names = (list) => list.map((x) => x.short).join('、')
// 这一格的数全是停住或没取到的（所有片区都在 out 里）：整格靛紫
const allOut = (out) => out.length > 0 && props.regions.length > 0 && out.length >= props.regions.length
// 副行的靛紫一句（第十三轮 #8）：有没取到的写"不含新疆、陕甘"，超过 2 个片区放不下，写"3 片区未载入"（悬停看是哪几个）；
// 没有没取到的、但有停住的写"新疆停 10:00""陕甘滞后 3 分"，两个以上写"2 片区停住"。都没有是 null
function note(out, what) {
  const empty = out.filter((x) => x.empty)
  if (empty.length) {
    const loading = empty.every((x) => x.state === 'loading')
    const text = empty.length > 2 ? `${empty.length} 片区${loading ? '载入中' : '未载入'}` : loading ? `${names(empty)}载入中` : `不含${names(empty)}`
    return { text, title: `这几个片区的${what}${loading ? '还在载入' : '没取到'}，上面的数没算它们：\n${names(empty)}` }
  }
  const stuck = out.filter((x) => x.state === 'stale' || x.state === 'down')
  if (!stuck.length) return null
  const text = stuck.length === 1 ? `${stuck[0].short}${stuck[0].label}` : `${stuck.length} 片区${stuck.every((x) => x.state === 'stale') ? '滞后' : '停住'}`
  return { text, title: `这几个片区的${what}停住了，上面的数是停住那一刻的：\n${stuck.map((x) => x.short + x.label).join('\n')}` }
}
const rtNote = computed(() => note(props.rtOut, '实时数据'))
const alNote = computed(() => note(props.alOut, '报警数据'))
const alLoading = computed(() => props.alOut.length > 0 && props.alOut.every((x) => x.label === '载入中'))
const liveLoading = computed(() => props.liveOut.length > 0 && props.liveOut.every((x) => x.label === '载入中'))
// 当前报警：一个片区写"新疆未知""新疆停 10:00""陕甘滞后 3 分"；两个以上放不下，写"N 片区不全"，悬停看各片区
const outItem = (x) => (x.empty ? `${x.short}${x.state === 'loading' ? '载入中' : '未知'}` : `${x.short}${x.label}`)
const liveOutText = computed(() => (props.liveOut.length === 1 ? outItem(props.liveOut[0]) : `${props.liveOut.length} 片区不全`))
const liveOutTitle = computed(() => `这几个片区的报警数据没取到（未知）或停住了，当前报警里没算它们、或是停住那一刻的：\n${props.liveOut.map(outItem).join('\n')}`)
// 今日报警和昨天同一时刻比（报警口径相同：只算超限、断电、馈电异常）
const diff = computed(() => {
  const y = props.kpi.alarmYesterday
  if (!y || props.kpi.alarmToday == null) return null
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
.open-center { background:none;border:none;padding:0;cursor:pointer; }
.open-center:hover { filter:brightness(1.25) }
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
/* 数据没取到 / 只因库断看不到（A5）：靛紫；"—"压暗一点 */
.k.data .v { color: var(--data-light); text-shadow: none; }
.k.data .v .of { color: #8f96c8; }
.k.data .ico { stroke: var(--data-light); filter: drop-shadow(0 0 4px rgba(149, 158, 255, 0.5)); }
.k.data .ico .ring { stroke: rgba(149, 158, 255, 0.45); stroke-dasharray: 3 3; }
.sub .dq { color: var(--data-light); }
.sub .rt { color: #ffb3bd; }
.sub .rt .num { color: #ffd0d6; }
/* 今天有平台判出的：标签旁一个浅红虚线小圈，悬停看几条 */
.rt-dot { display: inline-block; width: 7px; height: 7px; margin-left: 4px; border: 1px dashed rgba(255, 138, 153, 0.95); border-radius: 50%; vertical-align: 1px; }
</style>
