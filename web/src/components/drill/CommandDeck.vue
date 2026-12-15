<template>
  <Transition name="cmd-deck">
    <div v-if="open && current" class="deck-backdrop" @click.self="$emit('close')">
      <section class="deck-shell hud-corner" role="dialog" aria-modal="true" :aria-label="deckAriaLabel">
        <!-- 顶部中心展开光学轴线 -->
        <i class="deck-beam" />

        <!-- 统一指挥舱顶栏：返回按钮 + 动态面包屑 + 快捷切换 + 关闭 -->
        <header class="deck-hd">
          <div class="hd-left">
            <button type="button" class="back-btn" @click="$emit('back')">
              <svg viewBox="0 0 16 16"><path d="M10.5 3.5 L5.5 8 L10.5 12.5" /></svg>
              <span>{{ backLabel }}</span>
            </button>

            <nav class="crumbs" aria-label="导航路径">
              <button type="button" class="crumb root" @click="$emit('close')">全国大屏</button>
              <template v-for="(c, idx) in breadcrumbs" :key="c.key">
                <span class="c-sep">/</span>
                <button
                  v-if="idx < breadcrumbs.length - 1"
                  type="button"
                  class="crumb"
                  @click="onCrumbClick(c)"
                >
                  {{ c.label }}
                </button>
                <span v-else class="crumb cur">{{ c.label }}</span>
              </template>
            </nav>
          </div>

          <div class="hd-right">
            <button
              v-if="current.view !== 'alarms'"
              type="button"
              class="tac-btn"
              @click="$emit('open-alarms', {})"
            >
              全集团报警中心
            </button>
            <button
              v-if="current.view !== 'fans'"
              type="button"
              class="tac-btn"
              @click="$emit('open-fans', {})"
            >
              风机同停监控
            </button>
            <button type="button" class="tac-btn" @click="$emit('open-brief')">
              每日安全简报
            </button>
            <span class="esc-tip">ESC 返回</span>
            <button type="button" class="close-btn" title="回到全国大屏" @click="$emit('close')">
              <span>回大屏</span>
              <i>×</i>
            </button>
          </div>
        </header>

        <!-- 动态主内容舱：同层平滑切换 D 单矿 / B 测点历史 / C 报警中心 -->
        <div class="deck-body">
          <Transition name="deck-view" mode="out-in">
            <MineDeckView
              v-if="current.view === 'mine'"
              :key="'mine-' + current.mineCode"
              :mine-code="current.mineCode"
              :mode="current.mode"
              :initial-tab="current.tab"
              :initial-filter-type="current.filterType"
              :screen-data="screenData"
              :mock="mock"
              @switch-mine="(code, name) => $emit('switch-mine', code, name)"
              @set-mode="(mode, ft) => $emit('set-mode', mode, ft)"
              @open-history="(opts) => $emit('open-history', opts)"
              @open-alarms="(opts) => $emit('open-alarms', opts)"
              @open-fans="(opts) => $emit('open-fans', opts)"
              @auth-lost="(c) => $emit('auth-lost', c)"
            />

            <HistoryDeckView
              v-else-if="current.view === 'history'"
              :key="'hist-' + current.sensor"
              :mine-code="current.mineCode"
              :mine-name="current.mineName"
              :sensor="current.sensor"
              :address="current.address"
              :from="current.from"
              :to="current.to"
              :focus-time="current.focusTime"
              :focus-label="current.focusLabel"
              :preset="current.preset"
              :alarm-window="current.alarmWindow"
              :screen-data="screenData"
              :mock="mock"
              @open-mine="(code, name) => $emit('open-mine', code, name)"
              @auth-lost="(c) => $emit('auth-lost', c)"
            />

            <AlarmCenterView
              v-else-if="current.view === 'alarms'"
              :key="'alarms-' + (current.id || 0)"
              :initial-mine-code="current.mineCode"
              :initial-region="current.region"
              :initial-tab="current.tab"
              :initial-level="current.level"
              :initial-status="current.status"
              :initial-from="current.from"
              :initial-to="current.to"
              :saved-state="current"
              :screen-data="screenData"
              :mock="mock"
              @open-mine="(code, name) => $emit('open-mine', code, name)"
              @open-history="(opts) => $emit('open-history', opts)"
              @open-brief="$emit('open-brief')"
              @state-change="(patch) => $emit('patch-current', patch)"
              @auth-lost="(c) => $emit('auth-lost', c)"
            />

            <FanDualStopView
              v-else-if="current.view === 'fans'"
              :key="'fans-' + (current.id || 0)"
              :initial-mine-code="current.mineCode"
              :initial-region="current.region"
              :initial-kind="current.kind"
              :initial-days="current.days"
              :initial-tab="current.tab"
              :screen-data="screenData"
              :mock="mock"
              @open-mine="(code, name) => $emit('open-mine', code, name)"
              @open-history="(opts) => $emit('open-history', opts)"
              @auth-lost="(c) => $emit('auth-lost', c)"
            />
          </Transition>
        </div>
      </section>
    </div>
  </Transition>
</template>

<script setup>
import { computed } from 'vue'
import MineDeckView from './MineDeckView.vue'
import HistoryDeckView from './HistoryDeckView.vue'
import AlarmCenterView from './AlarmCenterView.vue'
import FanDualStopView from './FanDualStopView.vue'

const props = defineProps({
  open: Boolean,
  stack: { type: Array, default: () => [] },
  current: { type: Object, default: null },
  screenData: { type: Object, default: null },
  mock: Boolean,
})
const emit = defineEmits([
  'back', 'close', 'go-crumb', 'switch-mine', 'set-mode',
  'open-mine', 'open-history', 'open-alarms', 'open-fans', 'patch-current', 'open-brief', 'auth-lost',
])

const mineNameOf = (code, fallback) => {
  if (fallback) return fallback
  const m = props.screenData?.mines?.find((x) => x.code === code)
  return m?.name || code || '单矿'
}

const breadcrumbs = computed(() => {
  const out = []
  props.stack.forEach((f, idx) => {
    if (f.view === 'mine') {
      const mName = mineNameOf(f.mineCode, f.mineName)
      out.push({ key: `m-${idx}`, label: mName, action: 'frame', idx, resetPoints: true })
      if (f.mode === 'points') {
        out.push({ key: `mp-${idx}`, label: '全矿测点', action: 'none' })
      }
    } else if (f.view === 'alarms') {
      out.push({ key: `a-${idx}`, label: '报警中心', action: 'frame', idx })
    } else if (f.view === 'fans') {
      out.push({ key: `f-${idx}`, label: '风机同停监控', action: 'frame', idx })
    } else if (f.view === 'history') {
      out.push({ key: `h-${idx}`, label: f.address || f.sensor || '测点历史', action: 'frame', idx })
    }
  })
  return out
})

const backLabel = computed(() => {
  const cur = props.current
  if (!cur) return '返回'
  if (cur.view === 'mine' && cur.mode === 'points') return '返回单矿概览'
  if (props.stack.length > 1) return '返回上一级'
  return '返回大屏'
})

const deckAriaLabel = computed(() => breadcrumbs.value.map((b) => b.label).join(' - ') || '指挥舱')

function onCrumbClick(c) {
  if (c.action === 'frame') emit('go-crumb', c.idx)
}
</script>

<style scoped>
.deck-backdrop {
  position: absolute;
  top: 64px;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 8;
  background: var(--deck-backdrop);
}
.deck-shell {
  position: absolute;
  left: 48px;
  top: 12px;
  width: 1824px;
  height: 968px;
  display: flex;
  flex-direction: column;
  background:
    radial-gradient(ellipse 65% 40% at 50% 0%, rgba(34, 180, 255, 0.11), transparent 72%),
    linear-gradient(180deg, rgba(5, 16, 36, 0.97) 0%, rgba(3, 10, 24, 0.98) 100%);
  border: 1px solid rgba(79, 216, 255, 0.34);
  border-radius: 3px;
  box-shadow: var(--deck-shadow);
  overflow: hidden;
}
.deck-beam {
  position: absolute;
  left: 50%;
  top: 0;
  width: 68%;
  height: 2px;
  transform: translateX(-50%);
  pointer-events: none;
  background: linear-gradient(90deg, transparent, rgba(160, 242, 255, 0.9) 50%, transparent);
}

.deck-hd {
  flex: none;
  height: 48px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 18px;
  background: linear-gradient(90deg, rgba(9, 28, 58, 0.78), rgba(5, 18, 40, 0.72));
  border-bottom: 1px solid var(--deck-border);
}
.hd-left { display: flex; align-items: center; gap: 14px; min-width: 0; }
.back-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 11px 0 8px;
  font-family: var(--cn);
  font-size: 13px;
  color: #dff8ff;
  background: rgba(16, 52, 98, 0.65);
  border: 1px solid rgba(79, 216, 255, 0.46);
  border-radius: 2px;
  cursor: pointer;
  white-space: nowrap;
  transition: background 0.16s, border-color 0.16s, box-shadow 0.16s;
}
.back-btn svg { width: 14px; height: 14px; fill: none; stroke: var(--st-cyan); stroke-width: 2; stroke-linecap: round; stroke-linejoin: round; }
.back-btn:hover { background: rgba(26, 76, 138, 0.8); border-color: var(--st-cyan); box-shadow: 0 0 14px rgba(34, 228, 255, 0.25); }

.crumbs { display: flex; align-items: center; gap: 7px; min-width: 0; font-size: 14px; }
.crumb {
  padding: 2px 5px;
  font-family: var(--cn);
  font-size: 14px;
  color: var(--ink-3);
  background: none;
  border: none;
  border-radius: 2px;
  cursor: pointer;
  white-space: nowrap;
  transition: color 0.14s, background 0.14s;
}
.crumb:hover { color: #fff; background: rgba(34, 228, 255, 0.1); }
.crumb.root { color: var(--st-cyan-soft); }
.crumb.cur {
  color: #ffffff;
  font-weight: 600;
  cursor: default;
  max-width: 520px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.crumb.cur:hover { background: none; }
.c-sep { color: var(--ink-4); font-size: 13px; }

.hd-right { flex: none; display: flex; align-items: center; gap: 10px; }
.esc-tip { font-size: 11.5px; color: var(--ink-4); letter-spacing: 0.5px; }
.close-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 10px 0 12px;
  font-family: var(--cn);
  font-size: 13px;
  color: var(--ink-2);
  background: rgba(14, 34, 66, 0.65);
  border: 1px solid var(--deck-border);
  border-radius: 2px;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}
.close-btn i { font-style: normal; font-size: 18px; line-height: 1; }
.close-btn:hover { color: #fff; border-color: var(--st-cyan); background: rgba(25, 65, 118, 0.8); }

.deck-body {
  flex: 1;
  min-height: 0;
  padding: 13px 16px 14px;
  overflow: hidden;
}

/* 指挥舱全息入场 / 退场动画 */
.cmd-deck-enter-active { transition: opacity 0.28s var(--ease-deck); }
.cmd-deck-leave-active { transition: opacity 0.2s ease-in; }
.cmd-deck-enter-active .deck-shell { transition: transform 0.36s var(--ease-deck), opacity 0.3s var(--ease-deck); }
.cmd-deck-leave-active .deck-shell { transition: transform 0.2s ease-in, opacity 0.2s ease-in; }
.cmd-deck-enter-active .deck-beam { animation: axisExpand 0.45s var(--ease-deck) both; }
@keyframes axisExpand { from { transform: translateX(-50%) scaleX(0.08); opacity: 0; } to { transform: translateX(-50%) scaleX(1); opacity: 1; } }

.cmd-deck-enter-from, .cmd-deck-leave-to { opacity: 0; }
.cmd-deck-enter-from .deck-shell { opacity: 0; transform: translateY(14px) scale(0.978); }
.cmd-deck-leave-to .deck-shell { opacity: 0; transform: translateY(8px) scale(0.988); }

/* 舱内同层视图切换过渡 */
.deck-view-enter-active { transition: opacity 0.22s var(--ease-deck), transform 0.24s var(--ease-deck); }
.deck-view-leave-active { transition: opacity 0.14s ease-in, transform 0.14s ease-in; }
.deck-view-enter-from { opacity: 0; transform: translateX(10px); }
.deck-view-leave-to { opacity: 0; transform: translateX(-8px); }
</style>
