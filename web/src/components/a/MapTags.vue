<template>
  <!-- 地图上的矿名和状态标牌：用网页元素叠在地图上（不画在 ECharts 画布里），样式自由、字清楚，3D 版也能直接用 -->
  <div class="tags">
    <!-- 报警时刻（④）：2D 版该矿连发 3 圈红色雷达波（放在标牌下面）。3D 版的波纹在三维场景里画（有辉光），这里只给 2D（waves） -->
    <template v-if="fxAt && waves">
      <i v-for="k in 3" :key="'w' + fx.key + k" class="wave" :style="{ left: fxAt[0] + 'px', top: fxAt[1] + 'px', '--ry': ratio, animationDelay: (k - 1) * 0.4 + 's' }" />
    </template>
    <svg class="leaders" :viewBox="`0 0 ${w} ${h}`" :width="w" :height="h">
      <line v-for="l in leaders" :key="l.key" :class="{ off: off.has(l.key) }" :x1="l.x1" :y1="l.y1" :x2="l.x2" :y2="l.y2" stroke="rgba(160, 225, 255, 0.7)" stroke-width="1" />
    </svg>
    <div v-for="t in tags" :key="t.key + (fx && fx.code === t.key ? '/' + fx.key : '')" class="tag" :class="{ off: off.has(t.key), bump: fx && fx.code === t.key }" :data-k="t.key" :style="{ left: t.x + 'px', top: t.y + 'px' }">
      <div class="box" :class="[t.cls, { plain: t.plain }]" :style="t.style"
        @click="t.code && $emit('select', t.code)" @mouseenter="t.code && $emit('hover', true)" @mouseleave="t.code && $emit('hover', false)">
        <span class="nm">{{ t.name }}</span>
        <span v-if="t.badge" class="bd">{{ t.badge }}<b v-if="t.count != null">{{ t.count }}</b></span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { MINES, HQ } from '../../config/mines'

const props = defineProps({
  mines: { type: Array, required: true },
  anchors: { type: Object, default: null }, // 编码 → [x, y]，地图上点位的像素坐标；'hq' 是调度中心
  w: { type: Number, default: 1920 },
  h: { type: Number, default: 1080 },
  pad: { type: Number, default: 0 }, // 标签再离点位远多少像素（3D 版的贴地光圈大一些）
  hidden: { type: Array, default: () => [] }, // 暂时藏起来的标牌（3D 版报警推近时，被推到两翼底下的会压在两翼的字上）
  fx: { type: Object, default: null }, // 报警时刻：{ key, code }
  waves: Boolean, // 2D 版：冲击波、雷达波用网页元素画
  ratio: { type: Number, default: 0.4 }, // 贴地椭圆的扁度（2D 和地图光圈一样 30:12）
})
const fxAt = computed(() => (props.fx && props.anchors ? props.anchors[props.fx.code] : null))
const off = computed(() => new Set(props.hidden))
defineEmits(['select', 'hover'])

// 每种状态：主色、浅色（徽章里的字）、深底
const TONE = {
  alarm: { rgb: '255, 61, 87', light: '#ffa3b0', dark: '40, 8, 18' },
  fault: { rgb: '255, 154, 46', light: '#ffc47e', dark: '40, 22, 6' },
  offline: { rgb: '120, 136, 160', light: '#aab6c8', dark: '16, 22, 32' },
  hq: { rgb: '190, 240, 255', light: '#f2fbff', dark: '6, 28, 56' },
}
const BADGE = { alarm: '报警', fault: '故障', offline: '离线' }
const GAP = { left: 13, right: 13, top: 9, bottom: 9 } // 标签离点位边缘多远（左右要让开贴地光圈）

// wrapper 放在点位上，box 按方向挪开；callout 是额外挪开的像素（徐州一带点挤），用细线连回点位
function layout(dir, r, callout) {
  const [dx, dy] = callout || [0, 0]
  const g = r + GAP[dir] + props.pad
  const p = { right: [g, 0], left: [-g, 0], top: [0, -g], bottom: [0, g] }[dir]
  const tf = { right: 'translate(0, -50%)', left: 'translate(-100%, -50%)', top: 'translate(-50%, -100%)', bottom: 'translate(-50%, 0)' }[dir]
  const bx = p[0] + dx
  const by = p[1] + dy
  return { bx, by, tf, line: callout ? [bx, by] : null }
}

const tags = computed(() => {
  if (!props.anchors) return []
  const byCode = Object.fromEntries(props.mines.map((m) => [m.code, m]))
  const out = []
  for (const cfg of MINES) {
    const m = byCode[cfg.code]
    const a = props.anchors[cfg.code]
    if (!m || !a) continue
    const s = m.status
    out.push({
      key: cfg.code, code: cfg.code, x: a[0], y: a[1], name: m.name, dir: cfg.label, callout: cfg.callout,
      r: s === 'alarm' || s === 'fault' ? 5.5 : 3.5, // 点的半径（MapStage 里报警、故障的点大一号）
      plain: s === 'normal', cls: s, tone: TONE[s],
      badge: BADGE[s] || null,
      count: s === 'alarm' ? m.alarmNow : s === 'fault' ? m.faultNow : null,
    })
  }
  const a = props.anchors.hq
  if (a) out.push({ key: 'hq', code: null, x: a[0], y: a[1], name: HQ.name, dir: 'right', callout: HQ.callout, r: 7, plain: false, cls: 'hq', tone: TONE.hq, badge: null, count: null })
  return out.map((t) => {
    const L = layout(t.dir, t.r, t.callout)
    const style = { left: L.bx + 'px', top: L.by + 'px', transform: L.tf }
    if (t.tone) Object.assign(style, { '--rgb': t.tone.rgb, '--light': t.tone.light, '--dark': t.tone.dark })
    return { ...t, L, style }
  })
})

// 引线从点位边上开始，连到标签靠点位那一边的中点
const leaders = computed(() => tags.value.filter((t) => t.L.line).map((t) => {
  const [lx, ly] = t.L.line
  const len = Math.hypot(lx, ly) || 1
  return { key: t.key, x1: t.x + (lx / len) * t.r, y1: t.y + (ly / len) * t.r, x2: t.x + lx, y2: t.y + ly }
}))
</script>

<style scoped>
.tags { position: absolute; inset: 0; pointer-events: none; }
.leaders { position: absolute; left: 0; top: 0; overflow: visible; }
.tag { position: absolute; width: 0; height: 0; transition: opacity 0.22s; } /* 0.4→0.22 秒：3D 推近时伸进两翼的标牌要尽快藏好（第五轮评审） */
.tag.off { opacity: 0; }
.tag.off .box { pointer-events: none; }
.leaders line { transition: opacity 0.22s; }
.leaders line.off { opacity: 0; }
.box {
  position: absolute;
  display: flex;
  align-items: center;
  white-space: nowrap;
  pointer-events: auto;
  cursor: pointer;
  line-height: 1;
}
.nm { font-size: 14px; color: #fff; }

/* 正常的矿：只写矿名，不加框 */
.box.plain .nm { color: #d4eaff; text-shadow: 0 0 3px rgba(0, 8, 20, 0.95), 0 0 7px rgba(0, 8, 20, 0.9); }
/* 3D 版（MapStage3D 给的 in3d）：顶面、亮边、光柱都比 2D 亮，光晕压不住，百贯沟、森泰、张双楼的字发虚 →
   加一圈深色描边（描边画在字下面，不吃字形），字再提亮一点（第五轮评审） */
.tags.in3d .box.plain .nm { color: #eef8ff; -webkit-text-stroke: 2.5px rgba(2, 10, 24, 0.88); paint-order: stroke fill; text-shadow: 0 0 8px rgba(2, 10, 24, 0.95); }

/* 报警、故障、离线、调度中心：「细边色条」（2026-12-07 用户选定）——半透深底 + 1px 细状态边 + 左侧 3px 色条 + 内嵌浅色小徽章 */
.box:not(.plain) {
  height: 26px;
  padding: 0 4px 0 8px;
  background: rgba(var(--dark), 0.84);
  border: 1px solid rgba(var(--rgb), 0.5);
  border-left: 3px solid rgb(var(--rgb));
  border-radius: 2px;
  box-shadow: 0 0 12px rgba(var(--rgb), 0.22);
}
.box.hq { padding-right: 9px; cursor: default; }
.bd {
  display: flex;
  align-items: baseline;
  margin-left: 8px;
  padding: 3px 6px;
  border-radius: 2px;
  background: rgba(var(--rgb), 0.2);
  color: var(--light);
  font-size: 13px;
}
.bd b { font-family: var(--num); font-weight: 600; font-size: 15px; margin-left: 3px; }

/* ---- 报警时刻（④） ---- */
/* 标牌轻跳一次（以点位为圆心放大 8% 再回来），红晕加深 8 秒（和横幅一起退，第四轮评审） */
.tag.bump { transform-origin: 0 0; animation: bump 0.45s ease-out 0.15s both; }
@keyframes bump { 50% { transform: scale(1.08); } }
.tag.bump .box:not(.plain) { animation: deep 8s ease-in-out both; }
@keyframes deep { 8%, 85% { box-shadow: 0 0 22px rgba(var(--rgb), 0.6); border-color: rgba(var(--rgb), 0.9); } }
/* 2D 雷达波：连发 3 圈红椭圆（隔 0.4 秒），各 1.6 秒扩到 180 宽、淡掉（第四轮评审从方案 3 借来，200 宽收到 180，免得盖住邻矿） */
.wave {
  position: absolute;
  width: 180px;
  height: calc(180px * var(--ry));
  margin: calc(-90px * var(--ry)) 0 0 -90px;
  border-radius: 50%;
  border: 1.5px solid rgba(255, 90, 110, 0.95);
  box-shadow: 0 0 14px rgba(255, 61, 87, 0.7), inset 0 0 14px rgba(255, 61, 87, 0.45);
  opacity: 0;
  animation: wave 1.6s cubic-bezier(0.2, 0.6, 0.3, 1) both;
}
@keyframes wave { 0% { opacity: 0; transform: scale(0.08); } 12% { opacity: 1; } 100% { opacity: 0; transform: scale(1); } }
</style>
