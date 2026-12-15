<template>
  <div class="alarm-center">
    <section class="brief-strip" v-if="briefReport">
      <div><button class="summary" :aria-expanded="expanded" @click="toggleBrief"><i>{{ expanded ? '⌄' : '›' }}</i> 每日简报 · {{ briefReport.date.slice(5) }}</button>
        <span>{{ briefReport.overview }}</span><small v-if="briefReport.missing">缺 {{ briefReport.missing }} 矿数据</small>
        <small v-if="briefReport.ai">AI 生成，仅供参考</small><span class="spacer"/>
        <button @click="brief.copy(briefReport)">{{ brief.copied.value || '复制全文' }}</button><button @click="brief.show">查看简报 ›</button>
      </div>
      <div v-if="expanded" class="excerpt"><button v-for="p in briefReport.points" :key="p.text" @click="brief.jump(p, briefReport.date)">{{ p.text }}</button></div>
    </section>

    <div class="headline">
      <nav><button :aria-pressed="!analysis" @click="analysis=false">报警明细</button><button :aria-pressed="analysis" @click="analysis=true">统计分析</button></nav>
      <div class="totals" v-if="view"><span>报警数 <b>{{ counts.alarm }}</b> 次</span><span>进行中 <b :class="{ red:counts.live }">{{ counts.live }}</b> 条</span><span>设备故障 <b>{{ counts.fault }}</b> 次</span><span title="按所选级别已恢复记录的起止计算，缺结束或含统计补检的记录不计"><small>平均时长</small> <strong>{{ duration(counts.average) }}</strong></span></div>
      <button class="download" :disabled="busy || !detail.length" @click="download"><svg viewBox="0 0 24 24"><path d="M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5"/></svg>导出 Excel{{ detail.length > 10000 ? '（前 1 万条）' : '' }}</button>
    </div>
    <aside aria-label="报警筛选">
      <div class="section-title">筛选条件 <button v-if="hasFilters" @click="reset">重置筛选</button></div>
      <input class="search" aria-label="搜索报警" v-model="filter.q" maxlength="100" placeholder="位置、编码、原因、处置" type="search"/>
      <div class="switches level">
        <button v-for="(name,key) in choices" :key="key" :aria-pressed="level===key" @click="level=key; filter.type=''">{{ name }}</button>
        <button class="fan-filter" :aria-pressed="filter.fanOnly" @click="filter.fanOnly=!filter.fanOnly; level='ALL'; load()">主备同停</button>
      </div>
      <div class="fields">
      <select v-model="filter.area" aria-label="片区或矿井"><option value="">全部片区 / 矿井</option><optgroup v-for="region in regions" :key="region" :label="REGIONS[region].name"><option :value="region">{{ REGIONS[region].name }} · 全部</option><option v-for="m in data.mines.filter(m=>m.region===region)" :key="m.code" :value="m.code">{{ m.name }}</option></optgroup></select>
      <select v-model="filter.type" aria-label="报警类型"><option value="">全部类型</option><option v-for="name in types" :key="name">{{ name }}</option></select>
      <select v-model="filter.sensor" aria-label="传感器"><option value="">全部传感器</option><option v-for="s in sensorOptions" :key="s.value" :value="s.value">{{ s.label }}</option></select>
      <select v-model="filter.state" aria-label="状态"><option value="">全部状态</option><option v-for="(text,key) in states" :key="key" :value="key">{{ text }}</option></select>
      </div>
      <button class="live" :aria-pressed="filter.state==='live'" @click="filter.state=filter.state==='live'?'':'live'"><i/>仅进行中</button>
      <div class="section-title period">查询时段 <button :disabled="busy" @click="load()">刷新</button></div>
      <div class="switches periods"><button v-for="[n,label] of periods" :key="n" :aria-pressed="hours===n" @click="choose(n)">{{ label }}</button></div>
      <div class="custom" v-if="hours===-1">
        <input aria-label="开始" type="datetime-local" v-model="a"/>
        <input aria-label="结束" type="datetime-local" v-model="b"/>
        <button @click="load()">查询</button>
      </div>
      <div class="range" v-else-if="view">{{ view.from.slice(5,16) }} 至 {{ view.to.slice(5,16) }}</div>
      <div class="count-rule">
        <label>统计方式<select aria-label="统计方式" v-model="raw" @change="load()"><option :value="false">合并短时反复报警</option><option :value="true">逐条展开显示</option></select></label>
        <p v-if="view">{{ rule }}</p>
      </div>
    </aside>
    <div class="empty" v-if="!view">{{ failure || '正在查询报警记录…' }}</div>
    <AlarmAnalysis v-else-if="analysis && !paused && visible" :stats="stats" @history="history" @trend="analysisTrend" @mine="analysisMine" @pair="analysisPair"/>
    <div class="records" v-else-if="!analysis" :style="{ '--rows': pageSize }">
      <div class="line headings"><span>矿井</span><span>测点位置 / 传感器</span><span>报警类型</span><span>开始时间</span><span>状态 / 时长</span><span>矿方原因 / 处置</span><span>曲线</span></div>
      <template v-for="(r,i) in pageRows" :key="i">
      <div class="line" :class="{ current:r.ongoing, fault:r.level==='FAULT', expanded: expandedRow === rowKey(r) }" @click="toggleRow(r)">
        <button class="mine-link" @click.stop="emit('mine', r.mineCode)">{{ r.mine }}</button>
        <div :title="`${r.address || ''}\n${r.sensorCode}`"><span>{{ r.address || '位置未提供' }}</span><small>{{ r.sensorName }}<template v-if="!mock"> · {{ r.sensorCode }}</template></small></div>
        <div :class="r.level" :title="r.types.join('、')"><span><em v-for="name in r.types" :key="name">{{ name }}</em></span><small v-if="r.items.some(a=>a.source!=='MINE')">含平台补判</small></div>
        <div :title="r.start"><time>{{ r.start.slice(5) }}</time><small v-if="r.carried">时段前开始</small></div>
        <div :title="statOnly(r) ? '仅知极值时刻，无法确定实际持续时长' : r.end && `结束 ${r.end}`">
          <span :class="r.ongoing && r.level==='FAULT' ? 'orange' : r.ongoing ? 'red' : r.missingEnd || statOnly(r) ? 'muted' : 'ok'">{{ state(r) }}</span>
          <small>{{ rowDuration(r,view.now) }}</small>
        </div>
        <div :title="`原因：${r.reason || '未填'}\n处置：${r.handle || '未填'}`"><span :class="{muted:!r.reason}">{{ r.reason || '—' }}</span><small v-if="r.handle">{{ r.handle }}</small></div>
        <button class="trace" @click="history(r)" title="查看测点曲线"><svg viewBox="0 0 24 24"><path d="M1 13h5l4-9 4 16 4-9h5"/></svg>查曲线</button>
      </div>
      <div v-if="expandedRow === rowKey(r)" class="row-detail">
        <div><b>完整测点</b><span>{{ r.sensorCode || '—' }}</span></div>
        <div><b>首次触发</b><span>{{ r.firstStart || r.start || '—' }}</span></div>
        <div><b>结束时间</b><span>{{ r.end || (r.ongoing ? '进行中' : '缺结束时间') }}</span></div>
        <div><b>伴随报警</b><span>{{ r.types?.join('、') || '—' }}</span></div>
        <div><b>矿方原因</b><span>{{ r.reason || '未填' }}</span></div>
        <div><b>处置措施</b><span>{{ r.handle || '未填' }}</span></div>
        <div><b>填报人</b><span>{{ reports(r, 'reporter') || reports(r, 'user') || '未填' }}</span></div>
        <div><b>填报时间</b><span>{{ reports(r, 'time') || reports(r, 'reportedAt') || '未填' }}</span></div>
      </div>
      </template>
      <div v-if="!detail.length" class="empty">所选条件下暂无记录</div>
    </div>
    <footer>
      <span class="attention" v-if="view && (failure || busy || link || stale)">{{ failure || (busy ? '正在更新…' : link ? '平台连接中断，当前为上次查询结果' : '部分数据滞后，请核对状态') }}</span>
      <span v-else-if="view">{{ mock ? '演示仅含近 48 小时 · ' : '' }}{{ filter.state === 'live' ? '跨期记录计入进行中和明细，不计本期次数及排名' : '按开始时间归属' }} · {{ analysis ? '趋势和构成含报警及故障，排名按所选级别' : '报警数和故障数跨级别汇总，进行中和平均时长按所选级别' }}</span>
      <span class="spacer"/><span>共 {{ detail.length }} 条</span>
      <template v-if="!analysis"><button :disabled="page===1" @click="page--">‹ 上一页</button>{{ page }} / {{ pages }}<button :disabled="page===pages" @click="page++">下一页 ›</button></template>
    </footer>
  </div>
</template>
<script setup>
import { inject, ref, computed, reactive, shallowRef, onBeforeUnmount, watch } from 'vue'
import { REGIONS } from '../../config/mines'
import { fetchAlarms, AuthLost } from '../../api'
import { HOUR, tick, stamp } from '../../utils/history'
import { states, levels, prepare, selectRows, summary, analyze, duration, rowDuration, statOnly, state, reports, periodStart } from '../../utils/alarmCenter'
import AlarmAnalysis from './AlarmAnalysis.vue'
const props = defineProps({ data:Object, mock:Boolean, link:Object, mode:String, paused:Boolean, hourTarget:Object })
const emit = defineEmits(['lost','history','mine'])
const brief = inject('brief')
const expanded = ref(false)
const briefReport = computed(() => {
  const view = brief.latest.value
  return view?.report?.date === view?.due ? view?.report : null
})
function toggleBrief() {
  expanded.value = !expanded.value
  if (expanded.value) brief.mark()
}
const periods = [[24,'近 24 小时'],[168,'7 天'],[720,'30 天'],[0,'今日'],[-1,'自定义']]
const choices = { ALARM:'报警', FAULT:'故障', INFO:'标校', ALL:'全部级别' }
const defaults = () => ({ area:'',type:'',sensor:'',state:'',q:'',fanOnly:false })
const filter = reactive(defaults())
const visible = ref(!props.paused)
watch(()=>props.paused, paused=>{ visible.value=!paused }, {flush:'post'})
const analysis = ref(false), raw = ref(false), page = ref(1), hours = ref(24), level = ref('ALARM')
const expandedRow = ref(null)
const hourApplied = ref(false)
const a = ref(''), b = ref(''), failure = ref(''), busy = ref(false), view = shallowRef(null), rows = shallowRef([])
const regions = computed(() => [...new Set(props.data.mines.map(m => m.region))])
const stale = computed(() => view.value?.staleMines.length || props.data.mines.some(m=>m.dq))
const types = computed(() => [...new Set(rows.value.filter(r=>level.value==='ALL'||r.level===level.value).flatMap(r=>r.types))])
const sensorOptions = computed(() => [...new Map(rows.value.map(r => [r.sensorName, { value:r.sensorName, label:`${r.sensorName}${r.sensorType ? `（${r.sensorType}）` : ''}` }])).values()].sort((a,b)=>a.label.localeCompare(b.label,'zh-CN')))
const filtered = computed(() => selectRows(rows.value,filter))
const detail = computed(() => filtered.value.filter(r => level.value==='ALL' || r.level===level.value))
const counts = computed(() => summary(filtered.value,detail.value))
const stats = computed(() => analyze(filtered.value,detail.value,props.data.mines.filter(m=>!filter.area || [m.code,m.region].includes(filter.area)),view.value.from,view.value.to))
// 简报最多四条，展开后给每行留出位置、来源和填报的两行文字。
const pageSize = computed(() => expanded.value && briefReport.value ? 7 : 9)
const pages = computed(() => Math.max(1,Math.ceil(detail.value.length/pageSize.value)))
const pageRows = computed(() => detail.value.slice((page.value-1)*pageSize.value,page.value*pageSize.value))
watch(pageSize, (size, previous) => {
  const first = (page.value-1)*previous
  page.value = Math.min(pages.value, Math.floor(first/size)+1)
})
const rule = computed(() => view.value?.gapSeconds ? `同日间隔 < ${view.value.gapSeconds} 秒合并${view.value.excludeGas ? '，气体报警除外':''}` : '同测点同级同刻算一次')
const hasFilters = computed(() => level.value !== 'ALARM' || Object.values(filter).some(Boolean) || hours.value !== 24)
watch([filter,level], () => page.value=1)
watch(pages, n => page.value=Math.min(n,page.value))
function reset() { Object.assign(filter,defaults());level.value='ALARM';load() }
function rowKey(r) { return `${r.mineCode}|${r.sensorCode}|${r.firstStart || r.start}` }
function toggleRow(r) { expandedRow.value = expandedRow.value === rowKey(r) ? null : rowKey(r) }
function choose(n) { hours.value=n; if(n!==-1) load() }
let job
function cancel() { job?.abort(); job=null }
onBeforeUnmount(cancel)
async function load(auto=false) {
  if(auto && (busy.value || props.paused || hours.value!==24 && hours.value!==0)) return
  cancel()
  const end = tick(props.data.updateTime)+1000
  const input = v => v.replace('T',' ')+(v.length===16?':00':'')
  const to = hours.value<0 ? input(b.value) : stamp(end)
  const from = hours.value<0 ? input(a.value) : hours.value===0 ? `${props.data.updateTime.slice(0,10)} 00:00:00` : stamp(end-hours.value*HOUR)
  if(!auto) { page.value=1; view.value=null; rows.value=[] }
  failure.value=''; busy.value=false
  const span=tick(to)-tick(from)
  if (!Number.isFinite(span) || span<=0 || span>2160*HOUR) { failure.value='请选择有效时段，最长 90 天';return }
  if(hours.value!==-1) { a.value=from.slice(0,16).replace(' ','T'); b.value=to.slice(0,16).replace(' ','T') }
  const task=job=new AbortController()
  const timer=setTimeout(()=>task.abort(),60000)
  busy.value=!auto
  try {
    const result=await fetchAlarms(props.mock,props.data,from,to,raw.value,task.signal)
    if(job!==task) return
    rows.value=prepare(props.data,result);view.value=result
    if (props.hourTarget && !hourApplied.value) { hourApplied.value = true; applyHourTarget(props.hourTarget) }
  } catch(e) {
    if(job!==task) return
    if(e instanceof AuthLost) emit('lost',e.code)
    failure.value='查询失败，请检查数据连接或缩短时段后重试'
  } finally {
    clearTimeout(timer)
    if(job===task){ busy.value=false;job=null }
  }
}
watch(()=>props.mode, mode=>{
  reset()
  analysis.value = mode === 'analytics'
  filter.state = mode === 'live' ? 'live' : ''
  choose(mode === 'today' ? 0 : 24)
}, {immediate:true})
watch(()=>props.data.updateTime,()=>{ if (!job) load(true) })
watch(()=>props.paused, paused=>{ if(!paused)load(true) })
function history(r) {
  const item=r.items.find(i=>i.ongoing) || r.items[0]
  emit('history',{...r,id:`${r.sensorCode}-${r.start}`,type:item.type,typeName:item.name,source:item.source,value:item.peak,
    level:r.level.toLowerCase(), durationEstimated:statOnly(r), end:r.end})
}
function analysisTrend(p) {
  if (!p) return
  level.value = p.fault > p.alarm ? 'FAULT' : 'ALARM'
  filter.state = ''
  const base = periodStart(view.value.from, stats.value.hourly)
  const step = stats.value.hourly ? HOUR : 24 * HOUR
  const i = stats.value.trend.indexOf(p)
  if (i < 0) return
  hours.value = -1
  a.value = stamp(base + i * step).slice(0,16).replace(' ','T')
  b.value = stamp(base + (i + 1) * step).slice(0,16).replace(' ','T')
  analysis.value = false
  load()
}
function applyHourTarget(target) {
  if (!target || !view.value || !Number.isInteger(target.index)) return
  const base = periodStart(view.value.from, stats.value.hourly)
  const step = stats.value.hourly ? HOUR : 24 * HOUR
  hours.value = -1
  a.value = stamp(base + target.index * step).slice(0,16).replace(' ','T')
  b.value = stamp(base + (target.index + 1) * step).slice(0,16).replace(' ','T')
  level.value = target.alarm > 0 ? 'ALARM' : target.fault > 0 ? 'FAULT' : 'ALARM'
  analysis.value = false
  load()
}
watch(() => props.hourTarget, target => { hourApplied.value=false; if (target) applyHourTarget(target) })
function analysisMine(row) {
  const code = props.data.mines.find(m => m.name === row.name)?.code || ''
  filter.area = filter.area === code ? '' : code
}
function analysisPair(row) {
  if (!row) return
  filter.type = row.types?.[0] || ''
  filter.sensor = row.sensorName || ''
  level.value = row.level || 'ALARM'
  analysis.value = false
}
async function download(){
  const selected=detail.value, v=view.value
  const area=props.data.mines.find(m=>m.code===filter.area)?.name || REGIONS[filter.area]?.name || '全部授权矿'
  const note=[props.mock?'演示':'北京时间',`${v.from} 至 ${v.to}（不含）`,area,levels[level.value]||'全部级别',filter.type,filter.sensor,states[filter.state],filter.q,rule.value,'同测点同级同刻去重'].filter(Boolean).join(' · ')
  const {workbook}=await import('../../utils/alarmExcel')
  const file=new Blob([workbook(selected,note)],{type:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'})
  const url=URL.createObjectURL(file), el=document.createElement('a')
  el.href=url;el.download=`报警明细-${v.from.slice(0,10)}.xlsx`;el.click();setTimeout(()=>URL.revokeObjectURL(url),30000)
}
</script>
<style scoped>
.alarm-center {grid-column:1/-1;display:grid;grid-template-columns:304px minmax(0,1fr);grid-template-rows:92px auto minmax(0,1fr) 56px;column-gap:34px;min-height:0;color:#deefff}
.brief-strip{grid-column:2;grid-row:2;margin-bottom:18px;padding:0 12px;background:linear-gradient(100deg,#103750,#0a2137 70%);border-left:2px solid #5ed8ea;color:#cce5f6;font-size:17px}
.brief-strip div{display:flex;gap:20px;align-items:center;min-height:42px}.brief-strip button{font:inherit;color:#91def3;border:none;padding:4px 0;background:none}.brief-strip small{color:#b1cbe1}.brief-strip .summary{color:#9debff}.brief-strip i{font-style:normal;font-size:22px}.brief-strip .excerpt{align-items:stretch;padding:5px 0 12px}.excerpt button{text-align:left;line-height:1.55;color:#c9dfef;border-left:1px solid #346079;padding:0 12px;flex:1;font-size:16px}
.headline,.totals,nav,footer {display:flex;align-items:center;gap:16px}
.headline { grid-row:1; grid-column:1/-1; justify-content:space-between; padding-bottom:20px; }
aside { grid-column:1; grid-row:2/5; min-height:0; overflow:auto; scrollbar-width:thin; scrollbar-color:#254867 transparent; padding:0 23px 0 0; border-right:1px solid #19324d; font-size:17px; }
.alarm-center > :is(.records,.empty,.analysis) { grid-column:2; grid-row:3; }
footer { grid-column:2; grid-row:4; }
.section-title,.count-rule label { display:flex; align-items:center; justify-content:space-between; }
.section-title { font:22px var(--title); letter-spacing:2px; margin-bottom:12px; }
.section-title button { background:none; border:none; color:var(--ice); font:16px var(--cn); padding:6px 0; }
.period,.count-rule { border-top:1px solid #20394f; padding-top:20px; margin-top:19px; }
.fields,.custom { display:grid; gap:10px; margin-top:13px; }
.fields select,aside input,.custom button { width:100%; height:42px; }
.live { display:flex; align-items:center; gap:11px; margin-top:13px; padding:4px 0; border:0; background:none; }
.live i { width:30px; height:16px; border-radius:10px; background:#24415d; position:relative; }
.live i::before { content:''; position:absolute; left:3px; top:3px; width:10px; height:10px; border-radius:50%; background:#bdcee2; transition:transform .16s; }
.live[aria-pressed=true] { color:var(--ice); }
.live[aria-pressed=true] i { background:#126682; }
.live[aria-pressed=true] i::before { transform:translateX(14px); background:#89ecff; }
.count-rule p,.range { font-size:16px; line-height:1.55; color:var(--secondary); margin-top:10px; }
.count-rule select { max-width:178px; }
.periods,.level { display:grid; grid-template-columns:repeat(3,1fr); gap:4px; }
.level { margin-top:14px; grid-template-columns:repeat(3,1fr) 1.55fr; }
.periods button,.level button { font-size:16px; padding:9px 0; background:#091b30; border:0; }
.switches [aria-pressed=true] { color:#90ecff; background:#103451; box-shadow:inset 0 -2px #53d9ff; }
.periods button:last-child { grid-column:span 2; }
svg { width:20px; height:20px; stroke:currentColor; stroke-width:1.7; fill:none; vertical-align:middle; margin-right:9px; }

button,select,input {background:#0a1d32;border:1px solid #234766;color:#bed6ef;cursor:pointer;font:inherit;padding:7px 14px;border-radius:1px;color-scheme:dark}
button:enabled:hover,select:hover,input:focus {border-color:#48cced;color:white}button:disabled {opacity:.45;cursor:default}
nav{gap:32px}nav button {background:none;border:none;font:27px var(--title);letter-spacing:2px;padding:12px 0;color:#7798b8}
nav button[aria-pressed=true] {color:#edfcff;box-shadow:0 3px #57dcff}
.totals {gap:0;color:#a9c4de}.totals span{padding:0 34px;border-left:1px solid #244567;line-height:34px}.totals b {font:600 45px/1 var(--num);vertical-align:-3px;color:#eefaff;margin:0 7px}.totals small {font-size:18px}.totals strong {color:#f0f9ff;font-size:26px;margin-left:14px;font-weight:500}
.download {color:#6de9ff;background:#0b2a43;border-color:#225375}
.spacer { flex:1; }
.search { cursor:text; }
.search::placeholder { color:#89a8c6; }
footer { font-size:16px; color:var(--secondary); }
.records {display:grid;grid-template-rows:44px repeat(var(--rows),minmax(0,1fr));min-height:0}
.line {display:grid;align-items:center;grid-template-columns:110px minmax(0,1.42fr) 155px 155px 130px minmax(0,1fr) 94px;gap:14px;padding:0 14px;border-bottom:1px solid #142e45;font-size:18px;min-height:0}
.mine-link { justify-content:flex-start; padding:7px 0; color:#bfeaff; background:none; border:0; }
.row-detail { grid-column: 1/-1; display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:8px 26px; padding:12px 28px 16px 124px; border-bottom:1px solid #28506e; background:#081d31; }
.row-detail div { display:grid; grid-template-columns:88px minmax(0,1fr); gap:10px; min-width:0; }
.row-detail b { color:#8eb1cf; font-weight:400; }
.row-detail span { overflow-wrap:anywhere; white-space:normal; color:#e2f3ff; }
.line span,.line small {display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.line div{min-width:0}.line small {margin-top:3px;color:#8eacc9;font-size:16px}.line time{font:500 21px var(--num);letter-spacing:.5px;color:#b5cde4}
.line button {font-size:17px;background:none;color:#60dcff;border:none;padding:7px 0}.line:not(.headings):hover{background:#102c47}
.line em{font-weight:500;line-height:1.6;font-style:normal;font-size:17px;color:#b1c9df;padding:0;margin-right:5px;display:inline-block}.ALARM em{color:#ff94a2}.FAULT em{color:#ffbd71}
.current.fault{background:linear-gradient(90deg,#492b1466,transparent 76%);box-shadow:inset 3px 0 #ffac52}.orange{color:#ffbd71}.current{background:linear-gradient(90deg,#37192b66,transparent 76%);box-shadow:inset 3px 0 #fa576d}.headings{background:linear-gradient(90deg,#102c45,#0a1e31);color:#9dbed9;font-size:16px}
.empty {display:grid;place-items:center;color:#86a6c6}.records .empty{grid-row:2/-1}.red,.totals .red{color:#ff6b83}.ok{color:#79d5d7}.muted{color:#8f9eb0}.attention{color:var(--data-light)}footer button {padding:5px 12px}
.line em+em::before { content:' / '; color:#7293ac; }
.line:not(.headings) > span:first-child { color:#cee5ff; font-weight:500; }
.line.current > span:first-child { color:#fff; }
.headings span:last-child { text-align:center; }
.brief-strip { background:linear-gradient(100deg,#10324a,#0a1c3266); }
.brief-strip .excerpt { max-height:130px; overflow:auto; }
.brief-strip .excerpt button { overflow-wrap:anywhere; }
.brief-strip > div:first-child > span:first-of-type { flex-shrink:1; min-width:0; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.brief-strip > div:first-child > button { flex:none; }
</style>
