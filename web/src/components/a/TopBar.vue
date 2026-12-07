<template>
  <header class="top">
    <div class="side left">
      <span v-if="mock" class="demo">演示数据</span>
      <span class="upd"><i class="dot" />数据更新 <b class="num">{{ updateTime ? updateTime.slice(11) : '--:--:--' }}</b> · 每 {{ refreshSeconds }} 秒刷新</span>
    </div>

    <div class="title">
      <h1>徐矿集团安全监控联网平台</h1>
      <!-- 标题下一条中间亮、两头渐隐的细弧线，不用实心牌子 -->
      <svg class="arc" viewBox="0 0 1000 24" preserveAspectRatio="none">
        <defs>
          <linearGradient id="arcG" x1="0" x2="1">
            <stop offset="0" stop-color="#22e4ff" stop-opacity="0" />
            <stop offset="0.5" stop-color="#bff6ff" stop-opacity="1" />
            <stop offset="1" stop-color="#22e4ff" stop-opacity="0" />
          </linearGradient>
        </defs>
        <path d="M0 4 Q500 26 1000 4" fill="none" stroke="url(#arcG)" stroke-width="1.4" />
      </svg>
    </div>

    <div class="side right">
      <span class="date">{{ dateText }}</span>
      <b class="time num">{{ timeText }}</b>
      <button class="btn" :class="{ on: sound }" @click="$emit('toggle-sound')">{{ sound ? '声音 开' : '声音 关' }}</button>
    </div>
  </header>
</template>

<script setup>
import { computed } from 'vue'
import { useNow } from '../../composables/useNow'

defineProps({ mock: Boolean, sound: Boolean, updateTime: String, refreshSeconds: Number })
defineEmits(['toggle-sound'])

const now = useNow()
const p = (n) => String(n).padStart(2, '0')
const WEEK = '日一二三四五六'
const dateText = computed(() => {
  const d = new Date(now.value)
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} 星期${WEEK[d.getDay()]}`
})
const timeText = computed(() => {
  const d = new Date(now.value)
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
})
</script>

<style scoped>
.top {
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  height: 64px;
  z-index: 4;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 36px;
}
.title {
  position: absolute;
  left: 50%;
  top: 8px;
  transform: translateX(-50%);
  width: 900px;
  text-align: center;
}
h1 {
  font-family: var(--title);
  font-weight: normal;
  font-size: 36px;
  line-height: 44px;
  letter-spacing: 8px;
  padding-left: 8px;
  background: linear-gradient(180deg, #ffffff 30%, #bfe9ff 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
  filter: drop-shadow(0 2px 4px rgba(0, 10, 30, 0.8));
}
.arc { display: block; width: 900px; height: 14px; margin-top: 0; }
.side { display: flex; align-items: center; gap: 14px; font-size: 14px; color: #8fb0d2; }
.demo {
  padding: 2px 10px;
  border: 1px solid rgba(160, 190, 220, 0.4);
  color: #a9c2dc;
  font-size: 13px;
  letter-spacing: 2px;
}
.upd { display: flex; align-items: center; gap: 6px; }
.upd b { color: #d8ecff; font-weight: 500; font-size: 16px; }
.dot { width: 7px; height: 7px; border-radius: 50%; background: #3ee8a0; box-shadow: 0 0 6px #3ee8a0; }
.time { font-size: 28px; font-weight: 500; color: #f4faff; letter-spacing: 1px; }
.btn {
  margin-left: 6px;
  padding: 3px 10px;
  font-size: 13px;
  color: #8fb0d2;
  background: transparent;
  border: 1px solid rgba(110, 170, 230, 0.35);
  cursor: pointer;
  font-family: inherit;
}
.btn.on { color: #dff8ff; border-color: rgba(34, 228, 255, 0.7); }
</style>
