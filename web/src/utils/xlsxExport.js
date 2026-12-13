import { zipSync, strToU8 } from 'fflate'

/**
 * 轻量纯前端 OOXML (.xlsx) 导出器（基于 fflate zipSync，零外部重库依赖）。
 * 支持首行查询口径说明横幅（起止时间、范围、首页合并/原始去重口径）、冻结表头与自动列宽，
 * 单次支持导出最多 10,000 条报警明细，直接被 Microsoft Excel / WPS / Numbers 原生打开。
 */

function xmlEsc(v) {
  return String(v ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;')
    // 剥离 Excel 不允许的 XML 1.0 控制字符
    // eslint-disable-next-line no-control-regex
    .replace(/[\x00-\x08\x0B\x0C\x0E-\x1F]/g, '')
}

function colRef(idx) {
  let n = idx + 1
  let s = ''
  while (n > 0) {
    const r = (n - 1) % 26
    s = String.fromCharCode(65 + r) + s
    n = Math.floor((n - 1) / 26)
  }
  return s
}

function cellXml(colIdx, rowNum, val, styleIdx) {
  const ref = `${colRef(colIdx)}${rowNum}`
  if (val === null || val === undefined || val === '') {
    return `<c r="${ref}" s="${styleIdx}"/>`
  }
  if (typeof val === 'number' && Number.isFinite(val)) {
    return `<c r="${ref}" s="${styleIdx}"><v>${val}</v></c>`
  }
  return `<c r="${ref}" t="inlineStr" s="${styleIdx}"><is><t>${xmlEsc(val)}</t></is></c>`
}

/**
 * 构建 .xlsx 二进制字节数组（Uint8Array），便于单测直接校验与浏览器下载。
 * @param {object} opts
 * @param {string} opts.sheetName 工作表名
 * @param {string} opts.banner 首行统计口径说明横幅
 * @param {Array<{header: string, width?: number}>} opts.columns 列定义
 * @param {Array<Array<string|number|null>>} opts.rows 数据行
 * @returns {Uint8Array}
 */
export function buildXlsxBytes({ sheetName = '报警明细', banner = '', columns = [], rows = [] }) {
  const safeSheet = xmlEsc((sheetName || 'Sheet1').replace(/[\\/?*[\]:]/g, '').slice(0, 31) || 'Sheet1')
  const colCount = Math.max(1, columns.length)
  const lastCol = colRef(colCount - 1)

  const colsXml = columns
    .map((c, i) => `<col min="${i + 1}" max="${i + 1}" width="${c.width || 16}" customWidth="1"/>`)
    .join('')

  const rowChunks = []
  let rowNum = 1

  // 第 1 行：口径说明横幅（合并整行）
  if (banner) {
    const cells = [cellXml(0, rowNum, banner, 1)]
    for (let i = 1; i < colCount; i++) cells.push(`<c r="${colRef(i)}${rowNum}" s="1"/>`)
    rowChunks.push(`<row r="${rowNum}" ht="26" customHeight="1">${cells.join('')}</row>`)
    rowNum++
  }

  // 表头行
  const headerRowNum = rowNum
  const headCells = columns.map((c, i) => cellXml(i, rowNum, c.header, 2)).join('')
  rowChunks.push(`<row r="${rowNum}" ht="22" customHeight="1">${headCells}</row>`)
  rowNum++

  // 明细数据行
  for (const row of rows) {
    const cells = columns.map((_, i) => cellXml(i, rowNum, row[i], 3)).join('')
    rowChunks.push(`<row r="${rowNum}">${cells}</row>`)
    rowNum++
  }

  const mergeXml = banner ? `<mergeCells count="1"><mergeCell ref="A1:${lastCol}1"/></mergeCells>` : ''
  const freezePane = `<sheetViews><sheetView tabSelected="1" workbookViewId="0"><pane ySplit="${headerRowNum}" topLeftCell="A${headerRowNum + 1}" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>`

  const sheetXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  ${freezePane}
  <cols>${colsXml}</cols>
  <sheetData>${rowChunks.join('')}</sheetData>
  ${mergeXml}
</worksheet>`

  const stylesXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="3">
    <font><sz val="11"/><name val="Microsoft YaHei"/></font>
    <font><b/><sz val="11"/><color rgb="FF0F3B66"/><name val="Microsoft YaHei"/></font>
    <font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Microsoft YaHei"/></font>
  </fonts>
  <fills count="4">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFE6F4FF"/></patternFill></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FF0D3559"/></patternFill></fill>
  </fills>
  <borders count="2">
    <border><left/><right/><top/><bottom/><diagonal/></border>
    <border>
      <left style="thin"><color rgb="FFD0DFEE"/></left>
      <right style="thin"><color rgb="FFD0DFEE"/></right>
      <top style="thin"><color rgb="FFD0DFEE"/></top>
      <bottom style="thin"><color rgb="FFD0DFEE"/></bottom>
      <diagonal/>
    </border>
  </borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="4">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="2" fillId="3" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1"><alignment vertical="center"/></xf>
  </cellXfs>
</styleSheet>`

  const contentTypesXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
</Types>`

  const relsXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>`

  const wbXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets><sheet name="${safeSheet}" sheetId="1" r:id="rId1"/></sheets>
</workbook>`

  const wbRelsXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>`

  return zipSync({
    '[Content_Types].xml': strToU8(contentTypesXml),
    '_rels/.rels': strToU8(relsXml),
    'xl/workbook.xml': strToU8(wbXml),
    'xl/_rels/workbook.xml.rels': strToU8(wbRelsXml),
    'xl/styles.xml': strToU8(stylesXml),
    'xl/worksheets/sheet1.xml': strToU8(sheetXml),
  })
}

export function downloadXlsx(filename, opts) {
  const bytes = buildXlsxBytes(opts)
  const blob = new Blob([bytes], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename.endsWith('.xlsx') ? filename : `${filename}.xlsx`
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1500)
}
