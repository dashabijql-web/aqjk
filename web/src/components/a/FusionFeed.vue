<template>
  <!-- 融合版的实时报警（第十六轮）：1 条头条大数字 + 3 条紧凑行 + "另有…" + 最近结束。每一行都写测点位置，放不下就少几行最近结束，不省位置。
       说法、标法和 A 版同一套（utils/alarmText.js）；悬停 / 点击弹浮框的规则也一样：有没列出来的才悬停弹 -->
  <div class="ffeed" :class="{ lite: LITE }">
    <div v-if="!lead" class="calm" :class="{ dq: allUnknown || outText }" :title="outTitle"><i />{{ allUnknown ? (allLoading ? '报警数据载入中…' : '报警数据未载入') : outText ? `已知矿井无报警 · ${outText}` : '当前没有进行中的报警和故障' }}</div>
    <div v-else class="live-zone" @mouseleave="$emit('pop-leave')">
      <div :key="rootId(lead)" class="lead" :class="[lead.level, { sweep: rootId(lead) === fresh, derived: lead.unreported }]" :title="tip(lead)"
        @click="$emit('select', lead.mineCode)" @mouseenter="more.n && $emit('pop-hover', 300)">
        <div class="h1">
          <strong>{{ lead.mineName }}</strong>
          <span class="what">{{ what(lead) }}</span>
          <span v-if="srcTag(lead)" class="src-tag">{{ srcTag(lead).text }}</span>
          <span class="dur">已持续 <b class="num">{{ duration(seconds(lead)) }}</b></span>
        </div>
        <div class="txt">
          <div class="addr">{{ lead.address }}</div>
          <div class="note">{{ note(lead) }}</div>
        </div>
        <div v-if="valueText(lead)" class="val" :class="{ word: typeof lead.value !== 'number' }">
          <span v-if="isLost(lead)" class="peak">断线前峰值</span>
          <template v-if="typeof lead.value === 'number'"><b class="num" :class="{ long: String(lead.value).length > 4 }">{{ lead.value }}</b><i>{{ unitText(lead.unit) }}</i></template>
          <b v-else>{{ lead.value }}</b>
        </div>
      </div>

      <div v-for="a in queue" :key="rootId(a)" class="item" :class="[a.level, { sweep: rootId(a) === fresh, derived: a.unreported }]" :title="tip(a)"
        @click="$emit('select', a.mineCode)" @mouseenter="more.n && $emit('pop-hover', 300)">
        <div class="r1">
          <strong>{{ a.mineName }}</strong>
          <span class="what">{{ what(a) }}</span>
          <span v-if="srcTag(a)" class="src-tag">{{ srcTag(a).text }}</span>
          <span v-if="valueText(a)" class="v"><em v-if="isLost(a)">断线前峰值</em><em v-else-if="a.recoveredSince">读数已{{ a.low ? '高于下限' : '低于报警值' }}</em><b class="num">{{ valueText(a) }}</b></span>
        </div>
        <div class="r2">
          <span class="addr">{{ a.address }}</span>
          <span v-if="repeatText(a)" class="rep">{{ repeatText(a) }}</span>
          <span class="dur">已持续 <b class="num">{{ duration(seconds(a)) }}</b></span>
        </div>
      </div>

      <div v-if="more.n" class="more" :class="{ fault: !more.alarm }" data-pop-trigger title="点击列出全部进行中的报警和故障"
        @mouseenter="$emit('pop-hover', 150)" @click="$emit('pop-pin')">
        <span class="mt">{{ more.text }}</span><span class="go">全部 <b class="num">{{ live.length }}</b> 条 ›</span>
      </div>
    </div>

    <!-- 报着甲烷 / CO 报警、测点却没了的（3.11g）：不是恢复，单独写在上面 -->
    <div v-for="r in removed" :key="'rm' + r.alarm.id" class="row removed" :title="`${full(r.alarm)}\n${hhmmss(r.removedAt).slice(0, 5)} 起测点失效，原报警没有收到结束`" @click="$emit('select', r.alarm.mineCode)">
      <span class="t num">{{ hhmmss(r.removedAt).slice(0, 5) }}</span>
      <span class="m">{{ r.alarm.mineName }}</span>
      <span class="a"><b>测点已失效</b>{{ what(r.alarm) }}<em>{{ r.alarm.address }}</em></span>
      <span class="d">未收结束</span>
    </div>

    <div class="sub-t">最近恢复</div>
    <TransitionGroup name="row" tag="div" class="ended">
      <div v-for="a in recent.slice(0, slots)" :key="rootId(a)" class="row" :title="full(a)">
        <span class="t num">{{ hhmmss(a.end).slice(0, 5) }}</span>
        <span class="m">{{ a.mineName }}</span>
        <span class="a"><i v-if="srcTag(a)" class="src-tag off">{{ srcTag(a).text }}</i><i v-if="notRecovered(a)" class="src-tag off">{{ notRecovered(a).text }}</i>{{ what(a) }}<u v-if="repeatText(a)">{{ repeatText(a) }}</u><em>{{ a.address }}</em></span>
        <span class="d num">{{ endedDur(a) }}</span>
      </div>
    </TransitionGroup>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { rootId } from '../../composables/alarmBaseline'
import { duration, hhmmss } from '../../utils/format'
import { what, full, valueText, unitText, isFaultLevel, srcTag, limitText, startText, repeatText, backText, isLost, endedDur, notRecovered } from '../../utils/alarmText'
import { LITE } from '../../config/lite'

const props = defineProps({
  live: { type: Array, required: true }, // 进行中，已排好
  recent: { type: Array, required: true }, // 已结束，新的在前
  removed: { type: Array, default: () => [] },
  fresh: { type: String, default: null },
  seconds: { type: Function, required: true }, // 一条报警已持续多少秒（按后端的钟，AlarmFeed 给）
  outText: { type: String, default: '' }, outTitle: { type: String, default: null },
  allUnknown: Boolean, allLoading: Boolean,
})
defineEmits(['select', 'pop-hover', 'pop-pin', 'pop-leave'])

const QUEUE = 3
const lead = computed(() => props.live[0])
const queue = computed(() => props.live.slice(1, 1 + QUEUE))
// 没列出来的：报警几条、故障几条、哪几个矿（和 A 版一个写法）
const more = computed(() => {
  const r = props.live.slice(1 + QUEUE)
  const fault = r.filter(isFaultLevel).length
  const alarm = r.length - fault
  const names = [...new Set(r.map((a) => a.mineName))]
  const cnt = alarm && fault ? `报警 ${alarm} · 故障 ${fault}` : alarm ? `报警 ${alarm} 条` : `故障 ${fault} 条`
  return { n: r.length, alarm, text: `另有 ${cnt}（${names.slice(0, 2).join('、')}${names.length > 2 ? '等' : ''}）` }
})
// 这块锁高 396（下面的名册不跳）：上面占多少，剩下的放最近恢复。数和下面样式里的高度一致
const H = { all: 396, lead: 110, calm: 48, item: 46, more: 38, sub: 26, row: 28 }
const slots = computed(() => {
  const used = (lead.value ? H.lead : H.calm) + queue.value.length * H.item + (more.value.n ? H.more : 0) + props.removed.length * H.row + H.sub
  return Math.max(0, Math.floor((H.all - used) / H.row))
})
const tip = (a) => `${full(a)}\n${startText(a)} · 点击查看${a.mineName}`
// 头条第三行：报警值；反复第几次、读数已经下来了（这两样都没有才写几点开始，地方不够）
const note = (a) => {
  const more = [repeatText(a), backText(a)].filter(Boolean)
  return [limitText(a), ...(more.length ? more : [startText(a)])].filter(Boolean).join(' · ')
}
</script>

<style scoped>
.ffeed { height: 396px; overflow: hidden; }
.calm { display: flex; align-items: center; gap: 8px; height: 44px; margin-bottom: 4px; font-size: 15px; color: #9fe9ff; }
.calm i { flex: none; width: 8px; height: 8px; border-radius: 50%; background: #22e4ff; box-shadow: 0 0 8px #22e4ff; }
.calm.dq { display: block; line-height: 42px; padding: 0 12px; font-size: 14px; color: var(--data-light); background: rgba(18, 22, 52, 0.6); border: 1px dashed var(--data-border); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.calm.dq i { display: inline-block; margin-right: 8px; background: transparent; border: 1.5px solid var(--data); box-shadow: none; }

/* 颜色按档：报警红、预警黄、故障橙 */
.lead, .item { --c: 255, 61, 87; --lt: #ff8091; --soft: #ffb3bd; position: relative; cursor: pointer; }
.warn { --c: 255, 210, 63; --lt: #ffe08a; --soft: #ffe7a8; }
.fault { --c: 255, 154, 46; --lt: #ffb066; --soft: #ffc47e; }
.lead:hover, .item:hover { filter: brightness(1.2); }

.lead {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  grid-template-rows: 30px 54px;
  column-gap: 12px;
  height: 104px;
  margin-bottom: 6px;
  padding: 9px 14px 9px 14px;
  background: linear-gradient(90deg, rgba(var(--c), 0.26), rgba(var(--c), 0.07));
  border-left: 3px solid rgb(var(--c));
}
.lead.derived, .item.derived { border-left-style: dashed; } /* 平台判出、矿上没有记录：同样的红，虚线条 */
.lead.alarm { animation: breathe 2.4s ease-in-out infinite; }
@keyframes breathe { 50% { background-color: rgba(255, 61, 87, 0.09); } }
.h1 { grid-column: 1 / -1; display: flex; align-items: center; gap: 9px; white-space: nowrap; }
.h1 strong { font-family: var(--title); font-weight: normal; font-size: 20px; letter-spacing: 1px; color: #fff; }
.h1 .what { font-size: 16px; font-weight: 600; color: var(--lt); overflow: hidden; text-overflow: ellipsis; }
.h1 .dur { margin-left: auto; flex: none; font-size: 13px; color: #c9b3b8; }
.h1 .dur b { font-size: 17px; font-weight: 500; color: #ffe1e5; }
.txt { align-self: center; min-width: 0; }
.txt .addr { font-size: 15px; line-height: 24px; color: #f0f6fd; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.txt .note { font-size: 13px; line-height: 20px; color: #c3a6ad; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.fault .txt .note, .fault .h1 .dur { color: #c8b59d; }
.lead .val { position: relative; align-self: end; display: flex; align-items: baseline; gap: 4px; padding-bottom: 2px; white-space: nowrap; color: var(--lt); }
.lead .val b { font-size: 48px; line-height: 46px; font-weight: 600; color: #fff; text-shadow: 0 0 18px rgba(var(--c), 0.75); }
.lead .val b.long { font-size: 38px; }
.lead .val i { font-style: normal; font-size: 15px; font-weight: 600; }
.lead .val.word b { font-family: var(--title); font-weight: normal; font-size: 30px; }
.lead .val .peak { position: absolute; right: 0; top: -13px; font-size: 12px; line-height: 14px; color: var(--soft); }

.item { display: flex; flex-direction: column; justify-content: center; height: 45px; margin-bottom: 1px; padding: 0 10px 0 12px; background: linear-gradient(90deg, rgba(var(--c), 0.13), rgba(var(--c), 0.02) 70%); border-left: 2px solid rgba(var(--c), 0.85); }
.r1, .r2 { display: flex; align-items: baseline; gap: 8px; white-space: nowrap; }
.r1 { line-height: 22px; }
.r1 strong { flex: none; font-size: 15px; font-weight: 600; color: #f4faff; }
.r1 .what { min-width: 0; overflow: hidden; text-overflow: ellipsis; font-size: 14px; color: var(--soft); }
.r1 .src-tag { align-self: center; line-height: 15px; }
.r1 .v { margin-left: auto; flex: none; color: var(--lt); font-size: 14px; }
.r1 .v b { font-size: 18px; font-weight: 600; }
.r1 .v em { margin-right: 5px; font-style: normal; font-size: 12px; color: #c9b3b8; }
.r2 { line-height: 18px; font-size: 13px; color: #9db4cc; }
.r2 .addr { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; }
.r2 .rep { flex: none; color: var(--soft); }
.r2 .dur { flex: none; color: #8fa8c4; }
.r2 .dur b { font-size: 14px; font-weight: 500; color: #d8e6f5; }

/* 报警时刻（④）：新来的从上面滑进来，扫过一道亮光 */
.sweep { overflow: hidden; animation: cardIn 0.5s ease-out both; }
.lead.alarm.sweep { animation: cardIn 0.5s ease-out both, breathe 2.4s ease-in-out 0.5s infinite; }
@keyframes cardIn { from { opacity: 0; transform: translateY(-10px); } }
.sweep::after { content: ''; position: absolute; top: 0; bottom: 0; left: 0; width: 40%; pointer-events: none; background: linear-gradient(90deg, rgba(255, 120, 140, 0), rgba(255, 160, 175, 0.45), rgba(255, 120, 140, 0)); transform: translateX(-100%); animation: sweepBy 1.1s ease-in-out 0.3s both; }
@keyframes sweepBy { to { transform: translateX(260%); } }
.lite .lead.alarm { animation: none; } /* 低功耗：不呼吸（背景动画每帧都要重画） */
.lite .sweep { animation: cardIn 0.5s ease-out both; }

.more { display: flex; align-items: center; gap: 10px; height: 32px; margin: 5px 0 1px; padding: 0 10px 0 12px; cursor: pointer; background: rgba(255, 61, 87, 0.12); border-left: 2px solid #ff3d57; transition: background 0.2s; }
.more:hover { background: rgba(255, 61, 87, 0.24); }
.more.fault { background: rgba(255, 154, 46, 0.12); border-left-color: #ff9a2e; }
.more.fault:hover { background: rgba(255, 154, 46, 0.24); }
.more .mt { flex: 1; min-width: 0; font-size: 13px; color: #e8f3ff; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.more .go { flex: none; font-size: 13px; color: #ffb3bd; }
.more.fault .go { color: #ffc47e; }
.more .go .num { font-size: 15px; }

.sub-t { height: 26px; line-height: 28px; font-size: 13px; letter-spacing: 1px; color: #7f9cbd; }
.row { display: grid; grid-template-columns: 42px 62px minmax(0, 1fr) 62px; gap: 6px; align-items: baseline; height: 28px; line-height: 28px; font-size: 14px; color: #8fa8c4; border-bottom: 1px solid rgba(120, 170, 230, 0.07); white-space: nowrap; }
.row .t { font-size: 15px; color: #7f9cbd; }
.row .m { color: #b4c9de; }
.row .a { overflow: hidden; text-overflow: ellipsis; color: #9db4cc; }
.row .a em { font-style: normal; font-size: 13px; color: #6f8aa8; margin-left: 8px; }
.row .a u { text-decoration: none; margin-left: 6px; color: #b4c9de; }
.row .a .src-tag { margin-right: 5px; }
.row .d { text-align: right; font-size: 15px; color: #7f9cbd; }
.row.removed { cursor: pointer; color: #d6c2c6; background: rgba(255, 61, 87, 0.08); border-bottom: 1px dashed rgba(255, 107, 127, 0.45); }
.row.removed .a b { font-weight: normal; color: #ffb3bd; margin-right: 6px; }
.row.removed .d { font-size: 13px; color: #c9a0a8; }
.row-enter-active { transition: all 0.6s ease; }
.row-enter-from { opacity: 0; transform: translateY(-8px); }
.row-leave-active { display: none; }
</style>
