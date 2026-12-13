<template>
  <section class="points">
    <div class="tools">
      <button class="return" @click="$emit('back')"><svg viewBox="0 0 24 24"><path d="m14 5-7 7 7 7"/></svg>{{ mine.name }}概览</button>
      <h2>全矿测点</h2>
      <span class="stamp">{{ mock ? '模拟明细 · ' : '' }}{{ snapshot?.updateTime?.slice(11) }}</span>
      <label class="search">
        <svg viewBox="0 0 24 24"><circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/></svg>
        <input v-model="query" type="search" aria-label="搜索测点" placeholder="位置、编码或分站" />
      </label>
    </div>
    <p v-if="message" class="notice" role="status">{{ message }} <button v-if="failure" @click="load">重新读取</button></p>
    <StationStrip v-if="snapshot?.points" :stations="snapshot.stations" :selected="station" :frozen="!!frozen" @select="station = $event" />
    <div v-if="snapshot?.points" class="point-grid">
      <div class="types">
        <button :aria-pressed="!kind" @click="kind = ''"><span>全部类型</span><b>{{ points.length }}</b></button>
        <button v-for="g in groups" :key="g.key" :aria-pressed="kind === g.key" @click="kind = g.key">
          <SensorIcon v-if="g.kind" :kind="g.kind" /><i v-else />
          <span :title="g.name">{{ g.name }}</span><b>{{ g.count }}</b>
        </button>
      </div>
      <div class="list">
        <div class="filters">
          <button v-for="f in filters" :key="f.key" :aria-pressed="status === f.key" @click="status = f.key">{{ f.label }}</button>
          <span>共 {{ rows.length }} 个测点</span>
        </div>
        <div class="table" :class="{ frozen }">
          <div class="tr th"><span>位置 / 测点编码</span><span>类型</span><span>{{ frozen ? '上次读数' : '实时值' }}</span><span>状态</span><span>报警值</span><span>采集时间</span><span>曲线</span></div>
          <div v-for="p in visible" :key="p.code" class="tr point" role="button" tabindex="0" @click="$emit('history',p)" @keydown.space.prevent="$emit('history',p)" @keydown.enter="$emit('history',p)" :class="p.level">
            <div :title="`${p.address || '位置未提供'} · ${p.code} · 分站 ${p.station || '未提供'}`">
              <span>{{ p.address || '位置未提供' }}</span><small>{{ p.code }}</small>
            </div>
            <span :title="p.type">{{ p.name }}</span>
            <strong v-if="!p.unavailable && p.value != null">{{ p.value }} <em>{{ unitText(p.unit) }}</em></strong>
            <strong v-else>{{ p.unavailable ? '—' : p.text || '—' }}</strong>
            <div class="state" :class="p.level || (p.unavailable ? 'missing' : p.calibrationWindow ? 'cal' : '')">
              {{ p.event || p.unavailable || (p.calibrationWindow ? '标校时段' : '有数据') }}
              <small v-if="p.event && p.unavailable && p.unavailable !== p.event">{{ p.unavailable }}</small>
            </div>
            <span :title="p.cutoffMax ? `断电值 ${p.cutoffMax} ${unitText(p.unit)}` : ''">{{ pointLimit(p) }}</span>
            <time :title="p.valueTime">{{ p.valueTime?.slice(11) || '—' }}<small v-if="p.valueTime && p.valueTime.slice(0,10) !== snapshot.updateTime?.slice(0,10)">{{ p.valueTime.slice(0,10) }}</small></time>
            <svg class="trace" viewBox="0 0 24 24" aria-hidden="true"><path d="M1 13h5l4-9 4 16 4-9h5"/></svg>
          </div>
          <p v-if="!rows.length" class="none">{{ points.length ? '没有符合条件的测点' : '该矿暂无有效测点' }}</p>
        </div>
        <footer>
          <span>报警值：↑ 上限 · ↓ 下限</span>
          <button :disabled="page === 1" @click="page--">上一页</button>
          <span>{{ page }} / {{ pages }}</span>
          <button :disabled="page >= pages" @click="page++">下一页</button>
        </footer>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { AuthLost, fetchPoints } from '../../api'
import { pointGroups, pointRows, pointLimit } from '../../utils/points'
import { unitText } from '../../utils/alarmText'
import { partState } from '../../composables/useDataHealth'
import { parseTime } from '../../utils/format'
import SensorIcon from './SensorIcon.vue'
import StationStrip from './StationStrip.vue'

const props = defineProps({
  mine: { type: Object, required: true }, data: { type: Object, required: true },
  mock: Boolean, paused: Boolean, link: Object, initialKind: { type: String, default: '' },
})
const emit = defineEmits(['back', 'lost', 'history'])
const snapshot = shallowRef(null)
const failure = ref(false)
// 组件按矿编码挂载；只在首页成功更新时补一次同矿明细，离开即撤销。
let request
async function load() {
  if (request || props.paused) return
  const controller = new AbortController()
  request = controller
  const timer = setTimeout(() => controller.abort(), 8500)
  try {
    const result = await fetchPoints(props.mock, props.mine, props.data, controller.signal)
    if (request !== controller) return
    snapshot.value = result
    failure.value = false
  } catch (e) {
    if (request !== controller) return
    if (e instanceof AuthLost) emit('lost', e.code)
    snapshot.value = null
    failure.value = true
  } finally {
    clearTimeout(timer)
    request = null
  }
}
onMounted(load)
watch(() => [props.data, props.paused], load)
onBeforeUnmount(() => { request?.abort(); request = null })
const unhealthy = part => !props.mock && partState(part, parseTime(props.data.serverTime), Infinity) !== 'ok'
const frozen = computed(() => props.link || props.mine.dq?.rtFrozen || unhealthy(snapshot.value?.realtime))
const message = computed(() => {
  if (failure.value) return '测点获取失败，等待下次刷新'
  if (!snapshot.value) return '正在读取测点…'
  if (!snapshot.value.points) return '实时数据尚未载入'
  if (frozen.value) return '实时数据未更新，以下为上次快照'
  if (snapshot.value.offline) return '矿井离线，当前读数不可用'
  if (props.mine.dq?.alFrozen || unhealthy(snapshot.value.alarms)) return '报警数据未更新，事件状态待确认'
  return ''
})
const points = computed(() => snapshot.value?.points || [])
const groups = computed(() => pointGroups(points.value))
const station = ref('')
watch(snapshot, s => {
  if (!s?.stations?.some(row => row.code === station.value)) station.value = ''
})
const kind = ref(props.initialKind)
const query = ref('')
const status = ref('')
const filters = [{ key: '', label: '全部状态' }, { key: 'event', label: '报警与故障' }, { key: 'missing', label: '读数不可用' }, { key: 'cal', label: '标校时段' }]
const rows = computed(() => pointRows(points.value, kind.value, status.value, query.value, station.value))
const page = ref(1)
const size = 10
const pages = computed(() => Math.max(1, Math.ceil(rows.value.length / size)))
watch([kind, status, query, station], () => { page.value = 1 })
watch(pages, n => { page.value = Math.min(n, page.value) })
const visible = computed(() => rows.value.slice((page.value - 1) * size, page.value * size))
</script>

<style scoped>
.points, .list { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
.points { font-size: 18px; }
.tools, .filters, footer, button, .search { display: flex; align-items: center; }
.tools { min-height: 50px; padding-bottom: 13px; border-bottom: 1px solid #17304b; gap: 20px; }
button { cursor: pointer; font: inherit; color: #afc9e5; border: 0; background: none; }
button:hover:not(:disabled) { background: #112940; color: white; }
button:focus-visible, input:focus-visible { outline: 1px solid var(--cyan); }
button:disabled { opacity: .4; cursor: default; }
.return { color: #78dfff; height: 40px; padding: 0 14px; border-right: 1px solid #2b4a69; }
h2 { margin: 0; font: 400 30px var(--title); color: #edf8ff; letter-spacing: 2px; }
.stamp, footer, .filters span { color: #8faccb; font-size: 16px; }
.search { margin-left: auto; border: 1px solid #275272; background: #081a30; padding: 0 10px; }
.search svg { width: 20px; fill: none; stroke: #72d6f9; stroke-width: 2; }
input { font: inherit; color: #daf2ff; background: none; border: 0; height: 38px; padding: 0 8px; width: 250px; }
input::placeholder { color: #86a5c4; }
.notice { display:flex; align-items:center; gap:16px; color: var(--data-light); margin: 8px 0 0; }
.point-grid { flex: 1; min-height: 0; display: grid; grid-template-columns: 216px 1fr; gap: 28px; margin-top: 8px; }
.types, .table { overflow-y: auto; scrollbar-color: #285173 transparent; scrollbar-width: thin; }
.types { background: linear-gradient(155deg, #071b33, #05112166); }
.types button { width: 100%; height: 55px; padding: 0 14px; gap: 9px; }
.types span, .tr span { white-space: nowrap; text-overflow: ellipsis; overflow: hidden; display: block; }
.types button:first-child { font-size: 19px; }
.types svg, .types i { width: 27px; flex: none; color: #80ceeb; }
.types i { width: 6px; height: 6px; margin: 0 10px; background: #37617e; transform: rotate(45deg); }
.types b { margin-left: auto; font: 500 21px var(--num); }
.types [aria-pressed=true] { background: linear-gradient(90deg, #135076bb, #0b345144); color: #92f0ff; box-shadow: inset 3px 0 #48e6fb; }
.filters { height: 50px; gap: 10px; flex: none; }
.filters span, footer button:first-of-type { margin-left: auto; }
.filters button, footer button { height: 37px; padding: 0 14px; }
.filters [aria-pressed=true] { color: #78e9ff; box-shadow: inset 0 -2px #54dafb; }
.tr { display: grid; grid-template-columns: minmax(0, 1fr) 112px 121px 118px 99px 95px 38px; align-items: center; gap: 7px; padding: 0 10px; }
.th { position: sticky; top: 0; z-index: 1; height: 39px; color: #91b2d1; background: #0b1c33; font-size: 16px; }
.table { flex: 1; min-height: 0; }
.frozen { opacity: .68; }
.point { cursor:pointer; height: 59px; border-bottom: 1px solid #142841; }
.point:focus-visible,.point:hover { background: #10243c; }
.tr > div { min-width: 0; }
.tr small { display: block; color: #839fbd; font: 16px/1.35 var(--num); letter-spacing: .4px; }
.tr time { font: 20px var(--num); color: #adc6df; }
strong { font: 600 26px var(--num), var(--cn); color: #effaff; }
em { color: #a0bdd6; font: 15px var(--cn); }
.state { color: #66d8de; }.state.missing { color: #acbbcf; }.state.cal { color: #9aafff; }
.alarm strong, .state.alarm { color: #ff7082; }.fault strong, .state.fault, .state.warn { color: #ffbd6a; }
footer { height: 46px; gap: 12px; border-top: 1px solid #1a3654; }
.none { text-align: center; margin-top: 95px; color: #97b4d2; }
.return svg,.trace { width:21px; height:21px; stroke:currentColor; stroke-width:1.7; fill:none; }
.trace { justify-self:center; color:#659ec1; }
.point:hover .trace,.point:focus-visible .trace { color:var(--ice); }
.point.alarm { background:linear-gradient(90deg,#511a302e,transparent); }
.point.alarm:hover { background:#291b30; }
.state { font-size:17px; }
.state::before { content:''; display:inline-block; width:6px; height:6px; border-radius:50%; background:currentColor; margin:0 9px 3px 0; }
.search:focus-within { border-color:var(--ice); }
.types button { height:57px; }
.types b { font-size:24px; }
</style>
