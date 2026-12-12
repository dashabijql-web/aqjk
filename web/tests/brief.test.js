import { test, expect } from 'vitest'
import { briefText, validateBrief } from '../src/utils/brief'
const date = '2026-12-12'
const report = { date, published:'2026-12-13 07:30:00', mines:1, missing:1, ai:true, overview:'报警2次。', points:[{mineCode:'A',text:'甲矿2次。'}], attention:['请核实。'] }
const view = {dates:[date], report}
test('按授权矿、所选日期和近三十天限制接收正文', () => {
  expect(validateBrief(view,[{code:'A'}])).toBe(view)
  expect(() => validateBrief(view,[{code:'B'}])).toThrow()
  expect(() => validateBrief(view,[{code:'A'}],'2026-12-10')).toThrow()
  expect(() => validateBrief({...view,dates:Array(31).fill(date)},[{code:'A'}])).toThrow()
})
test('复制保留报告日、发布时间、缺失及生成方式', () => {
  const text = briefText(report,false)
  for (const s of [date, report.published, '另有 1 矿缺数据', 'AI 生成，仅供参考','甲矿2次。','请核实。']) expect(text).toContain(s)
  expect(briefText({...report, ai:false},true)).toContain('演示')
  expect(briefText({...report, ai:false},false)).not.toContain('AI')
})
