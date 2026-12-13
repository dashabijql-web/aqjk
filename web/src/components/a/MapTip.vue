<template>
  <!-- 地图矿点悬停提示（⑤f，第三轮评审第二部分第 2 条）：2D、3D 共用，MapTags 决定什么时候弹、弹给哪个矿。
       挂到 LayoutA 的 #map-tip-layer 上：地图整层在暗幕下面，提示框要压在暗幕上面、两翼下面，不然靠两边的矿提示框会被压暗 -->
  <Teleport defer to="#map-tip-layer">
    <Transition :name="instant ? 'none' : 'tip'">
      <!-- 第九轮评审：鼠标能移进来（朝点位那边有 24px 看不见的过渡区），点一下 = 切到这个矿，有进行中的再打开这个矿的报警浮框 -->
      <div v-if="mine && at" ref="box" class="tip" :class="[mine.status, { lite: LITE, up: place.up }]" :style="place.style" data-pop-trigger
        @mouseenter="$emit('enter')" @mouseleave="$emit('leave')" @click="$emit('pick', live.length > 0)">
        <div class="r1"><span class="fn">{{ mine.fullName || mine.name }}</span><span class="st">{{ stName }}</span></div>
        <div v-if="mine.sensors == null" class="r2">测点有数据 <b class="num">—</b></div>
        <div v-else class="r2">测点有数据 <b class="num">{{ mine.sensorsOnline }}</b><span class="num">/{{ mine.sensors }}</span>（{{ pct }}%）</div>
        <!-- 有进行中的报警、故障：直接列出前 3 条（排法和实时报警一样），多的写还有几条；没有就写今天的次数 -->
        <template v-if="live.length">
          <div v-for="a in live.slice(0, 3)" :key="rootId(a)" class="r3 hot" :class="a.level">
            <span class="w">{{ what(a) }}</span>
            <i v-if="srcTag(a)" class="src-tag">{{ srcTag(a).text }}</i>
            <b v-if="typeof a.value === 'number'" class="num v"><span v-if="isLost(a)" class="lost">断线前</span>{{ valueText(a) }}</b>
            <em>{{ a.address }}</em>
            <span class="du num">{{ duration(liveSeconds(a)) }}</span>
          </div>
          <div v-if="live.length > 3" class="more">另有 {{ live.length - 3 }} 条进行中</div>
        </template>
        <!-- 离线前还有没恢复的甲烷 / CO 报警：优先提示（第十二轮第 6 题 10） -->
        <div v-else-if="mine.status === 'offline' && before.length" class="r3 hot alarm"><span class="w">离线前未恢复：{{ what(before[0]) }}</span><b v-if="typeof before[0].value === 'number'" class="num v">{{ valueText(before[0]) }}</b><em>{{ before[0].address }}</em></div>
        <div v-else-if="mine.status === 'unknown'" class="r3 dq">{{ mine.dq?.state === 'loading' ? '数据载入中…' : mine.lastTime != null ? '报警数据没取到，有没有报警暂时不知道' : '数据库连接中断，暂时取不到这个矿的数据' }}</div>
        <div v-else-if="mine.status !== 'offline' && gone.length" class="r3 hot alarm"><span class="w">测点已失效，未收到结束：{{ what(gone[0].alarm) }}</span><em>{{ gone[0].alarm.address }}</em></div>
        <div v-else class="r3">今日报警 <b class="num">{{ mine.alarmToday ?? '—' }}</b> 次 · 故障 <b class="num">{{ mine.faultToday ?? '—' }}</b> 次</div>
        <div class="r4"><span v-if="rtFrozen" class="dq">数据停在 {{ mine.dq.rtP.stop }}（{{ lagText(mine.dq.rtP.lag) }}）</span><span v-else>最后上传 {{ ago(mine.lastTime, serverNow(now) - (mine.dbOffset || 0)) }}</span><span class="r4-acts"><button type="button" class="drill-btn" @click.stop="$emit('drill', mine.code, mine.name)">单矿详情 ›</button><span class="act" :class="{ hot: live.length, fault: live.length && live.every((a) => a.level === 'fault') }">{{ actText }}</span></span></div>
      </div>
    </Transition>
  </Teleport>
</template>

<script setup>
import { ref, computed, inject, onUpdated } from 'vue'
import { statusOf } from '../../config/dict'
import { useNow, serverNow } from '../../composables/useNow'
import { lagText } from '../../composables/useDataHealth'
import { ago, duration, parseTime } from '../../utils/format'
import { what, valueText, liveOf, srcTag, isLost } from '../../utils/alarmText'
import { rootId } from '../../composables/alarmBaseline'
import { LITE } from '../../config/lite'

const props = defineProps({
  mine: { type: Object, default: null },
  alarms: { type: Array, default: () => [] },
  at: { type: Array, default: null }, // 矿点的像素坐标 [x, y]（1920×1080 里）
  gap: { type: Number, default: 20 }, // 往下离点位多远（让开贴地光圈；标牌在点位下方时再让开标牌）
  instant: Boolean, // 不要淡入（截图参数 ?tip= 用：无头 Chrome 里过渡动画停在开头，截出来是半透明的）
  left: Boolean, // 标牌在点位左边：提示框往左伸，缩在自己标牌底下，少盖邻矿（新安左边是空的，右边挨着郭家河）
})
defineEmits(['enter', 'leave', 'pick', 'drill'])
const now = useNow()
const box = ref(null)
const h = ref(96) // 提示框高度，弹出后现量（翻面要用）
onUpdated(() => { if (box.value && box.value.offsetHeight) h.value = box.value.offsetHeight })

const popK = inject('popK', ref(1)) // 顶栏"放大 开"：整个提示框放大几倍，位置按放大后的算
const W0 = 296 // 第九轮评审：原来 240，要列 3 条警情
// 提示框只在两翼之间（左翼右边 412、右翼左边 1488，各让 18 像素），上面让开顶栏和大数字，
// 下面到 896：传感器板块顶边 906（原来到 1048，提示框会钻到板块底下）
const BOX0 = { x0: 430, x1: 1470, y0: 200, y1: 896 }

// 先放点位下方，放不下翻到上方（up：过渡区改到下边），再沿横向挤回框内（Floating UI 的 flip + shift）。
// 默认往右伸、左边的状态条大致对着点位；标牌在左边的往左伸
const place = computed(() => {
  const [x, y] = props.at
  let top = y + props.gap
  let up = false
  const K = popK.value
  const W = W0 * K
  const BOX = K > 1 ? { ...BOX0, y1: 1040 } : BOX0 // 放大后可以伸到传感器板块上面
  const H = h.value * K
  if (top + H > BOX.y1) {
    top = y - 20 - H
    up = true
  }
  top = Math.min(BOX.y1 - H, Math.max(BOX.y0, top))
  const left = Math.min(BOX.x1 - W, Math.max(BOX.x0, props.left ? x + 28 - W : x - 28))
  return { up, style: { left: left + 'px', top: top + 'px', width: W0 + 'px', ...(K > 1 ? { transform: `scale(${K})`, transformOrigin: '0 0' } : {}) } }
})

const pct = computed(() => {
  const m = props.mine
  return m && m.sensors ? ((m.sensorsOnline / m.sensors) * 100).toFixed(1) : '—'
})
// 该矿进行中的报警、故障（标校不算）；离线的矿不写进行中（和地图、名册一样按离线算）
const live = computed(() => (props.mine ? liveOf(props.alarms, [props.mine], props.mine.code) : []))
const liveSeconds = (a) => Math.max(0, Math.round((serverNow(now.value) - parseTime(a.start)) / 1000)) // 按后端的钟（第十二轮 #26），连不上时停住（第十三轮 #9）
const before = computed(() => props.mine?.gasBeforeOffline || [])
const gone = computed(() => props.mine?.gasRemoved || [])
// 数据新鲜度（A5）：有旧数但滞后 / 中断。实时、报警分开看（第十三轮 #4）：实时停了才把"最后上传"换成"数据停在"
const rtFrozen = computed(() => !!props.mine?.dq?.rtFrozen)
const stName = computed(() => {
  const m = props.mine
  if (m.status === 'unknown') return m.dq?.state === 'loading' ? '载入中' : m.lastTime != null ? '报警数据中断' : '连接中断'
  const d = m.dq
  const word = (p) => (p.state === 'stale' ? '滞后' : '中断')
  const tail = !d ? '' : d.rtFrozen ? ` · ${word(d.rtP)}` : d.alFrozen ? ` · 报警${word(d.alP)}` : ''
  return statusOf(m.status).name + tail
})
// 底行右边写点了会怎样（原来写"点击查看"，其实只是左下巡视卡换矿，看不出来）
const actText = computed(() => (!live.value.length ? '切至巡视卡 ›' : live.value.length > 3 ? `全部 ${live.value.length} 条 ›` : '完整明细 ›'))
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
  pointer-events: auto;
  cursor: pointer;
  font-size: 13px;
  line-height: 19px;
  color: #b4c9de;
  white-space: nowrap;
}
.tip.lite { backdrop-filter: none; }
/* 朝点位那边 24px 看不见的过渡区：从矿点、标牌挪进来，中间那段不算离开 */
.tip::before { content: ''; position: absolute; left: 0; right: 0; top: -24px; height: 24px; }
.tip.up::before { top: auto; bottom: -24px; }
.tip.alarm { --c: #ff3d57; }
.tip.fault { --c: #ff9a2e; }
.tip.offline { --c: #78889f; }
.tip.unknown { --c: #959eff; border-left-style: dashed; }
.tip.unknown .st, .dq { color: var(--data-light); }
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
.r3 .src-tag { font-size: 11px; line-height: 15px; padding: 0 3px; }
.r3 em { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; font-style: normal; color: #7f9cbd; }
.r3 .du { flex: none; font-size: 13px; font-weight: 500; color: #a9bdd2; }
.more { font-size: 12px; line-height: 18px; color: #8fa8c4; }
.r4 { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-top: 3px; color: #7f9cbd; }
.r4-acts { display: inline-flex; align-items: center; gap: 8px; }
.drill-btn {
  padding: 0 6px;
  font-family: inherit;
  font-size: 11.5px;
  line-height: 18px;
  color: #8fe9ff;
  background: rgba(34, 228, 255, 0.14);
  border: 1px solid rgba(79, 216, 255, 0.42);
  border-radius: 2px;
  cursor: pointer;
}
.drill-btn:hover { color: #fff; background: rgba(34, 228, 255, 0.28); }
.r4 .act { color: #8fb0d2; }
.r4 .act.hot { color: #ff8091; }
.r4 .act.fault { color: #ffb066; }
.tip:hover .r4 .act { color: #dff8ff; }
.tip.offline .r4 { color: #aab6c8; }

.tip-enter-active, .tip-leave-active { transition: opacity 0.15s ease-out, transform 0.15s ease-out; }
.tip-enter-from, .tip-leave-to { opacity: 0; transform: translateY(4px); }
</style>
