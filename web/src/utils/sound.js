// 报警提示音：用 WebAudio 现场合成，不依赖音频文件，内网也能用
import { ref } from 'vue'
import { sayParts, sayText, clipId } from './voiceText'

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
      audioReady.value = c.state === 'running'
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
// 先用离线语音包（public/voice/，Qwen3-TTS 预先生成的一段段录音，报警时按顺序首尾相接放，像火车站报站；全程不连外网，
// 每台电脑听到的都是同一个声音）；语音包取不到、缺某一段时，这一次整句退回浏览器的本机语音念。
// 12-09 晚起不再用微软在线语音"晓晓"：领导那台内网电脑上不了外网，接真实数据后矿名、读数也不能发到外网
// 网址加 ?voice=local 只用本机语音（对比、检查用；记在 localStorage，?voice=pack 改回来）
const vp = new URLSearchParams(location.search).get('voice')
if (vp === 'pack' || vp === 'local') localStorage.setItem('aqjk-voice', vp)
const wantPack = localStorage.getItem('aqjk-voice') !== 'local'

// 语音包：放在页面旁边的 voice/<版本>/，文件名是这段字的哈希（clipId）；换了声音或重新生成就换版本目录，免得浏览器用旧缓存
const PACK = 'voice/v1/'
let packInfo = null // voice/v1/index.json：{ voice, count, ... }；取不到 = 没有语音包
// 进首页时取一次（App 调 loadVoicePack）；没取到（网络抖了一下），念的时候再取，最多每分钟一次。
// 不在页面一打开就取：语音包念的是真实测点位置，要登录才给（A1a），登录页上取会被拒（401），
// 原来一拒就当"没有语音包"、一分钟内不再取，登录后头一分钟的报警会退回本机语音（12-10 自查发现）
let packTriedAt = 0
function loadPackInfo() {
  if (!wantPack || packInfo || Date.now() - packTriedAt < 60000) return Promise.resolve()
  packTriedAt = Date.now()
  return fetch(PACK + 'index.json', { credentials: 'same-origin' })
    .then((r) => (r.ok ? r.json() : null))
    .then((j) => { packInfo = j?.count ? j : null; syncVoiceReady() })
    .catch(() => {})
}
/** 进首页（已登录，或本机开发没后端）时调：马上取语音包目录，不受"一分钟只试一次"限制 */
export function loadVoicePack() {
  packTriedAt = 0
  return loadPackInfo()
}
// 取到的录音原样留着（每段约 10KB），再用时不用再下；解码每次现做（很快），省内存
const clipCache = new Map()
function fetchClip(key) {
  if (!key) return Promise.reject(new Error('语音包里没有这一句'))
  let p = clipCache.get(key)
  if (!p) {
    p = fetch(PACK + clipId(key) + '.ogg', { credentials: 'same-origin' })
      .then((r) => {
        if (!r.ok) throw new Error(`${r.status} ${key}`)
        return r.arrayBuffer()
      })
      .then((ab) => {
        // 开头不是 Ogg 文件头的也当没有（开发服务器对不存在的文件会回首页 HTML，状态还是 200）
        if (String.fromCharCode(...new Uint8Array(ab, 0, Math.min(4, ab.byteLength))) !== 'OggS') throw new Error(`不是录音 ${key}`)
        return ab
      })
    p.catch(() => clipCache.delete(key)) // 没取到的下次再试
    clipCache.set(key, p)
  }
  return p
}
// 一段：先找这句，找不到换 alt（新测点还没生成位置句时，念每矿一句的通用句）
async function loadPart(part) {
  try {
    return await fetchClip(part.key)
  } catch (e) {
    if (!part.alt) throw e
    console.warn('[语音播报] 语音包里没有这个测点，念通用句：', part.key)
    return fetchClip(part.alt)
  }
}
// 提示音响的时候先把要念的几段取好（不等结果，出错的到念的时候再处理）
export function preloadAlarm(list, demo) {
  if (!wantPack || !packInfo) return
  for (const part of sayParts(list, demo)) loadPart(part).catch(() => {})
}

// 本机语音（Windows 自带的 Huihui 等）：语音包用不了时才用
// 挑语音（2026-12-09 用户听了对比：女声标准多了）：
//   - 排除苹果的玩具语音（Eddy、Flo、Grandma 等，普通话很差，原来就是挑中了 Eddy）和方言语音（东北话、陕西话、粤语、台湾腔）
//   - 只挑本机语音（localService），按这个顺序：Huihui、Yaoyao（Windows 自带的女声）、Xiaoxiao、Tingting（苹果）、Lili，再是 Kangkang（男声），再是别的普通话语音
const NOVELTY = /^(Eddy|Flo|Grandma|Grandpa|Reed|Rocko|Sandy|Shelley|Albert|Bad News|Bahh|Bells|Boing|Bubbles|Cellos|Good News|Jester|Organ|Superstar|Trinoids|Whisper|Wobble|Zarvox)\b/i
const LOCAL_ORDER = [/Huihui/i, /Yaoyao/i, /Xiaoxiao/i, /Tingting/i, /Lili/i, /Kangkang/i]
let localVoice = null
// 能不能念：有语音包或者有中文本机语音（都没有就只响提示音，顶栏开关悬停会说明）
export const voiceReady = ref(false)
function syncVoiceReady() {
  voiceReady.value = !!((wantPack && packInfo) || localVoice)
}
function pickVoice() {
  const vs = window.speechSynthesis.getVoices() || []
  const local = vs.filter((v) => /^zh[-_](CN|Hans)$/i.test(v.lang) && !NOVELTY.test(v.name) && v.localService)
  localVoice = null
  for (const re of LOCAL_ORDER) if (!localVoice) localVoice = local.find((v) => re.test(v.name)) || null
  localVoice = localVoice || local[0] || null
  syncVoiceReady()
}
if ('speechSynthesis' in window) {
  pickVoice()
  window.speechSynthesis.addEventListener?.('voiceschanged', pickVoice)
}
export const voiceName = () => (wantPack && packInfo ? `离线语音包（${packInfo.voice || 'Qwen3-TTS'}）` : localVoice?.name || '')

// 正在念的：留着引用（Chrome 系浏览器念的过程中可能把没人引用的句子回收掉，之后 onend 不来），静音、关声音时能马上结束
let speakGen = 0
let active = null // { finish }
let pendingTimer = null

// 用语音包念：几段都取到、解码好才开始，首尾相接排好时间一起放；念完（或被停掉）时 resolve。
// 缺段、取不到、解码失败：resolve { ok: false }，由 speakAlarm 退回本机语音
async function playPack(list, demo, g) {
  const parts = sayParts(list, demo)
  let bufs
  try {
    const c = getCtx()
    const raw = await Promise.all(parts.map(loadPart))
    bufs = await Promise.all(raw.map((ab) => c.decodeAudioData(ab.slice(0)))) // decodeAudioData 会把传进去的缓冲区拿走，给它一份拷贝
  } catch (e) {
    return { ok: false, why: e.message || String(e) }
  }
  if (g !== speakGen) return { ok: false, why: 'stopped' }
  const c = getCtx()
  if (c.state !== 'running') { speechBlocked.value = true; return { ok: false, why: 'not-allowed' } }
  return new Promise((resolve) => {
    const bus = c.createGain()
    bus.connect(c.destination)
    const srcs = []
    let t = c.currentTime + 0.05
    bufs.forEach((b, i) => {
      t += parts[i].gap || 0
      const s = c.createBufferSource()
      s.buffer = b
      s.connect(bus)
      s.start(t)
      srcs.push(s)
      t += b.duration
    })
    const t0 = performance.now()
    let done = false
    const finish = (ok, why) => {
      if (done) return
      done = true
      clearTimeout(cap)
      if (!ok) {
        try { bus.gain.setValueAtTime(0, c.currentTime); for (const s of srcs) s.stop() } catch (e) { /* 已经停了 */ }
      }
      if (active && active.finish === finish) active = null
      resolve({ voice: '语音包', ok, why, ms: Math.round(performance.now() - t0) })
    }
    srcs[srcs.length - 1].onended = () => finish(true)
    const cap = setTimeout(() => finish(true), (t - c.currentTime) * 1000 + 2000) // 兜底：onended 偶尔不来
    active = { finish }
    console.info('[语音播报] 语音包', `${parts.length} 段 ${(t - c.currentTime).toFixed(1)} 秒`, parts.map((p) => p.key).join(' / '))
  })
}

// 本机语音念一句，返回 Promise：念完（或出错、超时、被停掉）时给 { voice, ok, why }
function say(text) {
  return new Promise((resolve) => {
    const u = new SpeechSynthesisUtterance(text.replace(/ppm/gi, 'P P M')) // 本机语音念 ppm 拖得很长（12-09 用户听出来的）
    u.voice = localVoice
    u.lang = localVoice.lang
    u.rate = 0.95
    let done = false
    const finish = (ok, why) => {
      if (done) return
      done = true
      clearTimeout(cap)
      if (active && active.finish === finish) active = null
      resolve({ voice: localVoice.name, ok, why })
    }
    u.onstart = () => console.info('[语音播报]', localVoice.name, text)
    u.onend = () => finish(true)
    u.onerror = (e) => finish(false, e.error)
    const cap = setTimeout(() => finish(false, '30 秒没念完'), 30000) // 兜底：浏览器偶尔不发 onend
    active = { finish, u }
    window.speechSynthesis.speak(u)
  })
}

// 念报警：返回 Promise（念完才 resolve），连响时等上一句念完再响下一次（12-09 用户：上一句没念完就被新的一组"嘀嘀"打断、从头再念）
export async function speakAlarm(list, demo = false) {
  const g = ++speakGen
  await loadPackInfo()
  if (g !== speakGen) return null
  if (wantPack && packInfo) {
    const r = await playPack(list, demo, g)
    if (r.ok || g !== speakGen || r.why === 'not-allowed') return r
    console.warn('[语音播报] 语音包这次念不了（' + r.why + '），换本机语音')
  }
  if (!('speechSynthesis' in window)) return null
  if (!localVoice) pickVoice() // 语音列表还没加载好：现场再挑一次（第七轮评审）
  if (!localVoice) return null
  const ss = window.speechSynthesis
  if (ss.speaking || ss.pending) {
    ss.cancel()
    await new Promise((r) => { pendingTimer = setTimeout(r, 150) })
    if (g !== speakGen) return null // 这 150ms 里被静音、关声音了
  }
  const r = await say(sayText(list, demo))
  if (r.why === 'not-allowed') speechBlocked.value = true
  return r
}
// 静音、关声音：正在放的语音包、排队待念的、正在念的、兜底计时都停掉
export function stopSpeak() {
  speakGen++
  clearTimeout(pendingTimer)
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
  if (active) active.finish(false, 'stopped')
  active = null
}
