<template>
  <section class="overview" role="dialog" :aria-label="`${mine.name}单矿概览`">
    <header v-if="target" class="trail">
      <button @click="$emit('close')">全国大屏</button> / <button @click="$emit('overview')">{{ mine.fullName }}</button>
      <template v-if="pointsKind !== null"> / <button @click="$emit('back')">全矿测点</button></template> / <strong>测点历史</strong>
      <button class="prev" @click="$emit('back')">‹ 返回</button>
      <button ref="closeBtn" class="close" aria-label="关闭测点历史" @click="$emit('close')">×</button>
    </header>
    <header v-else>
      <button class="back" @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m11 5-7 7 7 7m-7-7h16" /></svg>全国大屏</button>
      <nav aria-label="切换矿井">
        <button v-for="m in data.mines" :key="m.code" :aria-pressed="m.code === mine.code" @click="$emit('change', m.code)">
          <i class="dot" :class="link || m.dq ? 'unknown' : m.status" />{{ m.name }}
        </button>
      </nav>
      <button ref="closeBtn" class="close" aria-label="关闭单矿概览" @click="$emit('close')"><svg viewBox="0 0 24 24"><path d="m5 5 14 14M5 19 19 5" /></svg></button>
    </header>

    <PointHistory v-if="target" :key="target.key" :target="target" :mine="mine" :data="data" :link="link" :mock="mock" @lost="$emit('lost',$event)" />
    <MinePoints :paused="!!target" v-show="!target" v-if="pointsKind !== null" :key="mine.code" :mine="mine" :mock="mock" :data="data" :link="link" :initial-kind="pointsKind"
      @history="$emit('history', $event)" @back="$emit('points', null)" @lost="$emit('lost', $event)" />
    <div v-else-if="!target" class="main">
      <section class="identity">
        <div class="region"><svg viewBox="0 0 24 24"><path d="M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0Z"/><circle cx="12" cy="10" r="3"/></svg>{{ REGIONS[mine.region]?.name }}<span />最后上传 {{ mine.lastTime ?? '—' }}</div>
        <h2 :class="{ long: mine.fullName.length > 10 }">{{ mine.fullName }}</h2>
        <div class="condition">
          <span v-if="link" class="unknown">{{ link.kind === 'offline' ? '与平台连接中断' : '数据获取失败' }} · 以下为上次快照</span>
          <span v-else-if="mine.dq" class="unknown">{{ db && db.state !== 'ok' ? dbSentence(db, true) : mine.dq.label }}</span>
          <span v-else :class="mine.status"><i class="dot" />{{ states[mine.status] }}</span>
        </div>
        <div class="coverage" :class="{ dim: link || mine.dq?.rtFrozen }">
          <div><span class="metric">测点在线率</span><strong>{{ onlineRate }}<small v-if="onlineRate !== '—'"> %</small></strong></div>
          <div><span class="metric">有数据测点 / 总数</span><strong>{{ mine.sensorsOnline ?? '—' }}<small> / {{ mine.sensors ?? '—' }}</small></strong></div>
          <div><span class="metric">关联分站</span><strong>{{ mine.stations ?? '—' }}<small> 个</small></strong></div>
        </div>
      </section>

      <section class="trend">
        <WingTitle title="井下气体监测">
          <template #sub><span v-if="db && db.stats !== 'ok'" class="unknown">统计{{ db.statsText }}</span><span v-else>近 24 小时 · 每小时最高值</span></template>
        </WingTitle>
        <h3>
          <button v-for="g in gases" :key="g.key" :aria-pressed="gas === g.key" :class="{ dim: link || mine.dq?.rtFrozen }" @click="gas = g.key">
            <SensorIcon class="sensor" :kind="g.key" />
            <span class="gas-info">{{ g.name }}最高值<span v-if="g.at?.value > 0 && g.at.alarm > 0"> · 报警值 {{ g.at.alarm }} {{ g.unit }}</span>
              <strong :class="{ alarm: g.at?.alarm > 0 && g.at.value >= g.at.alarm }">{{ g.at?.value ?? '—' }} <small>{{ g.unit }}</small></strong>
            </span>
            <span class="where" :title="g.at?.address">{{ g.at?.address }}</span>
          </button>
        </h3>
        <GasTrend :gas="gases.find(g => g.key === gas)" :data="data" class="chart" :class="{ dim: link || db?.stats === 'stale' }" />
      </section>

      <section class="sensors">
        <div class="sensor-head"><WingTitle title="重点传感器在线" sub="在线 / 总数" />
          <button class="view-all" @click="$emit('points', '')">查看全矿测点 →</button>
        </div>
        <div class="kinds" :class="{ dim: link || mine.dq?.rtFrozen }">
          <button v-for="k in kinds" :disabled="!k.total" @click="$emit('points', k.key)" :key="k.key" class="kind" :class="{ fault: k.online != null && k.online < k.total }">
            <SensorIcon class="sensor" :kind="k.key" /><span>{{ k.name }}</span>
            <span v-if="k.total == null" class="unknown">未载入</span><span v-else-if="k.total === 0" class="muted">未接入</span>
            <strong v-else>{{ k.online ?? '—' }}<small> / {{ k.total }}</small></strong>
          </button>
        </div>
      </section>
    </div>

    <aside v-if="!target" class="events">
      <WingTitle :title="offline ? '离线前未恢复的气体报警' : '实时报警与故障'" />
      <div class="counts" :class="{ dim: link || mine.dq?.alFrozen }">
        <div v-for="c in counts" :key="c.label"><span class="metric">{{ c.label }}</span>
          <strong :class="c.value ? c.level : null">{{ c.value ?? '—' }}<small> {{ c.unit }}</small></strong>
        </div>
      </div>
      <div v-if="eventNote" class="note unknown">{{ eventNote }}</div>
      <div class="rows" tabindex="0" aria-label="当前报警和故障列表" :key="mine.code" :class="{ dim: link || mine.dq?.alFrozen || mine.dq?.rtFrozen }">
        <article v-for="{ a, removed } in events" :key="a.id" :class="a.level" :title="full(a)">
          <div class="event-head">
            <svg viewBox="0 0 24 24"><path d="M10.3 4a2 2 0 0 1 3.4 0l8.1 14a2 2 0 0 1-1.7 3H3.9a2 2 0 0 1-1.7-3Z M12 9v5m0 2v2"/></svg>
            {{ what(a) }}<span v-if="srcTag(a)" class="src-tag">{{ srcTag(a).text }}</span>
            <time>{{ a.start?.slice(5) }} {{ a.unreported ? '检出' : '开始' }}</time>
          </div>
          <div class="event-body">
            <div><button class="curve-link" @click="$emit('alarm',a)" title="查看测点曲线">{{ a.address || '位置未提供' }} <span>⌁</span></button>
              <div class="meta">{{ [limitText(a), repeatText(a), backText(a)].filter(Boolean).join(' · ') }}</div>
            </div>
            <div class="reading">
              <span v-if="removed">测点失效 · 未收结束 · 峰值</span><span v-else-if="offline">离线前</span><span v-else-if="isLost(a)">断线前峰值</span>
              <strong v-if="typeof a.value === 'number'">{{ a.value }} <small>{{ unitText(a.unit) }}</small></strong>
              <span v-else-if="a.value && !what(a).includes(a.value)">{{ a.value }}</span>
            </div>
          </div>
          <MineReport :alarm="a" />
        </article>
        <div v-if="!events.length && !eventNote" class="empty">
          <svg viewBox="0 0 56 56"><path d="m28 4 20 8v14q0 16-20 26Q8 42 8 26V12Z M18 27l7 7 14-15"/></svg>当前无进行中的报警或故障
        </div>
      </div>
      <section class="recent" :class="{ dim: link || mine.dq?.alFrozen }">
        <WingTitle title="最近结束" />
        <div v-for="a in recent" :key="a.id" class="record">
          <div class="history" :title="full(a)">
            <time>{{ a.end?.slice(5, 16) }}</time>
            <div><b>{{ what(a) }}</b><span v-if="srcTag(a)"> · {{ srcTag(a).text }}</span><button class="curve-link" @click="$emit('alarm',a)" title="查看测点曲线">{{ a.address || '位置未提供' }} <span>⌁</span></button></div>
            <span>{{ notRecovered(a)?.text || endedDur(a) }}</span>
          </div>
          <details v-if="a.report"><summary>矿方原因与处置</summary><MineReport :alarm="a" /></details>
        </div>
        <p v-if="!recent.length" class="muted">{{ mine.alarmToday == null ? '报警数据未载入' : '近期列表中暂无该矿记录' }}</p>
      </section>
    </aside>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { dbSentence } from '../../composables/useDataHealth'
import { liveOf, what, full, unitText, notRecovered, endedDur, isLost, srcTag, repeatText, limitText, backText } from '../../utils/alarmText'
import PointHistory from './PointHistory.vue'
import GasTrend from './GasTrend.vue'
import MinePoints from './MinePoints.vue'
import MineReport from './MineReport.vue'
import WingTitle from './WingTitle.vue'
import { REGIONS } from '../../config/mines'
import SensorIcon from './SensorIcon.vue'

const props = defineProps({
  target: Object, mock: Boolean, pointsKind: { type: String, default: null },
  mine: { type: Object, required: true }, data: { type: Object, required: true },
  link: { type: Object, default: null }, db: { type: Object, default: null },
})
defineEmits(['change', 'close', 'points', 'lost', 'history', 'alarm', 'back', 'overview'])
const closeBtn = ref(null)
onMounted(() => closeBtn.value.focus({ preventScroll: true }))
const states = { normal: '运行正常', alarm: '报警中', fault: '设备故障', offline: '矿井离线', unknown: '数据不全' }
const offline = computed(() => props.mine.status === 'offline')
const onlineRate = computed(() => {
  const { sensors, sensorsOnline } = props.mine
  return sensors && sensorsOnline != null ? (100 * sensorsOnline / sensors).toFixed(1) : '—'
})
const counts = computed(() => {
  const m = props.mine
  return [
    { label: '当前报警', value: offline.value ? null : m.alarmNow, level: 'alarm', unit: '条' },
    { label: '当前故障', value: offline.value ? null : m.faultNow, level: 'fault', unit: '条' },
    { label: '今日报警', value: m.alarmToday, unit: '次' },
    { label: '今日故障', value: m.faultToday, unit: '次' },
  ]
})
const kinds = computed(() => (props.data.sensorKinds || []).map(k => {
  const m = k.mines.find(m => m.code === props.mine.code)
  return { key: k.key, name: k.name, online: m?.online, total: m?.total }
}))
const eventNote = computed(() => {
  const m = props.mine
  if (props.link) return '平台数据未更新，当前状态待确认'
  if (offline.value) return '矿井离线，当前报警不统计'
  if (m.alarmNow == null || m.faultNow == null || m.status === 'unknown') return '数据不全，无法确认当前报警和故障'
  if (m.dq?.alFrozen || m.dq?.rtFrozen) return '数据未更新，以下为上次快照'
  return ''
})
const events = computed(() => {
  const m = props.mine
  const list = offline.value ? m.gasBeforeOffline || [] : liveOf(props.data.alarms, props.data.mines, m.code)
  return [...list.map(a => ({ a })), ...(m.gasRemoved || []).map(r => ({ a: r.alarm, removed: true }))]
})

// 当前报警多时给它留出更多空间；结束记录只从首页快照中筛选。
const recent = computed(() => props.data.alarms
  .filter(a => !a.ongoing && a.level !== 'info' && a.mineCode === props.mine.code)
  .slice(0, Math.max(2, 5 - events.value.length)))

const gases = computed(() => [
  { key: 'ch4', name: '甲烷', unit: '%', at: props.mine.ch4At, trend: props.mine.ch4Trend },
  { key: 'co', name: '一氧化碳', unit: 'ppm', at: props.mine.coAt, trend: props.mine.coTrend },
])
// 默认与巡视卡一致；用户手动切换后，刷新和切矿都保留选择。
const gas = ref(props.mine.coAt?.value > 0 || props.mine.coAlarm24h > 0 ? 'co' : 'ch4')
</script>

<style scoped>
.overview {
  position: absolute; inset: 78px 48px 34px; z-index: 4;
  display: grid; grid-template: 58px minmax(0, 1fr) / minmax(0, 1fr) 547px; gap: 24px 50px;
  color: #daebff; font-size: 18px; background: rgba(6,15,28,.95); box-shadow: 0 0 24px #0268a41a; outline: 1px solid #173856; padding: 0 16px 8px;
}
header, nav, button, .region, .coverage, .counts, .event-head, .event-body, .empty { display: flex; align-items: center; }
button { color: #acc4e1; cursor: pointer; font: inherit; border: 0; background: none; justify-content: center; gap: 11px; }
button:hover { color: #fff; background: #0d2640; }
button:focus-visible { outline: 2px solid var(--cyan); outline-offset: -2px; }
svg:not(.sensor) { width: 23px; height: 23px; fill: none; stroke: currentColor; stroke-width: 1.8; stroke-linejoin: round; }
header { grid-column: 1/-1; border-bottom: 1px solid #214261; }
.back { padding: 0 26px 0 4px; color: #c6e7fc; border-right: 1px solid #325374; }
.back svg { color: var(--cyan); }
.close { width: 52px; height: 45px; }
nav { flex: 1; height: 100%; padding: 0 32px; }
nav button { height: 100%; flex: 1; max-width: 178px; letter-spacing: 1px; font-size: 19px; }
nav button[aria-pressed=true] { color: #8ceeff; background: linear-gradient(0deg, #1296db38, transparent); box-shadow: inset 0 -3px #45e8ff; font-weight: 600; }
.dot { display: inline-block; width: 7px; height: 7px; background: currentColor; border-radius: 50%; box-shadow: 0 0 10px currentColor; }
.normal { color: #46dbde; } .alarm { color: #ff637a; } .fault, .warn { color: #ffb261; }
.offline, .muted { color: #839ab6; } .unknown { color: var(--data-light); } .dim { opacity: .65; }
.main { min-width: 0; display: grid; grid-template-rows: 310px 1fr 154px; }
.identity { position: relative; padding: 24px 0 0 14px; isolation: isolate; }
.identity::before {
  content: ''; position: absolute; z-index: -1; inset: -9px -25px 0 302px;
  background: url('../../assets/mine-skyline.svg') right center / 100% 100% no-repeat;
  mask-image: linear-gradient(90deg, transparent 8%, #000 39%, #000 85%, transparent);
}
.region { gap: 9px; color: #91b6dc; font-size: 17px; }
.region span { height: 15px; border-left: 1px solid #355576; margin: 0 9px; }
.region svg { color: #58d9ff; width: 20px; }
h2 { margin: 14px 0 5px; font: 400 53px/1.35 var(--title); color: #f0faff; letter-spacing: 4px; text-shadow: 0 0 26px #2880c97a; }
h2.long { font-size: 36px; line-height: 72px; letter-spacing: 1px; }
.condition { font-size: 19px; min-height: 28px; }
.condition .dot { margin: 0 12px 3px 4px; width: 9px; height: 9px; }
.coverage { margin-top: 28px; }
.coverage div { width: 183px; }
.coverage div:nth-child(2) { width: 208px; }
.metric { color: #a9c4e1; }
strong { display: block; font: 600 46px/1.25 var(--num); color: #eff7ff; }
strong small { color: #94b4d3; font-size: 24px; }
.coverage div:first-child strong { color: #6deaff; }
.overview :deep(.wt) { height: 46px; padding-left: 10px; gap: 14px; margin-bottom: 10px; }
.overview :deep(.wt .t) { font-size: 23px; }
.overview :deep(.wt .s) { font-size: 16px; color: #8baaca; }
h3 { display: flex; gap: 26px; font: 18px var(--cn); }
h3 button { flex: 1; min-width: 0; justify-content: flex-start; gap: 16px; text-align: left; padding: 10px 18px; border-bottom: 1px solid #18304b; }
h3 button[aria-pressed=true] { background: linear-gradient(100deg, #0a2846b3, #091c3644); border-color: #2bbde0; color: #c3f5ff; }
h3 button svg { width: 46px; height: 46px; flex: none; color: #77dfff; }
.gas-info { flex: none; }
.gas-info > span { color: #8cabc9; font-size: 16px; }
.gas-info strong { font-size: 40px; }
.where { margin-left: auto; max-width: 246px; font-size: 16px; line-height: 1.6; color: #98b2d0; overflow: hidden; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; }
.chart { height: 257px; }
.sensor-head { position: relative; }
.view-all { position: absolute; right: 6px; top: 5px; color: #70eaff; height: 38px; }
button.kind:disabled { cursor: default; background: none; }
button.kind { text-align: left; color: #daebff; }
button.kind.fault { color: #ffb261; }
.kinds { display: grid; grid-template-columns: repeat(7, 1fr); margin-top: 20px; }
.kind { display: grid; grid-template-columns: 50px 1fr; align-items: center; gap: 2px 10px; padding-left: 10px; font-size: 17px; }
.kind svg { grid-row: span 2; width: 40px; height: 40px; color: #86dfff; }
.kind strong { font-size: 31px; } .kind small { font-size: 21px; } .kind.fault strong { color: inherit; }
aside { display: flex; flex-direction: column; min-height: 0; }
.counts { justify-content: space-between; margin: 8px 0 26px; padding: 0 12px; }
.counts small { margin-left: 5px; font: 18px var(--cn); }
.note { padding: 4px 10px 16px; }
.rows { overflow-y: auto; min-height: 0; scrollbar-color: #285173 transparent; }
article { position: relative; padding: 20px 22px 22px; border-left: 3px solid currentColor; margin-bottom: 16px; background: linear-gradient(100deg, #54142877, #370d1d40); }
article.fault, article.warn { background: linear-gradient(100deg, #60331666, #371d0d33); }
.event-head { gap: 10px; font-weight: 600; font-size: 21px; }
.event-head time { margin-left: auto; white-space: nowrap; font-size: 16px; font-weight: 400; color: #abbbd1; }
.event-body { justify-content: space-between; gap: 12px; margin-top: 10px; }
.event-body p { font-size: 20px; line-height: 1.5; color: #e7f0fa; overflow-wrap: anywhere; }
.meta { color: #a9b6cc; line-height: 1.6; font-size: 16px; }
.reading { text-align: right; flex: none; max-width: 194px; font-size: 16px; }
.reading strong, .reading small { color: inherit; }
.reading strong { font-size: 49px; line-height: 1; }
.reading small { font-size: 22px; }
.empty { flex-direction: column; gap: 20px; padding: 48px 0 62px; color: #92b5d6; }
.empty svg { color: #53d9e5; width: 60px; height: 60px; stroke-width: 2px; }
.recent { margin-top: 24px; flex: none; max-height: 410px; overflow-y: auto; scrollbar-color: #285173 transparent; }
.record { border-bottom: 1px solid #12253b; }
details { padding: 0 10px 10px; }
summary { cursor: pointer; color: #7ed7fb; font-size: 16px; }
summary:hover { color: white; }
.recent > p { padding: 20px 8px; }
.history { display: grid; grid-template-columns: 110px 1fr auto; gap: 10px; align-items: baseline; padding: 10px 8px; color: #99b1cd; font-size: 16px; }
.history b { color: #c4d9f0; font-weight: 500; font-size: 18px; }
.history p { margin-top: 3px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.history div { min-width: 0; }
.trail { gap: 13px; color:#6188ad; }
.trail button,.trail strong { padding: 7px 12px; font-size:19px; }.trail strong {color:#dcf4ff}.trail .prev {margin-left:auto;color:#75eafa}.trail .close {font-size:29px}
.curve-link { text-align:left;justify-content:start; display:block; padding:0;color:#d9ebff;max-width:100%;white-space:nowrap;overflow:hidden;text-overflow:ellipsis }
.curve-link span,.curve-link:hover {color:#64e7ff}.event-body .curve-link { white-space:normal;font-size:19px;overflow-wrap:anywhere }
</style>
