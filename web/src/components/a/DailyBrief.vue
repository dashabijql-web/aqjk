<template>
  <div class="veil" @click.self="close">
    <section class="daily" role="dialog" aria-label="每日安全简报" aria-modal="true" @keydown.tab="tab">
      <header><h2>每日安全简报</h2><small v-if="mock">演示</small><small v-if="notice" class="notice">{{ notice }}</small><span>北京时间</span>
        <button v-if="report" class="copy" @click="copy(report)">{{ copied || '复制全文' }}</button>
        <button ref="exit" class="exit" aria-label="关闭简报" @click="close">×</button>
      </header>
      <nav aria-label="近 30 天报告日">
        <label>报告日</label>
        <button v-for="date in active?.dates" :key="date" :aria-current="date===(requested || report?.date)" @click="load(date)">{{ date.slice(5).replace('-', ' / ') }}<i v-if="date===active.due">最新</i></button>
      </nav>
      <main :aria-busy="busy">
        <div v-if="error" class="empty">{{ requested || '' }} 简报读取失败 <button @click="load(requested)">重试</button></div>
        <template v-else-if="report">
          <div class="meta">{{ report.date }}<span>覆盖 {{ report.mines }} 矿</span><em v-if="report.missing">另有 {{ report.missing }} 矿缺数据，未计入</em></div>
          <strong>{{ report.overview }}</strong>
          <button class="point" v-for="(p,i) of report.points" :key="i" @click="$emit('jump',p,report.date)" :title="p.sensorCode ? '回看测点曲线' : '进入单矿概览'">
            <b>0{{ i + 1 }}</b><span>{{ p.text }}</span><i>›</i>
          </button>
          <h3>{{ notice ? '当日关注' : '今日关注' }}</h3><p>{{ briefAttention(report, notice).join('') }}</p>
        </template>
        <div v-else class="empty">{{ busy ? '正在读取简报…' : '暂无已发布简报，每天 07:30 汇总前一天数据。' }}</div>
      </main>
      <footer v-if="report"><span>{{ report.ai ? 'AI 生成，仅供参考' : '按已收记录汇总' }}，零记录可能与缺传有关</span>发布于 {{ report.published.slice(0,16) }}</footer>
    </section>
  </div>
</template>
<script setup>
import { ref, computed, inject, onMounted, onBeforeUnmount, watch } from 'vue'
import { briefAttention, briefNotice } from '../../utils/brief'
defineProps({ mock:Boolean })
defineEmits(['jump'])
const { active, close, load, busy, error, requested, copy, copied } = inject('brief')
const report = computed(() => busy.value || error.value ? null : active.value?.report)
const notice = computed(() => report.value ? briefNotice(active.value) : '')
const exit = ref(null)
const previous = document.activeElement
onMounted(() => exit.value.focus())
onBeforeUnmount(() => previous?.focus({preventScroll:true}))
watch(report, () => { exit.value?.closest('section').querySelector('main').scrollTo(0,0) }, {flush:'post'})
function tab(e) {
  const buttons = [...e.currentTarget.querySelectorAll('button')]
  if (e.shiftKey && e.target === buttons[0]) { e.preventDefault(); buttons.at(-1).focus() }
  if (!e.shiftKey && e.target === buttons.at(-1)) { e.preventDefault(); buttons[0].focus() }
}
</script>
<style scoped>
.notice{font-size:14px;line-height:1.45;max-width:185px}
.veil{position:absolute;inset:0;z-index:5;background:#010917b5;display:grid;place-items:center;color:#daeeff}
.daily{width:760px;height:580px;display:grid;grid-template-columns:136px 1fr;grid-template-rows:66px minmax(0,1fr) 44px;background:#081b30;border:1px solid #386482;box-shadow:0 24px 70px #0009,inset 0 2px #55d5ed;font-size:17px}
header,footer,.meta{display:flex;align-items:center;gap:18px}header{grid-column:1/-1;padding:0 20px 0 26px;background:linear-gradient(115deg,#113753,#0b223a);border-bottom:1px solid #23465f}
h2{margin:0;font-weight:600;letter-spacing:2px;font-size:24px}header span,footer,nav label,.meta{font-size:15px;color:#95b2ca}header span{margin-left:auto}
button{cursor:pointer;color:inherit;background:none;border:none;font:inherit;padding:0}button:hover,button:focus-visible{color:white;background:#154565;outline:1px solid #34718c}
.copy,.empty button{color:#8adef4;border:1px solid #306683;padding:5px 13px;border-radius:3px;font-size:16px}.exit{width:32px;font-size:28px;line-height:32px;color:#abc3da}
nav{grid-row:2/4;overflow:auto;background:#061628;border-right:1px solid #1c3b54;padding:0 0 16px}nav label{display:block;padding:19px 0 12px 22px}nav button{display:flex;align-items:center;gap:9px;width:100%;color:#a9c3da;padding:10px 0 10px 20px;border-left:3px solid transparent;font-variant-numeric:tabular-nums}nav button[aria-current=true]{background:#123858;color:white;border-color:#58dafa}i{font-style:normal;color:#65d8ef}nav i{font-size:12px}
main{overflow:auto;padding:18px 26px 16px}main,nav{scrollbar-width:thin;scrollbar-color:#315571 transparent}main[aria-busy=true]{opacity:.65}.meta span{padding-left:16px;border-left:1px solid #35516a}.meta em,small{color:#ffc481;font-style:normal}
strong{display:block;font-weight:500;margin:6px 0 9px;font-size:23px;color:#f2fbff;line-height:1.5}
.point{display:grid;grid-template-columns:28px auto 14px;gap:9px;width:100%;padding:9px 0;text-align:left;line-height:1.55;border-top:1px solid #19384f}.point b{color:#65cde6;font:500 21px/1.24 var(--num)}.point i{align-self:center;font-size:22px}
h3{margin:12px 0 5px;font-size:17px;color:#83e7f2;font-weight:500}p{margin:0;font-size:16px;line-height:1.65;color:#bdd4e7}footer{padding:0 26px;justify-content:space-between;border-top:1px solid #20415a}.empty{margin-top:115px;text-align:center;color:#a3bfd6}
</style>
