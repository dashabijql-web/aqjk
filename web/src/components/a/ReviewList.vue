<template>
  <section class="reviews">
    <p>{{ mock ? '演示线索' : '近 7 天' }} · 同测点同规则每天保留最强记录</p>
    <p v-if="failure || link || mine.dq" class="stale">{{ failure || '数据滞后，请核实当前状态' }}</p>
    <p v-if="!rows.length && !failure">{{ loaded ? '暂无复核记录' : '正在读取…' }}</p>
    <article v-for="r in rows" :key="[r.rule,r.sensorCode,r.observed].join('|')">
      <div><strong>{{ labels[r.rule] }}</strong><time :title="`从 ${r.start} 至 ${r.observed}`">{{ r.observed.slice(5,16) }}</time></div>
      <div><span :title="r.address">{{ r.address }}</span><button v-if="r.sensorCode" @click="$emit('history',{code:r.sensorCode,address:r.address,review:r})">查曲线 ›</button></div>
      <small>{{ r.evidence }}</small>
    </article>
  </section>
</template>
<script setup>
import { onBeforeUnmount, onMounted, shallowRef, ref, watch } from 'vue'
import { AuthLost, fetchReviews } from '../../api'
const props=defineProps({mine:Object,data:Object,link:Object,mock:Boolean})
const emit=defineEmits(['history','lost'])
const labels={FAN_GAS:'局扇矿报后甲烷上升',STABLE:'读数恒定',BREAKS:'频繁断线',OVERS:'反复超限',POINT_GAP:'测点未更新',MINE_GAP:'矿井未更新'}
const rows=shallowRef([]),failure=ref(''),loaded=ref(false)
let task, last=0
async function refresh() {
  if (task || Date.now()-last<30000) return
  const job=task=new AbortController()
  const timer=setTimeout(()=>job.abort(),12000)
  try {
    const result=await fetchReviews(props.mock,props.mine,props.data,job.signal)
    if (job!==task) return
    rows.value=result; loaded.value=true; failure.value=''; last=Date.now()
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
.reviews {color:#d8edff;font-size:17px}p,small,time {color:#91acca;font-size:16px}p{margin:0 0 10px}.stale{color:var(--data-light)}
article{border-bottom:1px solid #15314b;padding:11px 8px}article div{display:flex;align-items:center;justify-content:space-between;gap:15px;margin-bottom:6px}
strong{color:#8fcaff;font-size:18px;font-weight:500}span{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
button{color:#62ddff;cursor:pointer;border:0;background:none;white-space:nowrap;font:inherit}button:hover{color:white}
</style>
