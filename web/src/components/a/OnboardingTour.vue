<template>
  <Transition name="tour-fade">
    <div
      v-if="active && step"
      class="tour-layer"
      role="dialog"
      aria-modal="true"
      :aria-label="`使用引导 第 ${stepIndex + 1} 步：${step.title}`"
      @click.self="onBackdropClick"
    >
      <!-- SVG 全屏暗幕 + 圆角聚光灯挖空（严格使用 1920×1080 舞台逻辑坐标） -->
      <svg class="tour-mask" viewBox="0 0 1920 1080" preserveAspectRatio="none" aria-hidden="true">
        <defs>
          <mask :id="maskId">
            <rect x="0" y="0" width="1920" height="1080" fill="#ffffff" />
            <rect
              v-if="spot"
              :x="spot.x"
              :y="spot.y"
              :width="spot.w"
              :height="spot.h"
              rx="6"
              ry="6"
              fill="#000000"
            />
          </mask>
        </defs>
        <rect
          x="0"
          y="0"
          width="1920"
          height="1080"
          fill="rgba(1, 7, 18, 0.74)"
          :mask="`url(#${maskId})`"
        />
      </svg>

      <!-- 聚光灯呼吸青框（套在被高亮板块的外缘，不挡画面本身） -->
      <div v-if="spot" class="spot-ring" :style="spotStyle" aria-hidden="true">
        <i class="c tl" /><i class="c tr" /><i class="c bl" /><i class="c br" />
      </div>

      <!-- 引导说明卡 -->
      <section class="tour-card hud-corner" :style="cardStyle">
        <div class="tc-top">
          <span class="tc-badge">{{ step.badge }}</span>
          <span class="tc-prog num">第 {{ stepIndex + 1 }} / {{ totalSteps }} 步</span>
          <button type="button" class="tc-x" title="跳过引导（Esc）" @click="$emit('finish')">×</button>
        </div>

        <h3 class="tc-title">{{ step.title }}</h3>
        <p class="tc-body">{{ step.body }}</p>

        <!-- 第 6 步（右键放大镜）配一张小示意图，一眼看懂鼠标操作 -->
        <div v-if="step.id === 'magnifier'" class="mag-demo" aria-hidden="true">
          <svg class="md-ico" viewBox="0 0 64 64" fill="none">
            <circle cx="28" cy="28" r="20" stroke="#4fd8ff" stroke-width="2" fill="rgba(34, 228, 255, 0.08)" />
            <circle cx="28" cy="28" r="15" stroke="rgba(143, 233, 255, 0.45)" stroke-width="1" stroke-dasharray="4 3" />
            <path d="M22 28 H34 M28 22 V34" stroke="#8fe9ff" stroke-width="1.8" stroke-linecap="round" />
            <path d="M43 43 L56 56" stroke="#4fd8ff" stroke-width="3" stroke-linecap="round" />
          </svg>
          <div class="md-keys">
            <span><b>右键点击</b> 开关放大镜</span>
            <span><b>滚轮上下</b> 调节 1.5× ~ 3.5×</span>
            <span><b>按 Esc</b> 随时关闭</span>
          </div>
        </div>

        <div v-if="step.tip" class="tc-tip">
          <i class="tip-dot" /><span>{{ step.tip }}</span>
        </div>

        <!-- 最后一步提供「熟练后隐藏顶栏入口」可选项 -->
        <label v-if="isLast" class="hide-opt">
          <input v-model="wantHideBtn" type="checkbox" />
          <span>我已经熟练了，完成后隐藏顶栏「?」图标（仍可从左上角账号菜单重开）</span>
        </label>

        <div class="tc-foot">
          <div class="dots" role="tablist" aria-label="引导步骤">
            <button
              v-for="i in totalSteps"
              :key="i"
              type="button"
              class="dot-btn"
              :class="{ cur: i - 1 === stepIndex, done: i - 1 < stepIndex }"
              :title="`跳到第 ${i} 步`"
              @click="$emit('go-to', i - 1)"
            />
          </div>

          <div class="acts">
            <button v-if="!isLast" type="button" class="t-skip" @click="$emit('finish')">跳过</button>
            <button v-if="!isFirst" type="button" class="tac-btn" @click="$emit('prev')">上一步</button>
            <button v-if="!isLast" type="button" class="tac-btn primary" @click="$emit('next')">下一步 →</button>
            <button v-else type="button" class="tac-btn primary" @click="completeTour">知道了，开始使用</button>
          </div>
        </div>
      </section>
    </div>
  </Transition>
</template>

<script setup>
import { ref, computed, watch, nextTick, onMounted, onBeforeUnmount } from 'vue'

const STAGE_W = 1920
const STAGE_H = 1080
const CARD_W = 430
const CARD_H_EST = 268
const GAP = 20

const props = defineProps({
  active: Boolean,
  step: { type: Object, default: null },
  stepIndex: { type: Number, default: 0 },
  totalSteps: { type: Number, default: 6 },
  isFirst: Boolean,
  isLast: Boolean,
  hideTopBtn: Boolean,
  stageEl: { type: Object, default: null },
})

const emit = defineEmits(['next', 'prev', 'go-to', 'finish'])

const maskId = 'aqjk-tour-spot-mask'
const spot = ref(null)
const wantHideBtn = ref(false)

watch(() => props.active, (on) => {
  if (on) {
    wantHideBtn.value = !!props.hideTopBtn
    nextTick(measure)
  } else {
    spot.value = null
  }
})

watch(() => props.step?.id, () => {
  if (props.active) nextTick(measure)
})

function measure() {
  if (!props.active || !props.step) {
    spot.value = null
    return
  }
  const sel = props.step.selector
  if (!sel || !props.stageEl) {
    spot.value = null
    return
  }
  const nodes = props.stageEl.querySelectorAll(sel)
  if (!nodes.length) {
    spot.value = null
    return
  }
  const sr = props.stageEl.getBoundingClientRect()
  if (!sr.width || !sr.height) {
    spot.value = null
    return
  }
  const sx = sr.width / STAGE_W
  const sy = sr.height / STAGE_H
  let minL = Infinity
  let minT = Infinity
  let maxR = -Infinity
  let maxB = -Infinity
  for (const el of nodes) {
    const r = el.getBoundingClientRect()
    if (!r.width && !r.height) continue
    if (r.left < minL) minL = r.left
    if (r.top < minT) minT = r.top
    if (r.right > maxR) maxR = r.right
    if (r.bottom > maxB) maxB = r.bottom
  }
  if (!Number.isFinite(minL)) {
    spot.value = null
    return
  }
  const pad = props.step.pad ?? 8
  const x = Math.max(8, (minL - sr.left) / sx - pad)
  const y = Math.max(6, (minT - sr.top) / sy - pad)
  const rEdge = Math.min(STAGE_W - 8, (maxR - sr.left) / sx + pad)
  const bEdge = Math.min(STAGE_H - 8, (maxB - sr.top) / sy + pad)
  spot.value = { x, y, w: Math.max(24, rEdge - x), h: Math.max(24, bEdge - y) }
}

const spotStyle = computed(() => {
  if (!spot.value) return {}
  return {
    left: `${spot.value.x}px`,
    top: `${spot.value.y}px`,
    width: `${spot.value.w}px`,
    height: `${spot.value.h}px`,
  }
})

const cardStyle = computed(() => {
  const s = spot.value
  const place = props.step?.placement || 'center'
  if (!s || place === 'center') {
    return {
      left: `${(STAGE_W - CARD_W) / 2}px`,
      top: `${(STAGE_H - 330) / 2}px`,
      width: `${CARD_W}px`,
    }
  }
  let left = (STAGE_W - CARD_W) / 2
  let top = (STAGE_H - CARD_H_EST) / 2
  if (place === 'bottom') {
    left = s.x
    top = s.y + s.h + GAP
  } else if (place === 'top') {
    left = s.x + s.w / 2 - CARD_W / 2
    top = s.y - CARD_H_EST - GAP
  } else if (place === 'left') {
    left = s.x - CARD_W - GAP
    top = s.y + 18
  } else if (place === 'right') {
    left = s.x + s.w + GAP
    top = s.y + s.h - CARD_H_EST
  }
  left = Math.max(24, Math.min(STAGE_W - CARD_W - 24, left))
  top = Math.max(74, Math.min(STAGE_H - CARD_H_EST - 24, top))
  return {
    left: `${left}px`,
    top: `${top}px`,
    width: `${CARD_W}px`,
  }
})

function completeTour() {
  emit('finish', { hideBtn: wantHideBtn.value })
}

function onBackdropClick() {
  // 点击暗幕不做误关闭，避免用户不小心点歪丢失步骤；需退出点「跳过」或按 Esc
}

function onKeydown(e) {
  if (!props.active) return
  if (e.key === 'ArrowRight' || e.key === 'Enter') {
    e.preventDefault()
    if (props.isLast) completeTour()
    else emit('next')
  } else if (e.key === 'ArrowLeft') {
    e.preventDefault()
    emit('prev')
  }
}

onMounted(() => {
  window.addEventListener('resize', measure)
  window.addEventListener('keydown', onKeydown)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', measure)
  window.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped>
.tour-layer {
  position: absolute;
  inset: 0;
  z-index: 11;
  pointer-events: auto;
}
.tour-mask {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
}

.spot-ring {
  position: absolute;
  border: 1.5px solid rgba(79, 216, 255, 0.85);
  border-radius: 6px;
  box-shadow: 0 0 24px rgba(34, 228, 255, 0.34), inset 0 0 12px rgba(34, 228, 255, 0.14);
  pointer-events: none;
  transition: left 0.28s cubic-bezier(0.16, 1, 0.3, 1), top 0.28s cubic-bezier(0.16, 1, 0.3, 1),
    width 0.28s cubic-bezier(0.16, 1, 0.3, 1), height 0.28s cubic-bezier(0.16, 1, 0.3, 1);
}
.spot-ring .c {
  position: absolute;
  width: 12px;
  height: 12px;
  border-color: #aef4ff;
  border-style: solid;
  border-width: 0;
}
.spot-ring .c.tl { left: -2px; top: -2px; border-top-width: 2.5px; border-left-width: 2.5px; border-top-left-radius: 4px; }
.spot-ring .c.tr { right: -2px; top: -2px; border-top-width: 2.5px; border-right-width: 2.5px; border-top-right-radius: 4px; }
.spot-ring .c.bl { left: -2px; bottom: -2px; border-bottom-width: 2.5px; border-left-width: 2.5px; border-bottom-left-radius: 4px; }
.spot-ring .c.br { right: -2px; bottom: -2px; border-bottom-width: 2.5px; border-right-width: 2.5px; border-bottom-right-radius: 4px; }

.tour-card {
  position: absolute;
  padding: 18px 20px 16px;
  background: linear-gradient(165deg, rgba(8, 26, 56, 0.97) 0%, rgba(4, 14, 34, 0.98) 100%);
  border: 1px solid rgba(79, 216, 255, 0.56);
  border-radius: 4px;
  box-shadow: 0 22px 54px rgba(0, 0, 0, 0.78), 0 0 28px rgba(34, 228, 255, 0.18);
  color: #e6f4ff;
  display: flex;
  flex-direction: column;
  gap: 10px;
  transition: left 0.28s cubic-bezier(0.16, 1, 0.3, 1), top 0.28s cubic-bezier(0.16, 1, 0.3, 1);
}

.tc-top {
  display: flex;
  align-items: center;
  gap: 10px;
}
.tc-badge {
  padding: 2px 8px;
  font-size: 12px;
  color: #9ff0ff;
  background: rgba(34, 228, 255, 0.14);
  border: 1px solid rgba(79, 216, 255, 0.44);
  border-radius: 2px;
}
.tc-prog {
  margin-left: auto;
  font-size: 12.5px;
  color: #8fb0d2;
}
.tc-x {
  width: 24px;
  height: 24px;
  padding: 0;
  border: none;
  background: none;
  color: #8fb0d2;
  font-size: 20px;
  line-height: 1;
  cursor: pointer;
}
.tc-x:hover { color: #ffffff; }

.tc-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: #ffffff;
  letter-spacing: 0.5px;
}
.tc-body {
  margin: 0;
  font-size: 14px;
  line-height: 1.68;
  color: #cfe4fa;
}

.mag-demo {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 10px 12px;
  background: rgba(5, 18, 40, 0.78);
  border: 1px solid rgba(79, 216, 255, 0.24);
  border-radius: 3px;
}
.md-ico { width: 52px; height: 52px; flex: none; }
.md-keys {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 13px;
  color: #a9cce8;
}
.md-keys b { color: #8fe9ff; font-weight: 600; margin-right: 4px; }

.tc-tip {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  padding: 7px 10px;
  font-size: 12.5px;
  line-height: 1.5;
  color: #9ec5e6;
  background: rgba(14, 42, 82, 0.45);
  border-left: 2px solid #4fd8ff;
  border-radius: 2px;
}
.tip-dot {
  flex: none;
  width: 5px;
  height: 5px;
  margin-top: 6px;
  border-radius: 50%;
  background: #4fd8ff;
}

.hide-opt {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  font-size: 12.5px;
  line-height: 1.45;
  color: #9cb8d4;
  cursor: pointer;
  user-select: none;
}
.hide-opt input {
  margin-top: 2px;
  accent-color: #22e4ff;
  cursor: pointer;
}

.tc-foot {
  margin-top: 4px;
  padding-top: 10px;
  border-top: 1px solid rgba(96, 168, 240, 0.16);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.dots {
  display: flex;
  align-items: center;
  gap: 6px;
}
.dot-btn {
  width: 8px;
  height: 8px;
  padding: 0;
  border-radius: 50%;
  border: none;
  background: rgba(143, 176, 210, 0.34);
  cursor: pointer;
  transition: width 0.2s, background 0.2s;
}
.dot-btn.done { background: rgba(79, 216, 255, 0.56); }
.dot-btn.cur {
  width: 20px;
  border-radius: 4px;
  background: #22e4ff;
  box-shadow: 0 0 8px rgba(34, 228, 255, 0.55);
}

.acts {
  display: flex;
  align-items: center;
  gap: 8px;
}
.t-skip {
  padding: 0 6px;
  height: 30px;
  border: none;
  background: none;
  font-family: var(--cn);
  font-size: 13px;
  color: #7f9cbd;
  cursor: pointer;
}
.t-skip:hover { color: #d8ecff; }

.tour-fade-enter-active,
.tour-fade-leave-active { transition: opacity 0.22s ease; }
.tour-fade-enter-from,
.tour-fade-leave-to { opacity: 0; }
</style>
