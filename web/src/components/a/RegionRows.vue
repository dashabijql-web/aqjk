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
         停住的旧数压暗：实时停了压暗在线、在线率，报警停了压暗当前报警、今日报警（第十三轮 #4、#10） -->
    <div v-for="r in regions" :key="r.key" class="row" :class="{ rts: r.dq?.rtFrozen, als: r.dq?.alFrozen }">
      <span class="name">{{ r.name }}<em v-if="r.dq" class="dq" :title="dqTitle(r.dq)">{{ dqText(r.dq) }}</em></span>
      <span v-if="r.online == null" class="num na">—<i>/{{ r.total }}</i></span>
      <span v-else class="num" :class="{ warn: r.online < r.total }">{{ r.online }}<i>/{{ r.total }}</i></span>
      <span v-if="r.sensors == null" class="num na">—</span>
      <span v-else class="num">{{ rate(r) }}<i>%</i></span>
      <!-- 数字槽定宽、"故障 N"槽定宽（没有故障也占着），三行的数字上下对齐（第三轮评审第四部分） -->
      <span class="now"><b v-if="r.alarmNow == null" class="num na">—</b><b v-else class="num" :class="{ red: r.alarmNow > 0, zero: !r.alarmNow }">{{ r.alarmNow }}</b><em class="f" :class="{ none: !r.faultNow }" title="进行中的设备故障（断线、基站断电等），不算在报警里">故障 {{ r.faultNow }}</em></span>
      <span class="num" :class="{ na: r.alarmToday == null }"><i v-if="fusion && r.alarmToday != null" class="ratio" :style="{ '--share': share(r) }" />{{ r.alarmToday ?? '—' }}</span>
    </div>
  </div>
</template>

<script setup>
const props = defineProps({ fusion: Boolean, regions: { type: Array, required: true } })
// 融合版：今日报警下面一道比例条，最多的片区是满格
const share = (r) => Math.round((100 * r.alarmToday) / Math.max(1, ...props.regions.map((x) => x.alarmToday ?? 0))) + '%'
const rate = (r) => (r.sensors ? ((r.sensorsOnline / r.sensors) * 100).toFixed(1) : '—')
// 名字下面那行（第十三轮 #10）：只有实时坏了写"实时…"，只有报警坏了写"报警…"，两类都坏了写重的那个
// （一样重、都没载入过写"连接中断"）。rtP / alP 是这个库实时、报警各自的状态（useDataHealth）
const SEV = { ok: 0, loading: 1, stale: 2, down: 3 }
const partText = (p) => (p.empty && p.state !== 'loading' ? '中断' : p.label)
function dqText(dq) {
  if (!dq.rtP) return dq.label || '连接中断'
  const r = dq.rtP
  const a = dq.alP
  if (dq.state === 'loading') return '载入中'
  if (r.state === 'ok') return '报警' + partText(a)
  if (a.state === 'ok') return '实时' + partText(r)
  if (r.empty && a.empty) return r.state === 'loading' && a.state === 'loading' ? '载入中' : '连接中断'
  if (SEV[r.state] === SEV[a.state]) {
    if (r.empty || a.empty) return (r.empty ? '实时' : '报警') + '中断' // 一个没载入过、一个停住：没载入过的更要紧
    return partText(r.lag >= a.lag ? r : a) // 都停住：写停得早的那个
  }
  return SEV[r.state] > SEV[a.state] ? '实时' + partText(r) : '报警' + partText(a)
}
// 悬停：实时、报警各一行
const line = (what, p) => `${what}：${p.state === 'ok' ? '正常' : p.state === 'loading' ? '载入中' : p.empty ? '中断（没取到）' : p.state === 'stale' ? `${p.label}（停在 ${p.stop}）` : `中断 · 停在 ${p.stop}`}`
const dqTitle = (dq) => (dq.rtP ? `${line('实时数据', dq.rtP)}\n${line('报警数据', dq.alP)}\n停住的数是停住那一刻的` : '')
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
.row.rts > span:nth-child(2), .row.rts > span:nth-child(3), .row.rts .now, .row.als .now, .row.als > span:nth-child(5) { opacity: 0.62; }
</style>
