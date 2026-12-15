<template>
  <!-- 重点传感器在线（2026-12-09 领导要）：地图下方一条，7 格。大数字 = 全集团"在线 / 总数"，下面两行小字 = 各片区在线数（有不在线的变橙，没有这类写"—"）；
       悬停一格弹出各矿明细。放在两翼之间、图例上方，盖住的是没有矿的华南一带。
       标题写"重点"：顶上"测点在线率"数的是全部约 3,900 个测点，这 7 类加起来约 2,000 个，免得领导问另一半去哪了（第七轮评审） -->
  <div class="sband" :class="{ lite: LITE }">
    <div class="hd">
      <i class="mark" />
      <span class="t">重点传感器在线</span>
      <span class="s" :title="RULE">重点 7 类 · 悬停看各矿 · 点击风机查同停</span>
    </div>
    <div class="cells">
      <div
        v-for="k in kinds"
        :key="k.key"
        class="cell"
        :class="{ warn: k.online < k.total, clickable: isFanKind(k.key) }"
        :data-tour="isFanKind(k.key) ? 'fans' : null"
        :title="isFanKind(k.key) ? '点击查看主备配对状态与同停记录' : ''"
        @mouseenter="hover = k.key"
        @mouseleave="hover = null"
        @click="onCellClick(k)"
      >
        <div class="lb"><SensorIcon v-if="icons" :kind="k.key" />{{ k.name }}<em v-if="isFanKind(k.key)" class="fan-go">同停›</em></div>
        <div class="v"><b class="num">{{ k.online ?? '—' }}</b><i>/{{ k.total ?? '—' }}</i></div>
        <!-- 片区：没取到（库断）写靛紫"—"、不变橙；没有这类测点写灰"—"；停住的旧数压暗（A5） -->
        <div class="rg">
          <span v-for="r in k.regions" :key="r.key" :class="{ warn: r.total != null && r.online < r.total && !frozenRegion(r.key), zero: r.total === 0, na: r.total == null, dim: frozenRegion(r.key) }">{{ r.name }}<b class="num">{{ r.total ? r.online : '—' }}</b></span>
        </div>
        <div v-if="hover === k.key" class="pop">
          <div class="ph">{{ k.name }} · 各矿在线 / 总数</div>
          <template v-for="g in groups(k)" :key="g.key">
            <div class="pg"><span>{{ g.name }}</span><span v-if="g.total" class="num" :class="{ warn: g.online < g.total }">{{ g.online }}<i>/{{ g.total }}</i></span></div>
            <div v-for="m in g.mines" :key="m.code" class="pr" :class="{ warn: m.total && m.online < m.total, zero: m.total === 0, unk: m.total == null }">
              <span>{{ m.name }}<em v-if="m.offline">（离线）</em><em v-else-if="tag(m.code)" class="dq">（{{ tag(m.code) }}）</em></span>
              <span v-if="m.total == null" class="na dq">未载入</span>
              <span v-else-if="m.total" class="num">{{ m.online }}<i>/{{ m.total }}</i></span>
              <span v-else class="na">未接入</span>
            </div>
          </template>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import SensorIcon from './SensorIcon.vue'
import { ref } from 'vue'
import { REGIONS } from '../../config/mines'
import { LITE } from '../../config/lite'

const props = defineProps({
  icons: Boolean, // 名字前面加线条小图标（首页默认）
  kinds: { type: Array, required: true },
  mines: { type: Array, default: () => [] }, // 带 dq 的矿（A5：标哪些矿的数据滞后 / 中断）
})
const emit = defineEmits(['open-fans'])
const isFanKind = (key) => key === 'fanLocal' || key === 'fanMain'
function onCellClick(k) {
  if (!isFanKind(k.key)) return
  emit('open-fans', { kind: k.key === 'fanMain' ? 'MAIN' : 'LOCAL' })
}
const RULE = '有效测点里近 30 分钟有数据、状态不是故障类的算在线。局扇、主扇、设备开停数的是开停传感器个数，不是风机台数。"未载入"是数据库连不上、没取到；"未接入"是这个矿没有这类测点'
const dqOf = (code) => props.mines.find((m) => m.code === code)?.dq || null
// 悬停明细里矿名后面：（滞后）（中断）（载入中），和（离线）分开。
// 在线只看实时表：只有报警没载入 / 停住时不标、不压暗（第十三轮 #5）
const rtState = (dq) => (!dq ? 'ok' : dq.rtP ? dq.rtP.state : dq.state)
const tag = (code) => {
  const st = rtState(dqOf(code))
  return st === 'ok' ? '' : st === 'loading' ? '载入中' : st === 'stale' ? '滞后' : '中断'
}
const frozenRegion = (key) => props.mines.some((m) => m.region === key && m.dq?.rtFrozen)
// ?skind=ch4 让某一格一打开就弹着（截图用）
const hover = ref(new URLSearchParams(location.search).get('skind'))
// 只看部分矿的账号：没有矿的片区不画（第十二轮 #24）
const groups = (k) => Object.entries(REGIONS).map(([key, r]) => {
  const sub = k.regions.find((x) => x.key === key) || { online: 0, total: 0 }
  return { key, name: r.name, online: sub.online, total: sub.total, mines: k.mines.filter((m) => m.region === key) }
}).filter((g) => g.mines.length)
</script>

<style scoped>
.sband {
  padding: 6px 8px 8px;
  background: linear-gradient(180deg, rgba(8, 22, 44, 0.78), rgba(4, 12, 26, 0.9));
  border-top: 1px solid rgba(120, 220, 255, 0.28);
  backdrop-filter: blur(6px);
}
.sband.lite { backdrop-filter: none; background: rgba(5, 15, 32, 0.92); }
.hd { display: flex; align-items: center; gap: 9px; height: 24px; padding-left: 4px; }
.mark { width: 6px; height: 6px; background: #4fd8ff; transform: rotate(45deg); box-shadow: 0 0 8px #4fd8ff; }
.t { font-family: var(--title); font-size: 16px; letter-spacing: 2px; color: #eaf6ff; }
.s { margin-left: auto; font-size: 13px; color: #7f9cbd; cursor: help; }
.cells { display: grid; grid-template-columns: repeat(7, 1fr); margin-top: 4px; }
/* 格内边距 7px：Windows 的微软雅黑比 Mac 的苹方宽，"新疆 294 陕甘 172"要留余量（第七轮评审） */
.cell { position: relative; padding: 2px 7px 0; border-left: 1px solid rgba(120, 170, 230, 0.14); cursor: default; }
.cell:first-child { border-left: none; }
.cell:hover { background: rgba(79, 216, 255, 0.06); }
.cell.clickable { cursor: pointer; }
.cell.clickable:hover { background: rgba(79, 216, 255, 0.12); }
.lb { font-size: 14px; letter-spacing: 1px; color: #8fb0d2; white-space: nowrap; display: flex; align-items: center; }
.cell.clickable .lb { letter-spacing: 0; font-size: 13.5px; }
.fan-go { margin-left: auto; padding-left: 3px; font-style: normal; font-size: 11px; letter-spacing: 0; color: #4fd8ff; opacity: 0.82; }
.cell.clickable:hover .fan-go { opacity: 1; color: #b5f4ff; }
.v { display: flex; align-items: baseline; height: 32px; }
.v b { font-family: var(--num); font-size: 28px; font-weight: 600; color: #f4faff; font-variant-numeric: tabular-nums; }
.v i { font-style: normal; font-family: var(--num); font-size: 15px; font-weight: 500; color: #7f9cbd; margin-left: 2px; }
.cell.warn .v b { color: #ffb066; }
.rg { display: grid; grid-template-columns: 1fr 1fr; column-gap: 4px; font-size: 13px; line-height: 17px; color: #7f9cbd; white-space: nowrap; }
.rg b { margin-left: 3px; font-family: var(--num); font-size: 14px; font-weight: 500; color: #b9d3ec; }
.rg .warn b { color: #ffb066; }
.rg .zero b { color: #56718f; }

/* 悬停明细：在这一格上方弹出；第一格、最后一格贴着板块边，不伸到两翼上 */
.pop {
  position: absolute;
  left: 50%;
  bottom: calc(100% + 40px);
  transform: translateX(-50%);
  width: 220px;
  padding: 8px 12px 10px;
  z-index: 5;
  background: rgba(6, 16, 32, 0.95);
  border: 1px solid rgba(120, 220, 255, 0.3);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.5);
  pointer-events: none;
}
.cell:first-child .pop { left: 0; transform: none; }
.cell:last-child .pop { left: auto; right: 0; transform: none; }
.ph { font-size: 13px; color: #cfe6ff; padding-bottom: 4px; border-bottom: 1px solid rgba(120, 170, 230, 0.16); }
.pg { display: flex; justify-content: space-between; margin-top: 6px; font-size: 13px; color: #6f8cab; }
.pg .num { font-family: var(--num); font-size: 14px; color: #8fb0d2; }
.pg .num i { font-style: normal; color: #6f8cab; }
.pg .num.warn { color: #ffb066; }
.pr { display: flex; justify-content: space-between; font-size: 14px; line-height: 20px; color: #dcecfb; }
.pr em { font-style: normal; font-size: 13px; color: #8a97ab; }
.pr .num { font-family: var(--num); font-size: 15px; font-variant-numeric: tabular-nums; }
.pr .num i { font-style: normal; color: #7f9cbd; }
.pr.warn .num { color: #ffb066; }
.pr.zero { color: #56718f; }
.pr .na { font-size: 13px; color: #56718f; }
/* 数据新鲜度（A5） */
.rg .na b { color: #8f96c8; }
.rg .dim b { opacity: 0.6; }
.pr.unk { color: #aab0d8; }
.pr .dq, .pr em.dq { color: var(--data-light); }
</style>
