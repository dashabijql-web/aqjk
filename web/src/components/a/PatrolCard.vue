<template>
  <div class="card" v-if="mine" :class="[mine.status, { dim: rtFrozen }]">
    <div class="hd">
      <div class="name">{{ mine.name }}<span class="full">{{ mine.fullName }}</span></div>
      <span class="st">{{ stText }}<em v-if="badge" class="dqt" :title="badge.title">{{ badge.text }}</em></span>
    </div>
    <div class="grid">
      <div>
        <div class="k">测点有数据</div>
        <div class="v num"><template v-if="mine.sensors == null">—</template><template v-else>{{ mine.sensorsOnline }}<small>/ {{ mine.sensors }}</small></template></div>
      </div>
      <!-- 有进行中的：这一格能悬停 200ms / 点击打开这个矿的报警浮框（第九轮评审） -->
      <div v-if="live.length" class="cell hot" data-pop-trigger title="悬停或点击：列出这个矿全部进行中的报警和故障"
        @mouseenter="$emit('pop-hover', 200)" @mouseleave="$emit('pop-leave')" @click="$emit('pop-pin')">
        <div class="k">进行中 · <span class="lk">明细 ›</span></div>
        <div class="v num two"><span :class="{ red: mine.alarmNow }"><small>报警</small>{{ mine.alarmNow }}</span><span :class="{ org: mine.faultNow }"><small>故障</small>{{ mine.faultNow }}</span></div>
      </div>
      <div v-else>
        <div class="k">进行中</div>
        <div class="v num two"><span :class="{ red: mine.alarmNow }"><small>报警</small>{{ mine.alarmNow ?? '—' }}</span><span :class="{ org: mine.faultNow }"><small>故障</small>{{ mine.faultNow ?? '—' }}</span></div>
      </div>
      <div>
        <div class="k">甲烷最高<span v-if="limit(mine.ch4At)" class="lm"> · 报警值 {{ limit(mine.ch4At) }}%</span></div>
        <div class="v num" :class="{ over: over(mine.ch4At) }">{{ mine.ch4At ? mine.ch4At.value.toFixed(2) : '—' }}<small v-if="mine.ch4At">%</small></div>
        <div class="w" :title="where(mine.ch4At)">{{ where(mine.ch4At) }}</div>
      </div>
      <div>
        <div class="k">CO 最高<span v-if="limit(mine.coAt)" class="lm"> · 报警值 {{ limit(mine.coAt) }}ppm</span></div>
        <div class="v num" :class="{ over: over(mine.coAt) }">{{ mine.coAt ? mine.coAt.value : '—' }}<small v-if="mine.coAt">ppm</small></div>
        <div class="w" :title="where(mine.coAt)">{{ where(mine.coAt) }}</div>
      </div>
    </div>
    <!-- 摘要行（第九轮评审）：所有矿都有、一样高，巡视换矿时下面的曲线不跳。
         有进行中：最要紧的 1 条 + 全部几条（投到大屏没人动鼠标也看得到头一条）；悬停 150ms / 点击打开这个矿的报警浮框 -->
    <div v-if="live.length" class="sum hot" :class="{ fault: !hasAlarm, derived: live[0].unreported }" data-pop-trigger
      @mouseenter="$emit('pop-hover', 150)" @mouseleave="$emit('pop-leave')" @click="$emit('pop-pin')">
      <span class="sw">{{ what(live[0]) }}</span>
      <span v-if="srcTag(live[0])" class="src-tag">{{ srcTag(live[0]).text }}</span>
      <b v-if="typeof live[0].value === 'number'" class="sv num"><span v-if="isLost(live[0])" class="lost">断线前峰值</span>{{ valueText(live[0]) }}</b>
      <span class="sa" :title="full(live[0])">{{ live[0].address }}</span>
      <span class="sg">{{ live.length > 1 ? `全部 ${live.length} 条 ›` : '明细 ›' }}</span>
    </div>
    <!-- 离线前还有没恢复的甲烷 / CO 报警（第十一轮 #10、第十二轮第 6 题 5）：红边提示，悬停看位置 -->
    <div v-else-if="mine.status === 'offline' && before.length" class="sum hot before" :title="before.map((a) => `${what(a)} ${valueText(a)} · ${a.address}`).join('\n')">
      <span class="sw">离线前未恢复：</span><span class="sw">{{ what(before[0]) }}</span>
      <span v-if="srcTag(before[0])" class="src-tag">{{ srcTag(before[0]).text }}</span>
      <b v-if="typeof before[0].value === 'number'" class="sv num">{{ valueText(before[0]) }}</b>
      <span class="sa">{{ before[0].address }}</span>
      <span v-if="before.length > 1" class="sg">共 {{ before.length }} 条</span>
    </div>
    <div v-else-if="mine.status === 'unknown'" class="sum data">
      <template v-if="dq && dq.state === 'loading'">数据载入中…</template>
      <template v-else-if="mine.lastTime != null">报警数据没取到 · 有没有报警暂时不知道</template>
      <template v-else>数据库连接中断 · 暂时取不到实时数据和报警</template>
    </div>
    <div v-else-if="rtFrozen && mine.status !== 'offline'" class="sum data">数据停在 {{ dq.rtP.stop }}（{{ lagText(dq.rtP.lag) }}）<template v-if="mine.alarmToday != null"> · 今日报警 <b class="num">{{ mine.alarmToday }}</b> 次</template></div>
    <!-- 只有报警停住（实时正常）：实时的数照常亮、"最后上传"照常走，只在这里说报警停在几点（第十三轮 #4） -->
    <div v-else-if="alFrozen && mine.status !== 'offline'" class="sum data">报警数据停在 {{ dq.alP.stop }}（{{ lagText(dq.alP.lag) }}）</div>
    <!-- 报着甲烷 / CO 报警、测点却没了（3.11g） -->
    <div v-else-if="mine.status !== 'offline' && gone.length" class="sum hot before" :title="gone.map((r) => `${full(r.alarm)}\n${hhmmss(r.removedAt).slice(0, 5)} 起测点失效，原报警没有收到结束`).join('\n')">
      <span class="sw">测点已失效：{{ what(gone[0].alarm) }}</span>
      <b v-if="typeof gone[0].alarm.value === 'number'" class="sv num">{{ valueText(gone[0].alarm) }}</b>
      <span class="sa">{{ gone[0].alarm.address }}</span>
      <span class="sg">未收结束</span>
    </div>
    <div v-else class="sum" :class="{ off: mine.status === 'offline' }">
      <template v-if="mine.status === 'offline'">矿井离线 · 进行中的报警暂不统计</template>
      <template v-else>当前无进行中报警 · 今日报警 <b class="num">{{ mine.alarmToday ?? '—' }}</b> 次</template>
    </div>
    <div class="spark">
      <div class="k sk">
        <span class="sk-l">
          <span title="每小时的最高值">近 24h</span>
          <span class="gas-sw" role="tablist">
            <button type="button" :class="{ on: !curve.co }" @click.stop="manualGas = 'ch4'">甲烷<i v-if="curve.ch4Over" class="ov-dot" title="近 24h 甲烷曾达报警值" /></button>
            <button type="button" :class="{ on: curve.co }" @click.stop="manualGas = 'co'">CO<i v-if="curve.coOver" class="ov-dot" title="近 24h CO 曾达报警值" /></button>
          </span>
        </span>
        <!-- 统计没载入 / 停了（只影响这条曲线，第十二轮第 4 题）：峰值那里写一句 -->
        <span v-if="statsNote" class="pk" :class="{ dqs: statsNote.data }">{{ statsNote.text }}</span>
        <button
          v-else-if="curve.peak && curve.peak.meta?.sensor"
          type="button"
          class="pk pk-btn"
          :title="`峰值测点：${curve.peak.meta.address || curve.peak.meta.sensor}（点击直达历史曲线）`"
          @click.stop="openPeakCurve(curve.peak.meta)"
        >峰值 <b :class="{ over: curve.peak.over }">{{ curve.peak.text }}</b> {{ curve.unit }}<template v-if="curve.peak.hour"> · {{ curve.peak.hour }}时</template> <em>›</em></button>
        <span v-else-if="curve.peak" class="pk">峰值 <b :class="{ over: curve.peak.over }">{{ curve.peak.text }}</b> {{ curve.unit }}<template v-if="curve.peak.hour"> · {{ curve.peak.hour }}时</template></span></div>
      <div ref="el" class="chart" :class="{ clickable: curve.hasPeaks }" />
    </div>
    <div class="ft">
      <span v-if="rtFrozen" class="dqs">数据停于 {{ dq.rtP.stop }}（{{ lagText(dq.rtP.lag) }}）</span>
      <span v-else>最后上传 {{ ago(mine.lastTime, dbNow) }}</span>
      <span class="ft-r">
        <span v-if="total > 1" class="pt-st">{{ paused ? '巡视已暂停' : `自动巡视 ${index + 1}/${total}` }}</span>
        <button type="button" class="drill-lk" title="打开该矿全景概览与全矿测点" @click.stop="$emit('open-mine', mine.code, mine.name)">全矿详情 ›</button>
      </span>
    </div>
    <!-- 进度条：走满就换下一个矿（每次重新计时 cycle 加一，进度条从头走）；只看一个矿时不巡视，不画 -->
    <div v-if="total > 1" class="bar"><i :key="cycle" :class="{ run: !paused }" :style="{ animationDuration: period + 'ms' }" /></div>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { useChart, tooltipStyle } from '../../utils/echarts'
import { useNow, serverNow } from '../../composables/useNow'
import { lagText } from '../../composables/useDataHealth'
import { ago, parseTime, hhmmss } from '../../utils/format'
import { what, full, valueText, liveOf, isFaultLevel, srcTag, isLost } from '../../utils/alarmText'
import { T, onIntroAt } from '../../composables/useIntro'

const props = defineProps({
  mine: { type: Object, default: null },
  alarms: { type: Array, default: () => [] }, // 摘要行、单矿报警浮框要用（第九轮评审）
  mines: { type: Array, default: () => [] },
  index: Number,
  total: Number,
  paused: Boolean,
  period: { type: Number, default: 12000 }, // 这个矿停多久（毫秒）：报警矿 20 秒、其余 12 秒、手动点选后 30 秒
  cycle: { type: Number, default: 0 },
  updateTime: { type: String, default: '' }, // 数据更新时间：曲线最后一个点是这一刻所在的整点（不用浏览器自己的钟，跨整点时差 1 分钟会错 1 小时）
  db: { type: Object, default: null }, // 这个矿所在库的状态（useDataHealth 的 dbHealth）：曲线载入了没有
})
const emit = defineEmits(['pop-hover', 'pop-pin', 'pop-leave', 'open-mine', 'open-history'])
const el = ref(null)
const now = useNow()
// 这个矿进行中的报警、故障（和右上、浮框一个取法）
const live = computed(() => (props.mine ? liveOf(props.alarms, props.mines, props.mine.code) : []))
const hasAlarm = computed(() => live.value.some((a) => !isFaultLevel(a)))

const dq = computed(() => props.mine?.dq || null)
// 有旧数但滞后 / 中断了（A5）：数照显示，标"滞后 3 分""停 10:00"。实时、报警分开看（第十三轮 #4）：
// 实时停了才压暗读数、把"最后上传"换成"数据停于"；只有报警停了，实时的数照常亮
const rtFrozen = computed(() => !!dq.value?.rtFrozen)
const alFrozen = computed(() => !!dq.value?.alFrozen)
// 状态后面的小角标：实时停了写实时的（"滞后 3 分""停 10:00"）；只有报警停了写"报警滞后 3 分"
const badge = computed(() => {
  const d = dq.value
  if (!d || (!rtFrozen.value && (!alFrozen.value || d.empty))) return null // 不知道的矿状态已经写了"报警数据中断"
  const p = rtFrozen.value ? d.rtP : d.alP
  const both = rtFrozen.value && alFrozen.value
  const title = both ? `实时、报警数据都停住了：实时${d.rtP.label}，报警${d.alP.label}` : `${rtFrozen.value ? '实时' : '报警'}数据${p.state === 'stale' ? p.label : `停在 ${p.stop}`}`
  return { text: (rtFrozen.value ? '' : '报警') + p.label, title }
})
const stText = computed(() => {
  const m = props.mine
  if (m?.status === 'unknown') return dq.value?.state === 'loading' ? '载入中' : m.lastTime != null ? '报警数据中断' : '连接中断'
  return ({ alarm: '报警', fault: '故障', offline: '离线', normal: '正常' })[m?.status] || ''
})
const before = computed(() => props.mine?.gasBeforeOffline || [])
const gone = computed(() => props.mine?.gasRemoved || [])
// "最后上传 X 前" = 这个库的此刻 − 最后上传（同一个库的钟，第十二轮 #6；dbOffset 见 useDataHealth）；和后端连不上时停住（第十三轮 #9）
const dbNow = computed(() => serverNow(now.value) - (props.mine?.dbOffset || 0))
// 曲线（统计）没载入 / 停了：只在曲线标题那里写
const statsNote = computed(() => {
  const st = props.db?.stats
  if (!st || st === 'ok') return null
  if (st === 'loading') return { text: '曲线载入中…', data: false }
  if (st === 'none') return { text: '曲线未载入', data: true }
  return { text: `曲线${props.db.statsText}`, data: true }
})
// 读数是 0 时不写位置（全矿都是 0，说不上哪个最高）
// 超过这个测点自己的报警值才变红
const over = (g) => g && g.alarm > 0 && g.value >= g.alarm // 报警值是 0 或空的不判（库里个别测点 ALARM_MAX 填 0）
const where = (g) => (g && g.value ? g.address || '' : '')
// 报警值写在小标题后面（2026-12-12：原来跟在位置后面，位置一长就成了"报警值…"，看不到数）
const limit = (g) => (g && g.value && g.alarm > 0 ? g.alarm : null)

// 小曲线手动切换（换矿时自动复位，由风险优先级自动决定默认展示甲烷还是 CO）
const manualGas = ref(null)
watch(() => props.mine?.code, () => { manualGas.value = null })

function maxVal(arr) {
  let max = null
  for (const x of arr || []) {
    if (x != null && (max == null || x > max)) max = x
  }
  return max
}

// 风险优先：甲烷 24h 曾超限最优先看甲烷；否则 CO 曾超限看 CO；均未超限时默认看甲烷（仅当甲烷为 0 且 CO ≥ 5ppm 时看 CO）
const curve = computed(() => {
  const m = props.mine
  if (!m) return { name: '甲烷', unit: '%', co: false, ch4Over: false, coOver: false, data: [], peaks: [], hasPeaks: false, alarm: null, peak: null }
  const ch4Limit = m.ch4At?.alarm > 0 ? m.ch4At.alarm : 1.0
  const coLimit = m.coTrendAlarm > 0 ? m.coTrendAlarm : (m.coAt?.alarm > 0 ? m.coAt.alarm : 24)
  const ch4Max = maxVal(m.ch4Trend)
  const coMax = maxVal(m.coTrend)
  const ch4Over = !!(over(m.ch4At) || (ch4Max != null && ch4Max >= ch4Limit))
  const coOver = !!(over(m.coAt) || m.coAlarm24h > 0 || (coMax != null && coMax >= coLimit))
  const autoCo = ch4Over
    ? false
    : coOver
      ? true
      : ((ch4Max == null || ch4Max <= 0) && ((m.coAt?.value || 0) >= 5 || (coMax != null && coMax >= 5)))
  const co = manualGas.value != null ? manualGas.value === 'co' : autoCo
  const data = (co ? m.coTrend : m.ch4Trend) || []
  const peaks = (co ? m.coTrendPeaks : m.ch4TrendPeaks) || []
  const hasPeaks = peaks.some((p) => p?.sensor)
  // 甲烷平时数值很低，仅在曾接近/超过报警值时画报警线避免把曲线压平；CO 照常画报警线
  const alarm = co
    ? (coLimit > 0 ? coLimit : null)
    : (ch4Max != null && ch4Max >= ch4Limit * 0.5 ? ch4Limit : null)
  let peak = null
  const vals = data.filter((x) => x != null) // 缺数据的小时是 null，不参与峰值
  if (vals.length) {
    const v = Math.max(...vals)
    const i = data.lastIndexOf(v)
    // 一整天都是 0：只写"峰值 0"，不写几点（说不上哪个小时最高）
    peak = {
      text: co ? String(v) : v.toFixed(2),
      hour: v > 0 ? hourOf(i, data.length) : '',
      over: alarm != null && v >= alarm,
      meta: peaks[i] || null,
    }
  }
  return { name: co ? ' CO ' : '甲烷', unit: co ? 'ppm' : '%', co, ch4Over, coOver, data, peaks, hasPeaks, alarm, peak }
})

let lastJumpAt = 0
function openPeakCurve(pk) {
  if (!pk?.sensor || !props.mine) return
  const nowMs = Date.now()
  if (nowMs - lastJumpAt < 350) return
  lastJumpAt = nowMs
  const { co, unit } = curve.value
  const valTxt = co ? Number(pk.value).toFixed(1) : Number(pk.value).toFixed(2)
  emit('open-history', {
    mineCode: props.mine.code,
    mineName: props.mine.name,
    sensor: pk.sensor,
    address: pk.address || pk.sensor,
    focusTime: pk.time || null,
    focusLabel: `${co ? 'CO' : '甲烷'}峰值 ${valTxt}${unit}`,
    preset: '24h',
  })
}

function escHtml(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]))
}

// 第 i 个点是几点（最后一个是当前这个小时）；不是今天的写"昨天"
function hourOf(i, len) {
  const base = props.updateTime ? parseTime(props.updateTime) : Date.now()
  const t = new Date(new Date(base).setMinutes(0, 0, 0) - (len - 1 - i) * 3600000)
  return (t.getDate() === new Date(base).getDate() ? '' : '昨天 ') + String(t.getHours()).padStart(2, '0')
}

const CYAN = '#4fd8ff'
const RED = '#ff4d64'
const { replay } = useChart(el, () => {
  const { data: d, alarm } = curve.value
  return {
    grid: { left: 2, right: 2, top: 6, bottom: 2 },
    // 悬停看每小时的值（2026-12-09 用户：原来鼠标放上去没反应，看不出值）。提示框放在曲线上方，左右不出卡片
    tooltip: {
      ...tooltipStyle,
      trigger: 'axis',
      padding: [5, 10],
      textStyle: { ...tooltipStyle.textStyle, fontSize: 13 },
      axisPointer: { type: 'line', lineStyle: { color: 'rgba(143, 233, 255, 0.55)', width: 1 } },
      position: (pt, _p, _d, _r, size) => [Math.min(Math.max(pt[0] - size.contentSize[0] / 2, 0), size.viewSize[0] - size.contentSize[0]), -size.contentSize[1] - 6],
      formatter: (ps) => {
        const p = ps[0]
        const { co, unit, data: arr, peaks, alarm: am } = curve.value
        const v = p.value
        const h = `${hourOf(p.dataIndex, arr.length)}时`
        if (v == null || v === '-') return `${h} · <span style="color:#8fb0d2">无数据</span>`
        const over = am != null && v >= am
        const txt = co ? String(v) : Number(v).toFixed(2)
        const tail = am != null ? `<span style="color:#7f9cbd"> · 报警值 ${am} ${unit}</span>` : ''
        const pk = peaks[p.dataIndex]
        const sensorLine = pk?.address
          ? `<div style="margin-top:3px;font-size:12px;color:#8fe9ff;max-width:300px;white-space:normal;line-height:1.35">测点：${escHtml(pk.address)} <span style="color:#6f8aa8">· 点击/双击看曲线</span></div>`
          : ''
        return `<div>${h} · 最高 <b style="font-family:var(--num);font-size:15px;color:${over ? '#ff6b7f' : '#f4faff'}">${txt}</b> ${unit}${over ? ' <span style="color:#ff6b7f">超限</span>' : ''}${tail}</div>${sensorLine}`
      },
    },
    xAxis: { type: 'category', show: false, boundaryGap: false, data: d.map((_, i) => i) },
    yAxis: { type: 'value', show: false, min: 0, max: (v) => Math.max(0.1, v.max * 1.25, alarm ? alarm * 1.4 : 0) },
    // 超过报警值的那段线变红。一直带着这个组件（切到甲烷时阈值设成一个很大的数，免得合并配置时残留）。
    // 每段都要两头封口：只写 gte 或只写 lt 的开口区间，ECharts 算线的渐变色时会报错、整条线画不出来
    visualMap: { show: false, seriesIndex: 0, dimension: 1, pieces: [{ gte: -1, lt: alarm ?? 1e6, color: CYAN }, { gte: alarm ?? 1e6, lte: 1e7, color: RED }] },
    series: [{
      // 平时不画点，悬停时那个小时出一个小圆点，46px 高的小图里好对准
      type: 'line', smooth: 0.4, symbol: 'circle', symbolSize: 5, showSymbol: false, data: d,
      lineStyle: { width: 1.6 },
      areaStyle: { color: { type: 'linear', x: 0, y: 0, x2: 0, y2: 1, colorStops: [{ offset: 0, color: 'rgba(34, 200, 255, 0.28)' }, { offset: 1, color: 'rgba(34, 200, 255, 0)' }] } },
      // 报警值：一条很淡的红虚线
      markLine: {
        silent: true, symbol: 'none', label: { show: false },
        lineStyle: { color: 'rgba(255, 77, 100, 0.55)', type: [3, 3], width: 1 },
        data: alarm ? [{ yAxis: alarm }] : [],
      },
    }, {
      // 前后都是 null 的孤立点（刚恢复只有一个小时有数）连不成线、会看不见：单独画一个小点（第十二轮 #25）。
      // visualMap 只管折线，孤立点超了报警值自己画红（第十三轮 #12）
      type: 'scatter', symbolSize: 4, silent: true,
      data: d.map((v, i) => (v != null && d[i - 1] == null && d[i + 1] == null ? { value: v, itemStyle: { color: alarm != null && v >= alarm ? RED : CYAN } } : null)),
    }],
  }
}, () => props.mine?.code + curve.value.co + curve.value.data.join() + curve.value.alarm + (curve.value.hasPeaks ? 1 : 0), (chart) => {
  const handleTrigger = (params) => {
    const pt = [params.offsetX, params.offsetY]
    if (!chart.containPixel('grid', pt)) return
    const coord = chart.convertFromPixel({ seriesIndex: 0 }, pt)
    const idx = Array.isArray(coord) ? Math.round(coord[0]) : -1
    if (idx < 0 || idx >= curve.value.peaks.length) return
    openPeakCurve(curve.value.peaks[idx])
  }
  chart.getZr().on('click', handleTrigger)
  chart.getZr().on('dblclick', handleTrigger)
})
// 入场（⑥）：左翼第 3 块（巡视卡）滑进来时小曲线重画一遍
onIntroAt(T.wing + 2 * T.wingStep, replay)
</script>

<style scoped>
/* 不画边框：暗蓝半透底 + 左侧 2px 状态色竖光条，和右边报警卡一个样子（「深空顶光」，2026-12-07 用户选定） */
.card {
  --st: #22e4ff; /* 状态色：平时青，报警红，故障橙，离线灰 */
  position: relative;
  padding: 14px 16px 10px;
  background: linear-gradient(90deg, rgba(8, 26, 52, 0.66), rgba(6, 22, 46, 0.44));
}
.card.alarm { --st: #ff3d57; }
.card.fault { --st: #ff9a2e; }
.card.offline { --st: #5d6d86; }
/* 不知道（A5）：靛紫虚线竖条 */
.card.unknown { --st: #959eff; }
.card.unknown::before { width: 0; border-left: 2px dashed var(--data); background: none; box-shadow: none; }
.card.dim .grid, .card.dim .spark { opacity: 0.65; }
.card::before { content: ''; position: absolute; left: 0; top: 0; bottom: 0; width: 2px; background: var(--st); box-shadow: 0 0 8px var(--st); }
.hd { display: flex; align-items: baseline; justify-content: space-between; }
.name { font-family: var(--title); font-size: 22px; letter-spacing: 2px; color: #f4faff; }
.full { font-family: var(--cn); font-size: 13px; letter-spacing: 0; color: #7f9cbd; margin-left: 10px; }
.st { font-size: 14px; color: #22e4ff; }
.alarm .st { color: #ff6b7f; }
.fault .st { color: #ffa24a; }
.offline .st { color: #8a97ab; }
.unknown .st { color: var(--data-light); }
.st .dqt { margin-left: 6px; font-style: normal; font-size: 12px; color: var(--data-light); padding: 0 5px; border: 1px dashed var(--data-border); border-radius: 2px; }
.dqs { color: var(--data-light); }
.grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 10px 16px; margin-top: 10px; }
.k { font-size: 13px; color: #7f9cbd; white-space: nowrap; }
.k .lm { color: #6f8aa8; }
.v { margin-top: 1px; font-family: var(--num); font-size: 24px; font-weight: 600; color: #f4faff; white-space: nowrap; }
.v small { font-size: 14px; font-weight: 500; color: #7f9cbd; margin-left: 3px; }
.v.two { display: flex; gap: 18px; }
.v.two small { margin: 0 4px 0 0; font-family: var(--cn); font-size: 13px; }
.v.over { color: #ff6b7f; }
.v .red { color: #ff6b7f; }
.v .org { color: #ffa24a; }
.w { min-height: 18px; font-size: 13px; color: #6f8aa8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
/* 进行中那一格能点：悬停泛一点红 */
.cell.hot { margin: -4px -6px; padding: 4px 6px; cursor: pointer; border-radius: 2px; transition: background 0.2s; }
.cell.hot:hover { background: rgba(255, 61, 87, 0.14); }
.cell.hot .lk { color: #ff8091; }
/* 摘要行：28px 高，所有矿都有 */
.sum {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 28px;
  margin-top: 8px;
  padding: 0 8px 0 10px;
  font-size: 13px;
  color: #8fb0d2;
  white-space: nowrap;
  background: rgba(120, 170, 230, 0.06);
  border-left: 2px solid rgba(34, 228, 255, 0.35);
}
.sum .num { font-family: var(--num); font-size: 15px; color: #b9d3ec; margin: 0 2px; }
.sum.off { color: #aab6c8; border-left-color: rgba(120, 136, 160, 0.6); }
.sum.data { color: var(--data-light); background: rgba(18, 22, 52, 0.7); border-left: 2px dashed var(--data); }
.sum.hot { cursor: pointer; color: #e8f3ff; background: rgba(255, 61, 87, 0.14); border-left-color: #ff3d57; transition: background 0.2s; }
.sum.hot:hover { background: rgba(255, 61, 87, 0.24); }
.sum.hot.derived { border-left-style: dashed; }
.sum.hot.fault { background: rgba(255, 154, 46, 0.14); border-left-color: #ff9a2e; }
.sum.hot.fault:hover { background: rgba(255, 154, 46, 0.24); }
/* 离线前未恢复：点不了，不出手型、悬停不变亮（要写在 .sum.hot 后面才压得住，第十三轮 #12） */
.sum.before { cursor: default; }
.sum.before:hover { background: rgba(255, 61, 87, 0.14); }
.sum .sw { flex: none; color: #ffb3bd; }
.sum.fault .sw { color: #ffc47e; }
.sum .sv { flex: none; font-family: var(--num); font-size: 15px; font-weight: 600; color: #ff8091; }
.sum .sa { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; color: #9db4cc; }
.sum .sg { flex: none; color: #ffb3bd; }
.sum.fault .sg { color: #ffc47e; }
.spark { margin-top: 10px; }
.chart { height: 46px; }
.chart.clickable { cursor: pointer; }
.sk { display: flex; justify-content: space-between; align-items: center; gap: 6px; white-space: nowrap; }
.sk-l { display: inline-flex; align-items: center; gap: 6px; }
.gas-sw {
  display: inline-flex;
  padding: 1px;
  background: rgba(6, 20, 42, 0.72);
  border: 1px solid rgba(79, 216, 255, 0.24);
  border-radius: 2px;
}
.gas-sw button {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 18px;
  padding: 0 6px;
  font-family: inherit;
  font-size: 11.5px;
  color: #7f9cbd;
  background: transparent;
  border: none;
  border-radius: 1px;
  cursor: pointer;
  transition: color 0.15s, background 0.15s;
}
.gas-sw button:hover { color: #dff3ff; }
.gas-sw button.on { color: #f4faff; background: rgba(34, 228, 255, 0.22); }
.ov-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #ff4d64;
  box-shadow: 0 0 5px #ff4d64;
}
.pk-btn {
  padding: 0;
  font-family: inherit;
  font-size: inherit;
  color: inherit;
  background: none;
  border: none;
  cursor: pointer;
}
.pk-btn em { font-style: normal; color: #4fd8ff; margin-left: 2px; }
.pk-btn:hover { color: #ffffff; }
.pk b { font-family: var(--num); font-size: 15px; font-weight: 600; color: #cfe6ff; }
.pk b.over { color: #ff6b7f; }
.pk.dqs { color: var(--data-light); }
.ft { display: flex; justify-content: space-between; align-items: center; margin-top: 6px; font-size: 13px; color: #6f8aa8; }
.ft-r { display: inline-flex; align-items: center; gap: 10px; }
.drill-lk {
  padding: 1px 7px;
  font-family: inherit;
  font-size: 12px;
  color: #8fe9ff;
  background: rgba(34, 228, 255, 0.1);
  border: 1px solid rgba(79, 216, 255, 0.34);
  border-radius: 2px;
  cursor: pointer;
  transition: color 0.15s, background 0.15s, border-color 0.15s;
}
.drill-lk:hover { color: #ffffff; background: rgba(34, 228, 255, 0.24); border-color: #22e4ff; }
.bar { height: 2px; margin-top: 6px; background: rgba(120, 170, 230, 0.12); overflow: hidden; }
.bar i { display: block; height: 100%; width: 100%; background: var(--st); transform-origin: left; transform: scaleX(0); }
.bar i.run { animation: grow linear forwards; }
@keyframes grow { to { transform: scaleX(1); } }
</style>
