<template>
  <!-- 地图矿点悬停提示（⑤f，第三轮评审第二部分第 2 条）：2D、3D 共用，MapTags 决定什么时候弹、弹给哪个矿。
       挂到 LayoutA 的 #map-tip-layer 上：地图整层在暗幕下面，提示框要压在暗幕上面、两翼下面，不然靠两边的矿提示框会被压暗 -->
  <Teleport defer to="#map-tip-layer">
    <Transition :name="instant ? 'none' : 'tip'">
      <div v-if="mine && at" ref="box" class="tip" :class="[mine.status, { lite: LITE }]" :style="pos">
        <div class="r1"><span class="fn">{{ mine.fullName || mine.name }}</span><span class="st">{{ STATUS[mine.status].name }}</span></div>
        <div class="r2">测点有数据 <b class="num">{{ mine.sensorsOnline }}</b><span class="num">/{{ mine.sensors }}</span>（{{ pct }}%）</div>
        <!-- 有进行中的报警、故障：写最要紧的一条（排法和实时报警一样）；没有就写今天的次数 -->
        <div v-if="first" class="r3 hot" :class="first.level">
          <span class="w">{{ what(first) }}</span>
          <b v-if="typeof first.value === 'number'" class="num v">{{ valueText(first) }}</b>
          <em>{{ first.address }}</em>
          <span v-if="live.length > 1" class="more">等 {{ live.length }} 条</span>
        </div>
        <div v-else class="r3">今日报警 <b class="num">{{ mine.alarmToday }}</b> 次 · 故障 <b class="num">{{ mine.faultToday ?? 0 }}</b> 次</div>
        <div class="r4">最后上传 {{ ago(mine.lastTime, now) }} · 点击查看</div>
      </div>
    </Transition>
  </Teleport>
</template>

<script setup>
import { ref, computed, onUpdated } from 'vue'
import { STATUS } from '../../config/dict'
import { useNow } from '../../composables/useNow'
import { ago } from '../../utils/format'
import { what, valueText, byUrgency } from '../../utils/alarmText'
import { LITE } from '../../config/lite'

const props = defineProps({
  mine: { type: Object, default: null },
  alarms: { type: Array, default: () => [] },
  at: { type: Array, default: null }, // 矿点的像素坐标 [x, y]（1920×1080 里）
  gap: { type: Number, default: 20 }, // 往下离点位多远（让开贴地光圈；标牌在点位下方时再让开标牌）
  instant: Boolean, // 不要淡入（截图参数 ?tip= 用：无头 Chrome 里过渡动画停在开头，截出来是半透明的）
  left: Boolean, // 标牌在点位左边：提示框往左伸，缩在自己标牌底下，少盖邻矿（新安左边是空的，右边挨着郭家河）
})
const now = useNow()
const box = ref(null)
const h = ref(96) // 提示框高度，弹出后现量（翻面要用）
onUpdated(() => { if (box.value && box.value.offsetHeight) h.value = box.value.offsetHeight })

const W = 240
// 提示框只在两翼之间（左翼右边 412、右翼左边 1488，各让 18 像素），上面让开顶栏和大数字，下面留 32 像素
const BOX = { x0: 430, x1: 1470, y0: 200, y1: 1048 }

// 先放点位下方，放不下翻到上方，再沿横向挤回框内（Floating UI 的 flip + shift）。
// 默认往右伸、左边的状态条大致对着点位；标牌在左边的往左伸
const pos = computed(() => {
  const [x, y] = props.at
  let top = y + props.gap
  if (top + h.value > BOX.y1) top = y - 20 - h.value
  top = Math.min(BOX.y1 - h.value, Math.max(BOX.y0, top))
  const left = Math.min(BOX.x1 - W, Math.max(BOX.x0, props.left ? x + 28 - W : x - 28))
  return { left: left + 'px', top: top + 'px', width: W + 'px' }
})

const pct = computed(() => {
  const m = props.mine
  return m && m.sensors ? ((m.sensorsOnline / m.sensors) * 100).toFixed(1) : '—'
})
// 该矿进行中的报警、故障（标校不算）；离线的矿不写进行中（和地图、名册一样按离线算）
const live = computed(() => {
  const m = props.mine
  if (!m || m.status === 'offline') return []
  return props.alarms.filter((a) => a.ongoing && a.mineCode === m.code && a.level !== 'info').sort(byUrgency)
})
const first = computed(() => live.value[0] || null)
</script>

<style scoped>
/* 「细边色条」：深蓝底 + 1px 细边 + 左侧 2px 状态色条 + 毛玻璃（低功耗模式不做毛玻璃） */
.tip {
  --c: var(--normal, #22e4ff);
  position: absolute;
  box-sizing: border-box;
  padding: 8px 10px 8px 11px;
  background: rgba(6, 20, 42, 0.92);
  border: 1px solid rgba(110, 200, 255, 0.35);
  border-left: 2px solid var(--c);
  border-radius: 2px;
  box-shadow: 0 6px 18px rgba(0, 4, 12, 0.55);
  backdrop-filter: blur(8px);
  pointer-events: none;
  font-size: 13px;
  line-height: 19px;
  color: #b4c9de;
  white-space: nowrap;
}
.tip.lite { backdrop-filter: none; }
.tip.alarm { --c: #ff3d57; }
.tip.fault { --c: #ff9a2e; }
.tip.offline { --c: #78889f; }
.r1 { display: flex; align-items: baseline; gap: 8px; margin-bottom: 3px; line-height: 20px; }
.fn { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; font-size: 14px; font-weight: 600; color: #f4faff; }
.st { font-size: 13px; color: var(--c); }
.tip.normal .st { color: #7fdcf0; }
.tip.offline .st { color: #aab6c8; }
.num { font-family: var(--num); font-size: 15px; font-weight: 600; }
.r2 b, .r3 b { color: #e8f3ff; }
.r2 .num:not(b) { color: #8fa8c4; font-weight: 500; }
.r3 { display: flex; align-items: baseline; gap: 6px; overflow: hidden; }
.r3.hot .w { color: #ffa3b0; }
.r3.hot.fault .w { color: #ffc47e; }
.r3.hot .v { color: #ff8091; }
.r3 em { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; font-style: normal; color: #7f9cbd; }
.r3 .more { color: #8fa8c4; }
.r4 { color: #7f9cbd; }
.tip.offline .r4 { color: #aab6c8; }

.tip-enter-active, .tip-leave-active { transition: opacity 0.15s ease-out, transform 0.15s ease-out; }
.tip-enter-from, .tip-leave-to { opacity: 0; transform: translateY(4px); }
</style>
