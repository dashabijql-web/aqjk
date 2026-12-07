import { ref, onMounted, onBeforeUnmount } from 'vue'

// 每秒走一次的当前时间，给时钟和“多久以前”用
export function useNow() {
  const now = ref(Date.now())
  let timer
  onMounted(() => { timer = setInterval(() => (now.value = Date.now()), 1000) })
  onBeforeUnmount(() => clearInterval(timer))
  return now
}
