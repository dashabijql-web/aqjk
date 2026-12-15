<template>
  <div class="feed" :class="{ lite: LITE }">
    <!-- 进行中：报警红、故障橙，置顶 -->
    <!-- 没有已知的进行中报警，但有库的报警没取到 / 停住了：不能写"没有报警"，用靛紫虚线写清楚（A5，第十二轮第 6 题 7） -->
    <div v-if="!live.length && allUnknown" class="calm dq"><i />{{ allLoading ? '报警数据载入中…' : '报警数据未载入' }}</div>
    <div v-else-if="!live.length && alOut.length" class="calm dq" :title="outTitle"><i />已知矿井无报警 · {{ outText }}</div>
    <div v-else-if="!live.length" class="calm"><i />当前没有进行中的报警和故障</div>
    <!-- 进行中这一块（第九轮评审）：超过 2 条时，悬停大卡 300ms、"另有…"一行 150ms 弹出全部；点"另有…"钉住。"最近恢复"不算在里面（鼠标往下去名册时别误弹） -->
    <div v-if="live.length" class="live-zone" @mouseleave="$emit('pop-leave')">
    <!-- 点卡片：地图、巡视卡跳到这个矿（第三轮评审第二部分第 3 条）；点"曲线"或双击直接查看测点历史曲线 -->
    <div v-for="a in live.slice(0, cards)" :key="rootId(a)" class="card" :class="[a.level, { sweep: rootId(a) === fresh, derived: a.unreported }]" :title="`${full(a)}\n${big ? startText(a) + ' · ' : ''}单击定位${a.mineName}，双击或点“曲线”查测点趋势`" @click="$emit('select', a.mineCode)" @dblclick.stop="openCurve(a)"
      @mouseenter="rest.n && $emit('pop-hover', 300)">
      <div class="l1">
        <span class="chip">{{ what(a) }}</span>
        <span v-if="srcTag(a)" class="src-tag">{{ srcTag(a).text }}</span>
        <span class="mine">{{ a.mineName }}</span>
        <span class="dur">已持续 <b class="num">{{ duration(liveSeconds(a)) }}</b></span>
        <button type="button" class="cv-btn" title="查看该测点报警时段历史曲线" @mouseenter="$emit('pop-leave')" @click.stop="openCurve(a)">曲线 ›</button>
      </div>
      <!-- 大读数（2026-12-12，以 A 为底一样一样加的第 1 样）：数字占右边两行高，卡片大小基本不变 -->
      <div v-if="big" class="bd">
        <div class="tx">
          <div class="addr">{{ a.address }}</div>
          <div class="l3" v-if="note(a)">{{ note(a) }}</div>
        </div>
        <div v-if="valueText(a)" class="bv" :class="{ word: typeof a.value !== 'number', back: a.recoveredSince }">
          <span v-if="isLost(a)" class="pk">断线前<br />峰值</span>
          <template v-if="typeof a.value === 'number'"><b class="num">{{ a.value }}</b><i>{{ unitText(a.unit) }}</i></template>
          <b v-else>{{ a.value }}</b>
        </div>
      </div>
      <template v-else>
        <div class="l2">
          <span class="addr">{{ a.address }}</span>
          <span class="val" v-if="valueText(a)"><span v-if="isLost(a)" class="lost">断线前峰值</span>{{ valueText(a) }}</span>
        </div>
        <div class="l3" v-if="note(a)">{{ note(a) }}</div>
      </template>
    </div>
    <!-- 细条（2026-12-12，第 2 样）：3 条以上时第一条留大卡，后面最多 3 条两行的细条，每条都写测点位置并可直查曲线；不套底板 -->
    <div v-for="a in lines" :key="rootId(a)" class="line" :class="[a.level, { sweep: rootId(a) === fresh, derived: a.unreported }]" :title="`${full(a)}\n${startText(a)} · 单击定位${a.mineName}，双击或点“曲线”查测点趋势`" @click="$emit('select', a.mineCode)" @dblclick.stop="openCurve(a)"
      @mouseenter="rest.n && $emit('pop-hover', 300)">
      <div class="r1">
        <span class="mine">{{ a.mineName }}</span>
        <span class="what">{{ what(a) }}</span>
        <span v-if="srcTag(a)" class="src-tag">{{ srcTag(a).text }}</span>
        <span class="dur">已持续 <b class="num">{{ duration(liveSeconds(a)) }}</b></span>
        <button type="button" class="cv-btn" title="查看该测点报警时段历史曲线" @mouseenter="$emit('pop-leave')" @click.stop="openCurve(a)">曲线 ›</button>
      </div>
      <div class="r2">
        <span class="addr">{{ a.address }}</span>
        <span v-if="repeatText(a)" class="nt">{{ repeatText(a) }}</span>
        <span v-if="a.recoveredSince" class="nt">读数已{{ a.low ? '高于下限' : '低于报警值' }}</span>
        <span v-if="isLost(a)" class="nt">断线前峰值</span>
        <span v-if="valueText(a)" class="lv" :class="{ word: typeof a.value !== 'number', back: a.recoveredSince }"><b :class="{ num: typeof a.value === 'number' }">{{ a.value }}</b><i v-if="typeof a.value === 'number'">{{ unitText(a.unit) }}</i></span>
      </div>
    </div>
    <!-- 放不下的：常驻一行写还有几条、哪几个矿（投到大屏没人动鼠标也看得出来不止 2 条） -->
    <div v-if="rest.n" class="more" :class="{ fault: !rest.alarm }" data-pop-trigger title="点击列出全部进行中的报警和故障"
      @mouseenter="$emit('pop-hover', 150)" @click="$emit('pop-pin')">
      <span class="mt">{{ rest.text }}</span>
      <span class="go">全部 <b class="num">{{ live.length }}</b> 条 ›</span>
    </div>
    </div>

    <!-- 报着甲烷 / CO 报警、测点却没了的（3.11g，后端留 30 分钟）：不是恢复，单独写在上面，"最近恢复"让出一样多的行 -->
    <div v-for="r in removed" :key="'rm' + r.alarm.id" class="row removed" :title="`${full(r.alarm)}\n${hhmmss(r.removedAt).slice(0, 5)} 起测点失效，原报警没有收到结束`" @click="$emit('select', r.alarm.mineCode)">
      <span class="t num">{{ hhmmss(r.removedAt).slice(0, 5) }}</span>
      <span class="m">{{ r.alarm.mineName }}</span>
      <span class="a"><b>测点已失效</b>{{ what(r.alarm) }}<em>{{ r.alarm.address }}</em></span>
      <span class="d">未收结束</span>
    </div>

    <!-- 最近恢复：一律冷灰，不再挂红橙标签。平台判的写来源；不是读数恢复才结束的写明（3.11） -->
    <div class="sub-t">最近恢复<span class="sub-tip">点击直查曲线</span></div>
    <TransitionGroup name="row" tag="div" class="ended">
      <div v-for="a in ended" :key="rootId(a)" class="row clickable" @click="openCurve(a)">
        <span class="t num">{{ hhmmss(a.end).slice(0, 5) }}</span>
        <span class="m">{{ a.mineName }}</span>
        <span class="a" :title="full(a)"><i v-if="srcTag(a)" class="src-tag off">{{ srcTag(a).text }}</i><i v-if="notRecovered(a)" class="src-tag off">{{ notRecovered(a).text }}</i>{{ what(a) }}<u v-if="repeatText(a)">{{ repeatText(a) }}</u><em>{{ a.address }}</em></span>
        <span class="d num">{{ endedDur(a) }}</span>
      </div>
    </TransitionGroup>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useNow, serverNow } from '../../composables/useNow'
import { parseTime, duration, hhmmss } from '../../utils/format'
import { what, full, valueText, unitText, liveOf, isFaultLevel, srcTag, limitText, startText, repeatText, backText, isLost, endedDur, notRecovered } from '../../utils/alarmText'
import { rootId } from '../../composables/alarmBaseline'
import { LITE } from '../../config/lite'

const props = defineProps({
  big: Boolean, // 大读数（首页默认）
  alarms: { type: Array, required: true },
  mines: { type: Array, default: () => [] }, // 离线的矿不算进行中（和 KPI、名册一个口径）
  fresh: { type: String, default: null }, // 报警时刻（④）刚弹出的那条：卡片扫过一道亮光
  alOut: { type: Array, default: () => [] }, // 进行中的报警没取到 / 停住的片区（A5；useDataHealth.notIn('live')，实时、报警两张表都要有）
  restricted: Boolean, // 受限账号：不写库名、片区名
})
const emit = defineEmits(['select', 'pop-hover', 'pop-pin', 'pop-leave', 'open-history'])
function openCurve(a) {
  emit('open-history', a)
}
const MAX_LIVE = 2
const now = useNow()

// 标校是例行标定，不算报警，这里也不显示
const shown = computed(() => props.alarms.filter((a) => a.level !== 'info'))
// 进行中：甲烷、CO 超限最前（只有它们触发报警时刻），然后是其余报警、故障；同级按开始时间新的在前（liveOf 排好的）
const live = computed(() => liveOf(props.alarms, props.mines))
// 大读数（首页默认）：1～2 条还是两张大卡；3 条以上时 1 张大卡 + 最多 3 条细条。别的版 2 张大卡
const LINES = 3
const cards = computed(() => (props.big && live.value.length > MAX_LIVE ? 1 : MAX_LIVE))
const lines = computed(() => (cards.value === 1 ? live.value.slice(1, 1 + LINES) : []))
// 大卡第三行：报警值、几点开始；反复第几次；矿上还报着但读数已经下来了。开关量没有报警值，平常不写这一行
const note = (a) => {
  const more = [repeatText(a), backText(a)].filter(Boolean)
  // 大读数时右边让给数字，地方窄：有"反复第几次""读数已经下来了"就不写几点开始（悬停里有）
  if (props.big && more.length) return [limitText(a), ...more].filter(Boolean).join(' · ')
  return limitText(a) || more.length || a.unreported ? [limitText(a), startText(a), ...more].filter(Boolean).join(' · ') : ''
}
// 测点失效的短提示：新的在前，最多 2 条
const removed = computed(() => props.mines.flatMap((m) => m.gasRemoved || []).sort((a, b) => (a.removedAt < b.removedAt ? 1 : -1)).slice(0, 2))
// 最近恢复：没有进行中 7 行，1～2 条 4 行，超过 2 条多了"另有…"一行，再让出一行（实时报警这块锁高 392，见 LayoutA）；测点失效的占几行就少几行
const recent = computed(() => shown.value.filter((a) => !a.ongoing))
// 大读数那版这块高 404，按剩下的地方放满：没有进行中 9 行，1 条 7、2 条 5、3 条 4、4 条 3、更多（有"另有…"）2 行
const BIG_ROWS = [9, 7, 5, 4, 3]
const ended = computed(() => {
  const n = live.value.length
  const rows = props.big ? BIG_ROWS[n] ?? 2 : !n ? 7 : n <= MAX_LIVE ? 4 : 3
  return recent.value.slice(0, Math.max(0, rows - removed.value.length))
})
// 没放进大卡的：报警几条、故障几条、哪几个矿（按排法先出现的矿在前，最多写 2 个）
const rest = computed(() => {
  const r = live.value.slice(cards.value + lines.value.length)
  const fault = r.filter(isFaultLevel).length
  const alarm = r.length - fault
  const names = [...new Set(r.map((a) => a.mineName))]
  const who = names.slice(0, 2).join('、') + (names.length > 2 ? '等' : '')
  const cnt = alarm && fault ? `报警 ${alarm} · 故障 ${fault}` : alarm ? `报警 ${alarm} 条` : `故障 ${fault} 条`
  return { n: r.length, alarm, fault, text: `另有 ${cnt}（${who}）` }
})

// 按后端的钟算（第十二轮 #26）；和后端连不上时停住（第十三轮 #9）
const liveSeconds = (a) => Math.max(0, Math.round((serverNow(now.value) - parseTime(a.start)) / 1000))
// 一个矿的报警都没载入：报警数据未载入
const allUnknown = computed(() => props.mines.length > 0 && props.mines.every((m) => m.alarmNow == null))
const allLoading = computed(() => props.alOut.length > 0 && props.alOut.every((x) => x.state === 'loading'))
// 受限账号不写片区名，按状态写（第十三轮 #11：原来写死"中断"，只滞后 3 分、载入中时也写中断）
const SEV = { loading: 1, stale: 2, down: 3 }
const outText = computed(() => {
  if (!props.alOut.length) return ''
  if (props.restricted) {
    const st = props.alOut.reduce((a, x) => (SEV[x.state] > SEV[a] ? x.state : a), 'loading')
    return st === 'loading' ? '报警数据载入中' : st === 'stale' ? '报警数据滞后' : '报警数据中断'
  }
  return props.alOut.map((x) => (x.empty ? `${x.short}报警${x.state === 'loading' ? '载入中' : '未取到'}` : `${x.short}${x.label}`)).join(' · ')
})
const outTitle = computed(() => (props.restricted || !props.alOut.length ? null : props.alOut.map((x) => x.short + (x.empty ? (x.state === 'loading' ? '：报警数据载入中' : '：报警数据没取到') : '：' + x.label)).join('\n')))
// "最近恢复"一行用简短说法（局扇停、风筒无风、CO超限，见 utils/alarmText.js），鼠标放上去看完整说法
</script>

<style scoped>
.feed { display: flex; flex-direction: column; }
.calm { display: flex; align-items: center; gap: 8px; height: 44px; font-size: 15px; color: #9fe9ff; }
.calm i { width: 8px; height: 8px; border-radius: 50%; background: #22e4ff; box-shadow: 0 0 8px #22e4ff; }
.calm.dq { height: 36px; margin: 4px 0; padding: 0 12px; font-size: 14px; color: var(--data-light); background: rgba(18, 22, 52, 0.6); border: 1px dashed var(--data-border); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.calm.dq i { flex: none; background: transparent; border: 1.5px solid var(--data); box-shadow: none; }

.card {
  position: relative;
  padding: 7px 12px 7px 14px;
  margin-bottom: 6px;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0.2), rgba(255, 61, 87, 0.04));
  border-left: 3px solid var(--alarm);
}
.card { cursor: pointer; }
.card:hover { filter: brightness(1.18); }
.card.fault { background: linear-gradient(90deg, rgba(255, 154, 46, 0.16), rgba(255, 154, 46, 0.03)); border-left-color: var(--fault); }
.card.derived { border-left-style: dashed; } /* 平台判出、矿上没有记录：同样的红，虚线条 */
.card.alarm { animation: breathe 2.4s ease-in-out infinite; }
@keyframes breathe { 50% { background-color: rgba(255, 61, 87, 0.08); } }
/* 报警时刻（④）：新卡从上面滑进来，扫过一道亮光 */
.card.sweep { overflow: hidden; animation: cardIn 0.5s ease-out both, breathe 2.4s ease-in-out 0.5s infinite; }
@keyframes cardIn { from { opacity: 0; transform: translateY(-10px); } }
/* 低功耗模式（?lite=1）：不呼吸。背景色动画每帧都要重画，整页就一直按屏幕刷新率（笔记本 120Hz）出帧，别处限了帧也白限 */
.lite .card.alarm { animation: none; }
.lite .card.sweep { animation: cardIn 0.5s ease-out both; }
.card.sweep::after, .line.sweep::after {
  content: '';
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  width: 40%;
  pointer-events: none;
  background: linear-gradient(90deg, rgba(255, 120, 140, 0), rgba(255, 160, 175, 0.45), rgba(255, 120, 140, 0));
  transform: translateX(-100%);
  animation: sweep 1.1s ease-in-out 0.3s both;
}
@keyframes sweep { to { transform: translateX(260%); } }
.l1 { display: flex; align-items: center; gap: 6px; white-space: nowrap; }
/* 类型小标：半透底 + 细边（和地图标牌「细边色条」一致；原来是实心色块，第三轮评审第四部分） */
.chip { flex: none; padding: 0 6px; font-size: 13px; line-height: 18px; color: #ffa3b0; background: rgba(255, 61, 87, 0.22); border: 1px solid rgba(255, 61, 87, 0.55); border-radius: 2px; }
.fault .chip { color: #ffc47e; background: rgba(255, 154, 46, 0.2); border-color: rgba(255, 154, 46, 0.55); }
.mine { flex: none; font-size: 16px; color: #fff; font-weight: 600; }
.dur { flex: none; margin-left: auto; font-size: 13px; color: #c9b3b8; }
.fault .dur { color: #d2bfa8; }
.dur b { font-family: var(--num); font-size: 15px; font-weight: 500; color: #ffe1e5; }
.l2 { display: flex; align-items: baseline; gap: 10px; margin-top: 4px; }
.addr { flex: 1; min-width: 0; font-size: 14px; color: #e4eef8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.val { font-family: var(--num); font-size: 20px; font-weight: 600; color: #ff8091; white-space: nowrap; }
.fault .val { color: #ffb066; }
.l3 { margin-top: 2px; font-size: 13px; color: #b79aa0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

/* 大读数：第一张最要紧，数字更大 */
.bd { display: flex; align-items: flex-end; gap: 12px; margin-top: 4px; }
.bd .tx { flex: 1; min-width: 0; }
.bd .addr { line-height: 21px; }
.bv { flex: none; display: flex; align-items: baseline; gap: 4px; margin-bottom: -2px; white-space: nowrap; color: #ff9aa8; }
.bv b { font-size: 36px; line-height: 36px; font-weight: 600; color: #fff; text-shadow: 0 0 16px rgba(255, 61, 87, 0.8); }
.card:first-child .bv b { font-size: 46px; line-height: 40px; }
.bv i { font-style: normal; font-size: 15px; font-weight: 600; }
.bv.word b, .card:first-child .bv.word b { font-family: var(--title); font-weight: normal; font-size: 26px; line-height: 28px; }
.bv .pk { align-self: center; margin-right: 4px; font-size: 12px; line-height: 14px; text-align: right; color: #ffb3bd; }
.bv.back { color: #b79aa0; }
.bv.back b, .card:first-child .bv.back b { color: #d6c2c6; text-shadow: none; } /* 读数已经回到报警值以下：数字不发光，免得当成还超着 */
.fault .bv { color: #ffb066; }
.fault .bv b { text-shadow: 0 0 16px rgba(255, 154, 46, 0.7); }

/* 细条：只有左边一道颜色竖线，不铺底 */
.line { position: relative; height: 40px; margin-bottom: 7px; padding: 0 12px 0 14px; cursor: pointer; border-left: 2px solid rgba(255, 61, 87, 0.85); }
.line:hover { background: linear-gradient(90deg, rgba(255, 61, 87, 0.16), rgba(255, 61, 87, 0)); }
.line.fault { border-left-color: rgba(255, 154, 46, 0.9); }
.line.fault:hover { background: linear-gradient(90deg, rgba(255, 154, 46, 0.14), rgba(255, 154, 46, 0)); }
.line.derived { border-left-style: dashed; }
.line .r1, .line .r2 { display: flex; align-items: center; gap: 6px; white-space: nowrap; }
.line .r1 { line-height: 20px; }
.line .r2 { height: 20px; line-height: 20px; }
.line .mine { flex: none; font-size: 15px; }
.line .what { min-width: 0; overflow: hidden; text-overflow: ellipsis; font-size: 14px; color: #ffa3b0; }
.line.fault .what { color: #ffc47e; }
.line .src-tag { flex: none; align-self: center; line-height: 15px; }
.line .dur { flex: none; color: #9aa9bd; }
.line .addr { font-size: 13px; color: #b9cbe0; }
.line .nt { flex: none; font-size: 12px; color: #d3a9b0; }
.line .lv { flex: none; color: #ff9aa8; }
.line .lv { line-height: 20px; }
.line .lv b { font-size: 24px; line-height: 20px; font-weight: 600; color: #fff; }
.line .lv i { margin-left: 3px; font-style: normal; font-size: 13px; font-weight: 600; }
.line .lv.word b { font-family: var(--title); font-weight: normal; font-size: 19px; }
.line .lv.back, .line .lv.back b { color: #b79aa0; }
.line.fault .lv { color: #ffb066; }
.line.sweep { overflow: hidden; animation: cardIn 0.5s ease-out both; }

/* "另有…"一行（第九轮评审）：剩下的里有报警用红，只剩故障用橙 */
.more {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 32px;
  margin-bottom: 6px;
  padding: 0 10px 0 12px;
  cursor: pointer;
  background: rgba(255, 61, 87, 0.14);
  border: 1px solid rgba(255, 61, 87, 0.38);
  border-left: 3px solid #ff3d57;
  border-radius: 2px;
  transition: background 0.2s, border-color 0.2s;
}
.more:hover { background: rgba(255, 61, 87, 0.24); border-color: rgba(255, 61, 87, 0.68); border-left-color: #ff3d57; }
.more.fault { background: rgba(255, 154, 46, 0.14); border-color: rgba(255, 154, 46, 0.38); border-left-color: #ff9a2e; }
.more.fault:hover { background: rgba(255, 154, 46, 0.24); border-color: rgba(255, 154, 46, 0.68); border-left-color: #ff9a2e; }
.more .mt { flex: 1; min-width: 0; font-size: 13px; color: #e8f3ff; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.more .go { flex: none; font-size: 13px; color: #ffb3bd; white-space: nowrap; }
.more.fault .go { color: #ffc47e; }
.more .go .num { font-family: var(--num); font-size: 15px; }
.sub-t { display: flex; align-items: center; justify-content: space-between; margin: 6px 0 2px; font-size: 13px; color: #7f9cbd; letter-spacing: 1px; }
.sub-tip { font-size: 11px; color: #5b799c; letter-spacing: 0; }
.cv-btn {
  flex: none;
  padding: 0 6px;
  font-family: inherit;
  font-size: 11.5px;
  line-height: 17px;
  color: #9fe9ff;
  background: rgba(34, 228, 255, 0.14);
  border: 1px solid rgba(79, 216, 255, 0.42);
  border-radius: 2px;
  cursor: pointer;
  opacity: 0.82;
  transition: opacity 0.15s, background 0.15s, color 0.15s;
}
.card:hover .cv-btn, .line:hover .cv-btn, .cv-btn:hover { opacity: 1; color: #fff; background: rgba(34, 228, 255, 0.28); }
.row.clickable { cursor: pointer; transition: background 0.15s; }
.row.clickable:hover { background: rgba(34, 228, 255, 0.08); }
.ended { display: flex; flex-direction: column; }
.row {
  display: grid;
  grid-template-columns: 40px 60px 1fr 58px;
  gap: 6px;
  align-items: baseline;
  height: 30px;
  line-height: 30px;
  font-size: 14px;
  color: #8fa8c4;
  border-bottom: 1px solid rgba(120, 170, 230, 0.08);
}
.row .t { font-family: var(--num); font-size: 15px; color: #7f9cbd; }
.row .m { color: #b4c9de; white-space: nowrap; }
.row .a { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; color: #9db4cc; }
.row .a em { font-style: normal; font-size: 13px; color: #6f8aa8; margin-left: 8px; }
.row .d { text-align: right; font-family: var(--num); font-size: 15px; color: #7f9cbd; }
.row .a .src-tag { margin-right: 5px; }
.row .a u { text-decoration: none; margin-left: 6px; color: #b4c9de; }
.row.removed { cursor: pointer; color: #d6c2c6; background: rgba(255, 61, 87, 0.08); border-bottom: 1px dashed rgba(255, 107, 127, 0.45); }
.row.removed .a b { font-weight: normal; color: #ffb3bd; margin-right: 6px; }
.row.removed .d { font-family: inherit; font-size: 13px; color: #c9a0a8; }
.row-enter-active { transition: all 0.6s ease; }
.row-enter-from { opacity: 0; transform: translateY(-8px); }
.row-leave-active { display: none; }
</style>
