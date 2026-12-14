<template>
  <div class="hist-view">
    <!-- 顶部测点遥测信息头 + 时间跨度栏 -->
    <section class="hist-hd hud-panel hud-corner">
      <div class="hd-left">
        <div class="hd-r1">
          <button type="button" class="mine-badge" title="进入该矿单矿页" @click="$emit('open-mine', sensorMineCode, sensorMineName)">
            {{ sensorMineName }}
          </button>
          <span class="st-pill cyan">{{ meta?.typeName || '测点' }}</span>
          <h2 class="s-addr" :title="displayAddress">{{ displayAddress }}</h2>
          <span class="s-code num">{{ sensor }}</span>
        </div>
        <div class="hd-r2">
          <div class="cur-read">
            <span class="lbl">最新值</span>
            <b class="val num" :class="currentTone">
              <template v-if="meta?.analog">
                {{ liveVal != null ? liveVal : '—' }}<small v-if="liveVal != null">{{ unitClean(meta?.unit) }}</small>
              </template>
              <template v-else>{{ meta?.currentStateText || '—' }}</template>
            </b>
          </div>
          <span class="sep">|</span>
          <div class="lims num">
            <template v-if="meta?.analog !== false">
              <span v-if="meta?.alarmMax > 0" class="lm red">报警 {{ meta.alarmMax }}{{ unitClean(meta.unit) }}</span>
              <span v-if="meta?.alarmMin > 0" class="lm red">下限 {{ meta.alarmMin }}{{ unitClean(meta.unit) }}</span>
              <span v-if="meta?.cutoffMax > 0" class="lm org">断电 {{ meta.cutoffMax }}{{ unitClean(meta.unit) }}</span>
              <span v-if="meta?.recoverMax > 0" class="lm ok">复电 {{ meta.recoverMax }}{{ unitClean(meta.unit) }}</span>
              <span v-if="!hasAnyLimit" class="lm dim">无模拟量限值</span>
            </template>
            <template v-else>
              <span class="lm dim">开关量状态</span>
              <span v-if="swInfo.normal" class="lm ok">正常：{{ swInfo.normal }}</span>
              <span v-if="swInfo.alarm" class="lm red">报警：{{ swInfo.alarm }}</span>
              <span v-if="!swInfo.normal && !swInfo.alarm" class="lm dim">{{ swInfo.states.map((st, idx) => `${idx}=${st}`).join(' / ') }}</span>
            </template>
          </div>
        </div>
      </div>

      <div class="hd-right">
        <SegmentedBar v-model="activePreset" :items="presetItems" @update:model-value="onPresetChange" />
        <div v-if="activePreset === 'custom'" class="custom-rng">
          <input v-model="customFrom" type="datetime-local" class="tac-input dt-inp" />
          <span class="to-sep">至</span>
          <input v-model="customTo" type="datetime-local" class="tac-input dt-inp" />
          <button type="button" class="tac-btn primary" @click="applyCustomRange">查询</button>
        </div>
      </div>
    </section>

    <!-- 工具条：阈值全景 / 复电线 / 隐藏标校 / 同矿 4 点对比 / 口径提示 -->
    <section class="hist-tools">
      <div class="tools-l">
        <ToggleSwitch
          v-model="fullThreshold"
          label="含阈值全景"
          :disabled="!meta?.analog || !(meta?.alarmMax > 0 || meta?.alarmMin > 0 || meta?.cutoffMax > 0)"
          title="默认按实测值自动放大纵轴；开启后纵轴拉伸至完整显示报警线、下限与断电线"
        />
        <ToggleSwitch
          v-model="showRecover"
          label="显示复电线"
          tone="emerald"
          :disabled="!meta?.analog || !(meta?.recoverMax > 0)"
          title="开启后在曲线图叠加绿色复电阈值虚线"
        />
        <ToggleSwitch
          v-model="hideCal"
          label="隐藏标校尖峰"
          tone="amber"
          :disabled="!meta?.analog"
          title="隐藏标校状态位（status & 4）的通标气尖峰，还原真实通风趋势"
        />

        <!-- 同矿多点对比（最多追加 3 个，共 4 点） -->
        <div ref="cmpEl" class="cmp-box">
          <button
            type="button"
            class="tac-btn"
            :class="{ active: cmpOpen || compares.length > 0 }"
            :disabled="compares.length >= 3"
            @click="toggleComparePicker"
          >
            + 同矿对比 ({{ compares.length + 1 }}/4)
          </button>
          <Transition name="tsel">
            <div v-if="cmpOpen" class="cmp-pop">
              <div class="cmp-pop-hd">
                <input
                  v-model.trim="cmpSearch"
                  type="text"
                  class="tac-input"
                  style="width:100%"
                  placeholder="搜索本矿其他测点（支持模拟量/开关量）..."
                />
                <div class="cmp-hint">最多同屏 4 个测点，模拟量最多 2 种单位；开关量自动叠至底轨</div>
              </div>
              <div class="cmp-list deck-scroll">
                <div v-if="cmpLoading" class="cmp-empty">正在加载本矿测点列表…</div>
                <div v-else-if="!cmpCandidates.length" class="cmp-empty">暂无可添加的同矿测点</div>
                <button
                  v-for="pt in cmpCandidates"
                  :key="pt.code"
                  type="button"
                  class="cmp-opt"
                  :disabled="isCompareBlocked(pt)"
                  :title="isCompareBlocked(pt) ? '已达模拟量双纵轴单位上限（最多 2 种不同单位）' : pt.address"
                  @click="addCompare(pt)"
                >
                  <span class="st-pill" :class="pt.analog ? 'cyan' : 'normal'">{{ pt.typeName }}</span>
                  <span class="co-addr">{{ pt.address }}</span>
                  <span class="co-u num">{{ pt.analog ? unitClean(pt.unit) : '开关量' }}</span>
                </button>
              </div>
            </div>
          </Transition>
        </div>

        <!-- 已选对比测点标签 -->
        <div v-if="compares.length" class="cmp-chips">
          <span v-for="(c, idx) in compares" :key="c.sensor" class="cmp-chip">
            <i class="sw" :style="{ background: CMP_COLORS[idx] }" />
            <span class="cn" :title="c.address">{{ c.address }}</span>
            <button type="button" class="cx" title="移除对比" @click="removeCompare(c.sensor)">×</button>
          </span>
        </div>
      </div>

      <div class="tools-r">
        <span v-if="historyData" class="mode-tag num">
          {{ modeLabel }} · {{ historyData.summary?.returnedCount ?? 0 }} 点
          <template v-if="historyData.summary?.downsampled">（原始 {{ historyData.summary.rawCount }} 点已抽稀）</template>
        </span>
        <span v-if="historyData?.summary?.statShifted" class="st-pill cyan" title="玉华 5 分钟统计时间窗系统性偏晚 5 分钟，平台已自动左移对齐">
          玉华时段已对齐
        </span>
        <span v-if="historyData?.summary?.statUnreliable" class="st-pill fault dashed" title="该矿 5 分钟统计存在重复/缺失，长时段曲线请结合 24h 原始曲线核对">
          5m统计整改中
        </span>
      </div>
    </section>

    <!-- 主曲线画布 -->
    <section class="chart-panel hud-panel hud-corner">
      <div class="chart-overlay-top">
        <div v-if="historyData?.summary && meta?.analog && hasValidAnalogSummary" class="stat-pills num">
          <span class="sp">峰值 <b class="hi">{{ fmtStat(historyData.summary.maxValue) }}</b> {{ unitClean(meta.unit) }}<small v-if="historyData.summary.maxTime"> ({{ shortClock(historyData.summary.maxTime) }})</small></span>
          <span class="sp">均值 <b>{{ fmtStat(historyData.summary.avgValue) }}</b> {{ unitClean(meta.unit) }}</span>
          <span class="sp">谷值 <b>{{ fmtStat(historyData.summary.minValue) }}</b> {{ unitClean(meta.unit) }}</span>
        </div>
        <div v-else-if="historyData && meta?.analog && !loading" class="stat-pills">
          <span class="sp dim">该时段暂无有效模拟量读数</span>
        </div>
        <div v-else />
        <div v-if="hasPlottableData" class="chart-legend">
          <span class="lg-item">
            <i class="lg-line" />{{ meta?.analog === false ? '开关状态阶梯' : '实测曲线' }}<em v-if="curveGapCount > 0">（断线自动断开）</em>
          </span>
          <span v-if="legendBandKinds.calibrate" class="lg-item"><i class="lg-band cal" />标校时段</span>
          <span v-if="legendBandKinds.fault" class="lg-item"><i class="lg-band fault" />断线/故障时段</span>
          <span v-if="legendBandKinds.alarm" class="lg-item"><i class="lg-band alarm" />{{ meta?.analog === false && swInfo.alarm ? `${swInfo.alarm}报警时段` : '超限报警时段' }}</span>
        </div>
        <div class="right-badges">
          <span v-if="unreachedLimitBadge" class="unreached-badge num">
            报警值 {{ meta.alarmMax }}{{ unitClean(meta.unit) }} · 当前未触及
          </span>
          <span v-if="localFocusTime" class="focus-badge" :title="focusRuleTip">
            定位时刻 {{ shortTime(localFocusTime) }}<template v-if="localFocusLabel"> · {{ localFocusLabel }}</template>
          </span>
        </div>
      </div>

      <div v-if="loading && !historyData" class="chart-loading">
        <div class="hud-skel" style="width:100%;height:100%" />
      </div>
      <div v-else-if="error" class="chart-error">
        <EmptyState :title="error" sub="可调整时间跨度或点击重试" />
        <button type="button" class="tac-btn primary" @click="loadHistory">重试</button>
      </div>
      <div v-else-if="!loading && historyData && !hasPlottableData" class="chart-empty">
        <EmptyState :title="emptyHint.title" :sub="emptyHint.sub" />
        <div v-if="emptyEventSummary.length" class="empty-events">
          <span v-for="(ev, idx) in emptyEventSummary" :key="idx" class="empty-ev-chip" :class="ev.tone">
            <b>{{ ev.label }}</b>
            <span class="num">{{ ev.time }}</span>
          </span>
        </div>
        <div class="empty-actions">
          <button v-if="emptyHint.canRestoreCal" type="button" class="tac-btn primary" @click="hideCal = false">
            关闭「隐藏标校」查看全部读数
          </button>
          <button v-if="activePreset !== '24h'" type="button" class="tac-btn primary" @click="jumpPreset('24h')">
            切换近 24 小时查看走势
          </button>
          <button v-if="activePreset !== '7d'" type="button" class="tac-btn" @click="jumpPreset('7d')">
            查看近 7 天统计
          </button>
        </div>
      </div>
      <div v-show="!error && hasPlottableData" ref="chartEl" class="main-chart" />
      <div v-if="loading && historyData" class="chart-busy">正在查询所选时段历史数据…</div>
    </section>

    <!-- 底部双页签明细坞：历史读数明细 / 测点历史报警 -->
    <section class="detail-dock hud-panel">
      <div class="dd-hd">
        <SegmentedBar
          v-model="detailTab"
          size="sm"
          :items="[
            { value: 'readings', label: '历史读数明细', count: displayedPoints.length },
            { value: 'bands', label: '测点历史报警与标校', count: historyData?.bands?.length ?? 0, countTone: alarmBandCount ? 'alarm' : '' },
          ]"
        />
        <div class="dd-acts">
          <span v-if="detailTab === 'readings' && syncedPoint" class="sync-pill num">
            <i class="sync-dot" />
            <span>随曲线定位 {{ shortClockSec(syncedPoint.t) }} 附近</span>
            <button type="button" class="sync-reset" title="回到最新读数" @click="resetDetailSync">回最新</button>
          </span>
          <span v-if="detailTab === 'readings' && totalPages > 1" class="pager num">
            <button type="button" class="pg-btn" :disabled="page <= 1" @click="page--">‹</button>
            <span>{{ page }} / {{ totalPages }}</span>
            <button type="button" class="pg-btn" :disabled="page >= totalPages" @click="page++">›</button>
          </span>
          <button type="button" class="tac-btn" style="height:26px;font-size:12px" :disabled="!displayedPoints.length" @click="exportCsv">
            导出读数 CSV
          </button>
        </div>
      </div>

      <!-- 明细 1：读数表 -->
      <div v-if="detailTab === 'readings'" ref="detailBodyEl" class="dd-body deck-scroll">
        <EmptyState v-if="!displayedPoints.length" compact title="所选时段内暂无历史读数" />
        <template v-else>
          <div class="rd-head" :class="{ stat: isStat5m }">
            <span>记录时间</span>
            <span class="r">{{ isStat5m ? '5m 均值' : '读数' }}</span>
            <template v-if="isStat5m">
              <span class="r">5m 最大</span>
              <span class="r">5m 最小</span>
            </template>
            <span>状态标志</span>
            <span>备注</span>
          </div>
          <div
            v-for="(pt, i) in pagedPoints"
            :key="pt.t + i"
            :data-rev-idx="rowRevIdx(i)"
            class="rd-row"
            :class="{
              stat: isStat5m,
              cal: (pt.status & 4) !== 0,
              fault: isPointFault(pt),
              over: isPointOver(pt),
              synced: syncedRevIdx === rowRevIdx(i),
              near: syncedRevIdx >= 0 && Math.abs(syncedRevIdx - rowRevIdx(i)) === 1,
            }"
            @mouseenter="onReadingRowEnter(pt, rowRevIdx(i))"
          >
            <span class="num tm-col">
              <i v-if="syncedRevIdx === rowRevIdx(i)" class="row-pin" />
              {{ pt.t }}
            </span>
            <span class="r num v-col">
              <template v-if="meta?.analog">
                <template v-if="(isStat5m ? pt.avg : pt.v) != null">{{ isStat5m ? fmtStat(pt.avg) : fmtStat(pt.v) }} {{ unitClean(meta.unit) }}</template>
                <template v-else>—</template>
              </template>
              <template v-else>{{ switchLabel(pt.v) }}</template>
            </span>
            <template v-if="isStat5m">
              <span class="r num">{{ fmtStat(pt.max) }}</span>
              <span class="r num">{{ fmtStat(pt.min) }}</span>
            </template>
            <span class="st-col">
              <span v-if="isPointFault(pt)" class="st-pill fault">故障</span>
              <span v-else-if="(pt.status & 4) !== 0" class="st-pill calibrate">标校</span>
              <span v-else-if="isPointOver(pt)" class="st-pill alarm">{{ meta?.analog === false ? '报警' : '超限' }}</span>
              <span v-else-if="!hasPointCutoff(pt)" class="st-pill normal">正常</span>
              <span
                v-if="!isPointFault(pt) && hasPointCutoff(pt)"
                class="st-pill cutoff"
                :title="(pt.status & 2) !== 0 ? '原始读数状态位含断电(bit 2)' : '该时刻处于断电报警时段'"
              >断电</span>
            </span>
            <span class="note-col">
              <template v-if="isPointFault(pt)">断线/故障状态（读数无效，曲线已断开）</template>
              <template v-else-if="pt.gapAfter">此点后存在断线/停传间隔</template>
              <template v-else-if="pt.shifted">原统计槽位 {{ pt.origSlot }}（已对齐 -5m）</template>
              <template v-else-if="meta?.analog === false">{{ switchHoldNote(rowRevIdx(i)) }}</template>
              <template v-else>—</template>
            </span>
          </div>
        </template>
      </div>

      <!-- 明细 2：测点历史报警与标校 -->
      <div v-else ref="bandsBodyEl" class="dd-body deck-scroll">
        <EmptyState v-if="!historyData?.bands?.length" kind="calm" compact title="该时段内无报警、故障或标校记录" />
        <div
          v-for="b in (historyData?.bands || [])"
          :key="b.key"
          :data-band-key="b.key"
          class="bd-row"
          :class="[b.kind, { synced: syncedBandKey === b.key }]"
        >
          <span class="st-pill" :class="b.kind">{{ b.typeName }}</span>
          <span v-if="b.unreported" class="st-pill alarm dashed">{{ b.source === 'STAT' ? '统计' : '实时值' }}</span>
          <span class="bd-tm num">{{ shortTime(b.start) }} → {{ b.ended ? shortTime(b.end) : '进行中' }}</span>
          <span class="bd-dur num">{{ b.durationSeconds != null ? duration(b.durationSeconds) : '—' }}</span>
          <span v-if="b.peakValue != null" class="bd-pk num">峰 {{ b.peakValue }}{{ unitClean(b.unit) }}</span>
          <span class="bd-rep" :title="b.report ? `${b.report.reason || ''} / ${b.report.handle || ''}` : ''">
            <template v-if="b.report && (b.report.reason || b.report.handle)">
              {{ b.report.reason || b.report.handle }}<em v-if="b.report.addPeople"> · {{ b.report.addPeople }}</em>
            </template>
            <template v-else><i class="dim">矿上暂未填报原因</i></template>
          </span>
          <button type="button" class="curve-link" @click="focusOnBand(b)">聚焦 ±30m ›</button>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { echarts, tooltipStyle } from '../../utils/echarts'
import { fetchSensorHistory, fetchMinePoints } from '../../api/drill'
import { duration } from '../../utils/format'
import {
  computeAlarmWindow,
  computePresetRange,
  buildCurveSeries,
  formatAxisTick,
  parseWallMs,
  fmtWallMs,
  localAxisMsToWallMs,
  findNearestPointIndex,
  staggerBandTiers,
  mergeVisualBands,
  switchStateInfo,
  switchStateLabel,
  findBandsNearTime,
} from '../../utils/historyWindow'
import SegmentedBar from './ui/SegmentedBar.vue'
import ToggleSwitch from './ui/ToggleSwitch.vue'
import EmptyState from './ui/EmptyState.vue'

const CMP_COLORS = ['#2ee8a5', '#ffc857', '#c084fc']

const props = defineProps({
  mineCode: { type: String, required: true },
  mineName: { type: String, default: '' },
  sensor: { type: String, required: true },
  address: { type: String, default: '' },
  from: { type: String, default: null },
  to: { type: String, default: null },
  focusTime: { type: String, default: null },
  focusLabel: { type: String, default: null },
  preset: { type: String, default: '24h' },
  alarmWindow: Boolean,
  screenData: { type: Object, default: null },
  mock: Boolean,
})
const emit = defineEmits(['open-mine', 'auth-lost'])

const loading = ref(false)
const error = ref('')
const historyData = ref(null)
const activePreset = ref(props.preset || '24h')
const customFrom = ref('')
const customTo = ref('')
const currentFrom = ref(props.from || null)
const currentTo = ref(props.to || null)
const localFocusTime = ref(props.focusTime || null)
const localFocusLabel = ref(props.focusLabel || null)

const fullThreshold = ref(false)
const showRecover = ref(false)
const hideCal = ref(false)
const detailTab = ref('readings')
const page = ref(1)
const PAGE_SIZE = 100
const detailBodyEl = ref(null)
const bandsBodyEl = ref(null)
const syncedAscIdx = ref(-1)
const syncedBandKey = ref(null)
const curveGapCount = ref(0)
let primaryIndexByTime = new Map()
let lastHoverWallMs = NaN
let syncingFromTable = false
let tableSyncTimer = null

// 对比测点状态
const cmpOpen = ref(false)
const cmpLoading = ref(false)
const cmpSearch = ref('')
const cmpEl = ref(null)
const minePointsCache = ref(null)
const compares = ref([]) // [{ sensor, address, data }]

const meta = computed(() => historyData.value?.sensor || null)
const swInfo = computed(() => switchStateInfo(meta.value?.type))
const displayAddress = computed(() => {
  const ma = meta.value?.address
  if (ma && ma !== props.sensor) return ma
  return props.address || ma || props.sensor
})
const sensorMineCode = computed(() => meta.value?.mine || props.mineCode)
const sensorMineName = computed(() => meta.value?.mineName || props.mineName || props.mineCode)
const isStat5m = computed(() => historyData.value?.mode === 'stat5m')
const focusRuleTip = computed(() => {
  const lbl = localFocusLabel.value || ''
  if (lbl.includes('读数突升')) {
    return '读数突升：相邻 5 分钟内原始读数上涨（甲烷 ≥0.20% 或 CO ≥5ppm），且涨幅 ≥ 该点前 30 分钟正常晃动幅度的 3 倍；前后 15 分钟未触发正式报警'
  }
  if (lbl.includes('5分钟尖峰')) {
    return '5分钟尖峰：矿上按秒统计的 5 分钟最大值，较前后相邻两段均值高出甲烷 ≥0.20% 或 CO ≥5ppm，且前后平稳；前后 15 分钟未触发正式报警'
  }
  return ''
})
const hasValidAnalogSummary = computed(() => historyData.value?.summary?.maxValue != null)

const hasPlottableData = computed(() => {
  const primaryPts = displayedPoints.value
  const primaryHas = primaryPts.some((p) => (isStat5m.value ? (p.avg != null || p.max != null || p.min != null) : p.v != null))
  if (primaryHas) return true
  return compares.value.some((c) => {
    const pts = c.data?.points || []
    const isSt = c.data?.mode === 'stat5m'
    return pts.some((p) => (!hideCal.value || (p.status & 4) === 0) && (isSt ? (p.avg != null || p.max != null) : p.v != null))
  })
})

const emptyHint = computed(() => {
  const hd = historyData.value
  const rawPts = hd?.points || []
  const spanText = hd ? `${shortTime(hd.from)} 至 ${shortTime(hd.to)}` : '所选时段'
  if (hideCal.value && rawPts.length > 0 && displayedPoints.value.length === 0) {
    return {
      title: '隐藏标校尖峰后，该时段暂无其他有效读数',
      sub: `${spanText} 共有 ${rawPts.length} 条标校读数，关闭「隐藏标校尖峰」即可恢复查看。`,
      canRestoreCal: true,
    }
  }
  if (rawPts.length > 0) {
    return {
      title: '该时段无有效读数（均为断线/故障状态）',
      sub: `${spanText} 仅记录到 ${rawPts.length} 条非有效采样，未能绘制连续波形，可切换更长时段查看断线前走势。`,
      canRestoreCal: false,
    }
  }
  return {
    title: '所选时段内暂无历史读数',
    sub: `${spanText} 该测点未上传有效采样（可能处于持续断线/离线状态或测点刚变更）。可切换 24 小时或 7 天查看历史走势。`,
    canRestoreCal: false,
  }
})

const emptyEventSummary = computed(() => {
  const out = []
  if (localFocusTime.value) {
    out.push({
      label: `定位事件 · ${localFocusLabel.value || '报警'}`,
      time: shortTime(localFocusTime.value),
      tone: 'focus',
    })
  }
  for (const b of (historyData.value?.bands || []).slice(0, 3)) {
    out.push({
      label: b.typeName,
      time: `${shortTime(b.start)} → ${b.ended ? shortTime(b.end) : '进行中'}`,
      tone: b.kind,
    })
  }
  return out
})

const presetItems = computed(() => {
  const list = []
  if (props.alarmWindow || activePreset.value === 'alarm') {
    list.push({ value: 'alarm', label: '报警时段', dot: '#ff3d57' })
  }
  list.push(
    { value: '1h', label: '1h' },
    { value: '6h', label: '6h' },
    { value: '24h', label: '24h' },
    { value: '7d', label: '7d' },
    { value: '30d', label: '30d' },
    { value: 'custom', label: '自定义' },
  )
  return list
})

const liveVal = computed(() => {
  const pts = historyData.value?.points
  if (pts?.length) {
    const last = pts[pts.length - 1]
    if (last.v != null) return last.v
  }
  return meta.value?.currentValue ?? null
})
const currentTone = computed(() => {
  if (!meta.value) return ''
  if (meta.value.analog && meta.value.alarmMax > 0 && liveVal.value >= meta.value.alarmMax) return 'alarm'
  if ((meta.value.currentStatus & 128) !== 0) return 'fault'
  if ((meta.value.currentStatus & 4) !== 0) return 'cal'
  return ''
})
const hasAnyLimit = computed(() => {
  const m = meta.value
  return !!(m && (m.alarmMax > 0 || m.alarmMin > 0 || m.cutoffMax > 0 || m.recoverMax > 0))
})

const modeLabel = computed(() => {
  const m = historyData.value?.mode
  if (m === 'stat5m') return '5 分钟统计包络'
  if (m === 'switch') return '开关量阶梯'
  return '原始监测曲线'
})

const displayedPoints = computed(() => {
  const pts = historyData.value?.points || []
  if (!hideCal.value || !meta.value?.analog) return pts
  return pts.filter((p) => (p.status & 4) === 0)
})

const totalPages = computed(() => Math.max(1, Math.ceil(displayedPoints.value.length / PAGE_SIZE)))
const pagedPoints = computed(() => {
  const rev = [...displayedPoints.value].reverse()
  return rev.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE)
})

const alarmBandCount = computed(() => (historyData.value?.bands || []).filter((b) => b.kind === 'alarm').length)
const visibleBands = computed(() => (historyData.value?.bands || []).filter((b) => !(hideCal.value && b.kind === 'calibrate')))
const legendBandKinds = computed(() => {
  const kinds = { alarm: false, fault: false, calibrate: false }
  for (const b of visibleBands.value) {
    if (b.kind === 'alarm') kinds.alarm = true
    else if (b.kind === 'calibrate') kinds.calibrate = true
    else kinds.fault = true
  }
  return kinds
})
const syncedPoint = computed(() => (syncedAscIdx.value >= 0 ? displayedPoints.value[syncedAscIdx.value] || null : null))
const syncedRevIdx = computed(() => (syncedAscIdx.value >= 0 ? displayedPoints.value.length - 1 - syncedAscIdx.value : -1))
function rowRevIdx(i) {
  return (page.value - 1) * PAGE_SIZE + i
}

const unreachedLimitBadge = computed(() => {
  if (!meta.value?.analog || fullThreshold.value) return false
  const lim = meta.value.alarmMax
  const max = historyData.value?.summary?.maxValue
  return lim > 0 && max != null && max < lim * 0.5
})

// 对比测点单位计算（模拟量最多 2 个不同单位）
const activeAnalogUnits = computed(() => {
  const units = []
  if (meta.value?.analog) units.push(unitClean(meta.value.unit) || '数值')
  for (const c of compares.value) {
    if (c.data?.sensor?.analog) {
      const u = unitClean(c.data.sensor.unit) || '数值'
      if (!units.includes(u)) units.push(u)
    }
  }
  return units
})

const cmpCandidates = computed(() => {
  const all = minePointsCache.value || []
  const used = new Set([props.sensor, ...compares.value.map((c) => c.sensor)])
  const kw = cmpSearch.value.toLowerCase()
  return all
    .filter((p) => !used.has(p.code))
    .filter((p) => !kw || `${p.address} ${p.typeName} ${p.code}`.toLowerCase().includes(kw))
    .slice(0, 40)
})

function isCompareBlocked(pt) {
  if (!pt.analog) return false
  const u = unitClean(pt.unit) || '数值'
  return activeAnalogUnits.value.length >= 2 && !activeAnalogUnits.value.includes(u)
}

function unitClean(u) { return u === '%CH4' ? '%' : (u || '') }
function shortTime(ts) { return ts ? ts.slice(5, 16) : '—' }
function shortClock(ts) { return ts ? ts.slice(11, 16) : '' }
function shortClockSec(ts) { return ts ? ts.slice(11, 19) : '' }
function fmtStat(v) { return v == null ? '—' : (Math.abs(v) < 10 ? Number(v).toFixed(2) : Number(v).toFixed(1)) }
function isPointFault(pt) {
  return ((pt?.status || 0) & 240) !== 0
}
function hasPointCutoff(pt) {
  if (!pt) return false
  if (((pt.status || 0) & 2) !== 0) return true
  const bands = historyData.value?.bands
  if (!bands?.length || !pt.t) return false
  return bands.some((b) => b.type === '002' && pt.t >= b.start && (!b.end || pt.t <= b.end))
}
function isPointOver(pt) {
  const m = meta.value
  if (!m || pt.v == null) return false
  if (!m.analog) {
    return swInfo.value.alarmVal != null && Math.round(Number(pt.v)) === swInfo.value.alarmVal
  }
  if (m.alarmMax > 0 && pt.v >= m.alarmMax) return true
  if (m.alarmMin > 0 && pt.v <= m.alarmMin) return true
  return false
}
function switchLabel(v, sensorType = meta.value?.type) {
  return switchStateLabel(sensorType, v)
}
function switchHoldNote(revIdx) {
  const pts = displayedPoints.value
  const ascIdx = pts.length - 1 - revIdx
  if (ascIdx < 0 || ascIdx >= pts.length) return '—'
  if (historyData.value?.summary?.downsampled) {
    if (ascIdx === pts.length - 1) return '最新采样状态'
    const cur = pts[ascIdx]
    const next = pts[ascIdx + 1]
    const sec = Math.max(0, Math.round((parseWallMs(next.t) - parseWallMs(cur.t)) / 1000))
    return `保持至 ${shortClockSec(next.t)}（${duration(sec)}）`
  }
  if (ascIdx > 0) {
    const prev = pts[ascIdx - 1]
    const cur = pts[ascIdx]
    if (prev.v != null && cur.v != null && prev.v !== cur.v) {
      return `状态跳变：${switchLabel(prev.v)} → ${switchLabel(cur.v)}`
    }
  }
  return '—'
}

function toInputDt(str) { return str ? str.replace(' ', 'T').slice(0, 16) : '' }
function fromInputDt(str) { return str ? str.replace('T', ' ') + ':00' : null }

function computeRange(preset) {
  if (preset === 'alarm' && props.from && props.to) {
    return { from: props.from, to: props.to }
  }
  return computePresetRange(preset, props.screenData?.updateTime)
}

function jumpPreset(val) {
  activePreset.value = val
  onPresetChange(val)
}

function onPresetChange(val) {
  if (val === 'custom') {
    customFrom.value = toInputDt(currentFrom.value || computeRange('24h').from)
    customTo.value = toInputDt(currentTo.value || computeRange('24h').to)
    return
  }
  const r = computeRange(val)
  currentFrom.value = r.from
  currentTo.value = r.to
  loadHistory()
}

function applyCustomRange() {
  const f = fromInputDt(customFrom.value)
  const t = fromInputDt(customTo.value)
  const fMs = parseWallMs(f)
  const tMs = parseWallMs(t)
  if (!Number.isFinite(fMs) || !Number.isFinite(tMs) || fMs >= tMs) {
    error.value = '请选择有效的自定义起止时间（结束时间须晚于开始时间）'
    return
  }
  const diffDays = (tMs - fMs) / 86400000
  if (diffDays > 30) {
    error.value = '单次测点历史查询跨度不能超过 30 天'
    return
  }
  currentFrom.value = f
  currentTo.value = t
  loadHistory()
}

function focusOnBand(b) {
  const { from, to } = computeAlarmWindow({ start: b.start, end: b.ended ? b.end : null }, props.screenData?.updateTime)
  currentFrom.value = from
  currentTo.value = to
  localFocusTime.value = b.start
  localFocusLabel.value = b.typeName || '报警'
  activePreset.value = 'custom'
  customFrom.value = toInputDt(currentFrom.value)
  customTo.value = toInputDt(currentTo.value)
  loadHistory()
}

// ---- 数据拉取 ----
let reqSeq = 0
async function loadHistory() {
  const seq = ++reqSeq
  loading.value = true
  error.value = ''
  page.value = 1
  syncedAscIdx.value = -1
  syncedBandKey.value = null
  curveGapCount.value = 0
  primaryIndexByTime = new Map()
  lastHoverWallMs = NaN
  const range = currentFrom.value && currentTo.value
    ? { from: currentFrom.value, to: currentTo.value }
    : computeRange(activePreset.value)
  currentFrom.value = range.from
  currentTo.value = range.to
  if (activePreset.value === 'custom') {
    customFrom.value = toInputDt(range.from)
    customTo.value = toInputDt(range.to)
  }

  try {
    const main = await fetchSensorHistory({ sensor: props.sensor, from: range.from, to: range.to }, props.mock, props.screenData)
    if (seq !== reqSeq) return
    historyData.value = main
    // 同步刷新已有对比测点到同一时间窗
    if (compares.value.length) {
      const updated = await Promise.all(
        compares.value.map(async (c) => {
          try {
            const d = await fetchSensorHistory({ sensor: c.sensor, from: range.from, to: range.to }, props.mock, props.screenData)
            return { ...c, data: d }
          } catch {
            return c
          }
        })
      )
      if (seq === reqSeq) compares.value = updated
    }
    await nextTick()
    renderChart()
  } catch (e) {
    if (seq !== reqSeq) return
    if (e.name === 'AuthLost') {
      emit('auth-lost', e.code)
      return
    }
    error.value = e.message || '加载测点历史曲线失败'
  } finally {
    if (seq === reqSeq) loading.value = false
  }
}

async function toggleComparePicker() {
  cmpOpen.value = !cmpOpen.value
  if (cmpOpen.value && !minePointsCache.value) {
    cmpLoading.value = true
    try {
      const res = await fetchMinePoints(sensorMineCode.value, props.mock, props.screenData)
      minePointsCache.value = res.points || []
    } catch {
      minePointsCache.value = []
    } finally {
      cmpLoading.value = false
    }
  }
}

async function addCompare(pt) {
  if (compares.value.length >= 3 || isCompareBlocked(pt)) return
  cmpOpen.value = false
  try {
    const data = await fetchSensorHistory({ sensor: pt.code, from: currentFrom.value, to: currentTo.value }, props.mock, props.screenData)
    compares.value = [...compares.value, { sensor: pt.code, address: pt.address, data }]
    await nextTick()
    renderChart()
  } catch (e) {
    if (e.name === 'AuthLost') emit('auth-lost', e.code)
  }
}

async function removeCompare(code) {
  compares.value = compares.value.filter((c) => c.sensor !== code)
  await nextTick()
  renderChart({ animate: false })
}

// ---- 图表 ↔ 底部历史明细双向联动 ----
async function scrollSyncedReadingIntoView(revIdx) {
  if (revIdx < 0) return
  const targetPage = Math.floor(revIdx / PAGE_SIZE) + 1
  if (page.value !== targetPage) {
    page.value = targetPage
    await nextTick()
  }
  const body = detailBodyEl.value
  if (!body) return
  const rowEl = body.querySelector(`[data-rev-idx="${revIdx}"]`)
  if (!rowEl) return
  const headH = 28
  const viewH = Math.max(40, body.clientHeight - headH)
  body.scrollTop = Math.max(0, rowEl.offsetTop - headH - viewH / 2 + rowEl.clientHeight / 2)
}

function scrollSyncedBandIntoView(bandKey) {
  const body = bandsBodyEl.value
  if (!body || !bandKey) return
  const rows = body.querySelectorAll('[data-band-key]')
  for (const el of rows) {
    if (el.getAttribute('data-band-key') === bandKey) {
      body.scrollTop = Math.max(0, el.offsetTop - body.clientHeight / 2 + el.clientHeight / 2)
      break
    }
  }
}

function onChartAxisPointer(event) {
  if (syncingFromTable) return
  const xInfo = event?.axesInfo?.find((a) => a.axisDim === 'x')
  if (!xInfo || xInfo.value == null) return
  const wallMs = localAxisMsToWallMs(xInfo.value)
  if (!Number.isFinite(wallMs)) return
  lastHoverWallMs = wallMs
  const pts = displayedPoints.value
  const ascIdx = findNearestPointIndex(pts, wallMs)
  if (ascIdx >= 0 && ascIdx !== syncedAscIdx.value) {
    syncedAscIdx.value = ascIdx
    if (detailTab.value === 'readings') scrollSyncedReadingIntoView(pts.length - 1 - ascIdx)
  }
  const toMs = parseWallMs(historyData.value?.to)
  const hit = findBandsNearTime(historyData.value?.bands, wallMs, toMs, 20)[0]
  const nextBandKey = hit?.key || null
  if (nextBandKey !== syncedBandKey.value) {
    syncedBandKey.value = nextBandKey
    if (detailTab.value === 'bands' && nextBandKey) scrollSyncedBandIntoView(nextBandKey)
  }
}

function onReadingRowEnter(pt, revIdx) {
  const ascIdx = displayedPoints.value.length - 1 - revIdx
  if (ascIdx >= 0) syncedAscIdx.value = ascIdx
  lastHoverWallMs = parseWallMs(pt.t)
  if (!chart || !hasPlottableData.value) return
  const dataIndex = primaryIndexByTime.get(pt.t)
  if (dataIndex == null) return
  syncingFromTable = true
  chart.dispatchAction({
    type: 'showTip',
    seriesIndex: isStat5m.value ? 1 : 0,
    dataIndex,
  })
  clearTimeout(tableSyncTimer)
  tableSyncTimer = setTimeout(() => { syncingFromTable = false }, 80)
}

function resetDetailSync() {
  syncedAscIdx.value = -1
  syncedBandKey.value = null
  page.value = 1
  if (detailBodyEl.value) detailBodyEl.value.scrollTop = 0
}

// ---- ECharts 波形绘制（支持原始断弧 / 5m包络 / 开关量底轨 / 最多4点对比 / 标校隐藏 / 阈值全景） ----
const chartEl = ref(null)
let chart = null
let resizeObserver = null

function renderChart({ animate = true } = {}) {
  if (!chartEl.value || !historyData.value || !hasPlottableData.value) return
  if (!chart) {
    chart = echarts.init(chartEl.value)
    chart.on('updateAxisPointer', onChartAxisPointer)
  }
  chart.resize()

  const hd = historyData.value
  const s = hd.sensor
  const primaryUnit = unitClean(s.unit) || (s.analog ? '数值' : '状态')
  const hasSwitchCompare = compares.value.some((c) => !c.data?.sensor?.analog)
  const isSwitchOnly = !s.analog && !compares.value.some((c) => c.data?.sensor?.analog)
  const hasBottomSwitchBand = s.analog && hasSwitchCompare
  const fromMs = parseWallMs(hd.from)
  const toMs = parseWallMs(hd.to)
  const spanMs = Math.max(0, toMs - fromMs)

  // 构建 Y 轴列表（最多 2 个模拟量轴 + 可选底轨开关量轴）
  const analogUnits = activeAnalogUnits.value
  const leftPad = isSwitchOnly ? 68 : 56
  const grids = hasBottomSwitchBand
    ? [
        { left: leftPad, right: analogUnits.length > 1 ? 56 : 24, top: 76, bottom: '25%' },
        { left: leftPad, right: analogUnits.length > 1 ? 56 : 24, top: '79%', bottom: 48 },
      ]
    : [{ left: leftPad, right: analogUnits.length > 1 ? 56 : 24, top: 76, bottom: 52 }]

  const xAxes = grids.map((_, gi) => ({
    type: 'time',
    gridIndex: gi,
    min: hd.from,
    max: hd.to,
    axisLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.24)' } },
    axisTick: { show: false },
    axisLabel: {
      show: gi === grids.length - 1,
      color: '#8fb0d2',
      fontSize: 11,
      fontFamily: 'var(--num)',
      hideOverlap: true,
      formatter: (val) => formatAxisTick(val, spanMs),
    },
    splitLine: { show: false },
  }))

  // 主模拟量纵轴极值计算（支持含阈值全景 vs 自动放大，且绝不裁掉已显示的报警阈值线）
  const yAxes = []
  const validPrimary = displayedPoints.value.map((p) => (isStat5m.value ? p.max : p.v)).filter((v) => v != null)
  const validPrimaryMin = displayedPoints.value.map((p) => (isStat5m.value ? p.min : p.v)).filter((v) => v != null)
  const pMax = validPrimary.length ? Math.max(...validPrimary) : 0
  const pMin = validPrimaryMin.length ? Math.min(...validPrimaryMin) : 0
  const showRails = !!(s.analog && (fullThreshold.value || (s.alarmMax > 0 && pMax >= s.alarmMax * 0.5)))

  const hasState2 = isSwitchOnly && validPrimary.some((v) => v >= 2)
  if (isSwitchOnly) {
    const info = switchStateInfo(s.type)
    yAxes.push({
      type: 'value',
      gridIndex: 0,
      min: -0.25,
      max: hasState2 ? 2.25 : 1.25,
      interval: 0.25,
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: {
        fontSize: 13,
        fontWeight: 600,
        margin: 12,
        color: (val) => {
          const n = Number(val)
          if (info.alarmVal != null && n === info.alarmVal) return '#ff8596'
          return '#9fe9ff'
        },
        formatter: (v) => (Number.isInteger(v) && v >= 0 && v < info.states.length ? info.states[v] : ''),
      },
      splitLine: { show: false },
    })
  } else {
    let y0Max = undefined
    const niceCeil = (v) => {
      if (v <= 1) return Math.ceil(v * 10) / 10
      if (v <= 10) return Math.ceil(v)
      if (v <= 50) return Math.ceil(v / 5) * 5
      return Math.ceil(v / 10) * 10
    }
    if (s.analog) {
      const visibleRail = Math.max(
        showRails && s.alarmMax > 0 ? s.alarmMax : 0,
        s.alarmMin > 0 ? s.alarmMin : 0,
        fullThreshold.value && s.cutoffMax > 0 ? s.cutoffMax : 0,
        showRecover.value && s.recoverMax > 0 ? s.recoverMax : 0,
      )
      if (visibleRail > 0) {
        y0Max = niceCeil(Math.max(pMax, visibleRail) * 1.12)
      } else if (s.alarmMax > 0 && pMax < s.alarmMax * 0.5) {
        y0Max = niceCeil(Math.max(pMax * 1.45, s.type === '0004' ? 10 : 0.4))
      } else if (pMax === 0) {
        y0Max = s.type === '0004' ? 10 : 1
      }
    }
    yAxes.push({
      type: 'value',
      name: analogUnits[0] || primaryUnit,
      nameGap: 10,
      nameTextStyle: { color: '#8fe9ff', fontSize: 11, padding: [0, 0, 0, -6] },
      gridIndex: 0,
      min: pMin < 0 ? undefined : 0,
      max: y0Max,
      splitNumber: 5,
      axisLabel: { color: '#8fb0d2', fontSize: 11, fontFamily: 'var(--num)' },
      splitLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.09)', type: 'dashed' } },
    })
    if (analogUnits.length > 1) {
      yAxes.push({
        type: 'value',
        name: analogUnits[1],
        nameGap: 10,
        nameTextStyle: { color: '#2ee8a5', fontSize: 11 },
        gridIndex: 0,
        position: 'right',
        min: 0,
        splitNumber: 5,
        axisLabel: { color: '#2ee8a5', fontSize: 11, fontFamily: 'var(--num)' },
        splitLine: { show: false },
      })
    }
    if (hasBottomSwitchBand) {
      yAxes.push({
        type: 'value',
        name: '开关量',
        nameTextStyle: { color: '#8fb0d2', fontSize: 10 },
        gridIndex: 1,
        min: -0.25,
        max: 1.25,
        interval: 0.25,
        axisLabel: { color: '#8fb0d2', fontSize: 10, formatter: (v) => (v === 1 ? '开/1' : v === 0 ? '停/0' : '') },
        splitLine: { show: false },
      })
    }
  }

  // 柔和背景时段色带：先合并同类型重叠/紧连记录（避免图上出现两个标校/超限），相邻不同色带自动错层
  const bandsShown = mergeVisualBands(visibleBands.value, hd.to)
  const bandTiers = staggerBandTiers(bandsShown, fromMs, toMs)
  const markAreas = bandsShown.map((b) => {
    const topCol = b.kind === 'alarm'
      ? 'rgba(255, 61, 87, 0.16)'
      : b.kind === 'calibrate'
        ? 'rgba(110, 168, 254, 0.14)'
        : 'rgba(255, 154, 46, 0.15)'
    const botCol = b.kind === 'alarm'
      ? 'rgba(255, 61, 87, 0.03)'
      : b.kind === 'calibrate'
        ? 'rgba(110, 168, 254, 0.03)'
        : 'rgba(255, 154, 46, 0.03)'
    const txt = b.kind === 'alarm' ? '#ff8596' : b.kind === 'calibrate' ? '#9bc3ff' : '#ffcb8a'
    const narrowBorder = b.ended && b.durationSec != null && b.durationSec < 60
      ? (b.kind === 'alarm' ? 'rgba(255, 92, 114, 0.55)' : b.kind === 'calibrate' ? 'rgba(110, 168, 254, 0.5)' : 'rgba(255, 168, 66, 0.55)')
      : 'transparent'
    const tier = bandTiers.get(b.key) || 0
    return [
      {
        name: b.label,
        xAxis: b.start,
        itemStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: topCol },
            { offset: 1, color: botCol },
          ]),
          borderColor: narrowBorder,
          borderWidth: narrowBorder === 'transparent' ? 0 : 1,
        },
        label: {
          show: true,
          position: 'insideTop',
          color: txt,
          fontSize: 11,
          distance: tier ? 26 : 6,
          backgroundColor: 'rgba(5, 16, 36, 0.72)',
          padding: [1, 5],
          borderRadius: 2,
        },
      },
      { xAxis: b.end || hd.to },
    ]
  })

  // 阈值线 / 开关量状态基线（仅画主测点，保持画面干净不缠丝）
  const markLines = []
  if (isSwitchOnly) {
    const info = switchStateInfo(s.type)
    const levels = hasState2 ? [0, 1, 2] : [0, 1]
    for (const lv of levels) {
      const isAlarmRail = info.alarmVal != null && lv === info.alarmVal
      markLines.push({
        yAxis: lv,
        lineStyle: {
          color: isAlarmRail ? 'rgba(255, 107, 127, 0.28)' : 'rgba(79, 216, 255, 0.18)',
          type: 'dashed',
          width: 1,
        },
        label: { show: false },
      })
    }
  } else if (s.analog) {
    if (s.alarmMax > 0 && showRails) {
      markLines.push({
        yAxis: s.alarmMax,
        lineStyle: { color: '#ff4d64', type: [5, 4], width: 1.3 },
        label: { formatter: `报警 ${s.alarmMax}${primaryUnit}`, color: '#ff8091', fontSize: 11, position: 'insideEndTop' },
      })
    }
    if (s.alarmMin > 0) {
      markLines.push({
        yAxis: s.alarmMin,
        lineStyle: { color: '#ff4d64', type: [5, 4], width: 1.3 },
        label: { formatter: `下限 ${s.alarmMin}${primaryUnit}`, color: '#ff8091', fontSize: 11, position: 'insideEndBottom' },
      })
    }
    if (s.cutoffMax > 0 && fullThreshold.value) {
      markLines.push({
        yAxis: s.cutoffMax,
        lineStyle: { color: '#ff9a2e', type: [3, 3], width: 1.2 },
        label: { formatter: `断电 ${s.cutoffMax}${primaryUnit}`, color: '#ffc47e', fontSize: 11, position: 'insideEndTop' },
      })
    }
    if (showRecover.value && s.recoverMax > 0) {
      markLines.push({
        yAxis: s.recoverMax,
        lineStyle: { color: '#2ee8a5', type: [4, 4], width: 1.3 },
        label: { formatter: `复电 ${s.recoverMax}${primaryUnit}`, color: '#8af7cc', fontSize: 11, position: 'insideEndBottom' },
      })
    }
  }
  const focusMs = parseWallMs(localFocusTime.value)
  if (Number.isFinite(focusMs) && focusMs >= fromMs && focusMs <= toMs) {
    const focusOnBand = bandsShown.some((b) => Math.abs(b.startMs - focusMs) <= 60_000)
    const focusTag = focusOnBand
      ? `定位 ${shortClock(localFocusTime.value)}`
      : `定位 · ${localFocusLabel.value || shortClock(localFocusTime.value)}`
    markLines.push({
      xAxis: localFocusTime.value,
      lineStyle: { color: '#ffd23f', width: 1.4, type: 'dashed' },
      label: {
        formatter: focusTag,
        color: '#ffe580',
        fontSize: 11,
        rotate: 0,
        position: 'end',
        distance: 8,
        backgroundColor: 'rgba(18, 28, 48, 0.92)',
        borderColor: 'rgba(255, 210, 63, 0.5)',
        borderWidth: 1,
        borderRadius: 2,
        padding: [2, 6],
      },
    })
  }

  const series = []
  const seriesMeta = []
  if (isStat5m.value && s.analog) {
    // 5 分钟统计包络：下沿 min + 上沿 max + 均值主线
    const maxCurve = buildCurveSeries(hd.points, 'max', { hideCal: hideCal.value })
    const avgCurve = buildCurveSeries(hd.points, 'avg', { hideCal: hideCal.value })
    const minCurve = buildCurveSeries(hd.points, 'min', { hideCal: hideCal.value })
    curveGapCount.value = avgCurve.gapCount
    primaryIndexByTime = avgCurve.indexByTime
    seriesMeta.push(
      { analog: true, sensorType: s.type, unit: primaryUnit },
      { analog: true, sensorType: s.type, unit: primaryUnit },
      { analog: true, sensorType: s.type, unit: primaryUnit },
    )
    series.push(
      {
        name: `${displayAddress.value} (5m最大)`,
        type: 'line',
        xAxisIndex: 0,
        yAxisIndex: 0,
        symbol: 'none',
        smooth: 0.25,
        connectNulls: false,
        lineStyle: { color: 'rgba(34, 228, 255, 0.55)', width: 1.2, type: 'dashed' },
        areaStyle: { color: 'rgba(34, 228, 255, 0.12)' },
        data: maxCurve.data,
        markArea: markAreas.length ? { silent: true, data: markAreas } : undefined,
        markLine: markLines.length ? { silent: true, symbol: 'none', data: markLines } : undefined,
      },
      {
        name: `${displayAddress.value} (5m均值)`,
        type: 'line',
        xAxisIndex: 0,
        yAxisIndex: 0,
        symbol: avgCurve.symbol,
        symbolSize: avgCurve.symbolSize,
        showSymbol: avgCurve.showSymbol,
        smooth: 0.3,
        connectNulls: false,
        lineStyle: { color: '#22e4ff', width: 2.2, shadowColor: 'rgba(34, 228, 255, 0.45)', shadowBlur: 8 },
        data: avgCurve.data,
      },
      {
        name: `${displayAddress.value} (5m最小)`,
        type: 'line',
        xAxisIndex: 0,
        yAxisIndex: 0,
        symbol: 'none',
        smooth: 0.25,
        connectNulls: false,
        lineStyle: { color: 'rgba(110, 175, 235, 0.42)', width: 1, type: 'dotted' },
        data: minCurve.data,
      },
    )
  } else {
    const rawCurve = buildCurveSeries(hd.points, 'v', { hideCal: hideCal.value })
    curveGapCount.value = rawCurve.gapCount
    primaryIndexByTime = rawCurve.indexByTime
    seriesMeta.push({ analog: !!s.analog, sensorType: s.type, unit: primaryUnit })
    series.push({
      name: displayAddress.value,
      type: 'line',
      xAxisIndex: 0,
      yAxisIndex: 0,
      step: s.analog ? false : 'end',
      smooth: s.analog ? 0.2 : false,
      symbol: rawCurve.symbol,
      symbolSize: s.analog ? rawCurve.symbolSize : (rawCurve.sparse ? 5 : 6),
      showSymbol: rawCurve.showSymbol,
      connectNulls: false,
      lineStyle: { color: '#22e4ff', width: s.analog ? 2.2 : 2.6, shadowColor: 'rgba(34, 228, 255, 0.5)', shadowBlur: 10 },
      areaStyle: s.analog ? {
        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
          { offset: 0, color: 'rgba(34, 228, 255, 0.28)' },
          { offset: 0.85, color: 'rgba(34, 228, 255, 0.03)' },
          { offset: 1, color: 'rgba(34, 228, 255, 0)' },
        ]),
      } : undefined,
      data: rawCurve.data,
      markArea: markAreas.length ? { silent: true, data: markAreas } : undefined,
      markLine: markLines.length ? { silent: true, symbol: 'none', data: markLines } : undefined,
    })
  }

  // 叠加最多 3 个对比测点
  compares.value.forEach((c, idx) => {
    const cs = c.data?.sensor
    if (!cs) return
    const col = CMP_COLORS[idx % CMP_COLORS.length]
    const isSw = !cs.analog
    const unit = unitClean(cs.unit) || '数值'
    const gridIdx = isSw && hasBottomSwitchBand ? 1 : 0
    const yAxisIdx = isSw
      ? (hasBottomSwitchBand ? yAxes.length - 1 : 0)
      : Math.max(0, analogUnits.indexOf(unit))
    const cmpCurve = buildCurveSeries(c.data.points || [], c.data.mode === 'stat5m' ? 'avg' : 'v', { hideCal: hideCal.value, color: col })
    seriesMeta.push({ analog: !isSw, sensorType: cs.type, unit })
    series.push({
      name: cs.address && cs.address !== c.sensor ? cs.address : c.address,
      type: 'line',
      xAxisIndex: gridIdx,
      yAxisIndex: yAxisIdx,
      step: isSw ? 'end' : false,
      smooth: isSw ? false : 0.2,
      symbol: cmpCurve.symbol,
      symbolSize: Math.min(4, cmpCurve.symbolSize),
      showSymbol: cmpCurve.showSymbol,
      connectNulls: false,
      lineStyle: { color: col, width: 1.8 },
      itemStyle: { color: col },
      data: cmpCurve.data,
    })
  })

  chart.setOption({
    animation: animate,
    animationDuration: animate ? 360 : 0,
    axisPointer: { link: [{ xAxisIndex: 'all' }] },
    tooltip: {
      ...tooltipStyle,
      trigger: 'axis',
      axisPointer: { type: isSwitchOnly ? 'line' : 'cross', lineStyle: { color: 'rgba(34, 228, 255, 0.55)' }, crossStyle: { color: 'rgba(34, 228, 255, 0.3)' } },
      formatter: (ps) => {
        if (!ps || !ps.length) return ''
        const t = ps[0].value?.[0] || ps[0].axisValueLabel
        const rows = ps.map((p) => {
          const val = p.value?.[1]
          const mp = p.data?.metaPoint
          const sm = seriesMeta[p.seriesIndex] || { analog: !!s.analog, sensorType: s.type, unit: primaryUnit }
          const flag = mp && (mp.status & 240) !== 0 ? ' <span style="color:#ffc47e">[故障]</span>'
            : mp && (mp.status & 4) !== 0 ? ' <span style="color:#8ab8ff">[标校]</span>' : ''
          const shiftNote = mp?.shifted ? ` <span style="color:#7f9cbd;font-size:11px">(原 ${mp.origSlot?.slice(11, 16)})</span>` : ''
          let display
          if (val == null) {
            display = '断线/无有效读数'
          } else if (!sm.analog) {
            display = switchLabel(val, sm.sensorType)
          } else {
            display = typeof val === 'number' ? `${Number(val).toFixed(2).replace(/\.00$/, '')}${sm.unit && sm.unit !== '数值' ? ` ${sm.unit}` : ''}` : val
          }
          return `<div style="display:flex;align-items:center;gap:8px;margin-top:3px">
            <span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:${p.color}"></span>
            <span style="color:#cfe4fa;max-width:220px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">${p.seriesName}</span>
            <b style="margin-left:auto;font-family:var(--num);font-size:15px;color:#fff">${display}</b>${flag}${shiftNote}
          </div>`
        }).join('')
        const tMs = parseWallMs(t)
        const hasCursor = Number.isFinite(lastHoverWallMs)
        const isCompressedCarry = !s.analog && hasCursor && Number.isFinite(tMs) && Math.abs(lastHoverWallMs - tMs) > 60_000
        const titleTime = isCompressedCarry
          ? `${fmtWallMs(lastHoverWallMs)} <span style="color:#7f9cbd;font-size:11px">（状态延续自 ${shortClockSec(t)}）</span>`
          : t
        const byCursor = hasCursor ? findBandsNearTime(hd.bands, lastHoverWallMs, toMs, 25) : []
        const byPoint = !isCompressedCarry ? findBandsNearTime(hd.bands, tMs, toMs, 15) : []
        const seenBand = new Set()
        const hitBands = [...byCursor, ...byPoint].filter((b) => {
          if (seenBand.has(b.key)) return false
          seenBand.add(b.key)
          return true
        })
        const bandText = hitBands.map((b) => {
          const span = b.ended && b.end
            ? `${shortClockSec(b.start)}–${shortClockSec(b.end)}${b.durationSeconds != null ? `，${duration(b.durationSeconds)}` : ''}`
            : `${shortClockSec(b.start)} 起进行中`
          const reason = b.report?.reason ? `，${b.report.reason}` : ''
          return `${b.typeName}（${span}${reason}）`
        }).join(' · ')
        const bandHtml = hitBands.length
          ? `<div style="margin-top:6px;padding-top:5px;border-top:1px solid rgba(79,216,255,0.2);font-size:12px;color:#ffb3bd">
              时段事件：${bandText}
            </div>`
          : ''
        return `<div style="min-width:220px"><div style="font-family:var(--num);color:#8fe9ff;font-size:12px">${titleTime}</div>${rows}${bandHtml}</div>`
      },
    },
    grid: grids,
    xAxis: xAxes,
    yAxis: yAxes,
    dataZoom: [
      { type: 'inside', xAxisIndex: grids.map((_, i) => i) },
      {
        type: 'slider',
        xAxisIndex: grids.map((_, i) => i),
        height: 18,
        bottom: 8,
        moveHandleSize: 0,
        brushSelect: false,
        showDataShadow: !!s.analog,
        borderColor: 'rgba(79, 216, 255, 0.18)',
        backgroundColor: 'rgba(4, 14, 30, 0.65)',
        fillerColor: 'rgba(34, 228, 255, 0.14)',
        handleSize: '85%',
        handleStyle: { color: '#22e4ff', borderColor: '#8fe9ff', borderWidth: 1 },
        textStyle: { color: '#7f9cbd', fontSize: 11 },
      },
    ],
    series,
  }, true)
}

function exportCsv() {
  const rows = displayedPoints.value
  if (!rows.length) return
  const hdr = isStat5m.value
    ? ['时间', '均值', '最大值', '最小值', '单位', '状态位']
    : ['时间', '读数', '单位', '状态位']
  const lines = [hdr.join(',')]
  for (const p of rows) {
    if (isStat5m.value) {
      lines.push([p.t, p.avg ?? '', p.max ?? '', p.min ?? '', unitClean(meta.value?.unit), p.status].join(','))
    } else {
      lines.push([p.t, meta.value?.analog ? (p.v ?? '') : switchLabel(p.v), unitClean(meta.value?.unit), p.status].join(','))
    }
  }
  const blob = new Blob(['\ufeff' + lines.join('\n')], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${sensorMineName.value}_${props.sensor}_历史读数.csv`
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

watch(detailTab, async (tab) => {
  await nextTick()
  if (tab === 'readings' && syncedRevIdx.value >= 0) {
    scrollSyncedReadingIntoView(syncedRevIdx.value)
  } else if (tab === 'bands' && syncedBandKey.value) {
    scrollSyncedBandIntoView(syncedBandKey.value)
  }
})

watch([fullThreshold, showRecover, hideCal], async () => {
  page.value = 1
  syncedAscIdx.value = -1
  await nextTick()
  renderChart({ animate: false })
})

watch(() => [props.sensor, props.from, props.to, props.preset, props.focusTime, props.focusLabel], () => {
  compares.value = []
  minePointsCache.value = null
  activePreset.value = props.preset || '24h'
  currentFrom.value = props.from || null
  currentTo.value = props.to || null
  localFocusTime.value = props.focusTime || null
  localFocusLabel.value = props.focusLabel || null
  loadHistory()
})

function onDocDown(e) {
  if (cmpOpen.value && !cmpEl.value?.contains(e.target)) cmpOpen.value = false
}

onMounted(() => {
  window.addEventListener('pointerdown', onDocDown, true)
  if (typeof ResizeObserver !== 'undefined' && chartEl.value) {
    resizeObserver = new ResizeObserver(() => {
      if (chart && hasPlottableData.value) chart.resize()
    })
    resizeObserver.observe(chartEl.value)
  }
  loadHistory()
})
onBeforeUnmount(() => {
  window.removeEventListener('pointerdown', onDocDown, true)
  clearTimeout(tableSyncTimer)
  if (resizeObserver) {
    resizeObserver.disconnect()
    resizeObserver = null
  }
  if (chart) {
    chart.off('updateAxisPointer', onChartAxisPointer)
    chart.dispose()
    chart = null
  }
})
</script>

<style scoped>
.hist-view {
  display: flex;
  flex-direction: column;
  gap: 10px;
  height: 100%;
  min-height: 0;
}

.hist-hd {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 16px;
}
.hd-left { min-width: 0; flex: 1; }
.hd-r1 { display: flex; align-items: center; gap: 9px; flex-wrap: wrap; }
.mine-badge {
  padding: 2px 9px;
  font-family: var(--cn);
  font-size: 13px;
  font-weight: 600;
  color: #dff8ff;
  background: rgba(34, 228, 255, 0.16);
  border: 1px solid rgba(79, 216, 255, 0.5);
  border-radius: 2px;
  cursor: pointer;
}
.mine-badge:hover { background: rgba(34, 228, 255, 0.28); color: #fff; }
.s-addr { font-size: 18px; font-weight: 600; color: #ffffff; letter-spacing: 0.5px; }
.s-code { font-size: 12.5px; color: var(--ink-4); }

.hd-r2 { display: flex; align-items: center; gap: 12px; margin-top: 7px; flex-wrap: wrap; }
.cur-read { display: flex; align-items: baseline; gap: 7px; }
.cur-read .lbl { font-size: 12px; color: var(--ink-3); }
.cur-read .val { font-size: 24px; font-weight: 600; color: var(--st-cyan); }
.cur-read .val small { font-size: 13px; margin-left: 2px; color: var(--ink-3); font-weight: 400; }
.cur-read .val.alarm { color: var(--st-alarm-hi); text-shadow: 0 0 12px rgba(255, 61, 87, 0.5); }
.cur-read .val.fault { color: var(--st-fault-soft); }
.cur-read .val.cal { color: var(--st-cal); }
.sep { color: rgba(120, 170, 230, 0.25); }
.lims { display: flex; align-items: center; gap: 10px; font-size: 12.5px; }
.lm.red { color: var(--st-alarm-soft); }
.lm.org { color: var(--st-fault-soft); }
.lm.ok { color: var(--st-ok); }
.lm.dim { color: var(--ink-4); }
.live-tail {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: 4px;
  padding: 1px 8px;
  font-size: 11.5px;
  color: #8af7cc;
  background: rgba(46, 232, 165, 0.1);
  border: 1px solid rgba(46, 232, 165, 0.35);
  border-radius: 10px;
}
.pulse-beacon {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--st-ok);
  box-shadow: 0 0 8px var(--st-ok);
  animation: livePulse 1.8s ease-in-out infinite;
}
@keyframes livePulse { 50% { opacity: 0.35; transform: scale(0.8); } }

.hd-right { flex: none; display: flex; flex-direction: column; align-items: flex-end; gap: 7px; }
.custom-rng { display: flex; align-items: center; gap: 6px; }
.dt-inp { width: 162px; height: 28px; font-size: 12px; color-scheme: dark; }
.to-sep { font-size: 12px; color: var(--ink-3); }

/* 工具条 */
.hist-tools {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.tools-l, .tools-r { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }

.cmp-box { position: relative; }
.cmp-pop {
  position: absolute;
  left: 0;
  top: calc(100% + 6px);
  z-index: 45;
  width: 382px;
  background: rgba(4, 15, 34, 0.98);
  border: 1px solid var(--deck-border-hi);
  border-radius: 3px;
  box-shadow: 0 18px 42px rgba(0, 0, 0, 0.78), 0 0 20px rgba(34, 228, 255, 0.16);
}
.cmp-pop-hd { padding: 10px 10px 8px; border-bottom: 1px solid var(--deck-border-subtle); }
.cmp-hint { margin-top: 6px; font-size: 11.5px; color: var(--ink-3); }
.cmp-list { max-height: 256px; overflow-y: auto; padding: 5px; display: flex; flex-direction: column; gap: 3px; }
.cmp-empty { padding: 20px; text-align: center; font-size: 12.5px; color: var(--ink-3); }
.cmp-opt {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 6px 8px;
  font-family: var(--cn);
  font-size: 12.5px;
  color: var(--ink-1);
  background: transparent;
  border: none;
  border-radius: 2px;
  cursor: pointer;
  text-align: left;
}
.cmp-opt:hover:not(:disabled) { background: rgba(34, 228, 255, 0.12); }
.cmp-opt:disabled { opacity: 0.38; cursor: not-allowed; }
.co-addr { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.co-u { font-size: 11.5px; color: var(--ink-3); }

.cmp-chips { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.cmp-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 6px 0 8px;
  font-size: 12px;
  color: var(--ink-1);
  background: rgba(8, 28, 56, 0.85);
  border: 1px solid var(--deck-border);
  border-radius: 2px;
}
.cmp-chip .sw { width: 8px; height: 8px; border-radius: 50%; flex: none; }
.cmp-chip .cn { max-width: 150px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cmp-chip .cx {
  background: none;
  border: none;
  color: var(--ink-3);
  cursor: pointer;
  font-size: 14px;
  line-height: 1;
}
.cmp-chip .cx:hover { color: #ff8091; }

.mode-tag { font-size: 12px; color: var(--ink-3); }

/* 主画布 */
.chart-panel {
  position: relative;
  flex: 1;
  min-height: 360px;
  display: flex;
  flex-direction: column;
  padding: 8px 12px 6px;
}
.chart-overlay-top {
  position: absolute;
  left: 16px;
  right: 16px;
  top: 10px;
  z-index: 4;
  display: flex;
  align-items: center;
  justify-content: space-between;
  pointer-events: none;
}
.stat-pills { display: flex; align-items: center; gap: 14px; font-size: 12.5px; color: var(--ink-3); }
.stat-pills b { color: var(--ink-1); font-size: 14px; }
.stat-pills b.hi { color: var(--st-cyan); }
.stat-pills small { color: var(--ink-4); font-size: 11.5px; }
.right-badges { display: flex; align-items: center; gap: 8px; }
.unreached-badge {
  padding: 2px 9px;
  font-size: 12px;
  color: #8af7cc;
  background: rgba(46, 232, 165, 0.12);
  border: 1px solid rgba(46, 232, 165, 0.42);
  border-radius: 2px;
}
.focus-badge {
  padding: 2px 9px;
  font-size: 12px;
  color: #ffe580;
  background: rgba(255, 210, 63, 0.14);
  border: 1px solid rgba(255, 210, 63, 0.5);
  border-radius: 2px;
}
.main-chart { flex: 1; width: 100%; min-height: 330px; }
.chart-loading, .chart-error, .chart-empty {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding-top: 24px;
}
.empty-events {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 8px;
}
.empty-ev-chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 10px;
  font-size: 12px;
  color: var(--ink-2);
  background: rgba(12, 30, 58, 0.72);
  border: 1px solid rgba(79, 216, 255, 0.3);
  border-radius: 2px;
}
.empty-ev-chip.focus { color: #ffe580; background: rgba(255, 210, 63, 0.12); border-color: rgba(255, 210, 63, 0.45); }
.empty-ev-chip.alarm { color: #ffb3bd; background: rgba(255, 61, 87, 0.14); border-color: rgba(255, 61, 87, 0.45); }
.empty-ev-chip.fault { color: #ffd19b; background: rgba(255, 154, 46, 0.14); border-color: rgba(255, 154, 46, 0.45); }
.empty-ev-chip.calibrate { color: #a9ccff; background: rgba(110, 168, 254, 0.14); border-color: rgba(110, 168, 254, 0.45); }
.empty-actions { display: flex; align-items: center; gap: 10px; margin-top: 2px; }
.chart-busy {
  position: absolute;
  inset: 0;
  z-index: 6;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
  color: #dff8ff;
  background: rgba(3, 10, 24, 0.56);
  backdrop-filter: blur(2px);
}
.stat-pills .sp.dim { color: var(--ink-4); }
.chart-legend {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 11.5px;
  color: var(--ink-3);
}
.lg-item { display: inline-flex; align-items: center; gap: 5px; white-space: nowrap; }
.lg-item em { font-style: normal; color: var(--ink-4); }
.lg-line {
  width: 14px;
  height: 2px;
  border-radius: 1px;
  background: #22e4ff;
  box-shadow: 0 0 6px rgba(34, 228, 255, 0.7);
}
.lg-band {
  width: 10px;
  height: 10px;
  border-radius: 2px;
}
.lg-band.cal { background: rgba(110, 168, 254, 0.36); border: 1px solid rgba(155, 195, 255, 0.55); }
.lg-band.fault { background: rgba(255, 154, 46, 0.36); border: 1px solid rgba(255, 203, 138, 0.55); }
.lg-band.alarm { background: rgba(255, 61, 87, 0.36); border: 1px solid rgba(255, 133, 150, 0.55); }

/* 底部双页签明细坞 */
.detail-dock { flex: none; height: 222px; display: flex; flex-direction: column; padding: 10px 14px; }
.dd-hd { flex: none; display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; }
.dd-acts { display: flex; align-items: center; gap: 10px; }
.sync-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 24px;
  padding: 0 6px 0 9px;
  font-size: 11.5px;
  color: #a9f0ff;
  background: rgba(34, 228, 255, 0.12);
  border: 1px solid rgba(79, 216, 255, 0.42);
  border-radius: 2px;
}
.sync-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #22e4ff;
  box-shadow: 0 0 6px #22e4ff;
}
.sync-reset {
  padding: 0 5px;
  height: 18px;
  font-family: var(--cn);
  font-size: 11px;
  color: var(--ink-2);
  background: rgba(8, 28, 56, 0.85);
  border: 1px solid rgba(79, 216, 255, 0.32);
  border-radius: 2px;
  cursor: pointer;
}
.sync-reset:hover { color: #fff; border-color: var(--st-cyan); }
.pager { display: inline-flex; align-items: center; gap: 7px; font-size: 12px; color: var(--ink-2); }
.pg-btn {
  width: 22px;
  height: 22px;
  color: var(--ink-2);
  background: rgba(10, 30, 60, 0.72);
  border: 1px solid var(--deck-border);
  border-radius: 2px;
  cursor: pointer;
}
.pg-btn:disabled { opacity: 0.35; cursor: not-allowed; }
.dd-body { position: relative; flex: 1; min-height: 0; overflow-y: auto; }

.rd-head, .rd-row {
  display: grid;
  grid-template-columns: 176px 130px 124px 1fr;
  align-items: center;
  gap: 12px;
  padding: 0 10px;
}
.rd-head.stat, .rd-row.stat { grid-template-columns: 176px 110px 96px 96px 124px 1fr; }
.st-col { display: inline-flex; align-items: center; gap: 5px; flex-wrap: nowrap; }
.st-pill.cutoff {
  color: #ffd08a;
  background: rgba(255, 138, 42, 0.22);
  border-color: rgba(255, 154, 46, 0.62);
}
.rd-head {
  position: sticky;
  top: 0;
  z-index: 2;
  height: 28px;
  font-size: 12px;
  color: var(--ink-3);
  background: #061630;
  box-shadow: 0 -2px 0 #061630;
  border-top: 1px solid var(--deck-border-subtle);
  border-bottom: 1px solid var(--deck-border);
}
.rd-row {
  position: relative;
  height: 31px;
  font-size: 12.5px;
  color: var(--ink-2);
  border-left: 2px solid transparent;
  border-bottom: 1px solid rgba(79, 216, 255, 0.07);
  transition: background 0.12s, border-color 0.12s;
}
.rd-row:hover { background: rgba(34, 228, 255, 0.09); }
.rd-row.over { background: rgba(255, 61, 87, 0.09); }
.rd-row.cal { background: rgba(110, 168, 254, 0.08); }
.rd-row.fault { background: rgba(255, 154, 46, 0.09); }
.rd-row.near { background: rgba(34, 228, 255, 0.06); }
.rd-row.synced {
  color: #ffffff;
  background: rgba(34, 228, 255, 0.19);
  border-left-color: #22e4ff;
  box-shadow: inset 0 0 0 1px rgba(79, 216, 255, 0.34);
}
.tm-col { display: inline-flex; align-items: center; gap: 6px; }
.row-pin {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
  background: #22e4ff;
  box-shadow: 0 0 8px #22e4ff;
}
.rd-head .r, .rd-row .r { text-align: right; }
.v-col { font-weight: 600; color: var(--ink-1); }
.note-col { color: var(--ink-4); font-size: 12px; }
.rd-row.synced .note-col { color: var(--ink-2); }

.bd-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  font-size: 12.5px;
  border-left: 2px solid transparent;
  border-bottom: 1px solid rgba(79, 216, 255, 0.08);
  transition: background 0.12s, border-color 0.12s;
}
.bd-row:hover { background: var(--deck-surface-hover); }
.bd-row.synced {
  background: rgba(34, 228, 255, 0.14);
  border-left-color: #22e4ff;
}
.bd-tm { color: var(--ink-2); white-space: nowrap; }
.bd-dur { color: var(--ink-3); min-width: 64px; }
.bd-pk { color: var(--st-alarm-soft); font-weight: 600; min-width: 74px; }
.bd-rep { flex: 1; min-width: 0; color: var(--ink-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.bd-rep em { font-style: normal; color: var(--ink-4); }
.bd-rep .dim { font-style: normal; color: var(--ink-4); }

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
</style>
