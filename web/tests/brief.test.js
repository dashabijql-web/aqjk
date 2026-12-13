import { test, expect } from 'vitest'
import { briefNotice, briefText, validateBrief } from '../src/utils/brief'
const date = '2026-12-12'
const report = { date, published:'2026-12-13 07:30:00', mines:1, missing:1, ai:true, overview:'报警2次。', points:[{mineCode:'A',text:'甲矿2次。'}], attention:['请核实。'] }
const view = {dates:[date], due:date, report}
const mines = [{code:'A'}, {code:'B'}]
test('按授权矿、所选日期和近三十天限制接收正文', () => {
  expect(validateBrief(view,mines)).toBe(view)
  expect(() => validateBrief(view,[{code:'C'},{code:'B'}])).toThrow()
  expect(() => validateBrief(view,[{code:'A'}])).toThrow()
  expect(() => validateBrief(view,mines,'2026-12-10')).toThrow()
  expect(() => validateBrief({...view,dates:Array(31).fill(date)},mines)).toThrow()
})
test('拒绝重复、越界和不存在的日期，缺正文可重试', () => {
  for (const d of [date, '2026-11-12', '2026-11-31', '2026-12-13']) {
    expect(() => validateBrief({...view,dates:[date,d]},mines)).toThrow()
  }
  expect(validateBrief({...view,dates:[date,'2026-11-13']},mines).report).toBe(report)
  expect(() => validateBrief({...view,report:null},mines,date)).toThrow()
  expect(validateBrief({...view,report:null,dates:[]},mines).report).toBeNull()
})
test('复制保留报告日、发布时间、缺失及生成方式', () => {
  const text = briefText(report,false)
  for (const s of [date, report.published, '另有 1 矿缺数据', 'AI 生成，仅供参考','甲矿2次。','请核实。','零记录可能与缺传有关']) expect(text).toContain(s)
  expect(briefText({...report, ai:false},true)).toContain('演示')
  expect(briefText({...report, ai:false},false)).not.toContain('AI')
})

test('报告日缺报时标出历史，主动翻阅旧报时不误称当日缺报', () => {
  expect(briefNotice(view)).toBe('')
  expect(briefNotice({ ...view, report:null })).toBe('')
  const due = '2026-12-13'
  expect(briefNotice({ ...view, due })).toContain('12-13 简报暂不可用')
  expect(briefNotice({ ...view, due, dates:[due, date] })).toBe('历史简报')
})

test('历史简报和复制文字注明原发布日，缺报提醒保留，原文不改写',()=>{
  const r={...report, attention:['今天交接班时，请复核记录。']}
  const notice=briefNotice({...view,report:r,due:'2026-12-14'})
  const text=briefText(r,false,notice)
  expect(text).toContain('12-14 简报暂不可用，当前为历史简报').toContain('当日关注').toContain('2026-12-13 交接班时')
  expect(text).not.toContain('今天交接班')
  expect(briefText(r,false)).toContain('今日关注').toContain('今天交接班')
})
