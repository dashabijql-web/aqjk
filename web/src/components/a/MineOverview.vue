<template>
  <section class="overview" role="dialog" :aria-label="`${mine.name}单矿概览`">
    <header>
      <button class="back" @click="$emit('close')">‹&emsp;全国大屏</button><span class="slash">/</span>
      <h2>{{ mine.fullName }}</h2>
      <span v-if="link" class="issue">{{ link.kind === 'offline' ? '与平台连接中断' : '数据获取失败' }} · 以下为上次快照</span>
      <span v-else-if="mine.dq" class="issue">{{ db && db.state !== 'ok' ? dbSentence(db, true) : mine.dq.label }}</span>
      <span v-else class="status" :class="mine.status">{{ states[mine.status] }}</span>
      <span class="stamp">最后上传&emsp;{{ mine.lastTime ?? '—' }}</span>
      <button ref="closeBtn" class="close" aria-label="关闭单矿概览" @click="$emit('close')">×</button>
    </header>
    <nav aria-label="切换矿井">
      <button v-for="m in data.mines" :key="m.code" :aria-pressed="m.code === mine.code" @click="$emit('change', m.code)">
        <i :class="m.dq ? 'unknown' : m.status" />{{ m.name }}
      </button>
    </nav>
    <div class="summary" :class="{ dim: link }">
      <div :class="{ dim: mine.dq?.rtFrozen }"><span>有数据测点 / 总数</span><strong>{{ mine.sensorsOnline ?? '—' }}<small> / {{ mine.sensors ?? '—' }}</small></strong></div>
      <div :class="{ dim: mine.dq?.rtFrozen }"><span>关联分站</span><strong>{{ mine.stations ?? '—' }}</strong></div>
      <div v-for="g in gases" :key="g.key" :class="{ dim: mine.dq?.rtFrozen }">
        <span>{{ g.name }}最高值 <small v-if="g.at?.value > 0 && g.at.alarm > 0"> · 报警值 {{ g.at.alarm }} {{ g.unit }}</small></span>
        <strong :class="{ alarm: g.at?.alarm > 0 && g.at.value >= g.at.alarm }">{{ g.at?.value ?? '—' }} <small>{{ g.unit }}</small></strong>
        <p :title="g.at?.address">{{ g.at?.address }}</p>
      </div>
      <div :class="{ dim: mine.dq?.alFrozen }"><span>今日报警</span><strong>{{ mine.alarmToday ?? '—' }} <small>次</small></strong></div>
      <div :class="{ dim: mine.dq?.alFrozen }"><span>今日故障</span><strong>{{ mine.faultToday ?? '—' }} <small>次</small></strong></div>
    </div>
    <div class="middle">
      <section>
        <h3>近 24 小时最高值 <small v-if="db && db.stats !== 'ok'" class="issue">统计{{ db.statsText }}</small>
          <button v-for="g in gases" :key="g.key" :aria-pressed="gas === g.key" @click="gas = g.key">{{ g.name }} · {{ g.unit }}</button>
        </h3>
        <div ref="chart" class="chart" :class="{ dim: link || db?.stats === 'stale' }" />
      </section>
      <section>
        <h3>重点传感器 <small>在线 / 总数</small></h3>
        <div class="kinds" :class="{ dim: link || mine.dq?.rtFrozen }">
          <div v-for="k in kinds" :key="k.key" class="kind" :class="{ fault: k.online != null && k.online < k.total }">
            <SensorIcon :kind="k.key" />{{ k.name }}
            <div class="track"><i v-if="k.total && k.online != null" :style="{ width: `${100 * k.online / k.total}%` }" /></div>
            <span v-if="k.total == null" class="issue">未载入</span><span v-else-if="k.total === 0">未接入</span>
            <span v-else class="num">{{ k.online ?? '—' }} <small>/ {{ k.total }}</small></span>
          </div>
        </div>
      </section>
    </div>
    <section class="events">
      <h3>{{ offline ? '离线前未恢复的气体报警' : '进行中的报警与故障' }}
        <small v-if="eventNote" class="issue">{{ eventNote }}</small>
        <small v-else>报警 {{ mine.alarmNow }} 条&emsp;故障 {{ mine.faultNow }} 条</small>
      </h3>
      <div class="rows" tabindex="0" :key="mine.code" :class="{ dim: link || mine.dq?.alFrozen || mine.dq?.rtFrozen }">
        <div v-for="{ a, removed } in events" :key="a.id" class="event" :title="full(a)">
          <b :class="a.level">{{ what(a) }}</b><span>{{ a.address || '位置未提供' }}</span>
          <span>{{ removed ? '测点失效 · 未收结束 · 峰值' : offline ? '离线前' : isLost(a) ? '断线前峰值' : backText(a) }} {{ valueText(a) }}</span>
          <span>{{ limitText(a) }}</span><span>{{ srcTag(a)?.text }} {{ repeatText(a) }}</span>
          <time>{{ a.start?.slice(5) }} {{ a.unreported ? '检出' : '开始' }}</time>
        </div>
        <p v-if="!events.length" class="empty">{{ eventNote || '当前无进行中的报警或故障' }}</p>
      </div>
    </section>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { dbSentence } from '../../composables/useDataHealth'
import { liveOf, what, full, valueText, isLost, srcTag, repeatText, limitText, backText } from '../../utils/alarmText'
import { useChart, tooltipStyle } from '../../utils/echarts'
import SensorIcon from './SensorIcon.vue'

const props = defineProps({
  mine: { type: Object, required: true }, data: { type: Object, required: true },
  link: { type: Object, default: null }, db: { type: Object, default: null },
})
defineEmits(['change', 'close'])
const closeBtn = ref(null)
onMounted(() => closeBtn.value.focus({ preventScroll: true }))
const states = { normal: '正常', alarm: '报警', fault: '故障', offline: '矿井离线', unknown: '数据不全' }
const offline = computed(() => props.mine.status === 'offline')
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

const gases = computed(() => [
  { key: 'ch4', name: '甲烷', unit: '%', at: props.mine.ch4At, trend: props.mine.ch4Trend },
  { key: 'co', name: '一氧化碳', unit: 'ppm', at: props.mine.coAt, trend: props.mine.coTrend },
])
// 默认与巡视卡一致；用户手动切换后，刷新和切矿都保留选择。
const gas = ref(props.mine.coAt?.value > 0 || props.mine.coAlarm24h > 0 ? 'co' : 'ch4')
const chart = ref(null)
const series = computed(() => gases.value.find(g => g.key === gas.value))
useChart(chart, () => {
  const { trend = [], unit, name } = series.value
  // 按接口时间标整点，不让大屏电脑的时区或夏令时改变横轴。
  const hour = Number((props.data.updateTime || props.data.serverTime).slice(11, 13))
  const hours = trend.map((_, i) => {
    const h = hour - (trend.length - 1 - i)
    return `${h < 0 ? '昨日 ' : ''}${String((h + 24) % 24).padStart(2, '0')}:00`
  })
  return {
    animation: false, grid: { left: 58, right: 32, top: 25, bottom: 39 },
    title: { text: trend.some(v => v != null) ? '' : '暂无统计数据', left: 'center', top: 'center', textStyle: { color: '#93aaca', fontWeight: 'normal' } },
    tooltip: { ...tooltipStyle, trigger: 'axis', confine: true, valueFormatter: v => v == null ? '—' : `${v} ${unit}` },
    xAxis: { type: 'category', data: hours, boundaryGap: false, axisLabel: { color: '#94afce', fontSize: 14, interval: 2 }, axisTick: { show: false } },
    yAxis: { type: 'value', splitNumber: 4, axisLabel: { color: '#94afce', fontSize: 15 }, splitLine: { lineStyle: { color: '#19324b', type: 'dashed' } } },
    series: [{ type: 'line', name, data: trend, connectNulls: false, symbol: 'circle', symbolSize: 6,
      color: '#42ddff', lineStyle: { width: 3 }, areaStyle: { color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [{ offset: 0, color: '#188fed88' }, { offset: 1, color: '#188fed00' }] } } }],
  }
}, () => [series.value, props.data.updateTime])
</script>

<style scoped>
.overview { position: absolute; inset: 80px 48px 32px; z-index: 4; padding: 0 36px 26px; background: radial-gradient(ellipse at 18% 0, #0b2844, transparent 55%), rgba(6, 15, 28, .97); border: 1px solid #225278; box-shadow: inset 0 1px 0 #32bade66, 0 0 36px #007ccd29; display: grid; grid-template-rows: 78px 58px 152px 390px minmax(0, 1fr); font-size: 18px; }
header, nav, h3, .kind { display: flex; align-items: center; }
button { color: #a3c1dc; cursor: pointer; font: inherit; border: none; background: transparent; }
button:hover, .normal, button[aria-pressed=true] { color: var(--cyan); }
button:focus-visible { outline: 2px solid var(--cyan); outline-offset: -2px; }
h2, h3 { font-family: var(--title); font-weight: 400; color: #eff9ff; }
h2 { font-size: 28px; letter-spacing: 2px; }
.slash { color: #51799c; margin: 0 24px; }
.stamp { margin-left: auto; color: #98b5d2; font-size: 16px; }
.close { font-size: 34px; width: 46px; margin-left: 28px; }
header .issue, .status { margin-left: 24px; font-size: 16px; }
.issue, .unknown { color: var(--data-light); }
.alarm { color: #ff6477; } .fault, .warn { color: #ffb060; } .offline { color: #8a9bb3; } .dim { opacity: .65; }
nav { background: #0b2138; border-bottom: 1px solid #254660; }
nav button { height: 100%; flex: 1; max-width: 220px; letter-spacing: 1px; }
nav button[aria-pressed=true] { background: linear-gradient(0deg, #1296db38, transparent); box-shadow: inset 0 -3px var(--cyan); font-weight: 600; }
nav i { display: inline-block; width: 7px; height: 7px; margin: 0 10px 3px 0; background: currentColor; border-radius: 50%; }
nav i.normal { color: #4dc7a4; }
.summary { display: grid; grid-template-columns: 1fr .8fr 1.45fr 1.45fr .8fr .7fr; padding: 0 16px; }
.summary div { height: 105px; min-width: 0; padding-left: 36px; border-left: 1px solid #25435c; }
.summary div:first-child { border: none; padding: 0; }
.summary span, small, .summary p { color: #94afce; }
.summary strong { display: block; font: 600 46px/1.32 var(--num); }
.summary strong small { font-size: 25px; }
.summary p { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; font-size: 16px; }
.middle { display: grid; grid-template-columns: 1.65fr 1fr; gap: 44px; }
section > h3 { height: 65px; border-top: 1px solid #26445f; font-size: 22px; letter-spacing: 1px; }
h3::before { content: ''; width: 4px; height: 19px; margin-right: 14px; background: var(--cyan); box-shadow: 0 0 12px #16dbff80; }
h3 small, h3 button { font: 16px var(--cn); letter-spacing: 0; margin-left: 20px; }
h3 button { padding: 6px 16px; margin-left: 0; border: 1px solid #274762; }
h3 button:first-of-type, .middle section:last-child small { margin-left: auto; }
h3 button[aria-pressed=true] { border-color: #2588aa; background: #0d3852; }
.chart { height: 295px; }
.kind { display: grid; grid-template-columns: 46px 144px 1fr 116px; height: 42px; }
.kind svg { width: 30px; color: #87dffe; }
.track { height: 5px; background: #142b44; }
.track i { display: block; height: 100%; background: #288eb7; }
.fault .track i { background: currentColor; }
.kind span { text-align: right; } .kind .num { font-size: 24px; }
.events { display: flex; flex-direction: column; min-height: 0; }
.rows { overflow: auto; scrollbar-color: #285173 transparent; }
.event { display: grid; grid-template-columns: 245px 1fr 300px 210px 200px 224px; align-items: center; gap: 16px; min-height: 58px; padding: 9px 16px; background: #10253b88; border-bottom: 1px solid #203850; }
.event > * { overflow-wrap: anywhere; }
.event time { color: #9eb9d2; text-align: right; }
.empty { color: #91abca; text-align: center; padding: 55px 0; }
</style>
