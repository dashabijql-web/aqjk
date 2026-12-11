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

// 和后端连不上（Home.vue 出细条时设，第十三轮 #9）：这时页面上的数都停在最后一次取到的那一刻，
// "最后上传 X 前""已持续"也要停住，不然后端停 15 分钟，"最后上传"涨到 15 分钟前、看着像矿离线
export const linkDown = ref(false)
export const lastOkAt = ref(0) // 最后一次取到数据时浏览器的钟（毫秒）

/** 后端的此刻（毫秒）：浏览器此刻 + clockSkew；连不上时停在最后一次取到数据那一刻。now 传 useNow() 的值（让它每秒重算） */
export const serverNow = (now) => (linkDown.value && lastOkAt.value ? lastOkAt.value : now) + clockSkew.value
