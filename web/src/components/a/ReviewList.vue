<template>
  <section class="reviews" aria-label="异常复核">
    <header>
      <h3>{{ mock ? '演示线索' : '近 7 天线索' }} <b>{{ loaded ? rows.length : '—' }}</b></h3>
      <span>同一测点、同一规则每天保留最强记录</span>
      <label>复核规则
        <select v-model="rule">
          <option value="">全部规则</option>
          <option v-for="key in rules" :key="key" :value="key">{{ labels[key] || key }}</option>
        </select>
      </label>
    </header>
    <div class="rule-card">
      <button class="rule-toggle" :aria-expanded="rulesOpen" @click="rulesOpen=!rulesOpen">判定规则 {{ rulesOpen ? '⌃' : '▾' }}</button>
      <span>异常线索来自报警、读数和测点更新时间的交叉核对。</span>
      <div v-if="rulesOpen" class="rule-detail">
        <p><b>频繁断线：</b>同一测点短时间内反复断线；<b>测点未更新：</b>超过配置的停传时限；<b>矿井未更新：</b>整矿数据超过停传时限。</p>
        <p><b>反复超限：</b>同一测点在统计窗口内多次正式超限；局扇矿报后甲烷上升则比较矿报前后各 5 分钟的读数。</p>
        <p>报警、标校、故障或数据滞后时只提示“需核实”，不把缺数当成正常读数。</p>
      </div>
    </div>
    <p v-if="failure || link || mine.dq" class="stale" role="status">{{ failure || '数据滞后，请核实当前状态' }} <button v-if="failure" @click="refresh">重新读取</button></p>
    <p v-if="!rows.length && !failure" class="empty">{{ loaded ? '近 7 天暂无复核记录' : '正在读取复核记录…' }}</p>
    <div v-else class="timeline" tabindex="0" aria-label="复核记录">
      <article v-for="r in filtered" :key="[r.rule,r.sensorCode,r.observed].join('|')">
        <time :title="`从 ${r.start} 至 ${r.observed}`">{{ r.observed.slice(5,10) }}<b>{{ r.observed.slice(11,16) }}</b></time>
        <div class="evidence">
          <div><strong>{{ labels[r.rule] || r.rule }}</strong><span>{{ r.address || r.sensorCode || mine.name }}</span></div>
          <p>{{ r.evidence }}</p>
        </div>
        <button v-if="r.sensorCode" @click="$emit('history',{code:r.sensorCode,address:r.address,review:r})">
          <svg viewBox="0 0 24 24"><path d="M1 13h5l4-9 4 16 4-9h5"/></svg>查曲线
        </button>
      </article>
    </div>
  </section>
</template>
<script setup>
import { computed, onBeforeUnmount, onMounted, shallowRef, ref, watch } from 'vue'
import { AuthLost, fetchReviews } from '../../api'
const props=defineProps({mine:Object,data:Object,link:Object,mock:Boolean})
const emit=defineEmits(['history','lost'])
const labels={FAN_GAS:'局扇矿报后甲烷上升',STABLE:'读数恒定',BREAKS:'频繁断线',OVERS:'反复超限',POINT_GAP:'测点未更新',MINE_GAP:'矿井未更新'}
const rows=shallowRef([]),failure=ref(''),loaded=ref(false),rulesOpen=ref(false)
const rule = defineModel({ type: String, default: '' })
const rules = computed(() => [...new Set(rows.value.map(r => r.rule))])
const filtered = computed(() => rule.value ? rows.value.filter(r => r.rule === rule.value) : rows.value)
let task, last=0
async function refresh() {
  if (task || Date.now()-last<30000) return
  const job=task=new AbortController()
  const timer=setTimeout(()=>job.abort(),12000)
  try {
    const result=await fetchReviews(props.mock,props.mine,props.data,job.signal)
    if (job!==task) return
    rows.value=result
    if (!rules.value.includes(rule.value)) rule.value=''
    loaded.value=true; failure.value=''; last=Date.now()
  } catch(e) {
    if (job!==task) return
    if (e instanceof AuthLost) emit('lost',e.code)
    failure.value='复核记录未更新'
  } finally {
    clearTimeout(timer)
    if(job===task) task=null
  }
}
onMounted(refresh)
watch(()=>props.data.updateTime,refresh)
onBeforeUnmount(()=>{ task?.abort(); task=null })
</script>
<style scoped>
.reviews { min-height:0; display:flex; flex-direction:column; color:var(--secondary); }
header, h3, label, button, .evidence div { display:flex; align-items:center; gap:16px; }
header { min-height:88px; padding:0 10px; font-size:17px; gap:26px; }
h3 { font:22px var(--title); color:var(--ink); }
h3 b { font:600 36px var(--num); color:var(--ice); }
label { margin-left:auto; }
select { font:inherit; color:var(--ink); background:#0a1d32; border:1px solid #22415f; padding:7px 12px; cursor:pointer; }
.stale { display:flex; align-items:center; gap:16px; color:var(--data-light); padding:0 10px 14px; }
.rule-card { margin:0 10px 12px; padding:9px 14px; border:1px solid #214766; background:#081d33; color:#a9c7df; }
.rule-toggle { padding:0 12px 0 0; color:#7be6ff; }
.rule-detail { margin-top:8px; padding-top:8px; border-top:1px solid #1d3e5a; line-height:1.6; }
.rule-detail p { margin:6px 0; }
.empty { margin:auto; }
.timeline { min-height:0; overflow:auto; scrollbar-color:#254867 transparent; scrollbar-width:thin; }
article { display:grid; grid-template-columns:114px 1fr 124px; align-items:center; min-height:108px; gap:28px; padding-right:8px; }
article:hover, article:focus-within { background:#10294077; }
time { text-align:right; padding-right:29px; position:relative; font:500 19px var(--num); align-self:stretch; display:grid; align-content:center; border-right:1px solid #244561; }
time b { font:500 29px var(--num); color:#d1e9ff; }
time::after { content:''; position:absolute; right:-5px; top:calc(50% - 5px); width:7px; height:7px; border:1px solid #63ddff; background:#0c2f4c; transform:rotate(45deg); box-shadow:0 0 0 6px #061226; }
.evidence { padding:20px 0; border-bottom:1px solid var(--rule); overflow-wrap:anywhere; }
strong { color:var(--ink); font-size:21px; font-weight:600; flex:none; }
.evidence span { padding-left:16px; border-left:1px solid #33516c; color:#bad6ee; }
p { margin-top:8px; line-height:1.5; font-size:17px; }
button { background:none; border:0; color:var(--ice); font:inherit; cursor:pointer; height:44px; justify-content:center; gap:10px; }
button:hover { background:#123451; color:white; }
svg { width:22px; fill:none; stroke:currentColor; stroke-width:1.7; }
</style>
