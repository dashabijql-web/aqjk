// 报警提示音：用 WebAudio 现场合成，不依赖音频文件，内网也能用
import { ref } from 'vue'

let ctx
// 浏览器让不让出声：Edge / Chrome 默认"受限"，页面没被点过（或网站没加进"允许自动播放"）时 AudioContext 停在 suspended
export const audioReady = ref(false)
// 语音被浏览器拦了（没点过页面时念，报 not-allowed）：顶栏和没解锁一样提示"点一下页面才能出声"，点一下就清掉
export const speechBlocked = ref(false)
function getCtx() {
  ctx = ctx || new (window.AudioContext || window.webkitAudioContext)()
  return ctx
}
// 页面一打开就调：能直接出声最好（网站被允许自动播放时）；被拦了就等第一次点页面、按键时解锁
export function initAudio() {
  try {
    const c = getCtx()
    const sync = () => {
      const was = audioReady.value
      audioReady.value = c.state === 'running'
      if (audioReady.value && !was) setTimeout(warmUp, 300) // 一解锁就让在线语音热身
    }
    c.onstatechange = sync
    sync()
    const unlock = () => {
      speechBlocked.value = false
      if (c.state === 'running') return // 已经能出声了：不再每次点击都新建一个 Promise（第七轮评审）
      c.resume().then(sync).catch(() => {})
    }
    for (const ev of ['pointerdown', 'keydown', 'touchstart']) window.addEventListener(ev, unlock, { capture: true, passive: true })
    unlock()
  } catch (e) {
    console.warn('声音初始化失败', e)
  }
}

// 甲烷、CO 超限的报警音（2026-12-09 用户定）："嘀嘀嘀—嘀嘀"一组约 1.3 秒（照 IEC 60601-1-8 高优先级报警的 3+2 节奏），
// 三角波 880Hz，音量 0.55（原来的轻柔双音是 0.18）。返回 false = 浏览器还不让出声，这次没响
let toneBus = null
let toneOscs = []
export function alarmTone() {
  try {
    const c = getCtx()
    if (c.state !== 'running') return false
    stopTone()
    // 5 声都接到同一个总音量上，静音、关声音时能一下全停（第七轮评审：原来剩下几声会响完）
    toneBus = c.createGain()
    toneBus.connect(c.destination)
    toneOscs = []
    const t0 = c.currentTime + 0.02
    for (const dt of [0, 0.22, 0.44, 0.9, 1.12]) {
      const osc = c.createOscillator()
      const gain = c.createGain()
      const t = t0 + dt
      osc.type = 'triangle'
      osc.frequency.value = 880
      gain.gain.setValueAtTime(0.0001, t)
      gain.gain.exponentialRampToValueAtTime(0.55, t + 0.015)
      gain.gain.setValueAtTime(0.55, t + 0.13)
      gain.gain.exponentialRampToValueAtTime(0.0001, t + 0.17)
      osc.connect(gain).connect(toneBus)
      osc.start(t)
      osc.stop(t + 0.2)
      toneOscs.push(osc)
    }
    return true
  } catch (e) {
    console.warn('报警音播放失败', e)
    return false
  }
}

export function stopTone() {
  try {
    if (toneBus && ctx) toneBus.gain.setValueAtTime(0, ctx.currentTime)
    for (const o of toneOscs) o.stop()
  } catch (e) { /* 已经停了的再停会报错，不管 */ }
  toneOscs = []
}

export function beep() {
  try {
    ctx = getCtx()
    const t0 = ctx.currentTime
    for (let i = 0; i < 2; i++) {
      const osc = ctx.createOscillator()
      const gain = ctx.createGain()
      osc.type = 'square'
      osc.frequency.value = 880
      gain.gain.setValueAtTime(0.0001, t0 + i * 0.28)
      gain.gain.exponentialRampToValueAtTime(0.25, t0 + i * 0.28 + 0.02)
      gain.gain.exponentialRampToValueAtTime(0.0001, t0 + i * 0.28 + 0.2)
      osc.connect(gain).connect(ctx.destination)
      osc.start(t0 + i * 0.28)
      osc.stop(t0 + i * 0.28 + 0.22)
    }
  } catch (e) {
    console.warn('提示音播放失败', e)
  }
}

// 报警时刻（甲烷、CO 超限）用：低沉的双音 520Hz → 680Hz，正弦波、淡入淡出，不刺耳（第三轮评审第一部分第 4 条）。
// 默认不响：顶栏"声音"开了才响，而且同一个测点 10 分钟内只响一次（见 useAlarmMoment）
export function chime() {
  try {
    ctx = ctx || new (window.AudioContext || window.webkitAudioContext)()
    const t0 = ctx.currentTime
    ;[520, 680].forEach((f, i) => {
      const osc = ctx.createOscillator()
      const gain = ctx.createGain()
      const t = t0 + i * 0.24
      osc.type = 'sine'
      osc.frequency.value = f
      gain.gain.setValueAtTime(0.0001, t)
      gain.gain.exponentialRampToValueAtTime(0.18, t + 0.06)
      gain.gain.exponentialRampToValueAtTime(0.0001, t + 0.45)
      osc.connect(gain).connect(ctx.destination)
      osc.start(t)
      osc.stop(t + 0.5)
    })
  } catch (e) {
    console.warn('提示音播放失败', e)
  }
}

// ---- 语音播报（2026-12-09 用户要：念出哪个矿、哪个测点、报什么警） ----
// 用浏览器自带的语音合成。Edge 用的是 Windows 本机装的语音（中文 Windows 自带"Huihui"等），内网也能用；
// 优先挑本机语音（localService）：Edge 另有一种在线语音，内网连不上会念不出来。没有中文语音就只响提示音。
// 和提示音一样，页面没被点过时浏览器不让念（顶栏会提示"点一下页面才能出声"）
export const voiceReady = ref(false)
// 挑语音（2026-12-09 用户听了对比：女声标准多了）：
//   - 排除苹果的玩具语音（Eddy、Flo、Grandma 等，普通话很差，原来就是挑中了 Eddy）和方言语音（东北话、陕西话、粤语、台湾腔）
//   - 本机语音按这个顺序：Huihui、Yaoyao（Windows 自带的女声）、Xiaoxiao、Tingting（苹果）、Lili，再是 Kangkang（男声），再是别的普通话语音
//   - 默认优先用微软在线的晓晓（用户听了 Tingting 和晓晓对比，选晓晓）：更自然，但要能上外网，
//     而且播报的文字会发到微软的服务器合成；念不出来（出错或 8 秒没开口）这一句换本机语音念，10 分钟后再试在线
const NOVELTY = /^(Eddy|Flo|Grandma|Grandpa|Reed|Rocko|Sandy|Shelley|Albert|Bad News|Bahh|Bells|Boing|Bubbles|Cellos|Good News|Jester|Organ|Superstar|Trinoids|Whisper|Wobble|Zarvox)\b/i
const LOCAL_ORDER = [/Huihui/i, /Yaoyao/i, /Xiaoxiao/i, /Tingting/i, /Lili/i, /Kangkang/i]
const vp = new URLSearchParams(location.search).get('voice')
if (vp === 'online' || vp === 'local') localStorage.setItem('aqjk-voice', vp)
let wantOnline = localStorage.getItem('aqjk-voice') !== 'local' // 默认在线晓晓（2026-12-09 用户听了对比选的）；网址加 ?voice=local 改成只用本机语音
let localVoice = null
let onlineVoice = null
function pickVoice() {
  const vs = window.speechSynthesis.getVoices() || []
  const zh = vs.filter((v) => /^zh[-_](CN|Hans)$/i.test(v.lang) && !NOVELTY.test(v.name))
  const local = zh.filter((v) => v.localService)
  localVoice = null
  for (const re of LOCAL_ORDER) if (!localVoice) localVoice = local.find((v) => re.test(v.name)) || null
  localVoice = localVoice || local[0] || null
  onlineVoice = zh.find((v) => !v.localService && /(晓晓|Xiaoxiao)/.test(v.name)) || null
  voiceReady.value = !!(localVoice || (wantOnline && onlineVoice))
  if (onlineVoice && typeof warmUp === 'function') setTimeout(warmUp, 300)
}
if ('speechSynthesis' in window) {
  pickVoice()
  window.speechSynthesis.addEventListener?.('voiceschanged', pickVoice)
}
export const voiceName = () => (useOnline() ? onlineVoice : localVoice)?.name || ''
// 在线语音出错后，10 分钟内先用本机语音，之后再试在线（原来出一次错就整次打开都不再试，会一直念本机的 Tingting / Huihui）
let onlineRetryAt = 0
const useOnline = () => !!(wantOnline && onlineVoice && Date.now() > onlineRetryAt)
// 在线语音多久没开口算连不上：5 秒（12-09 用户定；Gemini 建议 3.5 秒。实测没热身时第一次 3.1 秒才开口，热身后 0.5 秒）
const ONLINE_START_MS = 5000

// 正在念的那一句：留着引用（Chrome 系浏览器念的过程中可能把没人引用的句子回收掉，之后 onend 不来），静音、关声音时能马上结束
let speakGen = 0
let active = null // { u, finish }
let pendingTimer = null

// 念一句，返回 Promise：念完（或出错、超时、被停掉）时给 { voice, ok, why, startedMs }
function say(text, voice, { volume = 1, startMs = 0 } = {}) {
  return new Promise((resolve) => {
    const u = new SpeechSynthesisUtterance(text)
    u.voice = voice
    u.lang = voice.lang
    u.rate = 0.95
    u.volume = volume
    let started = null
    let done = false
    const t0 = performance.now()
    const finish = (ok, why) => {
      if (done) return
      done = true
      clearTimeout(guard)
      clearTimeout(cap)
      if (active && active.u === u) active = null
      resolve({ voice: voice.name, ok, why, startedMs: started })
    }
    u.onstart = () => {
      started = Math.round(performance.now() - t0)
      clearTimeout(guard)
      if (volume > 0) console.info('[语音播报]', voice.name, `${started}ms 开口`, text)
    }
    u.onend = () => finish(true)
    u.onerror = (e) => finish(false, e.error)
    const guard = startMs ? setTimeout(() => { if (started == null) { window.speechSynthesis.cancel(); finish(false, `${startMs / 1000} 秒没开口`) } }, startMs) : null
    const cap = setTimeout(() => finish(started != null, '30 秒没念完'), 30000) // 兜底：浏览器偶尔不发 onend
    active = { u, finish }
    window.speechSynthesis.speak(u)
  })
}
// 念报警：返回 Promise（念完才 resolve），连响时等上一句念完再响下一次（12-09 用户：上一句没念完就被新的一组"嘀嘀"打断、从头再念）
// 用本机语音时把"ppm"写成"P P M"（本机语音念 ppm 拖得很长，12-09 用户听出来的）
export async function speak(text) {
  if (!('speechSynthesis' in window)) return null
  if (!onlineVoice && !localVoice) pickVoice() // 语音列表还没加载好：现场再挑一次（第七轮评审）
  if (!useOnline() && !localVoice) return null
  const g = ++speakGen
  const ss = window.speechSynthesis
  // 正在念（多半是热身）才清空，清空后隔 150ms 再念
  if (ss.speaking || ss.pending) {
    ss.cancel()
    await new Promise((r) => { pendingTimer = setTimeout(r, 150) })
    if (g !== speakGen) return null // 这 150ms 里被静音、关声音了
  }
  const local = (t) => say(t.replace(/ppm/gi, 'P P M'), localVoice)
  if (useOnline()) {
    const r = await say(text, onlineVoice, { startMs: ONLINE_START_MS })
    if (g !== speakGen) return r // 被停掉了：不换语音重念
    // 念完了、念了一半出的错、被打断的：都不换语音重念；只有一个字都没念出来才换本机语音
    if (r.ok || r.startedMs != null || ['interrupted', 'canceled', 'stopped'].includes(r.why)) return r
    if (r.why === 'not-allowed') { speechBlocked.value = true; return r } // 没点过页面：不是晓晓坏了，不换语音（第七轮评审）
    console.warn('[语音播报] 在线语音念不出来（' + r.why + '），这次换本机语音，10 分钟后再试在线')
    onlineRetryAt = Date.now() + 10 * 60000
    if (!localVoice) return r
    return local(text)
  }
  const r = await local(text)
  if (r.why === 'not-allowed') speechBlocked.value = true
  return r
}
// 热身：页面一被点开就用音量 0 念一个字，让在线语音先连上服务器；之后每 3 分钟再热一次（没在念的时候）。
// 不然真报警时第一句要先连服务器，"嘀嘀"完要等好几秒才开口
let lastWarm = 0
export function warmUp() {
  if (!('speechSynthesis' in window) || !useOnline() || !audioReady.value) return
  const ss = window.speechSynthesis
  if (ss.speaking || ss.pending || active || Date.now() - lastWarm < 60000) return
  lastWarm = Date.now()
  say('好', onlineVoice, { volume: 0, startMs: ONLINE_START_MS }).then((r) => {
    if (r.why === 'not-allowed') speechBlocked.value = true
    console.info('[语音播报] 热身', r.voice, r.ok ? `${r.startedMs}ms 开口` : r.why)
  })
}
setInterval(warmUp, 3 * 60000)
// 静音、关声音：排队待念的、正在念的、兜底计时都停掉
export function stopSpeak() {
  speakGen++
  clearTimeout(pendingTimer)
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
  if (active) active.finish(false, 'stopped')
  active = null
}
