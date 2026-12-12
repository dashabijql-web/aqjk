<template>
  <div class="roster">
    <div class="head">
      <span>矿井</span>
      <span :title="GAS_TIP">甲烷 %</span>
      <span :title="GAS_TIP">CO ppm</span>
      <span>今日报警</span>
      <span>状态</span>
    </div>
    <template v-for="g in groups" :key="g.key">
      <div class="group">{{ g.name }}</div>
      <div v-for="m in g.mines" :key="m.code" class="row" :class="[m.status, { focus: m.code === focus, frozen: m.dq?.rtFrozen }]" :title="dqTitle(m)" @click="$emit('select', m.code)" @dblclick="$emit('detail', m.code)">
        <button class="detail" :aria-label="`查看${m.name}详情`" @click.stop="$emit('detail', m.code)">详情 ›</button>
        <i v-if="fx && fx.code === m.code" :key="fx.key" class="flash" />
        <!-- 状态变坏（正常→报警/故障/离线，或报警、故障条数增加）时整行泛一下；恢复不闪（每天两三百条开关量恢复，闪起来右翼会花）。报警时刻那一行已经在闪，不重复 -->
        <i v-else-if="worse[m.code]" :key="'w' + worse[m.code].key" class="worse" :class="worse[m.code].st" />
        <span class="name"><i class="dot" />{{ m.name }}</span>
        <span class="num" :class="{ over: over(m.ch4At), zero: !m.ch4At?.value }">{{ m.ch4At ? m.ch4At.value.toFixed(2) : '—' }}</span>
        <span class="num" :class="{ over: over(m.coAt), zero: !m.coAt?.value }">{{ m.coAt ? m.coAt.value : '—' }}</span>
        <span class="num today" :class="{ zero: !m.alarmToday }">{{ m.alarmToday ?? '—' }}</span>
        <span class="st">{{ stText(m) }}<em v-if="m.status === 'alarm' && m.faultNow" class="fc" :title="`另有 ${m.faultNow} 条故障进行中`">故{{ m.faultNow }}</em><em v-if="derived[m.code] && !(m.faultNow && frozen(m))" class="src-c" :title="`含 ${derived[m.code]} 条由实时读数判出的报警，暂未收到矿上的报警记录`">实</em><em v-if="frozen(m)" class="dqt">{{ m.dq.state === 'down' ? '断' : '滞' }}</em></span>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { REGIONS } from '../../config/mines'
import { platformLive } from '../../utils/alarmText'

const props = defineProps({ mines: { type: Array, required: true }, alarms: { type: Array, default: () => [] }, focus: String, fx: { type: Object, default: null } })
defineEmits(['select', 'detail'])
const GAS_TIP = '井下环境测点此刻的最高值（不含抽采管道、正在标校和故障的测点）；超过该测点自己的报警值才变红'

// 各矿有几条是实时读数判出、矿上没有记录的：状态后面一个"实"（3.11e）。故障、滞后、实三样一起时放不下，"实"让位（悬停、浮框里有）
const derived = computed(() => {
  const n = {}
  for (const a of platformLive(props.alarms, props.mines)) n[a.mineCode] = (n[a.mineCode] || 0) + 1
  return n
})

// 名册顺序固定（按片区），不随状态跳来跳去，领导找自己关心的矿位置不变；出问题的行靠颜色区分
// 只看部分矿的账号：没有矿的片区不画标题（第十二轮 #24）
const groups = computed(() => Object.entries(REGIONS).map(([key, r]) => ({ key, name: r.name, mines: props.mines.filter((m) => m.region === key) })).filter((g) => g.mines.length))
// 数据新鲜度（A5）：有旧数但滞后 / 中断的，状态后面一个"滞"或"断"（中断 5 分钟起，和顶栏一致，第十三轮 #8），悬停看停在几点。
// 实时停了才压暗整行（甲烷、CO 是实时的数）；只有报警停了只挂角标（第十三轮 #4）
const frozen = (m) => !!m.dq && !m.dq.empty && (m.dq.rtFrozen || m.dq.alFrozen) // 不知道的矿（empty）状态已经写了"中断"，不再挂
const partTitle = (what, p) => `${what}${p.state === 'stale' ? p.label : `停在 ${p.stop}`}`
const dqTitle = (m) => {
  const d = m.dq
  if (!d) return null
  if (frozen(m)) return [d.rtFrozen && partTitle('实时数据', d.rtP), d.alFrozen && partTitle('报警数据', d.alP)].filter(Boolean).join('；')
  return d.state === 'loading' ? '数据载入中' : m.lastTime != null ? '报警数据没取到' : '数据库连接中断，取不到这个矿的数据'
}
const over = (g) => g && g.alarm > 0 && g.value >= g.alarm // 报警值是 0 或空的不判（库里个别测点 ALARM_MAX 填 0）

// 名册状态变化轻闪（第 10 项；第四轮评审：只在变坏时闪）
const RANK = { normal: 0, unknown: 0, fault: 1, offline: 1, alarm: 2 } // 不知道（库断）不算变坏，不闪
const worse = ref({}) // 编码 → { key, st }
let prev = null
let seq = 0
watch(() => props.mines, (ms) => {
  if (prev) {
    const add = {}
    for (const m of ms) {
      const p = prev[m.code]
      if (!p) continue
      const bad = RANK[m.status] > RANK[p.status]
        || (m.status === p.status && m.status === 'alarm' && m.alarmNow > p.alarmNow)
        || (m.status === p.status && m.status === 'fault' && m.faultNow > p.faultNow)
      // 报警时刻那一行已经在闪（fx），不再记；记下的 1.5 秒后清掉，免得报警时刻的闪动结束后它才冒出来再闪一次
      if (bad && !(props.fx && props.fx.code === m.code)) add[m.code] = { key: ++seq, st: m.status }
    }
    if (Object.keys(add).length) {
      worse.value = { ...worse.value, ...add }
      setTimeout(() => {
        const left = { ...worse.value }
        for (const [code, w] of Object.entries(add)) if (left[code] === w) delete left[code]
        worse.value = left
      }, 1500)
    }
  }
  prev = Object.fromEntries(ms.map((m) => [m.code, { status: m.status, alarmNow: m.alarmNow, faultNow: m.faultNow }]))
}, { immediate: true })
function stText(m) {
  if (m.status === 'unknown') return m.dq?.state === 'loading' ? '载入中' : '中断'
  if (m.status === 'offline') return '离线'
  if (m.status === 'alarm') return `报警 ${m.alarmNow}`
  if (m.status === 'fault') return `故障 ${m.faultNow}`
  return '正常'
}
</script>

<style scoped>
.roster { display: flex; flex-direction: column; }
.head, .row {
  display: grid;
  /* 状态列放宽（第九轮评审）：报警的矿同时有故障时写"报警 2 故1"；总宽不变，矿名列不受影响 */
  grid-template-columns: 1fr 62px 62px 66px 98px; /* 状态列：两位数报警 + "故3" + "滞"同时出现也放得下（第十三轮 #14） */
  align-items: center;
  text-align: right;
}
.head { font-size: 13px; color: #7f9cbd; padding: 0 10px 4px 12px; }
.head span:first-child { text-align: left; }
.group { margin-top: 4px; padding-left: 12px; height: 18px; line-height: 18px; font-size: 13px; color: #5f7d9e; letter-spacing: 2px; }
.row {
  position: relative;
  height: 32px;
  padding: 0 10px 0 12px;
  cursor: pointer;
  border-bottom: 1px solid rgba(120, 170, 230, 0.07);
  transition: background 0.4s;
}
.detail { position: absolute; left: -56px; width: 60px; height: 100%; border: none; color: var(--cyan); background: #0b2541; font: inherit; font-size: 14px; opacity: 0; pointer-events: none; cursor: pointer; }
.row:hover .detail, .detail:focus-visible { opacity: 1; pointer-events: auto; }
.row:hover { background: rgba(80, 160, 240, 0.08); }
.row.focus { background: linear-gradient(90deg, rgba(34, 228, 255, 0.16), rgba(34, 228, 255, 0.02)); }
.row.focus::before { content: ''; position: absolute; left: 0; top: 5px; bottom: 5px; width: 2px; background: #22e4ff; box-shadow: 0 0 6px #22e4ff; }
.name { text-align: left; display: flex; align-items: center; gap: 9px; font-size: 15px; color: #dcecfb; }
.dot { width: 7px; height: 7px; border-radius: 50%; background: var(--cyan); box-shadow: 0 0 5px var(--cyan); }
.alarm .dot { background: var(--alarm); box-shadow: 0 0 8px var(--alarm); }
.fault .dot { background: var(--fault); box-shadow: 0 0 8px var(--fault); }
.offline .dot { background: var(--offline); box-shadow: none; }
/* 不知道（A5）：空心靛紫环；有旧数但库停了：整行压暗 */
.unknown .dot { width: 8px; height: 8px; background: transparent; border: 1.5px solid var(--data); box-shadow: none; }
.unknown .st { color: var(--data-light); }
.unknown .num { color: #8f96c8; }
.row.frozen > span { opacity: 0.65; }
.st .dqt { margin-left: 4px; padding: 0 3px; font-style: normal; font-size: 12px; line-height: 16px; color: var(--data-light); border: 1px dashed var(--data-border); border-radius: 2px; vertical-align: 1px; }
.num { font-family: var(--num); font-size: 19px; font-weight: 500; color: #eaf4ff; font-variant-numeric: tabular-nums; }
.num.today { color: #b9d3ec; }
.num.zero { color: #56718f; } /* 0 值压暗：平时甲烷、CO 大多是 0，满屏亮白的 0 太吵 */
.num.over { color: #ff6b7f; font-weight: 700; }
.st { font-size: 14px; color: #56718f; }
.alarm .st { color: #ff6b7f; }
.st { white-space: nowrap; }
.st .fc { margin-left: 4px; padding: 0 4px; font-style: normal; font-size: 12px; line-height: 16px; color: #ffb066; border: 1px solid rgba(255, 154, 46, 0.45); border-radius: 2px; vertical-align: 1px; }
.st .src-c { margin-left: 4px; padding: 0 2px; font-style: normal; font-size: 12px; line-height: 16px; color: #ffb3bd; border: 1px dashed rgba(255, 107, 127, 0.78); border-radius: 2px; vertical-align: 1px; }
.fault .st { color: #ffa24a; }
.offline .st, .offline .name { color: #7d8ba0; }
/* 报警时刻（④）：这一行底色泛红两次（0.8 秒一次） */
.flash {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0.42), rgba(255, 61, 87, 0.08));
  opacity: 0;
  animation: flash 0.8s ease-in-out 2 both;
}
@keyframes flash { 50% { opacity: 1; } }
.worse {
  position: absolute;
  inset: 0;
  pointer-events: none;
  opacity: 0;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0.3), rgba(255, 61, 87, 0.05));
  animation: flash 1.2s ease-in-out both;
}
.worse.fault { background: linear-gradient(90deg, rgba(255, 154, 46, 0.28), rgba(255, 154, 46, 0.05)); }
.worse.offline { background: linear-gradient(90deg, rgba(140, 156, 180, 0.26), rgba(140, 156, 180, 0.04)); }
</style>
