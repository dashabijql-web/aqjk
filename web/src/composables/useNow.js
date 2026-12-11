import { ref, onMounted, onBeforeUnmount } from 'vue'

// 每秒走一次的当前时间，给时钟和“多久以前”用
export function useNow() {
  const now = ref(Date.now())
  let timer
  onMounted(() => { timer = setInterval(() => (now.value = Date.now()), 1000) })
  onBeforeUnmount(() => clearInterval(timer))
  return now
}

// 后端的钟比浏览器快多少毫秒（A6，第十二轮 #26）：每次取到首页数据时按 serverTime 校一次（Home.vue）。
// "已持续多久"这类拿库里的时间和"现在"比的，用 now + clockSkew，免得领导电脑的钟慢了几分钟时新报警一直写"已持续 0秒"
export const clockSkew = ref(0)
