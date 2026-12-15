<template>
  <div class="fan-view">
    <!-- 顶部 4 格主备风机核心指标 -->
    <section class="fan-kpis">
      <div
        class="fk hud-panel hud-corner stagger-item"
        :class="{ 'is-hot': (summary?.dualStopNow || 0) > 0 }"
        style="--si:0"
      >
        <div class="fk-top">
          <span class="fk-k">当前同停报警</span>
          <span v-if="(summary?.dualStopNow || 0) > 0" class="st-pill alarm">紧急</span>
          <span v-else class="st-pill normal">正常</span>
        </div>
        <div class="fk-v num" :class="{ red: (summary?.dualStopNow || 0) > 0 }">
          {{ summary?.dualStopNow ?? 0 }}<i>组</i>
        </div>
        <div class="fk-sub">
          {{ (summary?.dualStopNow || 0) > 0 ? '主备风机全部停机，请立即核查通风' : '全范围暂无主备同时停机' }}
        </div>
      </div>

      <div class="fk hud-panel stagger-item" style="--si:1">
        <div class="fk-top">
          <span class="fk-k">备机顶班 / 待查</span>
          <span class="fk-tag">单机运行监控</span>
        </div>
        <div class="fk-v num" :class="{ org: attentionCount > 0 }">
          {{ attentionCount }}<i>组</i>
        </div>
        <div class="fk-sub">
          备机顶班 <b class="num">{{ summary?.backupRunningNow ?? 0 }}</b>
          · 单机长停 <b class="num">{{ summary?.longStopNow ?? 0 }}</b>
          · 故障待查 <b class="num">{{ summary?.backupFaultNow ?? 0 }}</b>
        </div>
      </div>

      <div class="fk hud-panel stagger-item" style="--si:2">
        <div class="fk-top">
          <span class="fk-k">{{ daysLabel }}同停记录</span>
          <span class="fk-tag">历史累计</span>
        </div>
        <div class="fk-v num" :class="{ red: (summary?.historyCount || 0) > 0 }">
          {{ summary?.historyCount ?? 0 }}<i>次</i>
        </div>
        <div class="fk-sub">
          主扇同停 <b class="num">{{ summary?.mainHistoryCount ?? 0 }}</b> 次
          · 局扇同停 <b class="num">{{ summary?.localHistoryCount ?? 0 }}</b> 次
        </div>
      </div>

      <div class="fk hud-panel stagger-item" style="--si:3">
        <div class="fk-top">
          <span class="fk-k">纳管主备风机</span>
          <span class="fk-tag">实时监控</span>
        </div>
        <div class="fk-v num cyan">
          {{ summary?.totalGroups ?? 0 }}<i>组</i>
        </div>
        <div class="fk-sub">
          局部通风机 <b class="num">{{ summary?.localGroups ?? 0 }}</b> 组
          · 主通风机 <b class="num">{{ summary?.mainGroups ?? 0 }}</b> 组
        </div>
      </div>
    </section>

    <!-- 筛选条 + 规则说明展开 -->
    <section class="fan-filter hud-panel">
      <div class="f-row">
        <TacticalSelect
          v-model="scopeKey"
          prefix="范围"
          :options="scopeOptions"
          pop-width="180px"
          @change="loadData"
        />

        <SegmentedBar
          v-model="kindFilter"
          size="sm"
          :items="[
            { value: 'all', label: '全部风机' },
            { value: 'LOCAL', label: '局部通风机' },
            { value: 'MAIN', label: '主通风机' },
          ]"
          @update:model-value="loadData"
        />

        <SegmentedBar
          v-model="statusFilter"
          size="sm"
          :items="[
            { value: 'all', label: '全部状态' },
            { value: 'attention', label: '异常与切换' },
            { value: 'dual_stop', label: '仅同停' },
          ]"
        />

        <SegmentedBar
          v-model="days"
          size="sm"
          :items="[
            { value: 1, label: '近24h' },
            { value: 7, label: '近7天' },
            { value: 30, label: '近30天' },
          ]"
          @update:model-value="loadData"
        />

        <input
          v-model.trim="keyword"
          type="text"
          class="tac-input kw-inp"
          placeholder="搜索矿名 / 巷道 / 风机..."
        />

        <div class="f-right">
          <button
            type="button"
            class="tac-btn"
            :class="{ active: showRules }"
            @click="showRules = !showRules"
          >
            {{ showRules ? '收起规则 ▴' : '判断规则 ▾' }}
          </button>
          <button type="button" class="tac-btn" :disabled="loading" @click="loadData">刷新</button>
        </div>
      </div>

      <div v-if="showRules" class="rule-box">
        <div class="rule-item">
          <b>1. 什么时候算「同停」：</b>同一掘进面或风井的 2～4 台真实主备风机全部读数为“停”，持续满 15 秒且跨过至少 2 帧新读数，才触发「局扇同停」或「主扇同停」——自动躲开切换瞬间和 1 分钟上传周期单帧误报。
        </div>
        <div class="rule-item">
          <b>2. 单台切换不扰屏：</b>单台风机停机，但同组至少有 1 台真实备机确认正在运行且无伴生断电时，自动过滤单机报警，明细留存右侧「已过滤的单机切换」随时可查。
        </div>
        <div class="rule-item">
          <b>3. 两条安全底线：</b>① 只要伴生断电，绝不过滤；② 备机断线/故障无法确认运行时，绝不过滤。单台停机靠备机顶班超 30 分钟标注橙色「单机长停」提醒检修。
        </div>
      </div>
    </section>

    <!-- 主体双栏：左 实时主备状态 / 右 同停记录与单机切换审计 -->
    <div v-if="error && !data" class="fan-err hud-panel">
      <EmptyState :title="error" sub="请检查网络连接或稍后重试" />
      <button type="button" class="tac-btn primary" @click="loadData">重新加载</button>
    </div>

    <div v-else class="fan-split">
      <!-- 左栏：全集团主备风机实时状态 -->
      <section class="fan-col hud-panel">
        <div class="sec-hd">
          <div class="ttl">主备风机实时状态 <span class="cnt-tag num">{{ filteredGroups.length }} 组</span></div>
          <span class="sub">按风险优先排序 · 点任意风机看历史曲线</span>
        </div>

        <div v-if="loading && !data" class="fan-skel">
          <div v-for="i in 6" :key="i" class="hud-skel" style="height:78px" />
        </div>

        <div v-else-if="!filteredGroups.length" class="fan-empty">
          <EmptyState kind="calm" title="当前筛选条件下暂无主备风机" sub="可切换「全部状态」或清空关键词查看全部纳管风机" />
        </div>

        <div v-else class="grp-list deck-scroll">
          <article
            v-for="g in filteredGroups"
            :key="g.groupId"
            class="grp-card"
            :class="['st-' + g.status]"
          >
            <div class="gc-hd">
              <div class="gc-left">
                <span class="st-pill" :class="pillClass(g.status)">
                  <i v-if="g.status === 'dual_stop'" class="p-dot" />{{ g.statusLabel }}
                </span>
                <span class="kind-chip" :class="g.kind === 'MAIN' ? 'main' : 'local'">
                  {{ g.kind === 'MAIN' ? '主扇' : '局扇' }}
                </span>
                <button type="button" class="mine-lk" @click="$emit('open-mine', g.mine, g.mineName)">
                  {{ g.mineName }}
                </button>
                <span class="gc-name" :title="g.displayName">{{ g.displayName }}</span>
              </div>
              <div class="gc-right">
                <span v-if="g.activeSeconds != null" class="dur-tag num" :class="g.status === 'dual_stop' ? 'red' : 'org'">
                  已持续 {{ fmtDur(g.activeSeconds) }}
                </span>
                <span class="run-ratio num">{{ g.runningCount }}/{{ g.realCount }} 运行</span>
              </div>
            </div>

            <div class="gc-reason">{{ g.statusReason }}</div>

            <div class="gc-members">
              <button
                v-for="m in g.members"
                :key="m.code"
                type="button"
                class="mem-chip"
                :class="['ms-' + m.state, { warn: m.warning }]"
                :title="`${m.address}（${m.stateText}，最新读数 ${m.valueTime || '未知'}）· 点击查历史曲线`"
                @click="openMemberHistory(g, m)"
              >
                <i class="m-led" />
                <span class="m-st">{{ m.stateText }}</span>
                <span class="m-addr">{{ shortMemberName(g.displayName, m.address) }}</span>
              </button>
            </div>
          </article>
        </div>
      </section>

      <!-- 右栏：同停历史记录 + 已过滤的单机切换 -->
      <section class="fan-col hud-panel">
        <div class="sec-hd">
          <SegmentedBar
            v-model="rightTab"
            size="sm"
            :items="[
              { value: 'history', label: `${daysLabel}同停记录`, count: filteredHistory.length },
              { value: 'suppressed', label: '已过滤的单机切换(24h)', count: filteredSuppressed.length },
            ]"
          />
          <span class="sub">
            {{ rightTab === 'history' ? '点击「查曲线」直达停机时段' : '备机顶班期间自动过滤，保留备查' }}
          </span>
        </div>

        <!-- 页签 1：同停历史记录 -->
        <template v-if="rightTab === 'history'">
          <div v-if="loading && !data" class="fan-skel">
            <div v-for="i in 5" :key="i" class="hud-skel" style="height:68px" />
          </div>
          <div v-else-if="!filteredHistory.length" class="fan-empty">
            <EmptyState
              kind="calm"
              :title="`${daysLabel}内未发生主备风机同停`"
              sub="可切换近7天 / 近30天查看更多记录，或切到「已过滤的单机切换」查看单台切换情况"
            />
          </div>
          <div v-else class="rec-list deck-scroll">
            <article
              v-for="r in filteredHistory"
              :key="r.key"
              class="rec-card"
              :class="{ ongoing: r.ongoing }"
            >
              <div class="rc-main">
                <div class="rc-top">
                  <span class="st-pill alarm">
                    <i v-if="r.ongoing" class="p-dot" />{{ r.typeName }}
                  </span>
                  <button type="button" class="mine-lk" @click="$emit('open-mine', r.mine, r.mineName)">
                    {{ r.mineName }}
                  </button>
                  <span class="rc-addr" :title="r.address">{{ r.address }}</span>
                  <span v-if="r.repeatCount > 1" class="rep-chip num">反复 {{ r.repeatCount }} 次</span>
                </div>
                <div class="rc-meta num">
                  <span>{{ shortDt(r.start) }} → {{ r.ongoing ? '至今' : shortDt(r.end) }}</span>
                  <span class="sep">·</span>
                  <span :class="{ red: r.ongoing }">持续 {{ fmtDur(r.durationSeconds) }}</span>
                  <span class="sep">·</span>
                  <span class="rc-close">{{ r.closeReasonText }}</span>
                </div>
              </div>
              <button type="button" class="tac-btn curve-btn" @click="openRecordHistory(r)">
                查曲线 ›
              </button>
            </article>
          </div>
        </template>

        <!-- 页签 2：已过滤的单机切换记录 -->
        <template v-else>
          <div v-if="!filteredSuppressed.length" class="fan-empty">
            <EmptyState
              kind="calm"
              title="近 24 小时暂无已过滤的单机切换"
              sub="当成对风机发生正常主备倒机且备机确认运行时，被过滤的单机记录会列在这里供随时核查"
            />
          </div>
          <div v-else class="rec-list deck-scroll">
            <article
              v-for="s in filteredSuppressed"
              :key="s.key"
              class="rec-card sup"
              :class="{ ongoing: s.ongoing }"
            >
              <div class="rc-main">
                <div class="rc-top">
                  <span class="st-pill" :class="s.ongoing ? 'cyan' : 'offline'">
                    {{ s.ongoing ? '备机顶班中' : '已过滤切换' }}
                  </span>
                  <button type="button" class="mine-lk" @click="$emit('open-mine', s.mine, s.mineName)">
                    {{ s.mineName }}
                  </button>
                  <span class="rc-addr" :title="s.address">{{ s.address }}</span>
                </div>
                <div class="rc-meta num">
                  <span>{{ shortDt(s.start) }} → {{ s.ongoing ? '至今' : shortDt(s.end) }}</span>
                  <template v-if="s.durationSeconds != null">
                    <span class="sep">·</span>
                    <span>持续 {{ fmtDur(s.durationSeconds) }}</span>
                  </template>
                  <template v-if="s.mineReason">
                    <span class="sep">·</span>
                    <span class="mine-reason" :title="s.mineReason">矿报：{{ s.mineReason }}</span>
                  </template>
                </div>
              </div>
              <button type="button" class="tac-btn curve-btn" @click="openSuppressedHistory(s)">
                查曲线 ›
              </button>
            </article>
          </div>
        </template>
      </section>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { fetchFanDualStop } from '../../api/drill'
import { AuthLost } from '../../api'
import { REGIONS } from '../../config/mines'
import { computeAlarmWindow } from '../../utils/historyWindow'
import SegmentedBar from './ui/SegmentedBar.vue'
import TacticalSelect from './ui/TacticalSelect.vue'
import EmptyState from './ui/EmptyState.vue'

const props = defineProps({
  initialMineCode: { type: String, default: '' },
  initialRegion: { type: String, default: '' },
  initialKind: { type: String, default: 'all' },
  initialDays: { type: Number, default: 7 },
  initialTab: { type: String, default: 'history' },
  screenData: { type: Object, default: null },
  mock: Boolean,
})

const emit = defineEmits(['open-mine', 'open-history', 'auth-lost'])

const scopeKey = ref(props.initialMineCode ? `mine:${props.initialMineCode}` : props.initialRegion ? `region:${props.initialRegion}` : 'all')
const kindFilter = ref(props.initialKind || 'all')
const statusFilter = ref('all')
const days = ref(props.initialDays || 7)
const keyword = ref('')
const rightTab = ref(props.initialTab || 'history')
const showRules = ref(false)

const loading = ref(false)
const error = ref('')
const data = ref(null)

const summary = computed(() => data.value?.summary || null)
const daysLabel = computed(() => (days.value === 1 ? '近24h' : `近${days.value}天`))
const attentionCount = computed(() => {
  const s = summary.value
  if (!s) return 0
  return (s.backupRunningNow || 0) + (s.longStopNow || 0) + (s.backupFaultNow || 0)
})

const scopeOptions = computed(() => {
  const mines = props.screenData?.mines || []
  const opts = [{ value: 'all', label: '全部授权矿井' }]
  const regSet = new Set(mines.map((m) => m.region).filter(Boolean))
  for (const [k, r] of Object.entries(REGIONS)) {
    if (regSet.has(k)) opts.push({ value: `region:${k}`, label: `${r.name}片区`, group: '按片区' })
  }
  for (const m of mines) {
    opts.push({ value: `mine:${m.code}`, label: m.name, group: '按单矿' })
  }
  return opts
})

const filteredGroups = computed(() => {
  const list = data.value?.groups || []
  const kw = keyword.value.trim().toLowerCase()
  return list.filter((g) => {
    if (statusFilter.value === 'dual_stop' && g.status !== 'dual_stop') return false
    if (statusFilter.value === 'attention' && g.status === 'normal') return false
    if (!kw) return true
    if (g.mineName?.toLowerCase().includes(kw) || g.displayName?.toLowerCase().includes(kw)) return true
    return (g.members || []).some((m) => m.address?.toLowerCase().includes(kw) || m.code?.toLowerCase().includes(kw))
  })
})

const filteredHistory = computed(() => {
  const list = data.value?.history || []
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return list
  return list.filter((r) =>
    r.mineName?.toLowerCase().includes(kw)
    || r.address?.toLowerCase().includes(kw)
    || r.typeName?.toLowerCase().includes(kw)
  )
})

const filteredSuppressed = computed(() => {
  const list = data.value?.suppressed || []
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return list
  return list.filter((s) =>
    s.mineName?.toLowerCase().includes(kw)
    || s.address?.toLowerCase().includes(kw)
    || s.groupName?.toLowerCase().includes(kw)
    || s.mineReason?.toLowerCase().includes(kw)
  )
})

let reqSeq = 0
async function loadData() {
  const id = ++reqSeq
  loading.value = true
  error.value = ''
  const params = {
    kind: kindFilter.value,
    days: days.value,
  }
  if (scopeKey.value.startsWith('mine:')) params.mine = scopeKey.value.slice(5)
  else if (scopeKey.value.startsWith('region:')) params.region = scopeKey.value.slice(7)

  try {
    const res = await fetchFanDualStop(params, props.mock, props.screenData)
    if (id !== reqSeq) return
    data.value = res
  } catch (e) {
    if (id !== reqSeq) return
    if (e instanceof AuthLost) {
      emit('auth-lost', e.code)
      return
    }
    error.value = e.message || '加载风机同停监控数据失败'
  } finally {
    if (id === reqSeq) loading.value = false
  }
}

let refreshTimer = null
onMounted(() => {
  loadData()
  refreshTimer = setInterval(loadData, 15000)
})
onBeforeUnmount(() => {
  if (refreshTimer) clearInterval(refreshTimer)
})

function pillClass(st) {
  if (st === 'dual_stop') return 'alarm'
  if (st === 'backup_fault' || st === 'long_stop') return 'fault'
  if (st === 'backup_running') return 'cyan'
  if (st === 'offline') return 'offline'
  return 'normal'
}

function shortMemberName(groupName, addr) {
  if (!addr) return ''
  let s = addr
  if (groupName && s.startsWith(groupName) && s.length > groupName.length + 1) {
    s = s.slice(groupName.length).replace(/^[-—\s]+/, '')
  }
  return s || addr
}

function shortDt(dt) {
  if (!dt) return '--'
  return dt.length >= 16 ? dt.slice(5, 16) : dt
}

function fmtDur(sec) {
  if (sec == null || sec < 0) return '--'
  const s = Math.floor(sec)
  if (s < 60) return `${s}秒`
  const m = Math.floor(s / 60)
  const r = s % 60
  if (m < 60) return r ? `${m}分${r}秒` : `${m}分`
  const h = Math.floor(m / 60)
  const rm = m % 60
  return rm ? `${h}小时${rm}分` : `${h}小时`
}

function openMemberHistory(group, member) {
  emit('open-history', {
    mineCode: group.mine,
    mineName: group.mineName,
    sensor: member.code,
    address: member.address,
    preset: '24h',
  })
}

function openRecordHistory(r) {
  const win = computeAlarmWindow({ start: r.start, end: r.end, ongoing: r.ongoing }, data.value?.summary?.updateTime || props.screenData?.updateTime)
  emit('open-history', {
    mineCode: r.mine,
    mineName: r.mineName,
    sensor: r.sensor,
    address: r.address,
    from: win.from,
    to: win.to,
    focusTime: r.start,
    focusLabel: r.typeName,
    alarmWindow: true,
    preset: 'alarm',
  })
}

function openSuppressedHistory(s) {
  const win = computeAlarmWindow({ start: s.start, end: s.end, ongoing: s.ongoing }, data.value?.summary?.updateTime || props.screenData?.updateTime)
  emit('open-history', {
    mineCode: s.mine,
    mineName: s.mineName,
    sensor: s.sensor,
    address: s.address,
    from: win.from,
    to: win.to,
    focusTime: s.start,
    focusLabel: '单机切换',
    alarmWindow: true,
    preset: 'alarm',
  })
}
</script>

<style scoped>
.fan-view {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 11px;
  min-height: 0;
}

/* 顶部 4 格 KPI */
.fan-kpis {
  flex: none;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 11px;
}
.fk {
  padding: 10px 14px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.fk.is-hot {
  border-color: var(--st-alarm-bd);
  background: linear-gradient(165deg, rgba(64, 14, 28, 0.72), rgba(22, 8, 18, 0.84));
  box-shadow: inset 0 0 24px rgba(255, 61, 87, 0.14);
}
.fk-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.fk-k { font-size: 13px; color: var(--ink-3); }
.fk-tag { font-size: 11.5px; color: var(--ink-4); }
.fk-v {
  font-size: 28px;
  font-weight: 600;
  line-height: 1.1;
  color: var(--ink-1);
}
.fk-v i { font-style: normal; font-size: 13px; font-weight: 400; color: var(--ink-3); margin-left: 4px; }
.fk-v.red { color: var(--st-alarm-hi); }
.fk-v.org { color: var(--st-fault-soft); }
.fk-v.cyan { color: var(--st-cyan-soft); }
.fk-sub { font-size: 12px; color: var(--ink-3); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.fk-sub b { color: var(--ink-2); font-weight: 500; }

/* 筛选条 */
.fan-filter {
  flex: none;
  padding: 8px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.f-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.kw-inp { width: 200px; }
.f-right { margin-left: auto; display: flex; align-items: center; gap: 8px; }

.rule-box {
  padding: 9px 12px;
  background: rgba(5, 18, 38, 0.72);
  border: 1px solid rgba(79, 216, 255, 0.24);
  border-radius: 2px;
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 12px;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--ink-2);
}
.rule-item b { color: var(--st-cyan-soft); font-weight: 600; }

/* 主体双栏 */
.fan-err {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
}
.fan-split {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 1.18fr 1fr;
  gap: 11px;
}
.fan-col {
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 11px 13px;
}
.cnt-tag {
  font-size: 12px;
  font-weight: 500;
  color: var(--st-cyan-soft);
  padding: 1px 6px;
  background: var(--st-cyan-bg);
  border: 1px solid var(--st-cyan-bd);
  border-radius: 2px;
}
.fan-skel { display: flex; flex-direction: column; gap: 8px; }
.fan-empty { flex: 1; display: flex; align-items: center; justify-content: center; }

/* 左栏风机组卡片 */
.grp-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-right: 4px;
}
.grp-card {
  padding: 9px 12px;
  background: var(--deck-surface-row);
  border: 1px solid var(--deck-border-subtle);
  border-left: 3px solid rgba(46, 232, 165, 0.45);
  border-radius: 2px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition: border-color 0.16s, background 0.16s;
}
.grp-card:hover {
  background: var(--deck-surface-hover);
  border-color: var(--deck-border);
}
.grp-card.st-dual_stop {
  border-left-color: var(--st-alarm);
  border-color: var(--st-alarm-bd);
  background: rgba(80, 14, 28, 0.34);
}
.grp-card.st-backup_fault,
.grp-card.st-long_stop {
  border-left-color: var(--st-fault);
  border-color: rgba(255, 154, 46, 0.34);
  background: rgba(70, 38, 12, 0.24);
}
.grp-card.st-backup_running {
  border-left-color: var(--st-cyan);
  border-color: rgba(34, 228, 255, 0.3);
}
.grp-card.st-offline {
  border-left-color: var(--st-off);
  opacity: 0.78;
}

.gc-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.gc-left {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}
.gc-right {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}
.kind-chip {
  font-size: 11.5px;
  padding: 1px 6px;
  border-radius: 2px;
  border: 1px solid var(--deck-border);
  color: var(--ink-2);
  background: rgba(16, 44, 82, 0.55);
  white-space: nowrap;
}
.kind-chip.main {
  color: #ffe3b8;
  border-color: rgba(255, 180, 70, 0.45);
  background: rgba(92, 54, 12, 0.4);
}
.mine-lk {
  padding: 0;
  border: none;
  background: none;
  font-family: var(--cn);
  font-size: 13px;
  font-weight: 600;
  color: var(--st-cyan-soft);
  cursor: pointer;
  white-space: nowrap;
}
.mine-lk:hover { color: #ffffff; text-decoration: underline; }
.gc-name {
  font-size: 13.5px;
  font-weight: 500;
  color: var(--ink-1);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.dur-tag { font-weight: 600; }
.dur-tag.red { color: var(--st-alarm-soft); }
.dur-tag.org { color: var(--st-fault-soft); }
.run-ratio { color: var(--ink-3); }

.gc-reason {
  font-size: 12px;
  color: var(--ink-3);
  line-height: 1.4;
}

.gc-members {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.mem-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 240px;
  padding: 3px 8px;
  font-family: var(--cn);
  font-size: 12px;
  color: var(--ink-2);
  background: rgba(6, 20, 42, 0.72);
  border: 1px solid rgba(96, 168, 240, 0.22);
  border-radius: 2px;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s, color 0.15s;
}
.mem-chip:hover {
  color: #ffffff;
  border-color: var(--st-cyan);
  background: rgba(18, 52, 98, 0.78);
}
.m-led {
  flex: none;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--st-off);
}
.mem-chip.ms-running .m-led { background: var(--st-ok); box-shadow: 0 0 6px var(--st-ok); }
.mem-chip.ms-running .m-st { color: #8af7cc; }
.mem-chip.ms-stopped .m-led { background: #859db8; }
.mem-chip.ms-stopped .m-st { color: var(--ink-3); }
.mem-chip.ms-stopped.warn { border-color: rgba(255, 107, 127, 0.45); }
.mem-chip.ms-stopped.warn .m-led { background: var(--st-alarm); box-shadow: 0 0 6px var(--st-alarm); }
.mem-chip.ms-stopped.warn .m-st { color: var(--st-alarm-soft); }
.mem-chip.ms-fault { border-color: var(--st-fault-bd); }
.mem-chip.ms-fault .m-led { background: var(--st-fault); }
.mem-chip.ms-fault .m-st { color: var(--st-fault-soft); }
.m-st { flex: none; font-weight: 600; }
.m-addr { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* 右栏记录列表 */
.rec-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-right: 4px;
}
.rec-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 12px;
  background: var(--deck-surface-row);
  border: 1px solid var(--deck-border-subtle);
  border-left: 3px solid var(--st-alarm);
  border-radius: 2px;
}
.rec-card.ongoing {
  border-color: var(--st-alarm-bd);
  background: rgba(82, 16, 30, 0.34);
}
.rec-card.sup {
  border-left-color: rgba(79, 216, 255, 0.48);
}
.rec-card.sup.ongoing {
  border-color: var(--st-cyan-bd);
  background: rgba(14, 48, 86, 0.36);
}
.rc-main { min-width: 0; display: flex; flex-direction: column; gap: 5px; }
.rc-top { display: flex; align-items: center; gap: 7px; min-width: 0; }
.rc-addr {
  font-size: 13.5px;
  font-weight: 500;
  color: var(--ink-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rep-chip {
  flex: none;
  font-size: 11.5px;
  padding: 1px 6px;
  color: var(--st-fault-soft);
  background: var(--st-fault-bg);
  border: 1px solid var(--st-fault-bd);
  border-radius: 2px;
}
.rc-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12px;
  color: var(--ink-3);
}
.rc-meta .sep { color: var(--ink-4); }
.rc-meta .red { color: var(--st-alarm-soft); font-weight: 600; }
.rc-close { color: var(--ink-2); }
.mine-reason {
  color: var(--st-cyan-soft);
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.curve-btn {
  flex: none;
  height: 28px;
  padding: 0 10px;
  font-size: 12.5px;
}

.p-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--st-alarm);
  box-shadow: 0 0 7px var(--st-alarm);
  animation: fanPulse 1.3s ease-in-out infinite;
}
@keyframes fanPulse { 50% { opacity: 0.35; } }
</style>
