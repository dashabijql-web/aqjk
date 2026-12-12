<template>
  <div class="atlas-feed">
    <button v-if="lead" :key="rootId(lead)" class="lead" type="button"
      :class="[lead.level, { fresh: rootId(lead) === fresh, derived: lead.unreported }]"
      :title="details(lead)" @click="$emit('select', lead.mineCode)">
      <span class="headline">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M10.3 4.3a2 2 0 0 1 3.4 0l8.1 14A2 2 0 0 1 20 21H4a2 2 0 0 1-1.8-2.7zM12 9v5m0 3v.2" />
        </svg>
        <strong>{{ lead.mineName }}</strong>
        <span class="issue clip">{{ issue(lead) }}</span>
        <span v-if="srcTag(lead)" class="tag">{{ srcTag(lead).text }}</span>
        <span class="elapsed">已持续 <b class="digits">{{ duration(elapsed) }}</b></span>
      </span>
      <span class="location clip">{{ lead.address }}</span>
      <span class="meta clip">
        <span v-if="limitText(lead) && !lead.recoveredSince" class="digits">{{ limitText(lead) }}</span>
        <span v-if="repeatText(lead)">{{ repeatText(lead) }}</span>
        <span v-if="backText(lead)">{{ backText(lead) }}</span>
        <span v-if="!repeatText(lead) && !backText(lead)" class="digits">{{ startText(lead) }}</span>
      </span>
      <span class="reading" :class="{ text: typeof lead.value !== 'number' }">
        <span v-if="isLost(lead)" class="peak">断线前峰值</span>
        <b class="clip" :class="{ small: String(lead.value).length > 4 }">{{ lead.value ?? '—' }}</b>
        <span v-if="typeof lead.value === 'number'" class="unit">{{ unitText(lead.unit) }}</span>
      </span>
    </button>
    <div v-else class="empty" :class="{ unknown: allUnknown || outText }" :title="outText">
      <i />
      <span v-if="allUnknown">{{ allLoading ? '报警数据载入中…' : '报警数据未载入' }}</span>
      <span v-else-if="outText" class="clip">已知矿井无报警 · {{ outText }}</span>
      <span v-else>当前没有进行中的报警和故障</span>
    </div>

    <button v-for="a in queue" :key="rootId(a)" type="button" class="entry"
      :class="[a.level, { fresh: rootId(a) === fresh }]" :title="details(a)" @click="$emit('select', a.mineCode)">
      <i class="signal" />
      <strong class="clip">{{ a.mineName }}</strong>
      <span class="problem">
        <span class="clip">{{ issue(a) }}</span>
        <span v-if="srcTag(a)" class="tag">{{ srcTag(a).text }}</span>
        <span v-if="a.repeatCount > 1" class="repeat">×{{ a.repeatCount }}</span>
      </span>
      <span class="value clip" :class="{ digits: typeof a.value === 'number', qualified: isLost(a) || a.recoveredSince }">
        <small v-if="isLost(a)">断线前峰值</small><small v-else-if="a.recoveredSince">{{ a.low ? '已高于下限' : '已低于报警值' }}</small>
        {{ valueText(a) || '—' }}
      </span>
      <time class="digits">{{ hhmmss(a.start) }}</time>
    </button>
    <button v-if="more" type="button" class="more" data-pop-trigger @click="$emit('pop-pin')">
      <span>另有 {{ more }} 条进行中</span><b>全部 {{ live.length }} 条 <span>›</span></b>
    </button>
    <div v-if="lead && outText" class="notice clip" :title="outText">{{ outText }}</div>
    <button v-for="r in removed" :key="r.alarm.id" type="button" class="history removed"
      :title="`${full(r.alarm)}\n测点失效，原报警未收到结束`" @click="$emit('select', r.alarm.mineCode)">
      <time class="digits">{{ hhmmss(r.removedAt).slice(0, 5) }}</time>
      <span class="clip">{{ r.alarm.mineName }}</span>
      <span class="clip">测点失效 · {{ what(r.alarm) }}</span><span>未收结束</span>
    </button>
    <template v-if="historySlots > 0">
      <div class="subhead">最近结束</div>
      <div v-for="a in ended.slice(0, historySlots)" :key="rootId(a)" class="history" :title="full(a)">
        <time class="digits">{{ hhmmss(a.end).slice(0, 5) }}</time>
        <span class="clip">{{ a.mineName }}</span>
        <span class="problem">
          <span v-if="notRecovered(a)" class="tag">{{ notRecovered(a).text }}</span>
          <span v-if="srcTag(a)" class="tag">{{ srcTag(a).text }}</span>
          <span class="clip">{{ what(a) }}</span>
          <span v-if="a.repeatCount > 1">×{{ a.repeatCount }}</span>
        </span>
        <span class="digits">{{ endedDur(a) }}</span>
      </div>
      <div v-if="!ended.length" class="no-history">{{ allUnknown ? '暂无可用记录' : '暂无结束记录' }}</div>
    </template>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { rootId } from '../../composables/alarmBaseline'
import { duration, hhmmss } from '../../utils/format'
import { what, full, valueText, unitText, srcTag, limitText, startText, repeatText, backText, isLost, endedDur, notRecovered } from '../../utils/alarmText'

const props = defineProps({
  live: Array, ended: Array, removed: Array, fresh: String, elapsed: Number,
  outText: String, allUnknown: Boolean, allLoading: Boolean,
})
defineEmits(['select', 'pop-pin'])
const lead = computed(() => props.live[0])
const queue = computed(() => props.live.slice(1, 4))
const more = computed(() => Math.max(0, props.live.length - 4))
// 头条 / 空态、紧凑行以外，每行 30px。状态提示优先占位，剩余空间再放标题和完整的结束记录。
const historySlots = computed(() => {
  const available = 348 - (lead.value ? 104 : 64) - queue.value.length * 40
  const notices = props.removed.length + Number(more.value > 0) + Number(!!lead.value && !!props.outText)
  return Math.floor(available / 30) - notices - 1
})
const details = (a) => `${full(a)}\n${startText(a)} · 点击查看${a.mineName}`
function issue(a) {
  // 同一工作面的两级局扇可能在同一秒断电，保留地址末尾的级别。
  const stage = a.sensorName === '局部通风机' && a.address?.match(/[一二三]级$/)
  return stage ? `${what(a)} · ${stage[0]}` : what(a)
}
</script>

<style scoped>
.atlas-feed {
  --tone: #ff566d;
  --muted: #94b4ce;
  width: 392px;
  max-width: 100%;
  height: 348px;
  overflow: hidden;
  background: #081a30;
  font: 14px/1.3 var(--cn);
  color: #eaf5ff;
  font-variant-numeric: tabular-nums;
}
.atlas-feed * { box-sizing: border-box; min-width: 0; white-space: nowrap; }
button {
  width: 100%; padding: 0; border: 0; background: none; cursor: pointer;
  font: inherit; color: inherit; text-align: left; transition: background-color .16s, filter .16s;
}
button:hover { background-color: #16334f; }
button:focus-visible { outline: 2px solid #8fdbff; outline-offset: -2px; }
.clip { overflow: hidden; text-overflow: ellipsis; }
.digits { font-family: var(--num), var(--cn); font-variant-numeric: tabular-nums; }
.fault { --tone: #ffb257; --wine: 111, 59, 26; --tint: #ffcd96; }
.warn { --tone: #ffd363; --wine: 104, 77, 26; --tint: #ffe09b; }
.lead {
  position: relative; display: grid; align-items: center; overflow: hidden;
  grid-template-columns: minmax(0, 1fr) auto; grid-template-rows: 29px 28px 22px;
  column-gap: 8px; height: 104px; padding: 10px 14px 13px 13px;
  border: 1px solid rgba(255, 159, 173, .21); border-left: 3px solid var(--tone); border-radius: 5px;
  background: radial-gradient(ellipse at 100% 100%, rgba(var(--wine, 128, 25, 52), .48), transparent 60%),
    linear-gradient(110deg, rgba(var(--wine, 112, 24, 48), .83), rgba(48, 21, 41, .72));
}
.lead:hover { filter: brightness(1.15); }
.lead.derived { border-left-style: dashed; }
.headline, .problem, .meta { display: flex; align-items: center; gap: 6px; }
.headline { grid-column: 1 / -1; gap: 9px; }
.headline svg { width: 19px; height: 19px; flex: none; stroke: var(--tone); stroke-width: 2; stroke-linecap: round; fill: none; }
.headline strong { flex: none; font-size: 20px; letter-spacing: 1px; color: #fff; }
.issue { font-size: 17px; color: var(--tint, #ff92a3); font-weight: 600; }
.tag { flex: none; padding: 0 4px; font-size: 12px; line-height: 16px; border: 1px dashed currentColor; border-radius: 3px; }
.elapsed { margin-left: auto; flex: none; font-size: 13px; color: #dfc8d2; }
.elapsed b { margin-left: 3px; font-size: 16px; font-weight: 500; color: #fff1f4; }
.location { font-size: 15px; color: #ffeef1; }
.meta { grid-column: 1; font-size: 13px; color: #dbb9c5; }
.meta span { flex: none; }
.meta span + span::before { content: '·'; margin-right: 6px; }
.reading { grid-area: 2 / 2 / 4 / 3; display: flex; align-items: baseline; gap: 5px; max-width: 148px; color: var(--tint, #ff8295); }
.reading b { font: 600 46px/1 var(--num); color: #fff6f7; text-shadow: 0 1px 14px rgba(255, 86, 109, .35); }
.reading .small { font-size: 34px; }
.reading.text b { font: 600 23px/1.3 var(--cn); color: inherit; }
.unit { font-weight: 600; flex: none; }
.peak { position: absolute; right: 14px; top: 39px; font-size: 12px; }
.peak + b { margin-top: 11px; font-size: 33px; }
.entry {
  display: grid; align-items: center; grid-template-columns: 7px 72px 1fr 78px 59px;
  column-gap: 8px; height: 40px; padding: 0 10px;
  border-bottom: 1px solid rgba(139, 189, 234, .13);
}
.signal { width: 6px; height: 6px; background: var(--tone); border-radius: 50%; }
.fault .signal { border-radius: 1px; transform: rotate(45deg); }
.entry strong { font-size: 15px; font-weight: 500; }
.entry .problem { color: #d4e5f5; }
.entry .tag, .repeat, .value { color: var(--tone); }
.repeat { flex: none; font-size: 12px; }
.value { font-weight: 600; text-align: right; }
.value.digits { font-size: 17px; }
.value.qualified { font-size: 15px; line-height: 17px; }
.value small { display: block; font: 12px/15px var(--cn); color: var(--muted); }
.entry time { font-size: 16px; text-align: right; color: var(--muted); }
.more, .subhead { display: flex; align-items: center; height: 30px; gap: 10px; font-size: 13px; }
.more { padding: 0 10px; justify-content: space-between; color: #c3daef; background-color: #102944; }
.more b { color: #88dbff; font-weight: 500; }
.more b span { margin-left: 3px; font-size: 17px; }
.subhead { color: var(--muted); letter-spacing: 1px; padding: 0 10px; }
.subhead::after { content: ''; flex: 1; height: 1px; background: rgba(139, 189, 234, .14); }
.history { display: grid; align-items: center; grid-template-columns: 46px 69px 1fr 76px; gap: 6px; padding: 0 10px; height: 30px; color: var(--muted); font-size: 13px; }
.history .digits { font-size: 15px; }
.history > :last-child { text-align: right; }
.history .problem { color: #a8c3db; }
.history.removed { color: #ffb7c2; }
.empty { display: flex; align-items: center; justify-content: center; gap: 9px; height: 64px; padding: 0 10px; color: #9fe9ff; background: #0a243c; }
.empty i { width: 8px; height: 8px; border-radius: 50%; background: currentColor; flex: none; }
.unknown, .notice { color: var(--data-light); background: var(--data-bg); border: 1px dashed var(--data-border); }
.unknown i { background: transparent; border: 1px solid currentColor; }
.notice, .no-history { height: 30px; padding: 0 10px; line-height: 28px; font-size: 13px; }
.no-history { color: var(--muted); }
@media (prefers-reduced-motion: no-preference) {
  .fresh { animation: highlight 1.4s ease-out; }
  @keyframes highlight { from { box-shadow: inset 0 0 0 1px var(--tone), inset 0 0 30px rgba(255, 86, 109, .32); } }
}
</style>
