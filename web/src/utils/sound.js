// 报警提示音：用 WebAudio 现场合成，不依赖音频文件，内网也能用
import { ref } from 'vue'

let ctx
// 浏览器让不让出声：Edge / Chrome 默认"受限"，页面没被点过（或网站没加进"允许自动播放"）时 AudioContext 停在 suspended
export const audioReady = ref(false)
function getCtx() {
  ctx = ctx || new (window.AudioContext || window.webkitAudioContext)()
  return ctx
}
// 页面一打开就调：能直接出声最好（网站被允许自动播放时）；被拦了就等第一次点页面、按键时解锁
export function initAudio() {
  try {
    const c = getCtx()
    const sync = () => (audioReady.value = c.state === 'running')
    c.onstatechange = sync
    sync()
    const unlock = () => c.resume().then(sync).catch(() => {})
    for (const ev of ['pointerdown', 'keydown', 'touchstart']) window.addEventListener(ev, unlock, { capture: true, passive: true })
    unlock()
  } catch (e) {
    console.warn('声音初始化失败', e)
  }
}

// 甲烷、CO 超限的报警音（2026-12-09 用户定）："嘀嘀嘀—嘀嘀"一组约 1.3 秒（照 IEC 60601-1-8 高优先级报警的 3+2 节奏），
// 三角波 880Hz，音量 0.55（原来的轻柔双音是 0.18）。返回 false = 浏览器还不让出声，这次没响
export function alarmTone() {
  try {
    const c = getCtx()
    if (c.state !== 'running') return false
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
      osc.connect(gain).connect(c.destination)
      osc.start(t)
      osc.stop(t + 0.2)
    }
    return true
  } catch (e) {
    console.warn('报警音播放失败', e)
    return false
  }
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
}
if ('speechSynthesis' in window) {
  pickVoice()
  window.speechSynthesis.addEventListener?.('voiceschanged', pickVoice)
}
export const voiceName = () => (wantOnline && onlineVoice && Date.now() > onlineRetryAt ? onlineVoice : localVoice)?.name || ''
// 在线语音出错后，10 分钟内先用本机语音，之后再试在线（原来出一次错就整次打开都不再试，会一直念本机的 Tingting / Huihui）
let onlineRetryAt = 0
function say(text, voice, onFail) {
  const u = new SpeechSynthesisUtterance(text)
  u.voice = voice
  u.lang = voice.lang
  u.rate = 0.95
  u.volume = 1
  let started = false
  let guard = null
  u.onstart = () => { started = true; clearTimeout(guard); console.info('[语音播报]', voice.name, text) }
  u.onerror = (e) => {
    clearTimeout(guard)
    if (!['interrupted', 'canceled'].includes(e.error) && onFail) onFail(e.error)
  }
  if (onFail) guard = setTimeout(() => { if (!started) { window.speechSynthesis.cancel(); onFail('8 秒没开口') } }, 8000) // 在线语音第一次要连服务器，开口慢
  window.speechSynthesis.speak(u)
}
export function speak(text) {
  if (!('speechSynthesis' in window)) return false
  const online = wantOnline && onlineVoice && Date.now() > onlineRetryAt
  if (!online && !localVoice) return false
  const go = () => {
    if (online) {
      say(text, onlineVoice, (why) => {
        console.warn('[语音播报] 在线语音念不出来（' + why + '），这次换本机语音，10 分钟后再试在线')
        onlineRetryAt = Date.now() + 10 * 60000
        if (localVoice) say(text, localVoice)
      })
    } else say(text, localVoice)
  }
  // 正在念才清空，清空后隔 150ms 再念：Chrome 系浏览器清空后紧接着念，在线语音有时不开口
  const ss = window.speechSynthesis
  if (ss.speaking || ss.pending) {
    ss.cancel()
    setTimeout(go, 150)
  } else go()
  return true
}
export function stopSpeak() {
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
}
