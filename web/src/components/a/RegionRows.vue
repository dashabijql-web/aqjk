<template>
  <div class="rows">
    <div class="head">
      <span />
      <span>在线</span>
      <span>测点在线率</span>
      <span>当前报警</span>
      <span>今日报警</span>
    </div>
    <!-- 数据新鲜度（A5，第十二轮第 6 题 3）：没取到的数写"—"（靛紫，不变橙）；有问题的片区在名字下面一行靛紫小字（连接中断 / 滞后 3 分 / 停 10:00），
         停住的旧数压暗 -->
    <div v-for="r in regions" :key="r.key" class="row" :class="{ stale: r.dq && !r.dq.empty && r.dq.state !== 'loading' }">
      <span class="name">{{ r.name }}<em v-if="r.dq" class="dq" :title="dqTitle(r.dq)">{{ dqText(r.dq) }}</em></span>
      <span v-if="r.online == null" class="num na">—<i>/{{ r.total }}</i></span>
      <span v-else class="num" :class="{ warn: r.online < r.total }">{{ r.online }}<i>/{{ r.total }}</i></span>
      <span v-if="r.sensors == null" class="num na">—</span>
      <span v-else class="num">{{ rate(r) }}<i>%</i></span>
      <!-- 数字槽定宽、"故障 N"槽定宽（没有故障也占着），三行的数字上下对齐（第三轮评审第四部分） -->
      <span class="now"><b v-if="r.alarmNow == null" class="num na">—</b><b v-else class="num" :class="{ red: r.alarmNow > 0, zero: !r.alarmNow }">{{ r.alarmNow }}</b><em class="f" :class="{ none: !r.faultNow }" title="进行中的设备故障（断线、基站断电等），不算在报警里">故障 {{ r.faultNow }}</em></span>
      <span class="num" :class="{ na: r.alarmToday == null }">{{ r.alarmToday ?? '—' }}</span>
    </div>
  </div>
</template>

<script setup>
defineProps({ regions: { type: Array, required: true } })
const rate = (r) => (r.sensors ? ((r.sensorsOnline / r.sensors) * 100).toFixed(1) : '—')
// 名字下面那行：只有报警坏了写"报警…"
function dqText(dq) {
  if (dq.state === 'loading') return '载入中'
  if (dq.empty) return dq.scope === 'alarms' ? '报警数据中断' : '连接中断'
  return (dq.scope === 'alarms' ? '报警' : '') + dq.label
}
const dqTitle = (dq) => (dq.stop && !dq.empty ? `数据停在 ${dq.stop}，下面是那一刻的数` : '')
</script>

<style scoped>
.rows { display: flex; flex-direction: column; }
.head, .row {
  display: grid;
  grid-template-columns: 96px 56px 1fr 86px 66px;
  align-items: baseline;
  text-align: right;
}
.head { font-size: 13px; color: #7f9cbd; padding-bottom: 6px; }
.head span:nth-child(4) { text-align: center; }
.row { height: 50px; align-items: center; border-bottom: 1px solid rgba(120, 170, 230, 0.1); }
.name { text-align: left; font-size: 16px; color: #dcecfb; letter-spacing: 1px; }
.row .num { font-family: var(--num); font-size: 24px; font-weight: 600; color: #f4faff; font-variant-numeric: tabular-nums; }
.row .num i { font-style: normal; font-size: 14px; font-weight: 500; color: #7f9cbd; margin-left: 1px; }
.row .num.red { color: #ff6b7f; }
.row .num.zero { color: #56718f; }
.now { display: flex; align-items: center; justify-content: flex-end; }
.now .num { width: 28px; text-align: right; }
.row .num.warn { color: #ffb066; }
.row .f {
  font-family: system-ui, sans-serif;
  font-style: normal;
  font-weight: normal;
  font-size: 13px;
  line-height: 18px;
  padding: 0 5px;
  margin-left: 6px;
  width: 52px;
  box-sizing: border-box;
  text-align: center;
  white-space: nowrap;
  color: #ffb066;
  border: 1px solid rgba(255, 154, 46, 0.45);
  border-radius: 2px;
}
.row .f.none { visibility: hidden; }
/* 数据新鲜度（A5） */
.name { position: relative; }
.name .dq { position: absolute; left: 0; top: 21px; font-style: normal; font-size: 11px; letter-spacing: 0; line-height: 14px; white-space: nowrap; color: var(--data-light); }
.row .num.na { color: #8f96c8; }
.row.stale > .num, .row.stale .now { opacity: 0.62; }
</style>
