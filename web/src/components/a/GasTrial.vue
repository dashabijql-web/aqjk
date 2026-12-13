<template>
  <section ref="root" class="trial" aria-label="突变试算">
    <p v-if="failure">试算读取失败 <button @click="load">重试</button></p>
    <p v-else-if="!loaded">正在读取试算…</p>
    <p v-else-if="!batch">{{ dailyTarget ? `${dailyTarget} 试算尚未就绪` : '尚未载入本矿的突变回放。' }} <button @click="load">刷新</button></p>
    <template v-else>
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
        <label><input type="checkbox" v-model="filter.strict" @change="filter.page=1" />仅超过</label>
      </div>
      <p v-if="dailyTarget" class="coverage">仅供核实 · {{ windows[filter.kind] }}可比 {{ comparable(filter.kind).toLocaleString('zh-CN') }} 组</p>
      <p v-if="filter.kind==='B' && batch.unreliable" class="caution">五分钟统计不可靠，请核实原始记录</p>
      <p v-if="!available(filter.kind)">缺少可比较的{{ windows[filter.kind] }}，无法判断。</p>
      <p v-else-if="!matches.length">{{ filter.strict ? '没有严格超过初筛线的候选' : '可比时段内未筛出候选' }}</p>
      <article v-for="r in visible" :key="r.sensorCode+r.time">
        <div><time :title="r.time">{{ r.time.slice(5) }}</time><span>{{ r.gas==='CH4' ? '甲烷' : 'CO' }}</span>
          <strong :title="hint(r)">{{ r.change>0 ? '+' : '' }}{{ r.change }} {{ r.gas==='CH4' ? '个百分点' : 'ppm' }}</strong>
          <span :title="hint(r)">{{ r.equal ? '恰好达线' : '超过初筛线' }}</span></div>
        <div><span class="address" :title="`${r.address} ${r.sensorCode}`">{{ r.address || r.sensorCode }}</span>
          <button @click="emit('history',{code:r.sensorCode,address:r.address,review:{...r,rule:'GAS_TRIAL'}})">查曲线 ›</button></div>
        <small :title="hint(r)">{{ evidence(r) }}</small>
      </article>
      <div v-if="pages>1" class="pager"><button :disabled="filter.page===1" @click="turn(-1)">上一页</button>{{ filter.page }} / {{ pages }}<button :disabled="filter.page===pages" @click="turn(1)">下一页</button></div>
    </template>
  </section>
</template>
<script setup>
import { computed, ref, shallowRef, onMounted, onBeforeUnmount } from 'vue'
import { AuthLost, fetchTrial } from '../../api'
import { kinds, checkTrial, evidence } from '../../utils/gasTrial'
import { tick, stamp } from '../../utils/history'
const props = defineProps({ mine:Object, data:Object, mock:Boolean })
const filter = defineModel({type:Object,required:true})
const emit = defineEmits(['history','lost'])
const batch = shallowRef(null), loaded = ref(false), failure = ref(false), root = ref(null)
const windows = { A:'相邻读数', B:'连续三段统计', C:'连续八小时读数' }
const lastDay = computed(()=>stamp(tick(batch.value.end+' 00:00:00')-1000).slice(0,10))
const dailyTarget = ref(null)
const comparable = k => batch.value[{A:'pairs',B:'triples',C:'windows'}[k]]
const available = k => comparable(k)>0
const totals = computed(()=>Object.fromEntries(Object.keys(kinds).map(k=>[k, available(k)?batch.value.rows.filter(r=>r.kind===k).length:'—'])))
const matches = computed(()=>batch.value.rows.filter(r=>r.kind===filter.value.kind && (!filter.value.strict || !r.equal)))
const pages = computed(()=>Math.ceil(matches.value.length/5))
const visible = computed(()=>matches.value.slice((filter.value.page-1)*5,filter.value.page*5))
const hint = r => [r.kind==='C'?'显示首小时变化，按两小时较小偏差判断':r.kind==='B'?'峰值与两侧较高均值之差':'相邻读数升幅',
  `初筛线 ${r.threshold}，判定差值 ${r.margin}`,r.kind==='B'?`中段均值 ${r.average}，原峰值时刻 ${r.original}`:'',`配置提取于 ${r.configTime}`].filter(Boolean).join('\n')
function change(kind) { filter.value={...filter.value,kind,page:1} }
function turn(n) { filter.value={...filter.value,page:filter.value.page+n}; root.value?.closest('.recent')?.scrollTo(0,0) }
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
.trial{font-size:16px;color:#bbd3ea;line-height:1.5;padding:0 6px 8px}.trial div{display:flex;align-items:center;gap:14px}.context,.pager{justify-content:space-between;color:#98b3cb}.trial .kinds{margin:8px 0 2px;gap:9px}.kinds button{border:1px solid #254661;padding:3px 11px;color:#c3d8e8}.kinds b{font-weight:500;margin-left:4px}.kinds button[aria-pressed=true]{background:#103a53;border-color:#3797ad;color:#98f1ff}label{margin-left:auto;cursor:pointer}input{accent-color:#52d7ed}button{color:#74dff8;cursor:pointer;font:inherit;background:none;border:none;padding:0}button:hover{color:white}button:disabled{opacity:.4;cursor:default}.coverage{color:#9cbad3}.caution{color:#ecc086}.trial p{margin:7px 0}article{border-bottom:1px solid #1d364d;padding:9px 0}time{font-variant-numeric:tabular-nums}strong{font-weight:500;color:#89ddef;margin-left:auto}.address{flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:#edf7ff;font-size:18px}small{color:#9cbad3;font-size:16px}.pager{margin-top:10px}
</style>
