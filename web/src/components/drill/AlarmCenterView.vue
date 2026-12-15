<template>
  <div class="ac-view">
    <!-- 顶部昨日安全简报摘要横条（可折叠，一键展开完整简报） -->
    <div v-if="latestBrief && !briefHidden" class="brief-bar">
      <span class="st-pill cyan">{{ latestBrief.reportDate }} 每日简报</span>
      <span class="bb-ttl">{{ latestBrief.headline }}</span>
      <span class="bb-ov">{{ latestBrief.overview }}</span>
      <button type="button" class="bb-go" @click="$emit('open-brief')">展开完整简报 ›</button>
      <button type="button" class="bb-x" title="收起横条" @click="briefHidden = true">×</button>
    </div>

    <!-- 4 张核心 KPI + 视图切换 + 导出 Excel -->
    <section class="ac-top">
      <div class="kpi-strip">
        <div class="ac-kpi hud-panel stagger-item" style="--si:0">
          <div class="ak-k">报警总数 <span class="ak-tag">{{ summary?.rawMode ? '原始记录' : '已合并降噪' }}</span></div>
          <div class="ak-v num">{{ summary?.alarmCount ?? '—' }}<small>次</small></div>
          <div class="ak-s">
            <template v-if="summary && !summary.rawMode">矿上原始上报 <b class="num">{{ summary.alarmRawCount }}</b> 条</template>
            <template v-else>含 3 分钟内反复报与单机切换</template>
          </div>
        </div>
        <div class="ac-kpi hud-panel stagger-item" :class="{ hot: (summary?.ongoingCount ?? 0) > 0 }" style="--si:1">
          <div class="ak-k">当前进行中</div>
          <div class="ak-v num">{{ summary?.ongoingCount ?? '—' }}<small>条</small></div>
          <div class="ak-s">缺结束时间 <b class="num">{{ summary?.unclosedCount ?? 0 }}</b> 条（未计入进行中）</div>
        </div>
        <div class="ac-kpi hud-panel stagger-item" style="--si:2">
          <div class="ak-k">设备故障</div>
          <div class="ak-v num org">{{ summary?.faultCount ?? '—' }}<small>次</small></div>
          <div class="ak-s">同期例行标校 <b class="num">{{ summary?.calibrateCount ?? 0 }}</b> 次</div>
        </div>
        <div class="ac-kpi hud-panel stagger-item" style="--si:3">
          <div class="ak-k">平均处置时长</div>
          <div class="ak-v num cyan">{{ summary?.avgDurationSeconds != null ? duration(summary.avgDurationSeconds) : '—' }}</div>
          <div class="ak-s">仅统计已恢复报警</div>
        </div>
      </div>

      <div class="ac-actions">
        <SegmentedBar
          v-model="activeTab"
          :items="[
            { value: 'list', label: '报警明细', count: total },
            { value: 'analytics', label: '统计分析 (2×2)' },
          ]"
        />
        <button type="button" class="tac-btn primary" :disabled="exporting || !total" @click="exportExcel">
          {{ exporting ? '正在生成 Excel…' : '导出 Excel' }}
        </button>
      </div>
    </section>

    <!-- 6 维筛选栏 + 双口径开关 -->
    <section class="filter-bar hud-panel">
      <div class="f-row">
        <TacticalSelect
          v-model="scopeKey"
          prefix="范围"
          :options="scopeOptions"
          pop-width="180px"
          @change="onFilterChange"
        />

        <div class="lv-pills">
          <button
            v-for="lv in LEVEL_OPTIONS"
            :key="lv.value"
            type="button"
            class="lv-btn"
            :class="[lv.value, { active: level === lv.value }]"
            @click="level = lv.value; onFilterChange()"
          >
            {{ lv.label }}
          </button>
        </div>

        <TacticalSelect
          v-model="sensorType"
          prefix="传感器"
          :options="SENSOR_OPTIONS"
          pop-width="150px"
          @change="onFilterChange"
        />

        <SegmentedBar
          v-model="timePreset"
          size="sm"
          :items="[
            { value: '24h', label: '近24h' },
            { value: '7d', label: '近7天' },
            { value: '30d', label: '近30天' },
            { value: 'custom', label: '自定义' },
          ]"
          @update:model-value="onTimePreset"
        />

        <TacticalSelect
          v-model="status"
          prefix="状态"
          :options="STATUS_OPTIONS"
          pop-width="150px"
          @change="onFilterChange"
        />

        <input
          v-model.trim="keyword"
          type="text"
          class="tac-input kw-inp"
          placeholder="搜索矿名 / 位置 / 原因..."
          @keyup.enter="onFilterChange"
        />

        <ToggleSwitch
          v-model="rawMode"
          label="显示原始记录"
          tone="amber"
          title="默认关闭：自动合并 3 分钟内反复报警，并滤掉备机正常运行的单台风机切换；开启后显示矿上原始上报的全部记录"
          @update:model-value="onFilterChange"
        />

        <button type="button" class="tac-btn" @click="onFilterChange">刷新</button>
        <button
          v-if="hasActiveFilter"
          type="button"
          class="tac-btn reset-btn"
          title="恢复默认筛选（全部授权矿井 · 报警 · 全部传感器 · 近 24h）"
          @click="resetFilters"
        >
          重置筛选
        </button>
      </div>

      <div v-if="timePreset === 'custom'" class="custom-bar">
        <span class="cb-lbl">自定义时间窗（最长 90 天）：</span>
        <input v-model="customFrom" type="datetime-local" class="tac-input dt-inp" />
        <span class="cb-sep">至</span>
        <input v-model="customTo" type="datetime-local" class="tac-input dt-inp" />
        <button type="button" class="tac-btn primary" @click="applyCustomRange">应用查询</button>
      </div>
    </section>

    <!-- 错误提示 -->
    <div v-if="error" class="ac-err hud-panel">
      <EmptyState :title="error" sub="可调整时间跨度或筛选项后重试" />
      <button type="button" class="tac-btn primary" @click="loadAlarms">重试</button>
    </div>

    <!-- ==================== 页签 1：报警明细表格 ==================== -->
    <section v-else-if="activeTab === 'list'" class="list-panel hud-panel">
      <div class="al-head">
        <span>状态 / 级别</span>
        <span>矿井</span>
        <span>报警类型 · 传感器</span>
        <span>安装位置与矿报说明</span>
        <span class="r">峰值 / 限值</span>
        <span>起止时间</span>
        <span class="r">历时</span>
        <span class="r">操作</span>
      </div>

      <div v-if="loading && !items.length" class="list-skel">
        <div v-for="n in 8" :key="n" class="hud-skel" style="height:40px;margin-bottom:6px" />
      </div>
      <div v-else class="al-body deck-scroll">
        <EmptyState v-if="!items.length" kind="calm" title="当前筛选条件下无匹配报警记录" sub="可切换级别、状态或扩大时间范围查询" />
        <template v-for="r in items" :key="r.key">
          <div
            class="al-row"
            :class="[r.level?.toLowerCase(), { ongoing: r.ongoing, expanded: expandedKey === r.key }]"
            @click="toggleExpand(r.key)"
          >
            <span class="c-st">
              <i v-if="r.ongoing" class="live-dot" />
              <span class="st-pill" :class="levelCls(r.level)">{{ levelLabel(r.level) }}</span>
              <span v-if="r.carried" class="tag-mini cyan" title="所选时间之前就已开始，至今仍在进行">延续至今</span>
              <span v-if="r.missingEnd" class="tag-mini org" title="历史记录一直没收到结束时间，不计入当前进行中与平均时长">缺结束时间</span>
            </span>

            <span>
              <button type="button" class="mine-lnk" @click.stop="$emit('open-mine', r.mine, r.mineName)">{{ r.mineName }}</button>
            </span>

            <span class="c-tp">
              <b class="tp-name">{{ r.typeName }}</b>
              <span class="st-name">{{ r.sensorTypeName }}</span>
              <span v-if="r.source === 'PAIR_LOCAL_FAN' || r.source === 'PAIR_MAIN_FAN'" class="st-pill alarm sm-p">主备同停</span>
              <span v-else-if="r.unreported" class="st-pill alarm dashed sm-p">{{ r.source === 'STAT' ? '统计' : '实时值' }}</span>
              <span v-if="r.repeatCount > 1" class="tag-mini cyan num">反复{{ r.repeatCount }}次</span>
            </span>

            <span class="c-addr">
              <span class="ad-txt" :title="r.address">{{ r.address }}</span>
              <span v-if="r.report && (r.report.reason || r.report.handle)" class="rep-chip" title="点击展开矿上填报原因与处置措施">
                矿报 ›
              </span>
            </span>

            <span class="c-val r num">
              <template v-if="r.value != null">
                <b>{{ r.value }}</b><small>{{ unitClean(r.unit) }}</small>
                <span v-if="r.alarmValue > 0" class="lm"> / {{ r.alarmValue }}</span>
              </template>
              <template v-else><i class="dim">—</i></template>
            </span>

            <span class="c-tm num">
              <span>{{ shortDt(r.start) }}</span>
              <span class="tm-e">→ {{ r.ongoing ? '进行中' : r.ended ? shortClock(r.end) : '缺结束时间' }}</span>
            </span>

            <span class="c-dur r num">{{ r.durationSeconds != null ? duration(r.durationSeconds) : '—' }}</span>

            <span class="r">
              <button type="button" class="curve-link" @click.stop="openCurve(r)">查曲线 ›</button>
            </span>
          </div>

          <!-- 展开的矿上填报原因 / 处置措施抽屉 -->
          <div v-if="expandedKey === r.key" class="al-drawer">
            <div class="dr-meta num">
              <span>测点编号：<b>{{ r.sensor }}</b></span>
              <span>首次触发：<b>{{ r.firstStart || r.start }}</b></span>
              <span>结束时间：<b>{{ r.end || (r.ongoing ? '持续进行中' : '未收到结束') }}</b></span>
              <span v-if="r.companions?.length">伴随触发：<b>{{ r.companions.join(' / ') }}</b></span>
            </div>
            <div v-if="r.report && (r.report.reason || r.report.handle)" class="dr-rep">
              <div><i class="dk">矿报原因</i>{{ r.report.reason || '—' }}</div>
              <div><i class="dk">处置措施</i>{{ r.report.handle || '—' }}</div>
              <div class="dr-who">填报人：{{ r.report.addPeople || '—' }} · 填报时间：{{ r.report.addTime || '—' }}</div>
            </div>
            <div v-else class="dr-empty">矿上暂未在安全监控系统中填报该条报警的原因与处置说明</div>
          </div>
        </template>
      </div>

      <!-- 底部分页条 -->
      <div class="al-foot">
        <span class="ft-info num">
          共 <b>{{ total }}</b> 条记录 · 当前显示第 <b>{{ page }}</b> / <b>{{ totalPages }}</b> 页
        </span>
        <div class="ft-pager">
          <button type="button" class="tac-btn" style="height:26px" :disabled="page <= 1" @click="goPage(page - 1)">上一页</button>
          <button type="button" class="tac-btn" style="height:26px" :disabled="page >= totalPages" @click="goPage(page + 1)">下一页</button>
        </div>
      </div>
    </section>

    <!-- ==================== 页签 2：2×2 统计分析面板 ==================== -->
    <section v-else class="ana-grid">
      <div class="ana-card hud-panel stagger-item" style="--si:0">
        <div class="sec-hd">
          <div class="ttl">报警与故障时序趋势</div>
          <span class="sub">{{ analytics?.granularity === 'hour' ? '按小时汇总 · 点击柱体看明细' : '按自然日汇总 · 点击柱体看明细' }}</span>
        </div>
        <div ref="trendEl" class="ana-chart clickable" />
      </div>

      <div class="ana-card hud-panel stagger-item" style="--si:1">
        <div class="sec-hd">
          <div class="ttl">各矿报警 / 故障 / 标校三色构成</div>
          <span class="sub">{{ scopeKey.startsWith('mine:') ? '再点当前柱体恢复全矿' : '点击柱体筛选单矿 · 再点恢复' }}</span>
        </div>
        <div ref="mineEl" class="ana-chart clickable" />
      </div>

      <div class="ana-card hud-panel stagger-item" style="--si:2">
        <div class="sec-hd">
          <div class="ttl">报警类型 × 传感器 Top 10</div>
          <span class="sub">按本时段报警频次降序 · 点击看明细</span>
        </div>
        <div ref="catEl" class="ana-chart clickable" />
      </div>

      <div class="ana-card hud-panel stagger-item" style="--si:3">
        <div class="sec-hd">
          <div class="ttl">高频报警测点 Top 10</div>
          <span class="sub">点击任意行直查近 7 天历史曲线</span>
        </div>
        <div class="top-sensors deck-scroll">
          <EmptyState v-if="!analytics?.topSensors?.length" kind="calm" compact title="本时段暂无高频报警测点" />
          <button
            v-for="(s, idx) in (analytics?.topSensors || [])"
            :key="s.sensor"
            type="button"
            class="ts-row"
            @click="openTopSensor(s)"
          >
            <span class="ts-rk num" :class="{ top: idx < 3 }">{{ idx + 1 }}</span>
            <span class="ts-mine">{{ s.mineName }}</span>
            <span class="ts-info">
              <b :title="s.address">{{ s.address }}</b>
              <small>{{ s.sensorTypeName }} · 最近 {{ shortDt(s.lastStart) }}</small>
            </span>
            <span class="ts-bar-wrap">
              <i class="ts-bar" :style="{ width: topBarWidth(s) + '%' }" />
            </span>
            <span class="ts-cnt num">
              <b class="red">{{ s.alarmCount }}</b>报
              <template v-if="s.faultCount"> / <i class="org">{{ s.faultCount }}</i>故</template>
            </span>
          </button>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { echarts, tooltipStyle } from '../../utils/echarts'
import { REGIONS } from '../../config/mines'
import { fetchAlarms, fetchBriefs } from '../../api/drill'
import { duration } from '../../utils/format'
import { computeAlarmWindow, formatAlarmTag, parseWallMs, fmtWallMs } from '../../utils/historyWindow'
import TacticalSelect from './ui/TacticalSelect.vue'
import ToggleSwitch from './ui/ToggleSwitch.vue'
import SegmentedBar from './ui/SegmentedBar.vue'
import EmptyState from './ui/EmptyState.vue'

const props = defineProps({
  initialMineCode: { type: String, default: '' },
  initialRegion: { type: String, default: '' },
  initialTab: { type: String, default: 'list' },
  initialLevel: { type: String, default: 'alarm' },
  initialStatus: { type: String, default: 'all' },
  initialFrom: { type: String, default: '' },
  initialTo: { type: String, default: '' },
  savedState: { type: Object, default: null },
  screenData: { type: Object, default: null },
  mock: Boolean,
})
const emit = defineEmits(['open-mine', 'open-history', 'open-brief', 'state-change', 'auth-lost'])

const LEVEL_OPTIONS = [
  { value: 'alarm', label: '报警' },
  { value: 'pair', label: '主备同停' },
  { value: 'fault', label: '故障' },
  { value: 'calibrate', label: '标校' },
  { value: 'all', label: '全部级别' },
]

const SENSOR_OPTIONS = [
  { value: 'all', label: '全部传感器' },
  { value: 'ch4', label: '甲烷' },
  { value: 'co', label: '一氧化碳' },
  { value: '0002', label: '风速' },
  { value: '0003', label: '温度' },
  { value: '0012', label: '氧气' },
  { value: '1001', label: '局部通风机' },
  { value: '1010', label: '主要通风机' },
  { value: '1002', label: '风门' },
  { value: '1003', label: '风筒' },
  { value: '1004', label: '设备开停' },
  { value: '1008', label: '烟雾' },
  { value: '4002', label: '电源状态' },
]

const STATUS_OPTIONS = [
  { value: 'all', label: '全部状态' },
  { value: 'ongoing', label: '仅进行中' },
  { value: 'ended', label: '已恢复' },
  { value: 'unclosed', label: '缺结束时间' },
]

const st0 = props.savedState || {}
const activeTab = ref(st0.tab || props.initialTab || 'list')
const scopeKey = ref(st0.scopeKey || (props.initialMineCode ? `mine:${props.initialMineCode}` : props.initialRegion ? `region:${props.initialRegion}` : 'all'))
const level = ref(st0.level || props.initialLevel || 'alarm')
const sensorType = ref(st0.sensorType || 'all')
const timePreset = ref(st0.timePreset || ((st0.from || props.initialFrom) && (st0.to || props.initialTo) ? 'custom' : '24h'))
const status = ref(st0.status || props.initialStatus || 'all')
const keyword = ref(st0.keyword || '')
const rawMode = ref(!!st0.rawMode)
const customFrom = ref('')
const customTo = ref('')
const rangeFrom = ref(st0.from || props.initialFrom || '')
const rangeTo = ref(st0.to || props.initialTo || '')

const loading = ref(false)
const exporting = ref(false)
const error = ref('')
const data = ref(null)
const page = ref(st0.page || 1)
const pageSize = 50
const expandedKey = ref(null)
const latestBrief = ref(null)
const briefHidden = ref(false)

const summary = computed(() => data.value?.summary || null)
const items = computed(() => data.value?.items || [])
const total = computed(() => data.value?.total || 0)
const analytics = computed(() => data.value?.analytics || null)
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const hasActiveFilter = computed(() => (
  scopeKey.value !== 'all'
  || level.value !== 'alarm'
  || sensorType.value !== 'all'
  || timePreset.value !== '24h'
  || status.value !== 'all'
  || !!keyword.value
  || rawMode.value
))

function syncState() {
  emit('state-change', {
    tab: activeTab.value,
    scopeKey: scopeKey.value,
    level: level.value,
    sensorType: sensorType.value,
    timePreset: timePreset.value,
    status: status.value,
    keyword: keyword.value,
    rawMode: rawMode.value,
    from: rangeFrom.value,
    to: rangeTo.value,
    page: page.value,
  })
}

function resetFilters() {
  scopeKey.value = 'all'
  level.value = 'alarm'
  sensorType.value = 'all'
  timePreset.value = '24h'
  status.value = 'all'
  keyword.value = ''
  rawMode.value = false
  page.value = 1
  const r = computeRange('24h')
  rangeFrom.value = r.from
  rangeTo.value = r.to
  syncState()
  loadAlarms()
}

function parseBucketRange(label, granularity, fromStr, toStr) {
  if (!label) return null
  const toYear = (toStr || '').slice(0, 4) || String(new Date().getFullYear())
  const fromYear = (fromStr || '').slice(0, 4) || toYear
  const toMmDd = (toStr || '').slice(5, 10)
  const mmdd = label.slice(0, 5)
  const yr = (fromYear !== toYear && toMmDd && mmdd > toMmDd) ? fromYear : toYear
  const startStr = granularity === 'hour' ? `${yr}-${label}:00` : `${yr}-${label} 00:00:00`
  const startMs = parseWallMs(startStr)
  if (!Number.isFinite(startMs)) return null
  const spanMs = granularity === 'hour' ? 3600_000 : 24 * 3600_000
  return { from: fmtWallMs(startMs), to: fmtWallMs(startMs + spanMs) }
}

function matchSensorOption(sensorTypeName) {
  const name = (sensorTypeName || '').trim()
  if (!name) return null
  if (name === '甲烷') return 'ch4'
  if (name === '一氧化碳') return 'co'
  if (name === '主通风机' || name === '主要通风机') return '1010'
  const hit = SENSOR_OPTIONS.find((o) => o.value !== 'all' && (o.label === name || name.includes(o.label) || o.label.includes(name)))
  return hit ? hit.value : null
}

const scopeOptions = computed(() => {
  const mines = props.screenData?.mines || []
  const opts = [{ value: 'all', label: '全部授权矿井' }]
  const seenRegions = new Set()
  for (const m of mines) {
    if (m.region && !seenRegions.has(m.region)) {
      seenRegions.add(m.region)
      opts.push({ value: `region:${m.region}`, label: `片区 · ${REGIONS[m.region]?.name || m.region}` })
    }
  }
  for (const m of mines) {
    const dot = m.status === 'alarm' ? '#ff3d57' : m.status === 'fault' ? '#ff9a2e' : m.status === 'offline' ? '#7a8da6' : '#22e4ff'
    opts.push({ value: `mine:${m.code}`, label: m.name, dot, badge: m.alarmNow > 0 ? m.alarmNow : null })
  }
  return opts
})

function fmtDt(d) {
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}
function toInputDt(s) { return s ? s.replace(' ', 'T').slice(0, 16) : '' }
function fromInputDt(s) { return s ? s.replace('T', ' ') + ':00' : '' }
function unitClean(u) { return u === '%CH4' ? '%' : (u || '') }
function shortDt(ts) { return ts ? ts.slice(5, 16) : '—' }
function shortClock(ts) { return ts ? ts.slice(11, 16) : '—' }
function levelLabel(lv) { return { ALARM: '报警', FAULT: '故障', CALIBRATE: '标校' }[lv] || lv }
function levelCls(lv) { return { ALARM: 'alarm', FAULT: 'fault', CALIBRATE: 'calibrate' }[lv] || 'normal' }

function computeRange(preset) {
  const baseStr = props.screenData?.updateTime
  const now = baseStr ? new Date(baseStr.replace(' ', 'T')) : new Date()
  const hours = { '24h': 24, '7d': 168, '30d': 720 }[preset] || 24
  return { from: fmtDt(new Date(now.getTime() - hours * 3600000)), to: fmtDt(now) }
}

function buildParams(extra = {}) {
  const p = {
    from: rangeFrom.value,
    to: rangeTo.value,
    level: level.value,
    sensorType: sensorType.value === 'all' ? '' : sensorType.value,
    status: status.value,
    keyword: keyword.value,
    raw: rawMode.value ? 'true' : 'false',
    page: page.value,
    pageSize,
    ...extra,
  }
  if (scopeKey.value.startsWith('mine:')) p.mine = scopeKey.value.slice(5)
  else if (scopeKey.value.startsWith('region:')) p.region = scopeKey.value.slice(7)
  return p
}

function onTimePreset(val) {
  if (val === 'custom') {
    customFrom.value = toInputDt(rangeFrom.value || computeRange('24h').from)
    customTo.value = toInputDt(rangeTo.value || computeRange('24h').to)
    return
  }
  const r = computeRange(val)
  rangeFrom.value = r.from
  rangeTo.value = r.to
  page.value = 1
  loadAlarms()
}

function applyCustomRange() {
  const f = fromInputDt(customFrom.value)
  const t = fromInputDt(customTo.value)
  if (!f || !t || f >= t) {
    error.value = '自定义起止时间无效，结束时间须晚于开始时间'
    return
  }
  const days = (new Date(t.replace(' ', 'T')) - new Date(f.replace(' ', 'T'))) / 86400000
  if (days > 90) {
    error.value = '报警中心单次查询跨度不能超过 90 天'
    return
  }
  rangeFrom.value = f
  rangeTo.value = t
  page.value = 1
  loadAlarms()
}

function onFilterChange() {
  page.value = 1
  loadAlarms()
}

function goPage(p) {
  page.value = Math.max(1, Math.min(totalPages.value, p))
  loadAlarms()
}

function toggleExpand(k) {
  expandedKey.value = expandedKey.value === k ? null : k
}

function openCurve(r) {
  const { from, to } = computeAlarmWindow(r, props.screenData?.updateTime)
  emit('open-history', {
    mineCode: r.mine,
    mineName: r.mineName,
    sensor: r.sensor,
    address: r.address,
    from,
    to,
    focusTime: r.start,
    focusLabel: formatAlarmTag(r.sensorTypeName, r.typeName),
    alarmWindow: true,
    preset: 'alarm',
  })
}

function openTopSensor(s) {
  emit('open-history', {
    mineCode: s.mine,
    mineName: s.mineName,
    sensor: s.sensor,
    address: s.address,
    preset: '7d',
  })
}

function topBarWidth(s) {
  const list = analytics.value?.topSensors || []
  const max = Math.max(1, ...list.map((x) => x.alarmCount + x.faultCount))
  return Math.max(12, Math.round(((s.alarmCount + s.faultCount) / max) * 100))
}

let reqSeq = 0
async function loadAlarms() {
  const seq = ++reqSeq
  loading.value = true
  error.value = ''
  if (!rangeFrom.value || !rangeTo.value) {
    const r = computeRange(timePreset.value)
    rangeFrom.value = r.from
    rangeTo.value = r.to
  }
  try {
    const res = await fetchAlarms(buildParams(), props.mock, props.screenData)
    if (seq !== reqSeq) return
    data.value = res
    if (activeTab.value === 'analytics') {
      await nextTick()
      renderAnalytics()
    }
  } catch (e) {
    if (seq !== reqSeq) return
    if (e.name === 'AuthLost') {
      emit('auth-lost', e.code)
      return
    }
    error.value = e.message || '加载报警中心数据失败'
  } finally {
    if (seq === reqSeq) loading.value = false
  }
}

async function exportExcel() {
  if (exporting.value) return
  exporting.value = true
  try {
    const [full, { downloadXlsx }] = await Promise.all([
      fetchAlarms(buildParams({ page: 1, pageSize: 10000 }), props.mock, props.screenData),
      import('../../utils/xlsxExport'),
    ])
    const scopeLabel = scopeOptions.value.find((o) => o.value === scopeKey.value)?.label || '全部授权矿井'
    const modeTxt = rawMode.value ? '矿上原始全部记录' : '首页默认（合并反复报、滤掉单机切换）'
    const banner = `徐矿集团安全监控报警导出 | 范围：${scopeLabel} | 时段：${rangeFrom.value} 至 ${rangeTo.value} | 统计方式：${modeTxt} | 共 ${full.items.length} 条`
    const columns = [
      { header: '级别', width: 10 },
      { header: '矿井', width: 12 },
      { header: '报警类型', width: 12 },
      { header: '传感器类型', width: 14 },
      { header: '安装位置', width: 32 },
      { header: '测点编号', width: 22 },
      { header: '开始时间', width: 20 },
      { header: '结束时间', width: 20 },
      { header: '持续时长', width: 12 },
      { header: '峰值读数', width: 12 },
      { header: '报警值', width: 10 },
      { header: '单位', width: 8 },
      { header: '反复次数', width: 10 },
      { header: '来源', width: 12 },
      { header: '矿报原因', width: 28 },
      { header: '处置措施', width: 32 },
      { header: '填报人', width: 10 },
    ]
    const rows = full.items.map((r) => [
      levelLabel(r.level),
      r.mineName,
      r.typeName,
      r.sensorTypeName,
      r.address,
      r.sensor,
      r.start,
      r.end || (r.ongoing ? '进行中' : '未收结束'),
      r.durationSeconds != null ? duration(r.durationSeconds) : '',
      r.value,
      r.alarmValue,
      unitClean(r.unit),
      r.repeatCount,
      r.source === 'PAIR_LOCAL_FAN' || r.source === 'PAIR_MAIN_FAN'
        ? '平台主备同停判定'
        : r.unreported ? (r.source === 'STAT' ? '平台统计补检' : '平台实时值判定') : '矿上报警记录',
      r.report?.reason || '',
      r.report?.handle || '',
      r.report?.addPeople || '',
    ])
    const stamp = rangeTo.value.slice(0, 10)
    downloadXlsx(`徐矿报警明细_${scopeLabel}_${stamp}.xlsx`, {
      sheetName: '报警明细',
      banner,
      columns,
      rows,
    })
  } catch (e) {
    if (e.name === 'AuthLost') emit('auth-lost', e.code)
    else error.value = e.message || '导出 Excel 失败'
  } finally {
    exporting.value = false
  }
}

// ---- 2×2 统计分析 ECharts ----
const trendEl = ref(null)
const mineEl = ref(null)
const catEl = ref(null)
let trendChart = null
let mineChart = null
let catChart = null

function disposeAnalytics() {
  if (trendChart) { trendChart.dispose(); trendChart = null }
  if (mineChart) { mineChart.dispose(); mineChart = null }
  if (catChart) { catChart.dispose(); catChart = null }
}

function renderAnalytics() {
  const ana = analytics.value
  if (!ana || activeTab.value !== 'analytics') return

  // 1. 时序趋势（点击某小时/某日柱体钻取该时段明细）
  if (trendEl.value) {
    if (!trendChart) {
      trendChart = echarts.init(trendEl.value)
      let lastTrendTap = 0
      const openBucket = (idx, clickedSeriesName) => {
        const nowTap = Date.now()
        if (nowTap - lastTrendTap < 250) return
        const tr = analytics.value?.trend || []
        const b = tr[idx]
        if (!b) return
        const rng = parseBucketRange(b.label, analytics.value?.granularity, summary.value?.from || rangeFrom.value, summary.value?.to || rangeTo.value)
        if (!rng) return
        lastTrendTap = nowTap
        timePreset.value = 'custom'
        rangeFrom.value = rng.from
        rangeTo.value = rng.to
        customFrom.value = toInputDt(rng.from)
        customTo.value = toInputDt(rng.to)
        if (clickedSeriesName === '故障' || (b.alarmCount === 0 && b.faultCount > 0)) {
          level.value = 'fault'
        } else if (b.alarmCount > 0) {
          level.value = 'alarm'
        } else {
          level.value = 'all'
        }
        activeTab.value = 'list'
        page.value = 1
        syncState()
        loadAlarms()
      }
      trendChart.on('click', (p) => openBucket(p.dataIndex, p.seriesName))
      trendChart.getZr().on('click', (params) => {
        const pt = [params.offsetX, params.offsetY]
        if (!trendChart.containPixel('grid', pt)) return
        const coord = trendChart.convertFromPixel({ seriesIndex: 0 }, pt)
        const idx = Array.isArray(coord) ? Math.round(coord[0]) : -1
        if (idx >= 0) openBucket(idx, '')
      })
    }
    const tr = ana.trend || []
    trendChart.setOption({
      animationDuration: 450,
      grid: { left: 42, right: 16, top: 28, bottom: 26 },
      legend: { top: 0, right: 8, itemWidth: 10, itemHeight: 8, textStyle: { color: '#8fb0d2', fontSize: 11 } },
      tooltip: { ...tooltipStyle, trigger: 'axis' },
      xAxis: {
        type: 'category',
        data: tr.map((t) => t.label),
        axisLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.2)' } },
        axisTick: { show: false },
        axisLabel: { color: '#7f9cbd', fontSize: 11, fontFamily: 'var(--num)' },
      },
      yAxis: {
        type: 'value',
        minInterval: 1,
        axisLabel: { color: '#7f9cbd', fontSize: 11, fontFamily: 'var(--num)' },
        splitLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.08)', type: 'dashed' } },
      },
      series: [
        {
          name: '报警',
          type: 'bar',
          barMaxWidth: 16,
          itemStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: '#ff4d64' },
              { offset: 1, color: 'rgba(255, 61, 87, 0.18)' },
            ]),
            borderRadius: [2, 2, 0, 0],
          },
          data: tr.map((t) => t.alarmCount),
        },
        {
          name: '故障',
          type: 'line',
          smooth: 0.35,
          symbolSize: 5,
          showSymbol: false,
          lineStyle: { color: '#ff9a2e', width: 2 },
          itemStyle: { color: '#ff9a2e' },
          data: tr.map((t) => t.faultCount),
        },
      ],
    }, true)
  }

  // 2. 各矿三色堆叠柱图（点击筛选单矿，再点当前单矿恢复全部授权矿井）
  if (mineEl.value) {
    if (!mineChart) {
      mineChart = echarts.init(mineEl.value)
      mineChart.on('click', (p) => {
        const mb = (analytics.value?.byMine || [])[p.dataIndex]
        if (mb?.mine) {
          const target = `mine:${mb.mine}`
          scopeKey.value = scopeKey.value === target ? 'all' : target
          onFilterChange()
        }
      })
    }
    const ms = ana.byMine || []
    mineChart.setOption({
      animationDuration: 450,
      grid: { left: 42, right: 16, top: 28, bottom: 32 },
      legend: { top: 0, right: 8, itemWidth: 10, itemHeight: 8, textStyle: { color: '#8fb0d2', fontSize: 11 } },
      tooltip: { ...tooltipStyle, trigger: 'axis', axisPointer: { type: 'shadow' } },
      xAxis: {
        type: 'category',
        data: ms.map((m) => m.mineName),
        axisLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.2)' } },
        axisTick: { show: false },
        axisLabel: { color: '#cfe4fa', fontSize: 11, interval: 0, rotate: ms.length > 7 ? 20 : 0 },
      },
      yAxis: {
        type: 'value',
        minInterval: 1,
        axisLabel: { color: '#7f9cbd', fontSize: 11, fontFamily: 'var(--num)' },
        splitLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.08)', type: 'dashed' } },
      },
      series: [
        { name: '报警', type: 'bar', stack: 'tot', barMaxWidth: 22, itemStyle: { color: '#ff4d64' }, data: ms.map((m) => m.alarmCount) },
        { name: '故障', type: 'bar', stack: 'tot', barMaxWidth: 22, itemStyle: { color: '#ff9a2e' }, data: ms.map((m) => m.faultCount) },
        { name: '标校', type: 'bar', stack: 'tot', barMaxWidth: 22, itemStyle: { color: '#6ea8fe', borderRadius: [2, 2, 0, 0] }, data: ms.map((m) => m.calibrateCount) },
      ],
    }, true)
  }

  // 3. 类型 × 传感器 Top 10（点击横条筛中该类传感器并切至明细列表）
  if (catEl.value) {
    if (!catChart) {
      catChart = echarts.init(catEl.value)
      catChart.on('click', (p) => {
        const cats = [...(analytics.value?.byCategory || [])].reverse()
        const c = cats[p.dataIndex]
        if (!c) return
        level.value = 'alarm'
        const opt = matchSensorOption(c.sensorTypeName)
        if (opt) {
          sensorType.value = opt
          keyword.value = ''
        } else {
          sensorType.value = 'all'
          keyword.value = c.sensorTypeName || ''
        }
        activeTab.value = 'list'
        page.value = 1
        syncState()
        loadAlarms()
      })
    }
    const cats = [...(ana.byCategory || [])].reverse()
    catChart.setOption({
      animationDuration: 450,
      grid: { left: 138, right: 42, top: 10, bottom: 28 },
      tooltip: { ...tooltipStyle, trigger: 'axis', axisPointer: { type: 'shadow' } },
      xAxis: {
        type: 'value',
        minInterval: 1,
        axisLabel: { color: '#7f9cbd', fontSize: 11, fontFamily: 'var(--num)' },
        splitLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.08)', type: 'dashed' } },
      },
      yAxis: {
        type: 'category',
        data: cats.map((c) => c.label),
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: '#cfe4fa', fontSize: 12 },
      },
      series: [{
        type: 'bar',
        barWidth: 13,
        itemStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 1, 0, [
            { offset: 0, color: 'rgba(34, 228, 255, 0.35)' },
            { offset: 1, color: '#22e4ff' },
          ]),
          borderRadius: [0, 2, 2, 0],
        },
        label: { show: true, position: 'right', color: '#8fe9ff', fontFamily: 'var(--num)', fontSize: 12 },
        data: cats.map((c) => c.count),
      }],
    }, true)
  }
}

watch([activeTab, scopeKey, level, sensorType, timePreset, status, keyword, rawMode, rangeFrom, rangeTo, page], syncState)

watch(activeTab, async (t) => {
  if (t === 'analytics') {
    await nextTick()
    renderAnalytics()
  } else {
    disposeAnalytics()
  }
})

onMounted(async () => {
  if (rangeFrom.value && rangeTo.value) {
    if (timePreset.value === 'custom') {
      customFrom.value = toInputDt(rangeFrom.value)
      customTo.value = toInputDt(rangeTo.value)
    }
  } else {
    const r = computeRange(timePreset.value === 'custom' ? '24h' : timePreset.value)
    rangeFrom.value = r.from
    rangeTo.value = r.to
  }
  syncState()
  loadAlarms()
  try {
    const b = await fetchBriefs(props.mock, props.screenData)
    latestBrief.value = b?.latest || null
  } catch { /* 简报未启用或暂空时不干扰报警中心 */ }
})

onBeforeUnmount(disposeAnalytics)
</script>

<style scoped>
.ac-view { display: flex; flex-direction: column; gap: 10px; height: 100%; min-height: 0; }

/* 顶部昨日简报横条 */
.brief-bar {
  flex: none;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 12px;
  background: linear-gradient(90deg, rgba(16, 52, 94, 0.62), rgba(7, 22, 46, 0.56));
  border: 1px solid rgba(79, 216, 255, 0.34);
  border-left: 3px solid var(--st-cyan);
  border-radius: 2px;
  font-size: 13px;
}
.bb-ttl { font-weight: 600; color: #ffffff; white-space: nowrap; }
.bb-ov { flex: 1; min-width: 0; color: var(--ink-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.bb-go {
  flex: none;
  padding: 2px 9px;
  font-family: var(--cn);
  font-size: 12px;
  color: #dff8ff;
  background: rgba(34, 228, 255, 0.16);
  border: 1px solid rgba(79, 216, 255, 0.45);
  border-radius: 2px;
  cursor: pointer;
}
.bb-go:hover { background: rgba(34, 228, 255, 0.3); color: #fff; }
.bb-x { background: none; border: none; color: var(--ink-3); font-size: 17px; cursor: pointer; padding: 0 3px; }
.bb-x:hover { color: #fff; }

/* KPI 条与动作区 */
.ac-top { flex: none; display: flex; align-items: stretch; justify-content: space-between; gap: 12px; }
.kpi-strip { flex: 1; display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.ac-kpi { padding: 10px 14px; }
.ac-kpi.hot { border-color: rgba(255, 61, 87, 0.5); background: linear-gradient(160deg, rgba(56, 12, 24, 0.72), rgba(14, 10, 24, 0.7)); }
.ak-k { display: flex; align-items: center; justify-content: space-between; font-size: 12px; color: var(--ink-3); }
.ak-tag { font-size: 11px; color: var(--st-cyan-soft); }
.ak-v { margin-top: 3px; font-size: 28px; font-weight: 600; color: #f4faff; line-height: 30px; }
.ak-v small { font-size: 13px; color: var(--ink-3); margin-left: 3px; font-weight: 400; }
.ac-kpi.hot .ak-v { color: var(--st-alarm-hi); text-shadow: 0 0 14px rgba(255, 61, 87, 0.45); }
.ak-v.org { color: var(--st-fault-soft); }
.ak-v.cyan { color: var(--st-cyan); }
.ak-s { margin-top: 3px; font-size: 11.5px; color: var(--ink-4); }
.ak-s b { color: var(--ink-2); }
.ac-actions { flex: none; display: flex; flex-direction: column; justify-content: center; align-items: flex-end; gap: 8px; }

/* 筛选条 */
.filter-bar { flex: none; padding: 9px 12px; display: flex; flex-direction: column; gap: 8px; }
.f-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.lv-pills { display: inline-flex; gap: 3px; }
.lv-btn {
  height: 30px;
  padding: 0 10px;
  font-family: var(--cn);
  font-size: 12.5px;
  color: var(--ink-3);
  background: rgba(5, 18, 38, 0.8);
  border: 1px solid var(--deck-border-subtle);
  border-radius: 2px;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}
.lv-btn:hover { color: #fff; border-color: var(--deck-border); }
.lv-btn.active { color: #fff; background: rgba(34, 228, 255, 0.18); border-color: var(--st-cyan); }
.lv-btn.alarm.active { color: #ffd0d6; background: rgba(255, 61, 87, 0.24); border-color: var(--st-alarm); }
.lv-btn.pair.active { color: #ffd0d6; background: rgba(255, 61, 87, 0.3); border-color: var(--st-alarm-hi); box-shadow: inset 0 0 10px rgba(255, 61, 87, 0.2); }
.lv-btn.fault.active { color: #ffd8ab; background: rgba(255, 154, 46, 0.22); border-color: var(--st-fault); }
.lv-btn.calibrate.active { color: #cfe2ff; background: rgba(110, 168, 254, 0.22); border-color: var(--st-cal); }
.kw-inp { width: 196px; }

.custom-bar { display: flex; align-items: center; gap: 8px; padding-top: 6px; border-top: 1px solid var(--deck-border-subtle); }
.cb-lbl, .cb-sep { font-size: 12px; color: var(--ink-3); }
.dt-inp { width: 168px; height: 28px; font-size: 12px; color-scheme: dark; }

.ac-err { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 10px; }

/* 报警明细表 */
.list-panel { flex: 1; min-height: 0; display: flex; flex-direction: column; padding: 10px 12px; }
.al-head, .al-row {
  display: grid;
  grid-template-columns: 152px 86px 210px minmax(240px, 1.8fr) 130px 175px 86px 86px;
  align-items: center;
  gap: 10px;
  padding: 0 10px;
}
.al-head {
  flex: none;
  height: 32px;
  font-size: 12px;
  color: var(--ink-3);
  background: rgba(10, 30, 62, 0.65);
  border-top: 1px solid var(--deck-border);
  border-bottom: 1px solid var(--deck-border);
}
.al-head .r, .al-row .r { text-align: right; }
.al-body { flex: 1; min-height: 0; overflow-y: auto; }
.list-skel { flex: 1; padding: 8px 0; }

.al-row {
  min-height: 44px;
  padding-top: 6px;
  padding-bottom: 6px;
  font-size: 13px;
  border-bottom: 1px solid rgba(79, 216, 255, 0.08);
  cursor: pointer;
  transition: background 0.14s;
}
.al-row:hover { background: var(--deck-surface-hover); }
.al-row.ongoing { background: rgba(255, 61, 87, 0.1); border-left: 2.5px solid var(--st-alarm); }
.al-row.ongoing.fault { background: rgba(255, 154, 46, 0.08); border-left-color: var(--st-fault); }
.al-row.expanded { background: rgba(14, 42, 82, 0.72); }

.c-st { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; }
.live-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--st-alarm); box-shadow: 0 0 8px var(--st-alarm); animation: liveBlink 1.5s ease-in-out infinite; }
@keyframes liveBlink { 50% { opacity: 0.3; } }
.tag-mini {
  padding: 0 4px;
  font-size: 11px;
  line-height: 16px;
  border-radius: 2px;
  border: 1px dashed transparent;
}
.tag-mini.cyan { color: var(--st-cyan-soft); background: rgba(34, 228, 255, 0.12); border-color: rgba(79, 216, 255, 0.42); }
.tag-mini.org { color: var(--st-fault-soft); background: rgba(255, 154, 46, 0.14); border-color: rgba(255, 154, 46, 0.5); }

.mine-lnk {
  padding: 0;
  font-family: var(--cn);
  font-size: 13px;
  font-weight: 500;
  color: var(--st-cyan-soft);
  background: none;
  border: none;
  cursor: pointer;
}
.mine-lnk:hover { color: #fff; text-decoration: underline; text-underline-offset: 3px; }

.c-tp { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.tp-name { color: #fff; font-weight: 500; }
.st-name { color: var(--ink-3); font-size: 12.5px; }
.sm-p { padding: 0 4px; font-size: 11px; line-height: 15px; }

.c-addr { display: flex; align-items: center; gap: 8px; min-width: 0; }
.ad-txt { flex: 1; min-width: 0; color: var(--ink-1); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.rep-chip {
  flex: none;
  padding: 0 6px;
  font-size: 11px;
  line-height: 17px;
  color: #8af7cc;
  background: rgba(46, 232, 165, 0.12);
  border: 1px solid rgba(46, 232, 165, 0.36);
  border-radius: 2px;
}

.c-val b { font-size: 15px; color: #f4faff; }
.c-val small { font-size: 11.5px; color: var(--ink-3); margin-left: 2px; }
.c-val .lm { font-size: 11.5px; color: var(--ink-4); }
.c-val .dim { font-style: normal; color: var(--ink-4); }

.c-tm { display: flex; flex-direction: column; font-size: 12px; color: var(--ink-2); line-height: 16px; }
.c-tm .tm-e { color: var(--ink-4); }
.c-dur { font-size: 12.5px; color: var(--ink-2); }

/* 展开的矿报抽屉 */
.al-drawer {
  padding: 10px 18px 12px 26px;
  background: rgba(5, 18, 38, 0.88);
  border-bottom: 1px solid rgba(79, 216, 255, 0.24);
  border-left: 3px solid var(--st-cyan);
}
.dr-meta { display: flex; flex-wrap: wrap; gap: 18px; font-size: 12px; color: var(--ink-3); margin-bottom: 7px; }
.dr-meta b { color: var(--ink-1); font-weight: 500; }
.dr-rep { display: flex; flex-direction: column; gap: 4px; font-size: 12.5px; color: var(--ink-1); line-height: 19px; }
.dr-rep .dk { font-style: normal; display: inline-block; width: 64px; color: var(--st-cyan-soft); }
.dr-who { font-size: 12px; color: var(--ink-4); margin-top: 2px; }
.dr-empty { font-size: 12px; color: var(--ink-4); font-style: italic; }

.al-foot {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 8px;
  margin-top: 4px;
  border-top: 1px solid var(--deck-border-subtle);
}
.ft-info { font-size: 12.5px; color: var(--ink-3); }
.ft-info b { color: var(--ink-1); }
.ft-pager { display: flex; gap: 8px; }

.curve-link {
  flex: none;
  padding: 2px 8px;
  font-family: var(--cn);
  font-size: 12px;
  color: var(--st-cyan-soft);
  background: rgba(34, 228, 255, 0.1);
  border: 1px solid rgba(79, 216, 255, 0.32);
  border-radius: 2px;
  cursor: pointer;
}
.curve-link:hover { color: #fff; background: rgba(34, 228, 255, 0.24); border-color: var(--st-cyan); }

/* ==================== 2×2 统计分析面板 ==================== */
.ana-grid {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 1fr 1fr;
  grid-template-rows: 1fr 1fr;
  gap: 12px;
}
.ana-card { display: flex; flex-direction: column; min-height: 0; padding: 12px 14px; }
.ana-chart { flex: 1; min-height: 0; width: 100%; }
.ana-chart.clickable { cursor: pointer; }
.reset-btn {
  color: var(--st-cyan-soft);
  border-color: rgba(79, 216, 255, 0.42);
  background: rgba(34, 228, 255, 0.12);
}
.reset-btn:hover { color: #fff; border-color: var(--st-cyan); background: rgba(34, 228, 255, 0.24); }

.top-sensors { flex: 1; min-height: 0; overflow-y: auto; display: flex; flex-direction: column; gap: 5px; padding-right: 3px; }
.ts-row {
  display: grid;
  grid-template-columns: 24px 66px minmax(140px, 1.4fr) 100px 92px;
  align-items: center;
  gap: 10px;
  padding: 6px 8px;
  text-align: left;
  font-family: var(--cn);
  background: rgba(7, 22, 44, 0.68);
  border: 1px solid rgba(79, 216, 255, 0.14);
  border-radius: 2px;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}
.ts-row:hover { background: rgba(16, 46, 86, 0.8); border-color: var(--st-cyan); }
.ts-rk {
  width: 22px;
  height: 22px;
  line-height: 22px;
  text-align: center;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-3);
  background: rgba(79, 216, 255, 0.1);
  border-radius: 2px;
}
.ts-rk.top { color: #ffd0d6; background: rgba(255, 61, 87, 0.28); border: 1px solid rgba(255, 61, 87, 0.55); }
.ts-mine { font-size: 12.5px; color: var(--st-cyan-soft); white-space: nowrap; }
.ts-info { display: flex; flex-direction: column; min-width: 0; }
.ts-info b { font-size: 13px; font-weight: 500; color: var(--ink-1); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.ts-info small { font-size: 11px; color: var(--ink-4); }
.ts-bar-wrap { height: 6px; background: rgba(120, 170, 230, 0.14); border-radius: 3px; overflow: hidden; }
.ts-bar { display: block; height: 100%; background: linear-gradient(90deg, #ff9a2e, #ff3d57); border-radius: 3px; }
.ts-cnt { text-align: right; font-size: 12px; color: var(--ink-3); white-space: nowrap; }
.ts-cnt .red { color: var(--st-alarm-hi); font-size: 14px; }
.ts-cnt .org { font-style: normal; color: var(--st-fault-soft); }
</style>
