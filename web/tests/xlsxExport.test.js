import { describe, it, expect } from 'vitest'
import { unzipSync, strFromU8 } from 'fflate'
import { buildXlsxBytes } from '../src/utils/xlsxExport'

describe('xlsxExport OOXML workbook generator', () => {
  it('generates a valid .xlsx archive with banner, XML escaping, and numeric/string cells', () => {
    const bytes = buildXlsxBytes({
      sheetName: '报警明细',
      banner: '范围：新安 | 口径：首页 180 秒合并口径 | 共 2 条',
      columns: [
        { header: '矿井', width: 12 },
        { header: '安装位置', width: 30 },
        { header: '峰值', width: 12 },
      ],
      rows: [
        ['新安', '一采区<回风>&CO', 182],
        ['玉华', '2403拆除(Y型)回风T1', 0.42],
      ],
    })

    // Valid PK ZIP header
    expect(bytes[0]).toBe(0x50)
    expect(bytes[1]).toBe(0x4b)

    const entries = unzipSync(bytes)
    expect(Object.keys(entries)).toEqual(
      expect.arrayContaining([
        '[Content_Types].xml',
        '_rels/.rels',
        'xl/workbook.xml',
        'xl/_rels/workbook.xml.rels',
        'xl/styles.xml',
        'xl/worksheets/sheet1.xml',
      ])
    )

    const sheet = strFromU8(entries['xl/worksheets/sheet1.xml'])
    expect(sheet).toContain('首页 180 秒合并口径')
    expect(sheet).toContain('一采区&lt;回风&gt;&amp;CO')
    expect(sheet).toContain('<v>182</v>')
    expect(sheet).toContain('<v>0.42</v>')
    expect(sheet).toContain('<mergeCell ref="A1:C1"/>')
  })
})
