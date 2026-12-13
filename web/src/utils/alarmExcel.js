import { strToU8, zipSync } from 'fflate'
import { state, seconds, levels, statOnly } from './alarmCenter'

// XML 1.0 不能写入这些控制符。
// eslint-disable-next-line no-control-regex
const xml = s => String(s ?? '').replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g,'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
const ns = 'http://schemas.openxmlformats.org/'
const rels = (type,target) => `<Relationships xmlns="${ns}package/2006/relationships"><Relationship Id="rId1" Type="${ns}officeDocument/2006/relationships/${type}" Target="${target}"/></Relationships>`
const header = ['矿井','测点位置','传感器','测点编码','级别','类型','开始时间','结束时间','状态','时长（秒）','原因','处置','来源','时间说明','缺结束的类型及开始时间']
const source = { MINE:'矿方', STAT:'统计补判', REALTIME:'实时补判' }
// 全部外来文本用 inlineStr。测点编码保留前导零，填报中的等号不解释为公式。
function row(n, cells) {
  return `<row r="${n}">${cells.map((v,i) => {
    const ref = `${String.fromCharCode(65+i)}${n}`
    return typeof v === 'number' ? `<c r="${ref}"><v>${v}</v></c>` : `<c r="${ref}" t="inlineStr"><is><t xml:space="preserve">${xml(v)}</t></is></c>`
  }).join('')}</row>`
}
export function workbook(records, note) {
  const rows = records.slice(0,10000)
  const data = rows.map((r,i) => row(i+3,[r.mine, r.address, r.sensorName, r.sensorCode, levels[r.level], r.types.join('、'), r.start,
    statOnly(r) ? null : r.end, state(r), seconds(r), r.reason, r.handle, [...new Set(r.items.map(a => source[a.source] || a.source))].join('、'),
    [r.carried && '跨期进行中',r.items.some(a => a.estimated) && '含统计极值时刻，时长未知'].filter(Boolean).join('、'),
    r.items.filter(a => a.missingEnd).map(a => `${a.name} ${a.start}`).join('、')])).join('')
  const widths = [16,40,18,36,12,25,24,24,23,16,44,44,20,20,50].map((w,i) => `<col min="${i+1}" max="${i+1}" width="${w}" customWidth="1"/>`).join('')
  const sheet = `<worksheet xmlns="${ns}spreadsheetml/2006/main"><sheetViews><sheetView workbookViewId="0"><pane ySplit="2" topLeftCell="A3" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><cols>${widths}</cols><sheetData>${row(1,[`${note} · 导出 ${rows.length} / ${records.length} 条`])}${row(2,header)}${data}</sheetData><autoFilter ref="A2:O${rows.length+2}"/><mergeCells count="1"><mergeCell ref="A1:O1"/></mergeCells></worksheet>`
  return zipSync({
    '[Content_Types].xml': strToU8(`<Types xmlns="${ns}package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>`),
    '_rels/.rels':strToU8(rels('officeDocument','xl/workbook.xml')),
    'xl/workbook.xml':strToU8(`<workbook xmlns="${ns}spreadsheetml/2006/main" xmlns:r="${ns}officeDocument/2006/relationships"><sheets><sheet name="报警明细" sheetId="1" r:id="rId1"/></sheets></workbook>`),
    'xl/_rels/workbook.xml.rels':strToU8(rels('worksheet','worksheets/sheet1.xml')),
    'xl/worksheets/sheet1.xml':strToU8(sheet),
  }, {level:1})
}
