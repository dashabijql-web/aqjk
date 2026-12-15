<template>
  <div class="analysis">
    <section><WingTitle title="报警与故障趋势" :sub="stats.hourly ? '按小时 · 次' : '按日 · 次'"/><div class="plot" ref="trend"/></section>
    <section><WingTitle title="各矿报警构成" :sub="`按开始时间 · ${stats.mix.length} 座矿`"/><div class="plot" ref="mix"/></section>
    <section><WingTitle title="报警类型 × 传感器" sub="前 10 · 伴生类型分别计数"/>
      <button class="rank" v-for="(p,i) in stats.pairs" :key="p.name" @click="$emit('pair',p.row)"><i>{{ String(i+1).padStart(2,'0') }}</i><span>{{ p.name }}</span><div><b :style="{ width:`${100*p.count/stats.pairs[0].count}%` }" /></div><strong>{{ p.count }}</strong></button>
      <p v-if="!stats.pairs.length">所选范围暂无记录</p>
    </section>
    <section><WingTitle title="高频测点" sub="前 10 · 点击查看最近一次曲线"/>
      <button class="rank" v-for="(p,i) in stats.points" :key="p.row.mineCode+p.row.sensorCode" @click="$emit('history',p.row)">
        <i>{{ String(i+1).padStart(2,'0') }}</i><span>{{ p.row.mine }}</span><span :title="[p.row.address,p.row.sensorCode].filter(Boolean).join('\n')">{{ p.row.address || p.row.sensorCode }}</span><strong>{{ p.count }}</strong><svg aria-hidden="true" viewBox="0 0 22 16"><path d="M1 12h4l4-9 4 10 3-6h5"/></svg>
      </button>
      <p v-if="!stats.points.length">所选范围暂无记录</p>
    </section>
  </div>
</template>
<script setup>
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { useChart, tooltipStyle } from '../../utils/echarts'
import WingTitle from './WingTitle.vue'
import { resetZoom, zoomControls } from '../../utils/chartZoom'
const props = defineProps({ stats: Object })
const emit = defineEmits(['history','mine','trend','pair'])
const trend = ref(null), mix = ref(null)
const common = {
  animation:false, grid:{ left:43,right:14,top:47,bottom:40 },
  tooltip:{ ...tooltipStyle, trigger:'axis', confine:true, renderMode:'richText' },
  legend:{ right:10,top:0,itemWidth:15,itemHeight:8,itemGap:24,textStyle:{ color:'#afcbe4',fontSize:15 } },
  yAxis:{ type:'value', minInterval:1, splitNumber:4, axisLabel:{ color:'#8eaecb',fontSize:16,hideOverlap:true },splitLine:{lineStyle:{color:'#19324b',type:'dashed'}} },
}
const axis = data => ({ type:'category', data, axisLabel:{ color:'#a6c4dd',fontSize:16,hideOverlap:true },axisTick:{show:false} })
const trendChart = useChart(trend, () => {
  const {trend, hourly} = props.stats
  return { ...common, dataZoom: zoomControls(0), xAxis:{...axis(trend.map(p => p.label)), axisLabel:{color:'#a6c4dd',fontSize:16,hideOverlap:true,formatter:v => hourly ? v.slice(6) : v}},
    series:[['alarm','报警','#ff6279'],['fault','故障','#ffb657']].map(([key,name,color]) => ({type:'line',name,color,symbol:'circle',symbolSize:4,
      data:trend.map(p => p[key]),areaStyle:{color:{type:'linear',x:0,y:0,x2:0,y2:1,colorStops:[{offset:0,color:color+'42'},{offset:1,color:color+'00'}]}},lineStyle:{width:2.6}})) }
}, () => props.stats, chart => {
  chart.getZr().on('click', event => {
    const point = [event.offsetX, event.offsetY]
    if (!chart.containPixel({ gridIndex: 0 }, point)) return
    const converted = chart.convertFromPixel({ xAxisIndex: 0 }, point)
    const raw = Array.isArray(converted) ? converted[0] : converted
    const index = Number(raw)
    if (Number.isFinite(index)) { const row = props.stats.trend[Math.max(0, Math.min(props.stats.trend.length - 1, Math.round(index)))] ; if (row) emit('trend', row) }
  })
  chart.getZr().on('dblclick', () => resetZoom(chart))
})
const mixChart = useChart(mix, () => {
  const rows = props.stats.mix
  return { ...common, dataZoom: zoomControls(0), grid:{ ...common.grid, bottom:74 },
    xAxis:{ ...axis(rows.map(m => m.name)), axisLabel:{ interval:0, color:'#a6c4dd', fontSize:16, lineHeight:20,
      formatter:name => name.length>3 ? `${name.slice(0,2)}\n${name.slice(2)}` : name } },
    series:[['gas','甲烷 / CO 超限','#ff5776'],['sw','开关量报警','#3ccfee'],['fault','设备故障','#ffb657'],['other','其他报警','#929eff']]
      .map(([key,name,color]) => ({ name,color,type:'bar',stack:'mine',barMaxWidth:26,data:rows.map(r => r[key]) })) }
}, () => props.stats, chart => {
  chart.on('click', p => {
  const row = props.stats.mix[p.dataIndex]
  if (row) emit('mine', row)
  })
  chart.getZr().on('dblclick', () => resetZoom(chart))
})

// 展开简报或简报迟到时图表容器会变高或变矮，窗口本身的宽高不变。
let observer
onMounted(() => {
  observer = new ResizeObserver(entries => {
    for (const { target } of entries) {
      if (!target.clientWidth || !target.clientHeight) continue
      const chart = (target === trend.value ? trendChart : mixChart).getChart()
      if (chart && !chart.isDisposed() && (chart.getWidth() !== target.clientWidth || chart.getHeight() !== target.clientHeight)) {
        chart.resize()
      }
    }
  })
  observer.observe(trend.value)
  observer.observe(mix.value)
})
onBeforeUnmount(() => observer?.disconnect())
</script>
<style scoped>
.analysis {display:grid;grid-template-columns:1fr 1fr;grid-template-rows:minmax(0,1fr) minmax(306px,1.18fr);gap:22px 42px;padding:0;min-height:0}
section {min-width:0;min-height:0;display:flex;flex-direction:column}
.plot {flex:1;min-height:0}
.rank {display:grid;grid-template-columns:46px 218px 1fr 52px;align-items:center;font-size:17px;flex:1;color:#d5eaff;text-align:left;min-height:0}
.rank i,.rank strong {font:500 21px/1 var(--num);color:#779abb}.rank strong {color:white;text-align:right}.rank div {background:#10283e}.rank b {display:block;background:linear-gradient(90deg,#136ea9,#4eeafe);height:6px}
button.rank {font-family:var(--cn);grid-template-columns:46px 110px 1fr 52px 42px;background:none;border:0;cursor:pointer;padding:0;border-bottom:1px solid #10263c}button:hover {background:#10304a}
span {overflow:hidden;text-overflow:ellipsis;white-space:nowrap}svg {width:21px;height:16px;justify-self:center;stroke:#58daff;stroke-width:1.7;stroke-linejoin:round;fill:none}p{margin:auto;color:#7699bb}
section :deep(.wt) { height:42px; margin-bottom:6px; gap:14px; padding:0 10px; }
section :deep(.wt .t) { font-size:22px; }
section :deep(.wt .s) { font-size:16px; }
.rank { max-height:44px; }
.rank:nth-child(-n+4) i { color:#83e7ff; }
.rank strong { font-size:23px; }
.rank:first-of-type b { background:linear-gradient(90deg,#2296d6,#7ef1ff); }
</style>
