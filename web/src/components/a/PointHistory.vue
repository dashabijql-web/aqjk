<template>
  <section class="history-page" aria-label="测点历史">
    <div class="heading">
      <div class="identity"><h2 :title="primary?.address">{{ primary?.address || target.address || '测点历史' }}</h2>
        <small>{{ mine.name }} · {{ primary?.name }} · {{ primary?.code }} · {{ mock ? '模拟数据' : '北京时间' }}</small></div>
      <div class="ranges">
        <div v-if="segments > 1" class="segments" aria-label="复核分段">
          <button :disabled="loading || offset === segments - 1" @click="pick(-2, offset + 1)">‹ 上一段</button>
          <span>{{ segments - offset }} / {{ segments }}</span>
          <button :disabled="loading || !offset" @click="pick(-2, offset - 1)">下一段 ›</button>
        </div>
        <button v-if="target.review" :aria-pressed="hours === -2" @click="pick(-2)">复核时段</button>
        <button v-if="target.alarm" :aria-pressed="hours === 0" @click="pick(0)">报警时段</button>
        <button v-for="[h, label] in ranges" :key="h" :aria-pressed="h === hours" @click="pick(h)">{{ label }}</button>
        <button :aria-pressed="hours === -1" @click="custom = !custom">自定义 ▾</button>
        <div v-if="custom" class="custom">
          <label>开始<input type="datetime-local" step="1" v-model="begin" /></label>
          <label>结束<input type="datetime-local" step="1" v-model="finish" /></label>
          <button @click="apply">查询</button>
        </div>
      </div>
    </div>
    <div class="keyline">
      <div v-for="(p,i) in chosen" :key="p.code" class="key" :style="{color: colors[i]}">
        <i/><div class="series-name"><span :title="p.address">{{ i + 1 }} · {{ p.address || p.name }}</span>
          <small v-if="!loading && !failure && extents[i]">{{ extents[i] }}</small>
        </div><button v-if="i" @click="remove(i)" aria-label="移除对比">×</button>
      </div>
      <div class="compare" :class="{ alignEnd:chosen.length>2 }">
        <button class="add" :disabled="chosen.length >= 4 || loading || !chosen.length" @click="adding = !adding">＋ 添加对比</button>
        <div class="options" v-if="adding">
          <input type="search" v-model="query" placeholder="搜索同矿测点位置、类型、编码" aria-label="搜索对比测点" />
          <button v-for="p in candidates" :key="p.code" :disabled="!!canAdd(chosen,p)" @click="add(p)"><span>{{ p.address || p.name }}<small>{{ p.code }}</small></span><em>{{ canAdd(chosen,p) || unitText(p.unit) || '开关量' }}</em></button>
          <p v-if="!candidates.length">没有匹配的测点</p>
        </div>
      </div>
      <div class="checks">
        <label><input type="checkbox" v-model="hideCal" />隐藏标校尖峰</label>
        <label v-if="main?.recoverMax"><input type="checkbox" v-model="recover" />复电线</label>
        <button v-if="zoomed" @click="full = !full">{{ full ? '放大读数' : '报警值 ' + primary.alarmMax + ' · 未触及 看全景' }}</button>
      </div>
    </div>
    <div v-if="loading || failure || !main" class="waiting" role="status">
      <p>{{ loading ? '正在读取历史数据…' : failure || '正在读取测点…' }}</p>
      <button v-if="loading" @click="cancel">取消查询</button><button v-else-if="failure" @click="retry">重新查询</button>
    </div>
    <template v-else>
      <div class="plot">
        <HistoryChart v-if="hasData" :views="plotted" :colors="colors" :recover="recover" :zoomed="zoomed" :full="full" :trial="marker" :hovered-time="hoveredTime" @hover="focusReading" />
        <p v-else class="empty">{{ hideCal ? '隐藏标校后没有可用读数' : '此时段没有可用读数' }}</p>
        <div class="foot"><span>{{ from }} 至 {{ to }} · {{ mode }}</span>
          <span v-if="gap" class="gap">矿报{{ gap.low ? '最低' : '峰值' }} {{ gap.peak }} {{ unitText(primary.unit) }} · 报警期间无有效原始读数</span>
          <span v-else-if="marker?.kind==='STAT'">统计极值 {{ marker.value ?? '—' }} {{ unitText(primary.unit) }}，原始采样可能未记录该时刻的读数</span>
          <span v-if="marker?.kind==='FAN_GAS'">虚线为局扇矿报时刻，前后各 5 分钟用于比较</span>
          <span v-if="trial?.kind==='B'">五分钟统计峰值 {{ trial.value }} {{ trial.gas==='CO' ? 'ppm' : '%' }}，原始采样可能未记录该峰值</span>
          <span v-if="warning" class="warn" :title="warning">{{ warning }}</span>
          <span class="legend"><i/>报警<i/>标校<i/>故障</span></div>
      </div>
      <div class="panels">
        <section class="readings">
          <h3>历史读数<small>{{ table.series.rows.length }} 条</small>
            <select v-if="views.length > 1" v-model.number="tab" aria-label="明细测点"><option v-for="(v,i) in views" :key="v.point.code" :value="i">{{ i+1 }} · {{ v.point.name }}</option></select>
            <button class="export" :disabled="!table.series.rows.length" @click="downloadCsv(table)">↓ 导出明细</button>
            <button v-if="hoveredTime" class="latest" @click="backToLatest">回最新</button><button :disabled="page === 1" @click="page--">‹</button><small>{{ page }} / {{ pages }}</small><button :disabled="page >= pages" @click="page++">›</button>
          </h3>
          <div class="line th" :class="{raw:table.series.mode==='RAW'}"><span>{{ table.point.analog ? '采集时间' : '状态起点' }}</span><span>{{ table.series.mode === 'STATS' ? '最高' : '读数' }} {{ unitText(table.point.unit) }}</span><span>{{ table.point.analog ? '平均' : '保持至' }}</span><span>{{ table.point.analog ? '最低' : '状态值' }}</span><span>状态</span></div>
          <div class="line" :class="{raw:table.series.mode==='RAW', focused: hoveredTime && rowNear(r)}" v-for="r in visible" :key="r.time" :ref="el => el ? rowRefs.set(r.time, el) : rowRefs.delete(r.time)" @mouseenter="hoveredTime=tick(r.time)"><time :title="r.reportedTime ? `原标注 ${r.reportedTime}` : ''">{{ r.time }}{{ r.reportedTime ? ' *' : '' }}</time><b>{{ r.text ?? r.value ?? '—' }}</b><span>{{ r.until?.slice(5) ?? r.avg ?? '—' }}</span><span>{{ table.point.analog ? r.min ?? '—' : r.value ?? '—' }}</span><span :class="{warn:r.missing}">{{ statusText(r, table.events) }}</span></div>
        </section>
        <section class="alarms"><h3>历史报警与故障<small>含标校 {{ table.events.length }} 条</small></h3>
          <div class="event-list">
            <article v-for="(a,i) in table.events" :key="i" :class="a.level">
              <div><b>{{ a.name }}</b><time v-if="a.estimated">{{ a.start.slice(5) }} · 统计极值时刻</time><time v-else>{{ a.start.slice(5) }} — {{ a.end?.slice(5) || (a.ongoing ? '进行中' : '缺结束时间') }}</time>
                <span v-if="a.peak != null">{{ a.low ? '最低' : '峰值' }} {{ a.peak }} {{ unitText(table.point.unit) }}</span></div>
              <small v-if="gaps[tab]?.includes(a)" class="gap">矿上上报 · 报警期间无有效原始读数</small>
              <small v-else-if="a.source !== 'MINE'">{{ a.source === 'STAT' ? '平台统计补检' : '平台实时判定' }}</small>
              <p v-if="a.report?.reason">原因 {{ a.report.reason }}</p><p v-if="a.report?.handle">处置 {{ a.report.handle }}</p>
              <button class="focus-event" @click="focusEvent(a)">聚焦 ±30m ›</button>
            </article>
            <p v-if="!table.events.length" class="empty">{{ table.alarmsLoaded ? '所选时段没有记录' : '报警快照尚未载入' }}</p>
          </div>
        </section>
      </div>
    </template>
  </section>
</template>
<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { AuthLost, fetchHistory, fetchPoints } from '../../api'
import { unitText } from '../../utils/alarmText'
import { loadHistoryPoints, canAdd, canZoomHistory, unsampledAlarms, historyPlot, mergeHistorySpans, downloadCsv, period, reviewPeriod, reviewSegments, rangeError, ranges, statusText, tick, stamp, HOUR, appendLive, updateEvents } from '../../utils/history'
import HistoryChart from './HistoryChart.vue'
const props = defineProps({ target: Object, data: Object, mine: Object, mock: Boolean, link: Object })
const emit = defineEmits(['lost'])
const colors = ['#43e5ff','#ffcc76','#bf99ff','#66f0a3']
const hours = ref(props.target.review ? -2 : props.target.alarm ? 0 : 24)
const offset = ref(0)
const segments = computed(() => hours.value === -2 ? reviewSegments(props.target.review) : 0)
const trial = computed(()=>hours.value===-2 && props.target.review?.rule==='GAS_TRIAL' ? props.target.review : null)
const eventMarker = ref(null)
const marker = computed(() => {
  if (eventMarker.value) return eventMarker.value
  const r = props.target.review
  if (hours.value === -2 && r?.rule === 'FAN_GAS') return {sensorCode:r.sensorCode, time:r.start, kind:r.rule}
  if (hours.value === 0 && main.value) {
    const peak = main.value.events.find(e => e.estimated && e.start === props.target.alarm?.start)
    if (peak) return { sensorCode:main.value.point.code, time:peak.start, kind:'STAT', value:peak.peak }
  }
  if (props.target.at && main.value) return { sensorCode:main.value.point.code, time:props.target.at, kind:'PEAK' }
  return trial.value
})
const from = ref(''), to = ref(''), begin = ref(''), finish = ref(''), query = ref('')
const chosen = shallowRef([]), options = shallowRef([]), views = shallowRef([])
const main = computed(() => views.value[0])
const primary = computed(() => main.value?.point || chosen.value[0])
const hideCal = ref(false), recover = ref(false), full = ref(false), custom = ref(false), adding = ref(false)
const stale = ref(false)
const loading = ref(false), failure = ref(''), page = ref(1), tab = ref(0)
const hoveredTime = ref(null), rowRefs = new Map()
const mode = computed(() => {
  const labels = { RAW:'原始读数', STATS:'5 分钟最大值 · 阴影为最低至最高', SWITCH:'开关状态跳变' }
  return [...new Set(views.value.map(v => labels[v.series.mode]))].join(' · ')
})
const warning = computed(() => {
  if (stale.value || props.link || props.mine.dq?.rtFrozen || props.mine.dq?.alFrozen) return '实时数据未更新，当前状态待核实'
  if (views.value.some(v => v.missingDates.length)) return '部分时段缺表，请核对数据覆盖'
  if (views.value.some(v => v.series.conflicts)) return '部分读数冲突，已断开曲线'
  if (views.value.some(v => v.series.rows.some(r => r.reportedTime))) return '* 极值均在前一段，已前移 5 分钟，悬停查看原标注'
  if (!main.value?.alarmsLoaded) return '报警快照尚未载入'
  if (views.value.some(v => v.series.mode === 'STATS') && ['新安','郭家河','张双楼'].includes(props.mine.name)) return '该矿统计存在重复或缺失，请核对原始读数'
  return ''
})
const table = computed(() => views.value[tab.value] || main.value)
const pages = computed(() => Math.max(1,Math.ceil((table.value?.series.rows.length || 0)/6)))
const visible = computed(() => table.value.series.rows.slice().reverse().slice((page.value-1)*6,page.value*6))
function rowNear(row) {
  return Math.abs(tick(row.time) - hoveredTime.value) <= 30 * 1000 || hoveredTime.value >= tick(row.time) && hoveredTime.value <= tick(row.until || row.time)
}
function focusReading(time) {
  hoveredTime.value = time
  const rows = table.value?.series.rows || []
  let i = rows.findIndex(r => time >= tick(r.time) && time <= tick(r.until || r.time))
  if (i < 0) i = rows.reduce((best, r, n) => Math.abs(tick(r.time)-time) < Math.abs(tick(rows[best].time)-time) ? n : best, 0)
  if (i >= 0) {
    page.value = Math.floor((rows.length - 1 - i) / 6) + 1
    nextTick(() => rowRefs.get(rows[i].time)?.scrollIntoView({ block:'center', behavior:'smooth' }))
  }
}
function backToLatest() {
  hoveredTime.value = null
  page.value = 1
  nextTick(() => rowRefs.get(table.value?.series.rows.at(-1)?.time)?.scrollIntoView({ block:'start', behavior:'smooth' }))
}
function focusEvent(event) {
  const start = tick(event.start)
  const end = tick(event.end || event.start)
  if (!Number.isFinite(start) || !Number.isFinite(end)) return
  const a = stamp(start - 30 * 60 * 1000)
  const b = stamp(end + 30 * 60 * 1000)
  hours.value = -1
  custom.value = false
  from.value = a; to.value = b
  begin.value = a.replace(' ', 'T'); finish.value = b.replace(' ', 'T')
  eventMarker.value = { sensorCode: main.value?.point.code, time: event.start, kind: event.type === '007' ? 'STAT' : 'EVENT' }
  load()
}
watch(tab, () => { page.value = 1 })
watch(pages, n => { if (page.value > n) page.value = n })
const gaps = computed(() => views.value.map(unsampledAlarms))
const gap = computed(() => hours.value === 0 && gaps.value[0]?.find(e =>
  e.start === props.target.alarm?.start && e.type === props.target.alarm?.type && e.peak != null))
const plotted = computed(() => views.value.map((v, i) => {
  const spans = mergeHistorySpans(v.events.map(e => ({ ...e, a:tick(e.start), b:tick(e.end || (e.ongoing ? v.to : e.start)) })))
  return { ...v, spans, data:historyPlot(v.series, spans, hideCal.value, v.from, v.to, gaps.value[i]) }
}))
// 与实际绘制的线一致，隐藏标校后不再计入相应数值。
const extents = computed(() => plotted.value.map(v => {
  if (!v.point.analog) return '开关状态'
  let min=Infinity, max=-Infinity
  for (const {value:[,n]} of v.data) if (Number.isFinite(n)) {
    min=Math.min(min,n)
    max=Math.max(max,n)
  }
  if (min===Infinity) return '无可用读数'
  const label = v.series.mode==='STATS' ? '五分钟峰值范围' : '曲线范围'
  return `${label} ${min} — ${max} ${unitText(v.point.unit)}`
}))
const hasData = computed(() => plotted.value.some(v => v.data.some(p => p.value[1] != null)))
const zoomed = computed(() => canZoomHistory(main.value))
const candidates = computed(() => options.value.filter(p => `${p.address} ${p.name} ${p.code}`.toLowerCase().includes(query.value.trim().toLowerCase())))
let current, refresh
function lost(e) { if (e instanceof AuthLost) emit('lost', e.code) }
function cancel() {
  current?.abort()
  current = null
  loading.value = false
  failure.value = '已取消查询'
}
async function load(keep = false) {
  current?.abort()
  refresh?.abort()
  custom.value = adding.value = false
  const job = new AbortController()
  current = job
  const timer = setTimeout(() => job.abort(), 65000)
  loading.value = true
  failure.value = ''
  tab.value = 0
  page.value = 1
  const cached = keep ? views.value : []
  views.value = []
  try {
    if (!chosen.value.length) {
      const result = await fetchPoints(props.mock, props.mine, props.data, job.signal)
      if (current !== job) return
      options.value = result.points || []
      const { code, alarm } = props.target
      let p = options.value.find(p => p.code === code)
      if (!p && props.mock && alarm && alarm.sensorCode) {
        p = options.value.find(p => p.address === alarm.address && p.type === alarm.sensorType)
        p = p ? { ...p, code: alarm.sensorCode } : null
        /* 演示报警也必须带真实的演示测点编码；没有编码就停止，不能凭地址/类型造一个可查询的假点。 */
        p ||= null
      }
      if (!p) { failure.value = result.points ? '测点已失效或不在当前矿井清单内' : '测点清单尚未载入'; return }
      chosen.value = [p]
    }
    failure.value = rangeError(from.value, to.value)
    if (failure.value) return
    const loaded = await loadHistoryPoints(chosen.value, cached, job.signal, (p,i) =>
      fetchHistory(props.mock, props.mine, p, from.value, to.value, !i && props.target.alarm, job.signal, !i && props.target.review, props.data.updateTime))
    if (current === job) { views.value = loaded; stale.value = false }
  } catch (e) {
    if (current !== job) return
    lost(e)
    failure.value = job.signal.aborted ? '查询超时，请缩短时段重试' : '历史数据获取失败，请稍后重试'
    job.abort()
  } finally {
    clearTimeout(timer)
    if (current === job) { current = null; loading.value = false }
  }
}
function pick(h, part = 0) {
  hours.value = h
  offset.value = part
  const [a,b] = h === -2 ? reviewPeriod(props.target.review, part) : period(h, props.data.updateTime, props.target.alarm)
  from.value = a; to.value = b
  begin.value = a.replace(' ','T'); finish.value = b.replace(' ','T')
  load()
}
function apply() {
  const fmt = v => v.replace('T',' ') + (v.length === 16 ? ':00' : '')
  from.value = fmt(begin.value); to.value = fmt(finish.value); hours.value = -1
  load()
}
function retry() { load() }
function add(p) {
  if (canAdd(chosen.value,p)) return
  chosen.value = [...chosen.value,p]; query.value = ''; load(true)
}
function remove(i) {
  chosen.value = chosen.value.filter((_,n) => n !== i)
  views.value = views.value.filter((_,n) => n !== i)
  tab.value = 0
  if (loading.value || failure.value) load(true)
}
onMounted(() => pick(hours.value))
onBeforeUnmount(() => { current?.abort(); refresh?.abort(); current = refresh = null; rowRefs.clear() })
watch(() => props.data, async data => {
  if (loading.value || !main.value || refresh || props.link || props.mine.dq?.rtFrozen || hours.value < 0 || hours.value > 24 || (!hours.value && (props.target.alarm?.end || props.target.alarm?.missingEnd))) return
  const job = new AbortController()
  refresh = job
  const timer = setTimeout(() => job.abort(), 8500)
  try {
    const snap = await fetchPoints(props.mock, props.mine, data, job.signal, views.value.map(v => v.point.code))
    if (refresh !== job || job.signal.aborted) return
    stale.value = !snap.points || !snap.updateTime || snap.offline
    if (stale.value || snap.updateTime <= to.value) return
    const [a,b] = period(hours.value, snap.updateTime, props.target.alarm)
    if (tick(b)-tick(a) > 24*HOUR) return
    from.value = a; to.value = b
    views.value = views.value.map(v => {
      const next = appendLive(v, snap.points.find(p => p.code === v.point.code), a, b)
      if (!props.mock && !props.mine.dq?.alFrozen && snap.alarms?.loaded && snap.historyEvents) {
        next.events = updateEvents(v, snap, a, b)
        next.alarmsLoaded = true
      }
      return next
    })
  } catch (e) { if (refresh === job) { stale.value = true; lost(e) } } finally { clearTimeout(timer); if (refresh === job) refresh = null }
})
</script>
<style scoped>
.history-page { grid-column: 1/-1; min-height:0; display:grid; grid-template-rows: 74px 78px 414px minmax(0,1fr); gap: 9px; color:#c0d9f1; font-size:17px; }
.focus-event { color: #7be6ff; background: transparent; border: 0; padding: 4px 0; cursor: pointer; }
.heading,.keyline,.ranges,.checks,.key,.foot,.legend,h3,article div,.options button,.custom {display:flex;align-items:center}
.heading,.foot,.options button {justify-content:space-between}
.identity,.key,.key span,.options button span,.panels section {min-width:0}
h2,h3,p {margin:0} h2 {font:400 34px var(--title);letter-spacing:1px;color:#effaff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
small {display:block;font:16px/1.8 var(--cn);color:#88a7c8}
button,input,select {border:0; font:inherit;color:inherit;background:none;cursor:pointer}
button {height:38px;padding:0 16px;white-space:nowrap}
button:hover:not(:disabled),button[aria-pressed=true] {color:#82efff;background:#0d2c49;box-shadow:inset 0 -2px #4cdbff}
button:disabled {cursor:default;opacity:.48} input,select {background:#091e36;border:1px solid #254866;color-scheme:dark;padding:6px 9px}
.ranges,.compare {position:relative;flex:none}.ranges {border-bottom:1px solid #204261}
.segments {display:flex;align-items:center;font-size:16px;color:#9bbdda;border-right:1px solid #204261;margin-right:12px}
.segments button {padding:0 12px;color:#74dbff}
.custom,.options {position:absolute;top:44px;z-index:4;padding:16px;background:#07172c;box-shadow:0 12px 44px #000b;border:1px solid #31658c}
.custom {right:0;gap:18px}.custom input {margin-left:10px}.options {width:435px;left:0;max-height:440px;overflow:auto}
.options button {height:61px;text-align:left;width:100%;gap:12px;border-bottom:1px solid #183453}.options span,.key span,.warn {white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.options small {font-size:14px}.options em {font-style:normal;color:#91badf}.options input {width:100%;margin-bottom:8px}
.keyline {gap:30px;border-top:1px solid #193858}.key {gap:9px}.key button {padding:0 4px}.key i {width:18px;height:3px;background:currentColor;flex:none;box-shadow:0 0 8px currentColor}
.checks {margin-left:auto;gap:20px;flex:none}.checks label {display:flex;align-items:center;gap:8px;cursor:pointer}.checks input {width:16px;height:16px;accent-color:#28cbe9}
.add,.custom button,.waiting button,.export,.checks button {color:#6ee4ff}.add,.waiting button {border:1px solid #235777}.checks button {color:#ffb47a}
.plot {position:relative;background:linear-gradient(180deg,#06172e,#050e1d);border-top:1px solid #183a57;display:grid;grid-template-rows:1fr 38px;min-width:0}.history-chart {min-height:0;min-width:0}
.foot {padding:0 24px;color:#92b2d3;font-size:16px;gap:26px}.legend {gap:8px;flex:none}.legend i {height:11px;width:11px;background:#ed6779;margin-left:12px}.legend i:nth-child(2) {background:#9baecc}.legend i:last-child {background:#f4ab5a}.warn {color:#ffc889}.gap {color:#ffb590}.foot .gap {white-space:nowrap}
.panels {display:grid;grid-template-columns:1.35fr 1fr;gap:48px;min-height:0;margin-top:7px}.panels section {min-height:0;display:flex;flex-direction:column}
h3 {font:400 22px var(--title);color:#ecfaff;height:46px;gap:14px;flex:none;border-bottom:1px solid #1b3d5a}h3:before {content:'';width:7px;height:7px;transform:rotate(45deg);background:#4be4fc;box-shadow:0 0 10px #28d9ef99}
h3 button,h3 select { font-family:var(--cn); }
h3 button {font-size:18px;padding:0 10px}h3 select {font-size:16px;padding:3px 6px}.export {margin-left:auto;font-size:16px}
.line {display:grid;grid-template-columns: 1.2fr 1fr 1fr .8fr .9fr;align-items:center;height:32px;padding:0 15px;border-bottom:1px solid #10253d;font-variant-numeric:tabular-nums}
.line b {color:#eafaff}.th {color:#88aacf;font-size:16px;background:#081c33}.event-list {min-height:0;overflow:auto}
article {padding:12px 8px;border-bottom:1px solid #18314d}article div {gap:19px}article b {color:#ff808f}.FAULT b {color:#ffb976}.INFO b {color:#9fb7dc}article span {margin-left:auto}article p {font-size:16px;margin-top:7px;color:#a9c6e4;overflow-wrap:anywhere}
.waiting {grid-row:3/-1;text-align:center;padding-top:165px}.waiting p {margin:24px;color:#bbd4ef}.empty {color:#8faccb;align-self:center;text-align:center;padding:70px 10px}
.series-name { min-width:0; }
.series-name span,.series-name small { display:block; white-space:nowrap; text-overflow:ellipsis; overflow:hidden; }
.series-name small { color:#afc8df; font-size:16px; line-height:1.6; }
.key { font-size:19px; }
.alignEnd .options { left:auto; right:0; }
.ranges { background:#07182c; }
.line.raw { grid-template-columns: 1.2fr 1fr .85fr; }
.line.raw > :is(:nth-child(3),:nth-child(4)) { display:none; }
.line time,article time { color:#a4bfd8; }
.line b { font:500 21px var(--num), var(--cn); }
.line:not(.th):hover,article:hover { background:#0b223b; }
.line.focused { background:#123553; box-shadow:inset 3px 0 #63e7ff; }
.latest { color:#7be6ff; border:1px solid #235777; }
.line { flex:1; min-height:30px; max-height:37px; }
article { padding:18px 12px; }
article div { flex-wrap:wrap; row-gap:6px; }
article span { color:var(--ink); }
.event-list { scrollbar-width:thin; scrollbar-color:#315571 transparent; }
</style>
