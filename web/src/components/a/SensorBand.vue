<template>
  <!-- 传感器在线（2026-12-09 领导要）：地图下方一条，7 格。大数字 = 全集团"在线 / 总数"，下面两行小字 = 各片区在线数（有不在线的变橙）；
       悬停一格弹出各矿明细。放在两翼之间、图例上方，盖住的是没有矿的华南一带 -->
  <div class="sband">
    <div class="hd">
      <i class="mark" />
      <span class="t">传感器在线</span>
      <span class="s">在线 / 总数 · 近 30 分钟有数据算在线 · 悬停看各矿</span>
    </div>
    <div class="cells">
      <div v-for="k in kinds" :key="k.key" class="cell" :class="{ warn: k.online < k.total }" @mouseenter="hover = k.key" @mouseleave="hover = null">
        <div class="lb">{{ k.name }}</div>
        <div class="v"><b class="num">{{ k.online }}</b><i>/{{ k.total }}</i></div>
        <div class="rg">
          <span v-for="r in k.regions" :key="r.key" :class="{ warn: r.online < r.total, zero: !r.total }">{{ r.name }} <b class="num">{{ r.online }}</b></span>
        </div>
        <div v-if="hover === k.key" class="pop">
          <div class="ph">{{ k.name }} · 各矿在线 / 总数</div>
          <template v-for="g in groups(k)" :key="g.key">
            <div class="pg">{{ g.name }}</div>
            <div v-for="m in g.mines" :key="m.code" class="pr" :class="{ warn: m.online < m.total, zero: !m.total }">
              <span>{{ m.name }}</span><span class="num">{{ m.online }}<i>/{{ m.total }}</i></span>
            </div>
          </template>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { REGIONS } from '../../config/mines'

defineProps({ kinds: { type: Array, required: true } })
// ?skind=ch4 让某一格一打开就弹着（截图用）
const hover = ref(new URLSearchParams(location.search).get('skind'))
const groups = (k) => Object.entries(REGIONS).map(([key, r]) => ({ key, name: r.name, mines: k.mines.filter((m) => m.region === key) }))
</script>

<style scoped>
.sband {
  padding: 6px 10px 8px;
  background: linear-gradient(180deg, rgba(8, 22, 44, 0.78), rgba(4, 12, 26, 0.9));
  border-top: 1px solid rgba(120, 220, 255, 0.28);
  backdrop-filter: blur(6px);
}
.hd { display: flex; align-items: center; gap: 9px; height: 24px; padding-left: 4px; }
.mark { width: 6px; height: 6px; background: #4fd8ff; transform: rotate(45deg); box-shadow: 0 0 8px #4fd8ff; }
.t { font-family: var(--title); font-size: 16px; letter-spacing: 2px; color: #eaf6ff; }
.s { margin-left: auto; font-size: 13px; color: #7f9cbd; }
.cells { display: grid; grid-template-columns: repeat(7, 1fr); margin-top: 4px; }
.cell { position: relative; padding: 2px 10px 0; border-left: 1px solid rgba(120, 170, 230, 0.14); cursor: default; }
.cell:first-child { border-left: none; }
.cell:hover { background: rgba(79, 216, 255, 0.06); }
.lb { font-size: 14px; letter-spacing: 1px; color: #8fb0d2; white-space: nowrap; }
.v { display: flex; align-items: baseline; height: 32px; }
.v b { font-family: var(--num); font-size: 28px; font-weight: 600; color: #f4faff; font-variant-numeric: tabular-nums; }
.v i { font-style: normal; font-family: var(--num); font-size: 15px; font-weight: 500; color: #7f9cbd; margin-left: 2px; }
.cell.warn .v b { color: #ffb066; }
.rg { display: grid; grid-template-columns: 1fr 1fr; column-gap: 6px; font-size: 13px; line-height: 17px; color: #7f9cbd; white-space: nowrap; }
.rg b { font-family: var(--num); font-size: 14px; font-weight: 500; color: #b9d3ec; }
.rg .warn b { color: #ffb066; }
.rg .zero b { color: #56718f; }

/* 悬停明细：在这一格上方弹出 */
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
.ph { font-size: 13px; color: #cfe6ff; padding-bottom: 4px; border-bottom: 1px solid rgba(120, 170, 230, 0.16); }
.pg { margin-top: 6px; font-size: 13px; color: #6f8cab; }
.pr { display: flex; justify-content: space-between; font-size: 14px; line-height: 20px; color: #dcecfb; }
.pr .num { font-family: var(--num); font-size: 15px; font-variant-numeric: tabular-nums; }
.pr .num i { font-style: normal; color: #7f9cbd; }
.pr.warn .num { color: #ffb066; }
.pr.zero { color: #56718f; }
.pr.zero .num { color: #56718f; }
</style>
