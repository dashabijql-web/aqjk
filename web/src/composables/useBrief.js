import { preference, remember } from '../utils/preferences'
import { ref, computed, shallowRef, watch, onBeforeUnmount } from 'vue'
import { AuthLost, fetchBrief } from '../api'
import { briefNotice, copyBrief } from '../utils/brief'

export function useBrief(data, props, emit) {
  const latest = shallowRef(null), active = shallowRef(null), open = ref(false)
  const busy = ref(false), error = ref(false), copied = ref('')
  const requested = ref()
  const key = `aqjk-brief-${props.mock ? 'demo' : 'live'}-${props.user?.username || ''}`
  const read = ref(preference(key))
  const unread = computed(() => !!latest.value?.report && latest.value.report.published !== read.value)
  let request, timer, toast
  function mark() {
    const r = latest.value?.report
    if (r) remember(key, read.value = r.published)
  }
  async function load(date) {
    if (!data.value?.mines?.length) return
    request?.abort()
    const current = request = new AbortController()
    busy.value = true
    requested.value = date
    error.value = false
    copied.value = ''
    try {
      const result = await fetchBrief(props.mock, data.value, date, current.signal)
      if (current.signal.aborted) return
      if (!date) latest.value = result
      active.value = result
      if (open.value && result.report?.date === latest.value?.report?.date) mark()
    } catch (e) {
      if (current.signal.aborted) return
      if (e instanceof AuthLost) emit('lost', e.code)
      else error.value = true
    } finally {
      if (!current.signal.aborted) busy.value = false
    }
  }
  function show() {
    open.value = true
    active.value = latest.value
    load()
  }
  function close() {
    open.value = false
    request?.abort()
    busy.value = false
    copied.value = ''
  }
  async function copy(r) {
    clearTimeout(toast)
    const notice = briefNotice(open.value ? active.value : latest.value)
    try { await copyBrief(r, props.mock, notice); copied.value = '已复制' }
    catch { copied.value = '复制失败' }
    toast = setTimeout(() => { copied.value = '' }, 1800)
  }
  watch(() => data.value?.mines.map(m => m.code).join(','), scope => {
    request?.abort()
    active.value = latest.value = null
    if (scope) load()
  }, { immediate:true })
  timer = setInterval(() => { if (!open.value && !document.hidden && !busy.value) load() }, 60000)
  onBeforeUnmount(() => { request?.abort(); clearInterval(timer); clearTimeout(toast) })
  return { open, active, latest, busy, error, requested, unread, mark, show, close, load, copy, copied }
}
