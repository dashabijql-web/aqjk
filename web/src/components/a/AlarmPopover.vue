<template>
  <!-- 报警浮框（第九轮评审，2026-12-10）：列出全部进行中的报警和故障；全集团（右上实时报警、顶部"当前报警"）和单矿（巡视卡、地图悬停框）共用。
       开着的时候行序不动（10 秒刷新不重排、不插行）：恢复的原位变灰，新来的在顶上提示，点一下才更新——鼠标底下那行不会被换掉 -->
  <div ref="box" class="apop" :class="['src-' + src, { lite: LITE, faultonly: !counts.alarm && counts.fault }]" :style="pos"
    @mouseenter="onEnter" @mouseleave="onLeave">
    <div class="hd">
      <span class="t">{{ title }}</span>
      <div v-if="showTabs" class="tabs">
        <button v-for="t in TABS" :key="t.k" :class="{ on: view === t.k }" @click="view = t.k">{{ t.name }} <b class="num">{{ counts[t.k] }}</b></button>
      </div>
      <button class="ic pin" :class="{ on: pinned }" :title="pinned ? '已钉住：鼠标移开也不关，再点一下取消' : '钉住：鼠标移开也不关'" @click="$emit('pin', !pinned)">
        <svg viewBox="0 0 16 16"><path d="M6 1.8 H10 M7 2 V6.4 L4.6 9 H11.4 L9 6.4 V2 M8 9 V14.2" /></svg>
      </button>
      <button class="ic x" title="关闭（Esc）" @click="$emit('close')">×</button>
    </div>

    <!-- 开着期间有新来的、恢复的：只在这里提示，点了才重排 -->
    <button v-if="!allClear && (newCount || goneCount)" class="news" :class="{ calm: !newCount }" @click="rebuild">
      <span v-if="newGas" class="gas">气体报警</span>
      <span class="nt"><template v-if="newCount">新来 <b class="num">{{ newCount }}</b> 条进行中</template><template v-if="goneCount">{{ newCount ? ' · ' : '' }}<b class="num">{{ goneCount }}</b> 条已恢复</template> · 点击更新列表</span>
    </button>

    <div v-if="allClear" class="clear">进行中的报警已全部恢复</div>
    <div v-else class="lw">
      <div ref="list" class="list" @scroll="checkMore">
        <template v-for="r in shownRows" :key="r.id">
          <div v-if="r.sep" class="sep">设备故障 · {{ r.n }} 条</div>
          <div v-else class="row" :class="[isFaultLevel(r.a) ? 'fault' : 'alarm', { gas: isGasAlert(r.a), gone: r.gone, hit: hit === r.id, derived: r.a.unreported }]" :title="code ? `${full(r.a)}\n点击查看该测点报警时段历史曲线` : `${full(r.a)}\n单击定位该矿，双击或点“查曲线”看报警时段趋势`" @click="pick(r)" @dblclick.stop="openCurve(r)">
            <div class="l1">
              <span class="chip">{{ what(r.a) }}</span>
              <span v-if="srcTag(r.a)" class="src-tag" :class="{ off: r.gone }">{{ srcTag(r.a).text }}</span>
              <span v-if="!code" class="m">{{ r.a.mineName }}</span>
              <span class="gap" />
              <b v-if="typeof r.a.value === 'number'" :key="r.id + '-' + (rise.has(r.id) ? riseKey : 0)" class="v num" :class="{ up: rise.has(r.id) }"><span v-if="isLost(r.a)" class="lost">断线前峰值</span>{{ valueText(r.a) }}</b>
              <span class="d" :class="{ num: !r.gone }">{{ r.gone ? goneText(r) : duration(liveSeconds(r.a)) }}</span>
              <button type="button" class="cv-btn" title="查看该测点报警时段历史曲线" @click.stop="openCurve(r)">查曲线 ›</button>
            </div>
            <div class="l2">
              <span class="addr">{{ r.a.address }}</span>
              <span class="basis">{{ basis(r.a) }}</span>
            </div>
          </div>
        </template>
      </div>
      <i v-if="more" class="fade" />
    </div>

    <div class="ft"><span>{{ footText }}</span><span>共 <b class="num">{{ liveNow.length }}</b> 条进行中<template v-if="platformCount"> · 含实时值 <b class="num">{{ platformCount }}</b> 条</template></span></div>
  </div>
</template>

<script setup>
import { ref, computed, watch, nextTick, inject, onMounted, onUpdated, onBeforeUnmount } from 'vue'
import { useNow, serverNow } from '../../composables/useNow'
import { parseTime, duration, hhmmss } from '../../utils/format'
import { what, full, valueText, liveOf, isFaultLevel, srcTag, limitText, startText, repeatText, backText, isLost, notRecovered } from '../../utils/alarmText'
import { rootId, sensorOf } from '../../composables/alarmBaseline'
import { isGasAlert } from '../../config/dict'
import { LITE } from '../../config/lite'

const props = defineProps({
  alarms: { type: Array, required: true },
  mines: { type: Array, required: true },
  src: { type: String, default: 'feed' }, // 从哪儿打开的：feed 右上实时报警、kpi 顶部"当前报警"、patrol 巡视卡、map 地图悬停框
  code: { type: String, default: null }, // 只看这个矿（单矿）；空 = 全集团
  pinned: Boolean, // 钉住：鼠标移开不关
  tab: { type: String, default: 'all' }, // 一打开看哪一页：all / alarm / fault
  at: { type: Array, default: null }, // 地图打开的：矿点像素坐标 [x, y]（1920×1080 里）
  banner: Boolean, // 报警时刻的横幅在：右上打开的往下让开（横幅 y 194～238）
  partial: { type: String, default: '' }, // 有片区的进行中没算进来（A5，第十三轮 #11）：empty 有没载入的、stale 只是停住了、'' 都正常
})
const emit = defineEmits(['close', 'pin', 'select', 'enter', 'leave', 'open-history'])
const now = useNow()

const liveNow = computed(() => liveOf(props.alarms, props.mines, props.code))
const liveMap = computed(() => new Map(liveNow.value.map((a) => [rootId(a), a]))) // 按 rootId：平台那条换成矿上那条，行不跳、不算恢复
const platformCount = computed(() => liveNow.value.filter((a) => a.unreported && !isFaultLevel(a)).length)

// ---- 冻结行序：打开时（和点"更新列表"时）按当时的排法记下 id，之后刷新只原位更新读数和时长 ----
const frozen = ref([])
const last = new Map() // rootId → 最后一次见到的样子（恢复以后照它画灰行）
const rise = ref(new Set()) // 这次刷新读数变大的：读数底下闪一下
const riseKey = ref(0)
let riseTimer
function rebuild() {
  frozen.value = liveNow.value.map(rootId)
  last.clear()
  for (const a of liveNow.value) last.set(rootId(a), a)
  rise.value = new Set()
  nextTick(() => {
    if (list.value) list.value.scrollTop = 0
    checkMore()
  })
}
rebuild()
watch(liveNow, (cur) => {
  const up = new Set()
  for (const a of cur) {
    const id = rootId(a)
    const old = last.get(id)
    if (old && !a.readingLost && typeof a.value === 'number' && typeof old.value === 'number' && a.value > old.value) up.add(id)
    if (old) last.set(id, a) // 只更新冻结里有的；新来的等点了"更新列表"再进来
  }
  if (up.size) {
    rise.value = up
    riseKey.value++
    clearTimeout(riseTimer)
    riseTimer = setTimeout(() => (rise.value = new Set()), 600)
  }
})

const rows = computed(() => frozen.value.map((id) => {
  const a = liveMap.value.get(id)
  return a ? { id, a, gone: false } : { id, a: last.get(id), gone: true }
}).filter((r) => r.a))
const frozenSet = computed(() => new Set(frozen.value))
const newOnes = computed(() => liveNow.value.filter((a) => !frozenSet.value.has(rootId(a))))
const newCount = computed(() => newOnes.value.length)
const newGas = computed(() => newOnes.value.some(isGasAlert))
const goneCount = computed(() => rows.value.filter((r) => r.gone).length)
// 全部恢复了：写一句，2 秒后自己关
const allClear = computed(() => liveNow.value.length === 0)
let clearTimer
watch(allClear, (z) => {
  clearTimeout(clearTimer)
  if (z) clearTimer = setTimeout(() => emit('close'), 2000)
}, { immediate: true })

// ---- 全部 / 报警 / 故障：同时有报警和故障才出这几个按钮 ----
const TABS = [{ k: 'all', name: '全部' }, { k: 'alarm', name: '报警' }, { k: 'fault', name: '故障' }]
const view = ref(props.tab)
const counts = computed(() => {
  const live = rows.value.filter((r) => !r.gone)
  const fault = live.filter((r) => isFaultLevel(r.a)).length
  return { all: live.length, alarm: live.length - fault, fault }
})
const showTabs = computed(() => (counts.value.alarm > 0 && counts.value.fault > 0) || view.value !== 'all')
// 报警在前、故障在后（冻结时就是这么排的），"全部"里两段中间插一条分隔
const shownRows = computed(() => {
  const rs = rows.value.filter((r) => view.value === 'all' || (view.value === 'fault') === isFaultLevel(r.a))
  const i = rs.findIndex((r) => isFaultLevel(r.a))
  if (view.value !== 'all' || i <= 0) return rs
  const n = rs.length - i
  return [...rs.slice(0, i), { id: 'sep', sep: true, n }, ...rs.slice(i)]
})

const mineName = computed(() => (props.code ? props.mines.find((m) => m.code === props.code)?.name || '' : ''))
const title = computed(() => (props.code ? `${mineName.value} · 进行中` : '实时报警 · 进行中'))
const footText = computed(() => (props.code ? '仅显示当前进行中 · 点击任意一条直查报警曲线' : '仅显示当前进行中 · 点行定位该矿 · 点“查曲线”看趋势') + (props.code ? '' : props.partial === 'empty' ? '（不含未载入片区）' : props.partial === 'stale' ? '（含滞后数据）' : ''))

const liveSeconds = (a) => Math.max(0, Math.round((serverNow(now.value) - parseTime(a.start)) / 1000)) // 按后端的钟（第十二轮 #26），连不上时停住（第十三轮 #9）
// 第二行右边：模拟量写报警值，都写几点开始；反复第几次、读数已经下来了
const basis = (a) => [limitText(a), startText(a), repeatText(a), backText(a)].filter(Boolean).join(' · ')
// 没了的行：已结束的列表里找得到就写几点恢复。几种类型合成一行的（超限后接着馈电异常，行的 id 是超限那条），按同一测点、时间套得上找。
// 平台判的不是读数恢复才结束的（矿离线、测点断线等），写明，不写"恢复"；测点被删了的在 mines[].gasRemoved 里
function goneText({ id, a }) {
  const done = props.alarms.filter((x) => !x.ongoing && x.end)
  const e = done.find((x) => rootId(x) === id)
    || done.find((x) => sensorOf(x.id) && sensorOf(x.id) === sensorOf(a.id) && x.level === a.level && x.firstStart <= a.start && x.end >= a.start)
  if (e) return `${notRecovered(e)?.text || '已恢复'} · ${hhmmss(e.end)}`
  const rm = (props.mines.find((m) => m.code === a.mineCode)?.gasRemoved || []).find((x) => rootId(x.alarm) === id || (sensorOf(a.id) && sensorOf(x.alarm.id) === sensorOf(a.id)))
  return rm ? `测点失效 · ${hhmmss(rm.removedAt)}` : '已结束'
}

// 点一行：单矿浮框已在看这个矿，直接打开该测点曲线；全集团浮框定位到这个矿（钉住的不关，悬停弹出的关掉让出地图）
const hit = ref(null)
let hitTimer
function pick(r) {
  if (props.code) {
    openCurve(r)
    return
  }
  hit.value = r.id
  clearTimeout(hitTimer)
  hitTimer = setTimeout(() => (hit.value = null), 300)
  emit('select', r.a.mineCode)
}
function openCurve(r) {
  if (!r?.a) return
  emit('open-history', r.a)
}

// 鼠标在浮框上：横幅来了、走了都先不挪（挪了鼠标底下的行就换了，Edge 里试出来会点错），等鼠标离开再让；这期间横幅暂时压住浮框的标题栏
const over = ref(false)
const shift = ref(props.banner)
watch([() => props.banner, over], ([b, o]) => { if (!o) shift.value = b })
function onEnter() {
  over.value = true
  emit('enter')
}
function onLeave() {
  over.value = false
  emit('leave')
}

// ---- 位置（1920×1080 逻辑像素；整页外面套了 scale，不读屏幕坐标） ----
const K = inject('popK', { value: 1 }).value // 顶栏"放大 开"：整个浮框放大几倍，位置和最高多少都按放大后的算（拨开关时浮框会先关掉，打开那一刻读一次就行）
const W = 520 * K
const box = ref(null)
const h = ref(200)
const measure = () => { if (box.value && box.value.offsetHeight) h.value = box.value.offsetHeight }
const pos = computed(() => (K > 1 ? posBig() : posNormal()))
// 放大后一般放不进矿点左右两边：左右、上、下挨个试，都放不下才压着矿点。底边可以伸到传感器板块上面
function posBig() {
  const H = h.value * K
  const [x0, x1, y0, y1] = [430, 1470, shift.value ? 248 : 194, 1050]
  const at = (left, top, maxH, origin = '0 0') => ({ left: left + 'px', top: top + 'px', maxHeight: Math.floor(maxH / K) + 'px', transform: `scale(${K})`, transformOrigin: origin })
  if (props.src === 'patrol') return { left: '432px', bottom: '184px', maxHeight: Math.floor((1080 - 184 - y0) / K) + 'px', transform: `scale(${K})`, transformOrigin: '0 100%' }
  if (props.src === 'map' && props.at) {
    const [x, y] = props.at
    const cx = Math.min(x1 - W, Math.max(x0, x - W / 2))
    const sideTop = Math.min(y1 - H, Math.max(y0, y - 60))
    if (x + 30 + W <= x1) return at(x + 30, sideTop, y1 - y0)
    if (x - 30 - W >= x0) return at(x - 30 - W, sideTop, y1 - y0)
    if (y - 36 - H >= y0) return at(cx, y - 36 - H, y1 - y0)
    if (y + 60 + H <= y1) return at(cx, y + 60, y1 - y0)
    return at(cx, sideTop, y1 - y0)
  }
  return at(1480 - W, y0, y1 - y0)
}
function posNormal() {
  // 巡视卡：贴左翼右边往右弹，底边 896（传感器板块顶边 906 上面）
  if (props.src === 'patrol') return { left: '420px', bottom: '184px', maxHeight: '540px' }
  // 地图：矿点在左半边往右弹、右半边往左弹，限在两翼之间、横幅下面、传感器板块上面
  if (props.src === 'map' && props.at) {
    const [x, y] = props.at
    const left = Math.min(1470 - W, Math.max(430, x < 960 ? x + 24 : x - 24 - W))
    const top = Math.min(896 - h.value, Math.max(248, y - 60))
    return { left: left + 'px', top: top + 'px', maxHeight: '540px' }
  }
  // 右上实时报警、顶部"当前报警"：贴右翼左边往左弹（右边 1480），顶边在 KPI 副行下面；横幅在时往下让，底边都是 874
  return { left: 1480 - W + 'px', top: (shift.value ? 248 : 194) + 'px', maxHeight: (shift.value ? 626 : 680) + 'px' }
}

// 列表没滚到底：底下加一道渐隐，看得出还能往下滚
const list = ref(null)
const more = ref(false)
function checkMore() {
  const el = list.value
  more.value = !!el && el.scrollTop + el.clientHeight < el.scrollHeight - 2
}
onMounted(() => { measure(); checkMore() })
onUpdated(() => { measure(); checkMore() })
onBeforeUnmount(() => { clearTimeout(riseTimer); clearTimeout(clearTimer); clearTimeout(hitTimer) })
</script>

<style scoped>
/* 「细边色条」：深蓝毛玻璃 + 1px 细边 + 左侧 3px 状态色条（低功耗模式不做毛玻璃） */
.apop {
  --c: #ff3d57;
  position: absolute;
  width: 520px;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  pointer-events: auto;
  background: rgba(6, 18, 38, 0.94);
  border: 1px solid rgba(110, 200, 255, 0.35);
  border-left: 3px solid var(--c);
  border-radius: 2px;
  box-shadow: 0 12px 32px rgba(0, 4, 12, 0.68);
  backdrop-filter: blur(10px);
  color: #b4c9de;
  font-size: 13px;
  transition: top 0.25s ease-out, max-height 0.25s ease-out;
}
.apop.lite { backdrop-filter: none; background: rgba(6, 18, 38, 0.97); }
.apop.faultonly { --c: #ff9a2e; }
/* 透明过渡区：从触发的地方挪过来，中间那几像素不算离开 */
/* 类名带 src- 前缀：根元素也吃 LayoutA 的样式，直接叫 map / kpi 会撞上那边的 .map { inset: 0 }、.kpi { top… } */
.apop.src-feed::after, .apop.src-kpi::after, .apop.src-patrol::after { content: ''; position: absolute; top: 0; bottom: 0; width: 12px; }
.apop.src-feed::after, .apop.src-kpi::after { right: -13px; }
.apop.src-patrol::after { left: -15px; }
/* 巡视卡的摘要行（y 902～930）比浮框底边（896）低：左下再补一块过渡区，从摘要行往右上挪进浮框不断 */
.apop.src-patrol::before { content: ''; position: absolute; left: -27px; bottom: -37px; width: 70px; height: 37px; }

.hd { flex: none; display: flex; align-items: center; gap: 8px; height: 44px; padding: 0 8px 0 14px; border-bottom: 1px solid rgba(120, 170, 230, 0.14); }
.hd .t { flex: 1; min-width: 0; font-family: var(--title); font-size: 17px; letter-spacing: 1px; color: #eaf6ff; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.tabs { display: flex; gap: 4px; }
.tabs button, .ic { font: inherit; cursor: pointer; border-radius: 2px; }
.tabs button { height: 24px; padding: 0 8px; font-size: 13px; color: #9db4cc; background: rgba(120, 170, 230, 0.06); border: 1px solid rgba(120, 170, 230, 0.2); }
.tabs button b { font-family: var(--num); font-size: 14px; font-weight: 600; color: #dcecfb; }
.tabs button.on { color: #dff8ff; background: rgba(79, 216, 255, 0.2); border-color: #4fd8ff; }
.tabs button:hover { color: #dff8ff; }
.ic { width: 26px; height: 26px; display: grid; place-items: center; padding: 0; color: #8fb0d2; background: none; border: 1px solid transparent; }
.ic:hover { color: #dff8ff; border-color: rgba(120, 170, 230, 0.3); }
.ic svg { width: 15px; height: 15px; fill: none; stroke: currentColor; stroke-width: 1.4; stroke-linecap: round; stroke-linejoin: round; }
.ic.pin.on { color: #4fd8ff; border-color: rgba(79, 216, 255, 0.5); background: rgba(79, 216, 255, 0.12); }
.ic.x { font-size: 20px; line-height: 1; }

.news {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 30px;
  margin: 6px 8px 0;
  padding: 0 10px;
  font: inherit;
  font-size: 13px;
  color: #ffd6dc;
  text-align: left;
  cursor: pointer;
  background: rgba(255, 61, 87, 0.24);
  border: 1px solid rgba(255, 61, 87, 0.6);
  border-radius: 2px;
}
.news:hover { background: rgba(255, 61, 87, 0.34); }
.news.calm { color: #b9d3ec; background: rgba(120, 170, 230, 0.1); border-color: rgba(120, 170, 230, 0.35); }
.news .num { font-family: var(--num); font-size: 15px; }
.news .gas { padding: 0 6px; line-height: 18px; font-size: 12px; color: #fff; background: #ff3d57; border-radius: 2px; }

.clear { padding: 22px 14px; font-size: 14px; color: #9fe9ff; }
.lw { position: relative; flex: 1 1 auto; min-height: 0; display: flex; flex-direction: column; }
.list { flex: 1 1 auto; min-height: 0; overflow-y: auto; overscroll-behavior: contain; scrollbar-width: thin; scrollbar-color: rgba(120, 185, 245, 0.35) transparent; }
.list::-webkit-scrollbar { width: 5px; }
.list::-webkit-scrollbar-thumb { background: rgba(120, 185, 245, 0.35); border-radius: 3px; }
.fade { position: absolute; left: 0; right: 6px; bottom: 0; height: 24px; pointer-events: none; background: linear-gradient(180deg, rgba(6, 18, 38, 0), rgba(6, 18, 38, 0.95)); }

.sep { height: 24px; line-height: 24px; padding-left: 13px; font-size: 12px; color: #ffc47e; letter-spacing: 1px; border-bottom: 1px solid rgba(255, 154, 46, 0.28); }
.row {
  --rc: #ff3d57;
  position: relative;
  box-sizing: border-box;
  height: 60px;
  padding: 8px 12px 8px 13px;
  cursor: pointer;
  background: rgba(255, 61, 87, 0.06);
  border-bottom: 1px solid rgba(120, 170, 230, 0.1);
  transition: background 0.3s;
}
.row::before { content: ''; position: absolute; left: 0; top: 0; bottom: 0; width: 3px; background: var(--rc); }
.row.derived::before { background: repeating-linear-gradient(180deg, var(--rc) 0 5px, transparent 5px 9px); }
.row.gas { background: rgba(255, 61, 87, 0.16); }
.row.fault { --rc: #ff9a2e; background: rgba(255, 154, 46, 0.06); }
.row:hover { filter: brightness(1.2); }
.row.hit { background: rgba(34, 228, 255, 0.22); }
.row.gone { --rc: #5d6d86; opacity: 0.62; background: rgba(120, 136, 160, 0.05); }
.l1, .l2 { display: flex; align-items: center; gap: 8px; white-space: nowrap; }
.l1 { height: 22px; }
.l2 { height: 19px; margin-top: 3px; align-items: baseline; }
.chip { flex: none; padding: 0 6px; font-size: 13px; line-height: 18px; color: #ffb3bd; background: rgba(255, 61, 87, 0.2); border: 1px solid rgba(255, 61, 87, 0.5); border-radius: 2px; }
.fault .chip { color: #ffc47e; background: rgba(255, 154, 46, 0.18); border-color: rgba(255, 154, 46, 0.5); }
.gone .chip { color: #aab6c8; background: rgba(120, 136, 160, 0.14); border-color: rgba(120, 136, 160, 0.4); }
.m { flex: none; font-size: 14px; font-weight: 600; color: #f4faff; }
.gap { flex: 1; min-width: 0; }
.v { flex: none; font-family: var(--num); font-size: 16px; font-weight: 600; color: #ff6b7f; font-variant-numeric: tabular-nums; padding: 0 3px; border-radius: 2px; }
.fault .v { color: #ffb066; }
.gone .v { color: #aab6c8; }
.v.up { animation: up 0.4s ease-out; }
@keyframes up { from { background: rgba(255, 61, 87, 0.28); } }
.d { flex: none; min-width: 64px; text-align: right; font-size: 13px; color: #d6c2c6; }
.d.num { font-family: var(--num); font-variant-numeric: tabular-nums; }
.fault .d { color: #d2bfa8; }
.gone .d { color: #aab6c8; }
.cv-btn {
  flex: none;
  padding: 0 7px;
  font-family: inherit;
  font-size: 11.5px;
  line-height: 18px;
  color: #9fe9ff;
  background: rgba(34, 228, 255, 0.14);
  border: 1px solid rgba(79, 216, 255, 0.45);
  border-radius: 2px;
  cursor: pointer;
  opacity: 0.85;
  transition: opacity 0.15s, background 0.15s, color 0.15s, border-color 0.15s;
}
.row:hover .cv-btn, .cv-btn:hover { opacity: 1; color: #fff; background: rgba(34, 228, 255, 0.28); border-color: #6df2ff; }
.addr { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; font-size: 13px; color: #cfe6ff; }
.basis { flex: none; font-size: 12px; color: #7f9cbd; }

.ft { flex: none; display: flex; justify-content: space-between; align-items: center; height: 36px; padding: 0 12px 0 14px; font-size: 12px; color: #7f9cbd; border-top: 1px solid rgba(120, 170, 230, 0.12); }
.ft .num { font-family: var(--num); font-size: 14px; color: #b9d3ec; }
</style>
