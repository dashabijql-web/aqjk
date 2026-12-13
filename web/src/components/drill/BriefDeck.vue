<template>
  <Transition name="brief-deck">
    <div v-if="open" class="brief-overlay" @click.self="$emit('close')">
      <div class="brief-shell hud-panel hud-corner" role="dialog" aria-modal="true" aria-label="每日安全简报">
        <i class="top-axis" />

        <!-- 顶栏 -->
        <header class="b-hd">
          <div class="b-hd-l">
            <span class="b-emblem" />
            <div>
              <div class="b-title">每日安全简报</div>
              <div class="b-sub">每日 07:30 自动汇总昨日全集团井下安全监测事实 · 保留近 30 天</div>
            </div>
          </div>
          <div class="b-hd-r">
            <button
              v-if="activeBrief"
              type="button"
              class="tac-btn"
              :class="{ copied }"
              @click="copyFullText"
            >
              {{ copied ? '已复制全文 ✓' : '复制全文' }}
            </button>
            <button type="button" class="b-close" title="关闭（Esc）" @click="$emit('close')">×</button>
          </div>
        </header>

        <!-- 主体：左 30 天时间轨 + 右 简报正文 -->
        <div class="b-body">
          <aside class="b-rail deck-scroll">
            <div class="rail-hd">近 30 日简报归档</div>
            <div v-if="loadingList && !dates.length" class="rail-skel">
              <div v-for="n in 6" :key="n" class="hud-skel" style="height:50px;margin-bottom:6px" />
            </div>
            <EmptyState v-else-if="!dates.length" compact title="暂无历史简报" />
            <button
              v-for="d in dates"
              :key="d.reportDate"
              type="button"
              class="date-item"
              :class="{ active: d.reportDate === selectedDate }"
              @click="selectDate(d.reportDate)"
            >
              <div class="di-r1">
                <span class="di-dt num">{{ d.reportDate }}</span>
                <span class="di-dots">
                  <i v-if="d.gasOverTotal > 0" class="dot red" :title="`气体超限 ${d.gasOverTotal} 次`" />
                  <i v-if="d.hasMissingData" class="dot dq" title="存在部分矿数据缺失" />
                </span>
              </div>
              <div class="di-r2 num">
                <span>报警 <b>{{ d.alarmTotal }}</b></span>
                <span>故障 <b>{{ d.faultTotal }}</b></span>
              </div>
            </button>
          </aside>

          <main class="b-main deck-scroll">
            <div v-if="loadingDetail && !activeBrief" class="detail-skel">
              <div class="hud-skel" style="height:28px;width:65%;margin-bottom:12px" />
              <div class="hud-skel" style="height:74px;margin-bottom:14px" />
              <div class="hud-skel" style="height:96px;margin-bottom:10px" />
              <div class="hud-skel" style="height:96px" />
            </div>

            <div v-else-if="error" class="b-err">
              <EmptyState :title="error" sub="可稍后重试或切换其他日期查看" />
              <button type="button" class="tac-btn primary" @click="loadList">重新加载</button>
            </div>

            <EmptyState v-else-if="!activeBrief" title="暂无当日安全简报" sub="系统将在每日 07:30 自动生成昨日安全简报" />

            <article v-else class="brief-doc">
              <div class="doc-meta">
                <span class="doc-date num">{{ activeBrief.reportDate }}</span>
                <span class="st-pill" :class="activeBrief.aiGenerated ? 'cyan' : 'calibrate'">
                  {{ activeBrief.attribution || (activeBrief.aiGenerated ? 'AI 生成，仅供参考' : '按已收记录汇总') }}
                </span>
                <span v-if="activeBrief.modelName" class="doc-model num">{{ activeBrief.modelName }}</span>
              </div>

              <h2 class="doc-headline">{{ activeBrief.headline }}</h2>

              <div class="doc-overview">{{ activeBrief.overview }}</div>

              <!-- 重点事项（可点击直接下钻矿/测点曲线） -->
              <section v-if="activeBrief.findings?.length" class="doc-sec">
                <div class="sec-hd">
                  <div class="ttl">重点事项</div>
                  <span class="sub">点击任一条目直接下钻定位</span>
                </div>
                <div class="find-list">
                  <button
                    v-for="(f, idx) in activeBrief.findings"
                    :key="idx"
                    type="button"
                    class="find-card stagger-item"
                    :class="f.severity?.toLowerCase()"
                    :style="{ '--si': idx }"
                    @click="jumpFinding(f)"
                  >
                    <div class="fc-r1">
                      <span class="st-pill" :class="f.severity === 'HIGH' ? 'alarm' : 'fault'">
                        {{ f.severity === 'HIGH' ? '重点' : '提示' }}
                      </span>
                      <span v-if="f.mineName" class="fc-mine">{{ f.mineName }}</span>
                      <span class="fc-ttl">{{ f.title }}</span>
                      <span class="fc-go">{{ f.jumpTarget === 'history' && f.sensor ? '查曲线 ›' : '看单矿 ›' }}</span>
                    </div>
                    <div class="fc-det">{{ f.detail }}</div>
                  </button>
                </div>
              </section>

              <!-- 今日关注 -->
              <section v-if="activeBrief.watchItems?.length" class="doc-sec">
                <div class="sec-hd">
                  <div class="ttl">今日关注</div>
                </div>
                <div class="watch-list">
                  <button
                    v-for="(w, idx) in activeBrief.watchItems"
                    :key="idx"
                    type="button"
                    class="watch-item"
                    @click="jumpWatch(w)"
                  >
                    <i class="w-dot" />
                    <span class="w-txt">{{ w.text }}</span>
                    <span v-if="w.mine" class="w-go">定位 ›</span>
                  </button>
                </div>
              </section>

              <!-- 数据说明脚注 -->
              <footer v-if="activeBrief.dataNote" class="doc-note">
                <span class="dn-k">数据与口径说明：</span>{{ activeBrief.dataNote }}
              </footer>
            </article>
          </main>
        </div>
      </div>
    </div>
  </Transition>
</template>

<script setup>
import { ref, watch } from 'vue'
import { fetchBriefs, fetchBriefByDate } from '../../api/drill'
import EmptyState from './ui/EmptyState.vue'

const props = defineProps({
  open: Boolean,
  screenData: { type: Object, default: null },
  mock: Boolean,
})
const emit = defineEmits(['close', 'jump-mine', 'jump-history', 'auth-lost'])

const loadingList = ref(false)
const loadingDetail = ref(false)
const error = ref('')
const dates = ref([])
const selectedDate = ref('')
const activeBrief = ref(null)
const copied = ref(false)
let copyTimer

async function loadList() {
  loadingList.value = true
  error.value = ''
  try {
    const res = await fetchBriefs(props.mock, props.screenData)
    dates.value = res.dates || []
    activeBrief.value = res.latest || null
    selectedDate.value = res.latest?.reportDate || dates.value[0]?.reportDate || ''
  } catch (e) {
    if (e.name === 'AuthLost') {
      emit('auth-lost', e.code)
      return
    }
    error.value = e.message || '加载每日安全简报失败'
  } finally {
    loadingList.value = false
  }
}

async function selectDate(dt) {
  if (!dt || dt === selectedDate.value) return
  selectedDate.value = dt
  loadingDetail.value = true
  error.value = ''
  try {
    activeBrief.value = await fetchBriefByDate(dt, props.mock, props.screenData)
  } catch (e) {
    if (e.name === 'AuthLost') {
      emit('auth-lost', e.code)
      return
    }
    error.value = e.message || '加载指定日期简报失败'
  } finally {
    loadingDetail.value = false
  }
}

async function copyFullText() {
  const txt = activeBrief.value?.plainText || `${activeBrief.value?.headline}\n${activeBrief.value?.overview}`
  if (!txt) return
  try {
    await navigator.clipboard.writeText(txt)
  } catch {
    const ta = document.createElement('textarea')
    ta.value = txt
    document.body.appendChild(ta)
    ta.select()
    document.execCommand('copy')
    document.body.removeChild(ta)
  }
  copied.value = true
  clearTimeout(copyTimer)
  copyTimer = setTimeout(() => (copied.value = false), 2200)
}

function jumpFinding(f) {
  if (f.jumpTarget === 'history' && f.sensor && f.mine) {
    emit('jump-history', { mineCode: f.mine, mineName: f.mineName || '', sensor: f.sensor, address: f.title, preset: '24h' })
  } else if (f.mine) {
    emit('jump-mine', f.mine, f.mineName || '')
  }
}

function jumpWatch(w) {
  if (w.sensor && w.mine) {
    emit('jump-history', { mineCode: w.mine, mineName: w.mineName || '', sensor: w.sensor, address: w.text, preset: '24h' })
  } else if (w.mine) {
    emit('jump-mine', w.mine, w.mineName || '')
  }
}

watch(() => props.open, (v) => {
  if (v) loadList()
})
</script>

<style scoped>
.brief-overlay {
  position: absolute;
  inset: 0;
  z-index: 10;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(1, 6, 16, 0.72);
}
.brief-shell {
  position: relative;
  width: 900px;
  height: 660px;
  display: flex;
  flex-direction: column;
  background: linear-gradient(175deg, rgba(6, 19, 42, 0.98) 0%, rgba(3, 11, 24, 0.99) 100%);
  border: 1px solid rgba(79, 216, 255, 0.36);
  box-shadow: 0 28px 80px rgba(0, 0, 0, 0.82), 0 0 28px rgba(34, 228, 255, 0.16);
  overflow: hidden;
}
.top-axis {
  position: absolute;
  left: 50%;
  top: 0;
  width: 72%;
  height: 2px;
  transform: translateX(-50%);
  background: linear-gradient(90deg, transparent, #8fe9ff 50%, transparent);
  pointer-events: none;
}

.b-hd {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 13px 18px;
  border-bottom: 1px solid var(--deck-border);
  background: rgba(7, 24, 50, 0.65);
}
.b-hd-l { display: flex; align-items: center; gap: 11px; }
.b-emblem {
  width: 4px;
  height: 30px;
  background: linear-gradient(180deg, #6df2ff, #1ca6e8);
  box-shadow: 0 0 12px rgba(34, 228, 255, 0.65);
  border-radius: 2px;
}
.b-title { font-family: var(--title); font-size: 20px; letter-spacing: 3px; color: #ffffff; }
.b-sub { margin-top: 1px; font-size: 12px; color: var(--ink-3); }
.b-hd-r { display: flex; align-items: center; gap: 10px; }
.tac-btn.copied { color: #8af7cc; border-color: var(--st-ok); background: rgba(46, 232, 165, 0.16); }
.b-close {
  width: 30px;
  height: 30px;
  font-size: 22px;
  line-height: 28px;
  color: var(--ink-3);
  background: rgba(10, 30, 62, 0.55);
  border: 1px solid var(--deck-border);
  border-radius: 2px;
  cursor: pointer;
}
.b-close:hover { color: #fff; border-color: var(--st-cyan); background: rgba(25, 65, 118, 0.72); }

.b-body { flex: 1; min-height: 0; display: grid; grid-template-columns: 222px minmax(0, 1fr); }

.b-rail {
  padding: 12px 10px;
  overflow-y: auto;
  border-right: 1px solid var(--deck-border);
  background: rgba(3, 12, 26, 0.68);
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.rail-hd { padding: 0 6px 6px; font-size: 12px; color: var(--ink-3); letter-spacing: 1.5px; border-bottom: 1px solid var(--deck-border-subtle); }
.date-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 10px;
  text-align: left;
  font-family: var(--cn);
  background: rgba(8, 22, 46, 0.52);
  border: 1px solid rgba(79, 216, 255, 0.12);
  border-left: 2.5px solid transparent;
  border-radius: 2px;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}
.date-item:hover { background: rgba(16, 44, 84, 0.65); border-color: rgba(79, 216, 255, 0.34); }
.date-item.active {
  background: rgba(20, 62, 114, 0.7);
  border-color: rgba(79, 216, 255, 0.48);
  border-left-color: var(--st-cyan);
}
.di-r1 { display: flex; align-items: center; justify-content: space-between; }
.di-dt { font-size: 13.5px; font-weight: 600; color: var(--ink-1); }
.di-dots { display: flex; align-items: center; gap: 5px; }
.di-dots .dot { width: 6px; height: 6px; border-radius: 50%; }
.di-dots .dot.red { background: var(--st-alarm); box-shadow: 0 0 6px var(--st-alarm); }
.di-dots .dot.dq { background: var(--data); }
.di-r2 { display: flex; gap: 12px; font-size: 11.5px; color: var(--ink-3); }
.di-r2 b { color: var(--ink-2); }

.b-main { padding: 18px 22px; overflow-y: auto; }
.b-err { height: 100%; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 10px; }

.doc-meta { display: flex; align-items: center; gap: 10px; margin-bottom: 8px; }
.doc-date { font-size: 13px; color: var(--st-cyan-soft); font-weight: 600; }
.doc-model { font-size: 11.5px; color: var(--ink-4); }
.doc-headline { font-size: 20px; font-weight: 600; color: #ffffff; line-height: 28px; margin-bottom: 12px; }
.doc-overview {
  padding: 12px 14px;
  font-size: 14px;
  line-height: 23px;
  color: var(--ink-1);
  background: linear-gradient(90deg, rgba(16, 52, 96, 0.5), rgba(8, 26, 52, 0.35));
  border: 1px solid rgba(79, 216, 255, 0.25);
  border-left: 3px solid var(--st-cyan);
  border-radius: 2px;
  margin-bottom: 16px;
}

.doc-sec { margin-bottom: 16px; }
.find-list { display: flex; flex-direction: column; gap: 8px; }
.find-card {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 10px 13px;
  text-align: left;
  font-family: var(--cn);
  background: rgba(8, 24, 48, 0.68);
  border: 1px solid rgba(79, 216, 255, 0.16);
  border-left: 3px solid var(--st-fault);
  border-radius: 2px;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s, transform 0.14s;
}
.find-card.high { border-left-color: var(--st-alarm); }
.find-card:hover { background: rgba(16, 48, 88, 0.8); border-color: var(--st-cyan); transform: translateX(2px); }
.fc-r1 { display: flex; align-items: center; gap: 8px; }
.fc-mine { font-size: 13px; font-weight: 600; color: var(--st-cyan-soft); }
.fc-ttl { font-size: 14px; font-weight: 600; color: #ffffff; }
.fc-go { margin-left: auto; font-size: 12px; color: var(--st-cyan-soft); }
.fc-det { font-size: 13px; line-height: 20px; color: var(--ink-2); }

.watch-list { display: flex; flex-direction: column; gap: 6px; }
.watch-item {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 12px;
  text-align: left;
  font-family: var(--cn);
  font-size: 13px;
  color: var(--ink-1);
  background: rgba(6, 20, 42, 0.62);
  border: 1px solid rgba(79, 216, 255, 0.14);
  border-radius: 2px;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}
.watch-item:hover { background: rgba(14, 42, 82, 0.75); border-color: var(--st-cyan); }
.w-dot { width: 6px; height: 6px; border-radius: 50%; flex: none; background: var(--st-cyan); box-shadow: 0 0 6px var(--st-cyan); }
.w-txt { flex: 1; line-height: 20px; }
.w-go { flex: none; font-size: 12px; color: var(--st-cyan-soft); }

.doc-note {
  margin-top: 14px;
  padding: 9px 12px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-3);
  background: rgba(5, 16, 34, 0.72);
  border: 1px dashed rgba(120, 170, 230, 0.25);
  border-radius: 2px;
}
.dn-k { color: var(--ink-2); font-weight: 500; }

.brief-deck-enter-active, .brief-deck-leave-active { transition: opacity 0.24s var(--ease-deck); }
.brief-deck-enter-active .brief-shell, .brief-deck-leave-active .brief-shell { transition: transform 0.28s var(--ease-deck), opacity 0.24s var(--ease-deck); }
.brief-deck-enter-from, .brief-deck-leave-to { opacity: 0; }
.brief-deck-enter-from .brief-shell, .brief-deck-leave-to .brief-shell { opacity: 0; transform: scale(0.96) translateY(10px); }
</style>
