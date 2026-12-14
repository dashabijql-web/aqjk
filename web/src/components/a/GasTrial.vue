<template>
  <section class="trial" aria-label="突变试算">
    <p v-if="mine.dq || link" class="stale">数据滞后，请核实当前状态</p>
    <p v-if="failure" class="empty">试算读取失败 <button @click="load">重试</button></p>
    <p v-else-if="!loaded" class="empty">正在读取试算…</p>
    <div v-else-if="!batch" class="empty pending" role="status">
      <svg viewBox="0 0 100 54" aria-hidden="true"><path d="M2 45h96M8 45V10m6 23h15l9-18 12 24 11-18h13"/><circle cx="85" cy="21" r="11"/><path d="M85 14v7l4 3"/></svg>
      <p>{{ dailyTarget ? `${dailyTarget} 试算尚未就绪` : '尚未载入本矿的突变回放。' }}</p>
      <button @click="load">刷新试算</button>
    </div>
    <template v-else>
      <div class="rule-card">
        <button class="rule-toggle" :aria-expanded="rulesOpen" @click="rulesOpen=!rulesOpen">判定规则 {{ rulesOpen ? '⌃' : '▾' }}</button>
        <span>只看未被报警、标校、故障影响的读数突升和 5 分钟尖峰。</span>
        <div v-if="rulesOpen" class="rule-detail">
          <p><b>读数突升：</b>甲烷至少升高 0.20 个百分点，CO 至少升高 5 ppm；还要比前 30 分钟正常晃动幅度大 3 倍。</p>
          <p><b>5 分钟尖峰：</b>比较连续 5 分钟统计中的峰值和前后时段均值，达到对应初筛线才列出。</p>
          <p>候选点前后各 15 分钟只要出现报警门限读数、超限状态位、正式报警、断电、标校或故障，就不算“未报警突升”；试算结果只用于核实，不会生成正式报警。</p>
        </div>
      </div>
      <div v-if="dailyTarget" class="context">
        <span>每日试算 · {{ batch.start }}</span>
        <span>原始{{ batch.rawDays ? '有记录' : '缺数' }} · 统计{{ batch.statDays ? '有记录' : '缺数' }}</span>
        <button @click="load">刷新</button>
      </div>
      <div v-else class="context"><span :title="`${batch.start} 至 ${lastDay}，北京时间`">{{ mock ? '演示' : '回放' }} {{ batch.start.slice(5) }} 至 {{ lastDay.slice(5) }}</span>
        <span>原始 {{ batch.rawDays }}/30 天 统计 {{ batch.statDays }}/30 天</span></div>
      <p v-if="dailyTarget && dailyTarget!==batch.start" class="caution">{{ dailyTarget }} 尚未就绪，当前显示上次结果。</p>
      <div class="kinds">
        <button v-for="(label,key) in kinds" :key="key" :aria-pressed="filter.kind===key" @click="change(key)">{{ label }} <b>{{ totals[key] }}</b></button>
        <label><input type="checkbox" :checked="filter.strict" @change="updateFilter({strict:$event.target.checked,page:1})" />仅看超过初筛线的记录</label>
      </div>
      <p class="coverage">试算仅供核实，不计入报警 · {{ windows[filter.kind] }}可比 {{ comparable(filter.kind).toLocaleString('zh-CN') }} 组</p>
      <p v-if="filter.kind==='B' && batch.unreliable" class="caution">五分钟统计不可靠，请核实原始记录</p>
      <p class="empty" v-if="!available(filter.kind)">缺少可比较的{{ windows[filter.kind] }}，无法判断。</p>
      <p class="empty" v-else-if="!matches.length">{{ filter.strict ? '没有严格超过初筛线的候选' : '可比时段内未筛出候选' }}</p>
      <div v-else class="candidates" ref="list" tabindex="0" aria-label="试算候选">
        <article v-for="r in visible" :key="r.sensorCode+r.time" :title="hint(r)" :class="{ selected:r===featured }" @click="select(r)">
          <time>{{ r.time.slice(5,10) }}<b>{{ r.time.slice(11) }}</b></time>
          <div class="record">
            <h4>{{ r.address || r.sensorCode }}</h4>
            <p>{{ evidence(r) }}</p>
          </div>
          <div class="difference">
            <strong>{{ r.change>0 ? '+' : '' }}{{ r.change }}</strong> {{ r.gas==='CH4' ? '个百分点' : 'ppm' }}
            <p>{{ r.gas==='CH4' ? '甲烷' : 'CO' }} · {{ r.kind==='C' ? '首小时变化' : '变化量' }}</p>
          </div>
          <div class="scale">
            <span>{{ r.equal ? '恰好达线' : '超过初筛线' }}</span>
            <div class="track" aria-hidden="true"><i :style="{width:extent(r.margin,r)}"/><b :style="{left:extent(r.threshold,r)}"/></div>
            判定 {{ r.margin }} · 初筛线 {{ r.threshold }}
          </div>
          <button @click.stop="emit('history',{code:r.sensorCode,address:r.address,review:{...r,rule:'GAS_TRIAL'}})">查曲线 ›</button>
          <button class="inspect" :aria-label="`核对 ${r.address || r.sensorCode} 的读数`" :aria-pressed="r===featured" @click.stop="select(r)"/>
        </article>
      </div>
      <section v-if="featured" class="sample" aria-label="选中候选的读数依据" aria-live="polite">
        <div>
          <h4>{{ kinds[featured.kind] }}依据 · {{ featured.time.slice(5) }}</h4>
            <p>{{ explanation[featured.kind] }}</p>
          <p v-if="featured.kind==='B'">中段均值 {{ featured.average ?? '—' }}{{ featured.gas==='CO' ? 'ppm' : '%' }} · 原峰值时刻 {{ featured.original || '—' }}</p>
          <p>配置提取于 {{ featured.configTime || '—' }}</p>
        </div>
        <div class="samples">
          <div v-for="(label,i) in sampleLabels[featured.kind]" :key="label">
            <span>{{ label }}</span>
            <strong>{{ [featured.before,featured.value,featured.after][i] }}</strong> {{ featured.gas==='CO' ? 'ppm' : '%' }}
          </div>
        </div>
      </section>
      <div v-if="pages>1" class="pager"><button :disabled="filter.page===1" @click="turn(-1)">上一页</button>{{ filter.page }} / {{ pages }}<button :disabled="filter.page===pages" @click="turn(1)">下一页</button></div>
    </template>
  </section>
</template>
<script setup>
import { computed, ref, shallowRef, onMounted, onBeforeUnmount } from 'vue'
import { AuthLost, fetchTrial } from '../../api'
import { kinds, checkTrial, evidence } from '../../utils/gasTrial'
import { tick, stamp } from '../../utils/history'
const props = defineProps({ mine:Object, link:Object, data:Object, mock:Boolean })
const filter = defineModel({type:Object,required:true})
const emit = defineEmits(['history','lost'])
const batch = shallowRef(null), loaded = ref(false), failure = ref(false), list = ref(null), rulesOpen = ref(false)
const windows = { A:'相邻读数', B:'连续三段统计' }
const lastDay = computed(()=>stamp(tick(batch.value.end+' 00:00:00')-1000).slice(0,10))
const dailyTarget = ref(null)
const comparable = k => batch.value[{A:'pairs',B:'triples'}[k]]
const available = k => comparable(k)>0
const totals = computed(()=>Object.fromEntries(Object.keys(kinds).map(k=>[k, available(k)?batch.value.rows.filter(r=>r.kind===k).length:'—'])))
const matches = computed(()=>batch.value.rows.filter(r=>r.kind===filter.value.kind && (!filter.value.strict || !r.equal)))
const pages = computed(()=>Math.ceil(matches.value.length/5))
const visible = computed(()=>matches.value.slice((filter.value.page-1)*5,filter.value.page*5))
const sampleLabels = { A:['前次读数','本次读数'], B:['前段均值','中段峰值','后段均值'] }
const selectedKey = r => `${r.sensorCode}|${r.time}`
const featured = computed(() => available(filter.value.kind)
  ? visible.value.find(r => selectedKey(r) === filter.value.selected) || visible.value[0] : null)
const explanation = { A:'相邻读数升幅；报警前后 15 分钟内有正式报警、断电或故障的会排除。', B:'峰值与两侧较高均值之差；前后 15 分钟内有正式报警、断电或故障的会排除。' }
function select(r) { filter.value={...filter.value,selected:selectedKey(r)} }
function updateFilter(patch) {
  filter.value={...filter.value,...patch,selected:null}
  list.value?.scrollTo(0,0)
}
const hint = r => [explanation[r.kind],
  `初筛线 ${r.threshold}，判定差值 ${r.margin}`,r.kind==='B'?`中段均值 ${r.average}，原峰值时刻 ${r.original}`:'',`配置提取于 ${r.configTime}`].filter(Boolean).join('\n')
// 每条以自身差值和初筛线为标尺，不跨气体或单位比较。
const extent = (n,r) => `${90*Math.max(0,n)/Math.max(r.threshold,r.margin,Number.EPSILON)}%`
function change(kind) { updateFilter({kind,page:1}) }
function turn(n) { updateFilter({page:filter.value.page+n}) }
let request
async function load() {
  request?.abort()
  const job=request=new AbortController()
  const timer=setTimeout(()=>job.abort(),12000)
  failure.value=false
  try {
    const result=await fetchTrial(props.mock,props.mine,props.data,job.signal)
    if (job!==request) return
    const next=checkTrial(result,props.mine.code)
    if (batch.value?.start && next?.start!==batch.value.start) filter.value.page=1
    batch.value=next
    dailyTarget.value=result.dailyTarget ?? null
    if (batch.value && filter.value.page>Math.max(pages.value,1)) filter.value.page=1
    loaded.value=true
  } catch(e) {
    if (job!==request) return
    if (e instanceof AuthLost) emit('lost',e.code)
    failure.value=true
  } finally {clearTimeout(timer)}
}
onMounted(load)
onBeforeUnmount(()=>{ request?.abort(); request=null })
</script>
<style scoped>
.trial { display:flex; flex-direction:column; min-height:0; color:var(--secondary); font-size:17px; }
.context,.kinds,.pager,label { display:flex; gap:24px; align-items:center; }
.rule-card { margin:0 10px 8px; padding:9px 14px; border:1px solid #214766; background:#081d33; color:#a9c7df; }
.rule-toggle { padding:0 10px 0 0; color:#7be6ff; }
.rule-detail { flex-basis:100%; padding-top:8px; border-top:1px solid #1d3e5a; line-height:1.6; }
.rule-detail p { margin:6px 0; }
.context { min-height:62px; padding:0 10px; }
.context span:first-child { color:#d9edff; }
button { background:none; border:0; color:var(--ice); cursor:pointer; font:inherit; padding:8px 12px; }
button:enabled:hover { color:white; background:#12314d; }
button:disabled { opacity:.4; cursor:default; }
.kinds { background:linear-gradient(90deg,#0b223b,transparent); gap:4px; }
.kinds button { color:#adc8de; padding:12px 29px; font-size:20px; }
.kinds b { margin-left:14px; font:600 26px var(--num); }
.kinds [aria-pressed=true] { color:var(--ice); background:#103453; box-shadow:inset 0 -2px #4ddcf8; }
label { margin-left:auto; gap:10px; cursor:pointer; color:#c3d9ed; }
input { width:17px; height:17px; }
.coverage,.stale,.caution { margin:14px 10px 0; }
.stale { color:var(--data-light); }
.caution { color:#ffca85; }
.empty { margin:auto; font-size:20px; }
.pending { text-align:center; }
.pending svg { width:110px; stroke:#5386a7; stroke-width:1.8; fill:none; margin-bottom:16px; }
.pending button { margin-top:14px; font-size:17px; }
.candidates { margin-top:12px; overflow:auto; scrollbar-width:thin; scrollbar-color:#28465c transparent; }
article { position:relative; display:grid; grid-template-columns:114px minmax(0,1fr) 174px 213px 106px; align-items:center; gap:24px; min-height:111px; padding:16px 10px; border-bottom:1px solid var(--rule); }
article:hover,article:focus-within { background:#0a1c30; }
time { font:500 19px var(--num); }
time b { display:block; font:500 26px var(--num); color:#d7ebfc; }
h4 { color:var(--ink); font-size:21px; font-weight:500; margin-bottom:7px; overflow-wrap:anywhere; }
strong { font:600 34px var(--num); color:var(--ice); }
.scale { font-size:16px; }
.scale span { color:#caddf1; }
.track { height:5px; position:relative; background:#1b364e; margin:10px 0; }
.track i { display:block; height:100%; background:linear-gradient(90deg,#276cb4,#59d9ee); }
.track b { position:absolute; width:2px; height:15px; top:-5px; background:#effaff; }
.pager { margin-top:auto; justify-content:flex-end; }
.inspect { position:absolute; inset:0; z-index:1; }
.inspect:enabled:hover { background:transparent; }
article button:not(.inspect) { position:relative; z-index:2; }
article.selected { background:linear-gradient(90deg,#0c2944,transparent); box-shadow:inset 2px 0 #7ae3ff; }
.sample { flex:none; display:flex; align-items:center; justify-content:space-between; gap:32px; padding:18px 24px; margin:18px 0 auto; background:linear-gradient(100deg,#0c2138,transparent); }
.sample p { margin-top:8px; }
.samples { display:flex; flex:none; }
.samples div { min-width:174px; border-left:1px solid #23405c; padding:0 24px; }
.samples span { display:block; margin-bottom:6px; }
.samples div:not(:nth-child(2)) strong { color:var(--ink); }
</style>
