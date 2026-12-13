// 离线语音包的句子清单（2026-12-09）：node tools/voice/build-list.mjs → tools/voice/list.tsv
// 每行：id（文件名，= 页面算的 clipId）、类别、key（页面拼出来的字，找文件用）、tts（交给 Qwen3-TTS 念的字：数字写成汉字等）
// 念法直接 import 页面的 web/src/utils/voiceText.js，清单里的字和页面拼的一定一样。
// 测点来自 sensors.tsv（三个库只读查 SENSOR_INFO 有效的甲烷、CO 测点，查法见 README.md）+ 演示数据里用到的测点
// 只输出本机 v1 还没有的句子：node tools/voice/build-list.mjs --missing > /tmp/补录.tsv
import { readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { placeLine, genericLine, readingLine, moreLine, MORE_MAX, clipId } from '../../web/src/utils/voiceText.js'
import { MINES } from '../../web/src/config/mines.js'
import { GAS_SENSOR } from '../../web/src/config/dict.js'
import { SOURCES } from '../../web/src/mock/realData.js'

const here = dirname(fileURLToPath(import.meta.url))
const web = join(here, '../../web/src')
const mineName = Object.fromEntries(MINES.map((m) => [m.code, m.name]))
const isCh4Type = (t) => GAS_SENSOR[t] === 'ch4'

const rows = [] // [类别, key]
const add = (kind, key) => rows.push([kind, key])

add('固定', '演示数据')
add('固定', '注意')
for (let n = 1; n <= MORE_MAX + 1; n++) add('另有', moreLine(n))
for (const m of MINES) for (const ch4 of [true, false]) add('通用', genericLine(m.name, ch4))

// 测点位置句：库里的 + 演示数据里的（演示数据的测点多数也在库里，去重）
const places = [] // [矿编码, 地址, 是否甲烷, 来源]
for (const line of readFileSync(join(here, 'sensors.tsv'), 'utf8').trim().split('\n').slice(1)) {
  const [, mine, type, , address] = line.split('\t')
  if (mineName[mine] && GAS_SENSOR[type] && address) places.push([mine, address, isCh4Type(type), '库'])
}
for (const [mine, list] of Object.entries(SOURCES)) {
  for (const s of list) if (GAS_SENSOR[s[1]]) for (const [address] of s[4]) places.push([mine, address, isCh4Type(s[1]), '演示'])
}
// 演示数据的 CO 超限事件写在 mock/screen.js 里（那个文件要在浏览器里跑，这里按字面取）
const screen = readFileSync(join(web, 'mock/screen.js'), 'utf8')
const coEvents = screen.slice(screen.indexOf('const CO_EVENTS'), screen.indexOf(']\n', screen.indexOf('const CO_EVENTS')))
for (const m of coEvents.matchAll(/\['(\d{12})', '([^']+)'/g)) places.push([m[1], m[2], false, '演示'])
let fromDemo = 0
const seenPlace = new Set()
for (const [mine, address, ch4, src] of places) {
  const key = placeLine(mineName[mine], address, ch4)
  if (seenPlace.has(key)) continue
  seenPlace.add(key)
  if (src === '演示') fromDemo++
  add('位置', key)
}

// 读数句：CO 0～1000 ppm；甲烷 0.00～9.99、10～100
for (let v = 0; v <= 1000; v++) add('读数CO', readingLine(v, false))
for (let i = 0; i < 1000; i++) add('读数甲烷', readingLine(i / 100, true))
for (let v = 10; v <= 100; v++) add('读数甲烷', readingLine(v, true))

// 交给语音合成念的字：数字写成汉字（不让模型自己猜"1.82"怎么念），末尾加句号（收尾的语调稳一点）
const D = '零一二三四五六七八九'
function cnInt(n) {
  if (n === 0) return '零'
  if (n === 1000) return '一千'
  const h = Math.floor(n / 100)
  const t = Math.floor((n % 100) / 10)
  const u = n % 10
  let s = h ? D[h] + '百' : ''
  if (t) s += (t === 1 && !h ? '' : D[t]) + '十'
  else if (h && u) s += '零'
  if (u) s += D[u]
  return s
}
const cnNum = (str) => {
  const [i, f] = str.split('.')
  return cnInt(Number(i)) + (f ? '点' + [...f].map((d) => D[d]).join('') : '')
}
function tts(key) {
  let m
  if ((m = key.match(/^当前百分之([\d.]+)$/))) return `当前百分之${cnNum(m[1])}。`
  if ((m = key.match(/^当前 (\d+) ppm$/))) return `当前${cnInt(Number(m[1]))}个 PPM。` // 12-09 用户听样音后定：加"个"
  if ((m = key.match(/^另有(\d+)处$/))) return `另有${cnInt(Number(m[1]))}处。`
  return key + '。'
}

const ids = new Map()
const out = ['id\tkind\tkey\ttts']
for (const [kind, key] of rows) {
  const id = clipId(key)
  if (ids.has(id)) {
    if (ids.get(id) !== key) throw new Error(`文件名撞了：${key} / ${ids.get(id)}`)
    continue
  }
  ids.set(id, key)
  out.push([id, kind, key, tts(key)].join('\t'))
}
if (process.argv.length === 3 && process.argv[2] === '--missing') {
  const files = new Set(readdirSync(join(here, '../../web/public/voice/v1')))
  const missing = out.filter((line, i) => i === 0 || !files.has(line.split('\t')[0] + '.ogg'))
  process.stdout.write(missing.join('\n') + '\n')
} else if (process.argv.length === 2) {
  writeFileSync(join(here, 'list.tsv'), out.join('\n') + '\n')
} else throw new Error('用法：node tools/voice/build-list.mjs [--missing]')
const count = {}
for (const l of out.slice(1)) { const k = l.split('\t')[1]; count[k] = (count[k] || 0) + 1 }
console.error(`共 ${out.length - 1} 句`, count, `位置句里只在演示数据出现的 ${fromDemo} 句`)
