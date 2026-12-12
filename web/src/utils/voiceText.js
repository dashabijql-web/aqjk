// 报警播报念什么（2026-12-09 从 useAlarmSound.js 抽出来）：页面念（拼离线语音包、退回本机语音）和生成语音包的脚本
// （tools/voice/build-list.mjs，用 Node 直接 import 这个文件）共用，所以语音包里每段的字和页面拼出来的字一定一样。
// 这里不能引用 Vue 和浏览器的东西
import { gasOf } from '../config/dict.js'

export const isCh4 = (a) => gasOf(a) === 'ch4' // 认后端给的 a.gas（玉华的 0044 是甲烷、别的矿的 0044 是氨气）
export const num = (v) => (v == null || v === '' || isNaN(Number(v)) ? null : Number(v))
// 矿名后面加"矿"：光说"新安""玉华"容易听成地名。
// 12-10 用户把"哈密""赛尔红山"改名为"哈密能源""红山能源"；语音包是 12-09 按旧名生成的，重新生成之前先念旧名（才拼得上语音包）。
// 重新生成语音包时删掉 SPOKEN 这两项：新名不会听成地名，也不用再加"矿"（那时把 mineSpoken 改成以"能源"结尾的不加）
const SPOKEN = { 哈密能源: '哈密矿', 红山能源: '赛尔红山矿' }
export const mineSpoken = (name) => SPOKEN[name] || (name.endsWith('矿') ? name : `${name}矿`)
const gasWord = (ch4) => (ch4 ? '甲烷' : '一氧化碳')

// 念给人听的地址（第七轮评审拿真实测点名试出来的坑）：
//   去掉"井下其他-"前缀；气体名不管在哪都去掉（后面会说"一氧化碳超限"），连带"高低浓、激光、无线、传感器"，但"瓦斯抽采泵房"这种地名里的不去；
//   去掉末尾带字母的设备号（"T1""11-T3""2-Y5-2""10-K""C"，念出来是一串字母数字，领导听不懂）；
//   "800m"念"800米"，"+800"念"800"，开头或字后面的"-500"念"负500"，汉字之间的"-"念成停顿，数字之间的"-"念"杠"；
//   4 位以上的编号转成中文数字逐位念（"52111"→"五二一一一"；本机语音会无视空格念成"五万二千……"）；"#"念"号"
const DIGIT = '零一二三四五六七八九'
export function spoken(addr) {
  return (addr || '')
    .replace(/^井下其他[-—]?/, '')
    .replace(/(高低浓|激光|无线)?(一氧化碳|CO|甲烷|瓦斯)(?![抽泵管])(传感器)?/gi, '')
    .replace(/传感器/g, '')
    .replace(/[-\s]*\d*-?[A-Za-z]+[\dA-Za-z]*(-[\dA-Za-z]+)*$/, '')
    .replace(/(\d)\s*m(?![a-z])/gi, '$1米')
    .replace(/\+(?=\d)/g, '')
    .replace(/(^|[^\d])-(?=\d)/g, '$1负')
    .replace(/([一-龥])-(?=[一-龥])/g, '$1，')
    .replace(/(\d)-(?=\d)/g, '$1杠')
    .replace(/\d{4,}(?![\d米])/g, (n) => n.split('').map((d) => DIGIT[d]).join(''))
    .replace(/#/g, '号')
    .replace(/[-—\s]+$/, '')
}

// 一条报警的位置句："新安矿，一采区轨道上山回风，一氧化碳超限"。typeName：断电、馈电异常也念（12-10 用户定它们也报，A6）；
// 默认"超限"，和语音包（12-09 只生成了超限）、生成脚本 tools/voice/build-list.mjs 一样
export const placeLine = (mineName, address, ch4, typeName = '超限') => `${mineSpoken(mineName)}，${spoken(address)}，${gasWord(ch4)}${typeName}`
// 还没生成过位置句的新测点，念这一句："新安矿，一处一氧化碳测点超限"
export const genericLine = (mineName, ch4, typeName = '超限') => `${mineSpoken(mineName)}，一处${gasWord(ch4)}测点${typeName}`
// 念哪个类型：超限照旧；断电、馈电异常按名字念。语音包里没有这两种的句子，取不到就整句退回本机语音——
// 不能退到"一处甲烷测点超限"那句通用句，会把断电念成超限（第十二轮 #21）
const typeWord = (a) => (a.type === '001' || !a.typeName ? '超限' : a.typeName)

// 读数句（语音包里有的范围）：甲烷 0～9.99 按两位小数、10～100 按整数；CO 0～1000 ppm 按整数。
// 返回 null = 没有读数（不念）；undefined = 有读数但语音包里没有这一句（整句退回本机语音念）
export function readingLine(value, ch4) {
  const v = num(value)
  if (v == null) return null
  if (v < 0) return undefined
  if (ch4) {
    if (v < 9.995) return `当前百分之${Math.round(v * 100) / 100}`
    return v <= 100 ? `当前百分之${Math.round(v)}` : undefined
  }
  return v <= 1000 ? `当前 ${Math.round(v)} ppm` : undefined
}
export const MORE_MAX = 20 // "另有 N 处"语音包里有 1～20，再多念"另有多处"
export const moreLine = (n) => (n <= MORE_MAX ? `另有${n}处` : '另有多处')

// 危险度排序（第七轮评审：几条一起时甲烷不能被挤到"另有 N 处"里；第十二轮 #21 加上断电、馈电异常）：
// 甲烷超限 / 断电 > CO 超限 / 断电 > 甲烷馈电异常 > CO 馈电异常；同一档按超限倍数（读数 / 报警值）从高到低
const tier = (a) => (a.type === '003' ? 2 : 0) + (isCh4(a) ? 0 : 1)
export function rank(list) {
  // 没有报警值（或是 0）的按常见报警值算：甲烷 1%、CO 24ppm（第十三轮 #7：原来按 1 算，CO 30ppm 会排到 289ppm 前面）
  const ratio = (a) => (num(a.value) ?? 0) / (num(a.alarmValue) > 0 ? num(a.alarmValue) : isCh4(a) ? 1 : 24)
  return [...list].sort((a, b) => (tier(a) - tier(b)) || (ratio(b) - ratio(a)))
}

// 本机语音念的整句（和 12-09 上线时一样）："演示数据，注意，新安矿，一采区轨道上山回风，一氧化碳超限，当前 24 ppm；另有1处。"
export function sayText(list, demo = false) {
  const parts = rank(list).slice(0, 3).map((a) => {
    const v = a.readingLost ? null : num(a.value) // 断线了：value 是断线前峰值，不能念成"当前"
    const reading = v == null ? '' : isCh4(a) ? `，当前百分之${v}` : `，当前 ${v} ppm`
    return `${placeLine(a.mineName, a.address, isCh4(a), typeWord(a))}${reading}`
  })
  // 演示数据时开头先说"演示数据"，免得听的人当成真报警
  return `${demo ? '演示数据，' : ''}注意，${parts.join('；')}${list.length > 3 ? `；另有${list.length - 3}处` : ''}。`
}

// 5 分钟统计判出、矿上没传的（早过去了，3.11f）：语音包里只有"超限、当前多少"，念了会以为此刻还在超，所以整句用本机语音念：
// "提示，5分钟统计补检，新安矿，一采区轨道上山回风，一氧化碳曾超限，最高 35 ppm，10点04分，已回落。"
export function statText(list, demo = false) {
  const parts = rank(list).slice(0, 3).map((a) => {
    const v = num(a.value)
    const top = v == null ? '' : isCh4(a) ? `，最高百分之${v}` : `，最高 ${v} ppm`
    const [h, m] = (a.start || '').slice(11, 16).split(':')
    return `${mineSpoken(a.mineName)}，${spoken(a.address)}，${isCh4(a) ? '甲烷' : '一氧化碳'}曾超限${top}${m ? `，${Number(h)}点${m}分` : ''}`
  })
  return `${demo ? '演示数据，' : ''}提示，5分钟统计补检，${parts.join('；')}${list.length > 3 ? `；另有${list.length - 3}处` : ''}，已回落。`
}

// 用语音包念：拆成一段段，按顺序首尾相接放。key = 这段的字（找文件用）；alt = 找不到时换这一句；
// gap = 这段前面空多久（秒）：同一条报警里的几段之间短，两条报警之间长（相当于"；"）
export const GAP_SHORT = 0.12
export const GAP_LONG = 0.32
export function sayParts(list, demo = false) {
  const out = []
  if (demo) out.push({ key: '演示数据', gap: 0 })
  out.push({ key: '注意', gap: demo ? GAP_SHORT : 0 })
  rank(list).slice(0, 3).forEach((a, i) => {
    const ch4 = isCh4(a)
    const t = typeWord(a)
    // 断电、馈电异常：语音包（12-09 生成）里没有这类句子，直接整句退回本机语音，不去白取两段（第十三轮 #7）
    if (t !== '超限') out.push({ key: null, gap: i ? GAP_LONG : GAP_SHORT })
    else out.push({ key: placeLine(a.mineName, a.address, ch4, t), alt: genericLine(a.mineName, ch4, t), gap: i ? GAP_LONG : GAP_SHORT })
    const r = a.readingLost ? null : readingLine(a.value, ch4) // 断线了不念读数
    if (r !== null) out.push({ key: r || null, gap: GAP_SHORT }) // key 为 null：语音包里没有这个读数，整句退回本机语音
  })
  if (list.length > 3) out.push({ key: moreLine(list.length - 3), gap: GAP_LONG })
  return out
}

// 语音包的文件名：这段字的 53 位哈希（cyrb53），页面和生成脚本算法一样。内网是 http，浏览器里用不了 crypto.subtle，所以自己算
export function clipId(text) {
  let h1 = 0xdeadbeef
  let h2 = 0x41c6ce57
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i)
    h1 = Math.imul(h1 ^ ch, 2654435761)
    h2 = Math.imul(h2 ^ ch, 1597334677)
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909)
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909)
  return (4294967296 * (2097151 & h2) + (h1 >>> 0)).toString(36)
}
