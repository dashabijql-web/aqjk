<template>
  <div class="veil" @click.self="close">
    <section class="daily" role="dialog" aria-label="每日安全简报" aria-modal="true" @keydown.tab="tab">
      <header>
        <svg viewBox="0 0 32 32" aria-hidden="true"><path d="M6 3h14l6 6v20H6z M19 3v7h7 M11 15h10m-10 5h10m-10 5h6"/></svg>
        <h2>每日安全简报</h2><small v-if="mock">演示</small><small v-if="notice" class="notice">{{ notice }}</small><span>北京时间</span>
        <button v-if="report" class="copy" @click="copy(report)">{{ copied || '复制全文' }}</button>
        <button ref="exit" class="exit" aria-label="关闭简报" @click="close">×</button>
      </header>
      <nav aria-label="近 30 天报告日">
        <div class="dates">报告日</div>
        <button v-for="date in active?.dates" :key="date" :aria-current="date===(requested || report?.date)" @click="load(date)">{{ date.slice(5).replace('-', ' / ') }}<i v-if="date===active.due">最新</i></button>
      </nav>
      <main :aria-busy="busy">
        <div v-if="error" class="empty">{{ requested || '' }} 简报读取失败 <button @click="load(requested)">重试</button></div>
        <template v-else-if="report">
          <div class="summary"><div class="meta">{{ report.date }}<span>覆盖 {{ report.mines }} 矿</span><em v-if="report.missing">另有 {{ report.missing }} 矿缺数据，未计入</em></div>
          <strong>{{ report.overview }}</strong></div>
          <button class="point" v-for="(p,i) of report.points" :key="i" @click="$emit('jump',p,report.date)" :title="p.sensorCode ? '回看测点曲线' : '进入单矿概览'">
            <b>{{ String(i + 1).padStart(2,'0') }}</b><span>{{ p.text }}</span>
            <i>{{ p.sensorCode ? '查曲线' : '看矿井' }}  ›</i>
          </button>
          <div class="attention"><h3>{{ notice ? '当日关注' : '今日关注' }}</h3><p>{{ briefAttention(report, notice).join('') }}</p></div>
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
.veil { position:absolute; inset:0; z-index:5; display:grid; place-items:center; background:#020916c9; backdrop-filter:blur(5px); color:#daeeff; }
.daily { width:1140px; height:798px; display:grid; grid-template-columns:182px minmax(0,1fr); grid-template-rows:86px minmax(0,1fr) 60px; background:#061428; border:1px solid #2a506e; box-shadow:0 30px 100px #000a; font-size:19px; }
header,footer,.meta { display:flex; align-items:center; gap:18px; }
header { grid-column:1/-1; padding:0 30px; border-bottom:1px solid #23435e; background:linear-gradient(115deg,#103452,#081930); }
header svg { width:32px; fill:none; stroke:#7de5ff; stroke-width:1.7; stroke-linejoin:round; }
h2 { font:30px var(--title); letter-spacing:3px; }
header span,footer,.dates,.meta { color:#9ebbd6; font-size:17px; }
header span { margin-left:auto; white-space:nowrap; }
.notice { max-width:320px; line-height:1.4; }
button { cursor:pointer; color:inherit; background:none; border:0; font:inherit; transition:background-color .15s,color .15s; }
button:hover,button:focus-visible { color:white; background:#12334f; }
button:focus-visible { outline:2px solid #78e2ff; outline-offset:-2px; }
.copy,.empty button { color:#8fe6ff; border:1px solid #306683; padding:8px 18px; white-space:nowrap; font-size:17px; }
.exit { width:40px; font-size:30px; line-height:40px; color:#a9c0d7; }
nav { grid-row:2/4; overflow:auto; background:#041022; border-right:1px solid #1c3852; }
.dates { padding:25px 0 12px 32px; position:sticky; top:0; background:#041022; }
nav button { display:flex; align-items:center; gap:12px; width:100%; color:#a7bfd6; padding:12px 0 12px 29px; border-left:3px solid transparent; font-variant-numeric:tabular-nums; }
nav button[aria-current=true] { background:linear-gradient(90deg,#103654,#0a2038); color:white; border-color:#58dafa; }
i { font-style:normal; color:#74def6; }
nav i { font-size:14px; }
main { overflow:auto; padding:0 44px 24px; }
main,nav { scrollbar-width:thin; scrollbar-color:#315571 transparent; }
main[aria-busy=true] { opacity:.65; }
.summary { padding:32px 0 26px; background:linear-gradient(90deg,#061428 32%,#06142877),url('../../assets/mine-skyline.svg') right center/auto 100% no-repeat; }
.meta span { padding-left:18px; border-left:1px solid #35516a; }
.meta em,small { color:#ffc481; font-style:normal; }
strong { display:block; margin-top:14px; font:32px/1.45 var(--title); letter-spacing:1px; color:#f2fbff; }
.point { display:grid; grid-template-columns:50px 1fr 105px; gap:16px; align-items:baseline; width:100%; padding:17px 6px; text-align:left; line-height:1.7; border-top:1px solid #1b364e; }
.point b { color:#72d6ed; font:500 28px/1 var(--num); }
.point i { text-align:right; align-self:center; font-size:16px; }
.attention { border-left:2px solid #55cde5; margin-top:16px; padding:16px 24px; background:linear-gradient(90deg,#0c2842,transparent); }
h3 { margin:0 0 7px; font:20px var(--title); color:#9feeff; letter-spacing:2px; }
p { font-size:18px; line-height:1.75; color:#c5daec; }
footer { padding:0 44px; justify-content:space-between; border-top:1px solid #20415a; font-size:16px; }
.empty { margin-top:220px; text-align:center; color:#a3bfd6; }
</style>
