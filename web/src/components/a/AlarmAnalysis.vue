<template>
  <div class="analysis">
    <section><WingTitle title="报警与故障趋势" :sub="stats.hourly ? '按小时 · 次' : '按日 · 次'"/><div class="plot" ref="trend"/></section>
    <section><WingTitle title="各矿报警构成" :sub="`按开始时间 · ${stats.mix.length} 座矿`"/><div class="plot" ref="mix"/></section>
    <section><WingTitle title="报警类型 × 传感器" sub="前 10 · 伴生类型分别计数"/>
      <div class="rank" v-for="(p,i) in stats.pairs" :key="p.name"><i>{{ String(i+1).padStart(2,'0') }}</i><span>{{ p.name }}</span><div><b :style="{ width:`${100*p.count/stats.pairs[0].count}%` }" /></div><strong>{{ p.count }}</strong></div>
      <p v-if="!stats.pairs.length">所选范围暂无记录</p>
    </section>
    <section><WingTitle title="高频测点" sub="前 10 · 点击查看最近一次曲线"/>
      <button class="rank" v-for="(p,i) in stats.points" :key="p.row.mineCode+p.row.sensorCode" @click="$emit('history',p.row)">
        <i>{{ String(i+1).padStart(2,'0') }}</i><span>{{ p.row.mine }}</span><span :title="p.row.sensorCode">{{ p.row.address || p.row.sensorCode }}</span><strong>{{ p.count }}</strong><em>⌁</em>
      </button>
      <p v-if="!stats.points.length">所选范围暂无记录</p>
    </section>
  </div>
</template>
<script setup>
import { ref } from 'vue'
import { useChart, tooltipStyle } from '../../utils/echarts'
import WingTitle from './WingTitle.vue'
const props = defineProps({ stats: Object })
defineEmits(['history'])
const trend = ref(null), mix = ref(null)
const common = {
  animation:false, grid:{ left:47,right:18,top:46,bottom:36 },
  tooltip:{ ...tooltipStyle, trigger:'axis', confine:true, renderMode:'richText' },
  legend:{ right:10,top:0,itemWidth:18,itemHeight:9,textStyle:{ color:'#afcbe4',fontSize:15 } },
  yAxis:{ type:'value', minInterval:1, splitNumber:4, axisLabel:{ color:'#8eaecb',fontSize:14 },splitLine:{lineStyle:{color:'#19324b'}} },
}
const axis = data => ({ type:'category', data, axisLabel:{ color:'#a6c4dd',fontSize:14,hideOverlap:true },axisTick:{show:false} })
useChart(trend, () => {
  const {trend, hourly} = props.stats
  return { ...common, xAxis:{...axis(trend.map(p => p.label)), axisLabel:{color:'#a6c4dd',fontSize:14,hideOverlap:true,formatter:v => hourly ? v.slice(6) : v}},
    series:[['alarm','报警','#ff6279'],['fault','故障','#ffb657']].map(([key,name,color]) => ({type:'line',name,color,symbolSize:6,
      data:trend.map(p => p[key]),areaStyle:{opacity:.08},lineStyle:{width:2.5}})) }
}, () => props.stats)
useChart(mix, () => {
  const rows = props.stats.mix
  return { ...common, xAxis:{...axis(rows.map(m => m.name)),axisLabel:{interval:0,color:'#a6c4dd',fontSize:14}},
    series:[['gas','甲烷 / CO 超限','#ff5776'],['sw','开关量报警','#3ccfee'],['fault','设备故障','#ffb657'],['other','其他报警','#929eff']]
      .map(([key,name,color]) => ({ name,color,type:'bar',stack:'mine',barMaxWidth:28,data:rows.map(r => r[key]) })) }
}, () => props.stats)
</script>
<style scoped>
.analysis {display:grid;grid-template-columns:1fr 1fr;grid-template-rows:1fr 1.14fr;gap:12px 56px;padding:0 14px;min-height:0}
section {min-width:0;min-height:0;display:flex;flex-direction:column}
.plot {flex:1;min-height:0}
.rank {display:grid;grid-template-columns:48px 264px 1fr 48px;align-items:center;font-size:17px;flex:1;color:#d5eaff;text-align:left;min-height:0}
.rank i,.rank strong {font:500 21px var(--num);color:#779abb}.rank strong {color:white;text-align:right}.rank div {background:#10283e}.rank b {display:block;background:linear-gradient(90deg,#136ea9,#4eeafe);height:7px}
button.rank {grid-template-columns:48px 138px 1fr 55px 46px;background:none;border:0;cursor:pointer;padding:0;border-bottom:1px solid #10263c}button:hover {background:#10304a}
span {overflow:hidden;text-overflow:ellipsis;white-space:nowrap}em {color:#58daff;font:24px/1 sans-serif;text-align:right}p{margin:auto;color:#7699bb}
</style>
