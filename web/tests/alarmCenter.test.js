import { describe, it, test, expect } from 'vitest'
import { unzipSync, strFromU8 } from 'fflate'
import { workbook } from '../src/utils/alarmExcel'
import { prepare, selectRows, summary, analyze, seconds, state, rowDuration } from '../src/utils/alarmCenter'
import { period } from '../src/utils/history'
const data={ mines:[{ code:'001', name:'甲矿', region:'xz' },{ code:'002',name:'乙矿',region:'sg' }] }
const from='2026-12-10 00:00:00', to='2026-12-11 00:00:00'
const base={ mineCode:'001', sensorCode:'0004', sensorName:'甲烷', address:'一号回风', level:'ALARM', start:from,end:'2026-12-10 00:00:30', items:[{name:'超限',report:{reason:'=A1&<测试>',handle:'复核'}}] }
const rows=prepare(data,{rows:[base,{...base,mineCode:'003'}, {...base,missingEnd:true,end:null,items:[{name:'超限',missingEnd:true,start:from},{name:'断电'}]},
  {...base,ongoing:true,end:null,gasOver:true},{...base,mineCode:'002',ongoing:true,end:null,level:'FAULT'},
  {...base,start:'2026-12-09 23:55:00',ongoing:true,end:null,carried:true}]})
const filter={q:''}
describe('报警中心',()=>{
  it('名称、编码、原因处置、片区、未闭合及进行中筛选',()=>{
    expect(rows.length).toBe(5)
    expect(rows[0].gasOver).toBe(true)
    expect(selectRows(rows,{q:'复核',area:'xz'})).toHaveLength(2)
    expect(selectRows(rows,{q:'0004',area:'002',state:'live'})).toHaveLength(1)
    expect(selectRows(rows,{q:'一号',type:'断电',state:'missing'})).toHaveLength(1)
    expect(selectRows(rows,{q:'',state:'live'})).toHaveLength(3)
  })
  it('时长只取已恢复，孤儿不延长到现在',()=>{
    const r=selectRows(rows,{...filter,state:'missing'})[0]
    expect(state(r)).toBe('缺结束时间')
    expect(seconds(r)).toBe(null)
    expect(period(0,to,r)).toEqual(['2026-12-09 23:30:00','2026-12-10 00:30:00'])
    const visible=selectRows(rows,filter)
    expect(summary(visible,visible.filter(r=>r.level==='ALARM'))).toEqual({alarm:3,fault:1,live:1,average:30})
  })
  it('同矿同测点合并排名、伴生类型分别计数、48小时边界和其他模拟量不丢失',()=>{
    const visible=selectRows(rows,filter), v=analyze(visible,visible,data.mines,from,'2026-12-12 00:00:00')
    expect(v.trend.length).toBe(48)
    expect(v.trend[0]).toMatchObject({alarm:3,fault:1})
    expect(v.mix[0]).toMatchObject({gas:1,other:2})
    expect(v.points.map(p=>p.count)).toEqual([3,1])
    expect(v.pairs.map(p=>p.count)).toEqual([4,1])
    expect(analyze([],[],[],from,'2026-12-12 00:00:01').trend.length).toBe(3)
  })
  it('统计极值时刻不当恢复，不拉低均值，混合记录也不导出估算秒数',()=>{
    const stat = { name:'超限',estimated:true,source:'STAT' }
    const records=prepare(data,{rows:[base,{...base,end:from,items:[stat]},{...base,items:[stat,...base.items]}]})
    const only=selectRows(records,{...filter,state:'stat'})
    expect(only).toHaveLength(1)
    expect(state(only[0])).toBe('统计补检')
    expect(rowDuration(only[0],to)).toBe('<1分')
    expect(selectRows(records,{...filter,state:'done'})).toHaveLength(2)
    expect(summary(records,records)).toEqual({alarm:3,fault:0,live:0,average:30})
    expect(summary(only,only).average).toBeNull()
    const xml=strFromU8(unzipSync(workbook(only,'统计'))['xl/worksheets/sheet1.xml'])
    expect(xml).toContain('含统计极值时刻，时长未知').not.toContain('<v>0</v>')
    expect(xml.split(from)).toHaveLength(2)
  })
  it('工作簿最多一万条，保留前导零、中文、缺结束成员和公式状原文',()=>{
    const missing=selectRows(rows,{...filter,state:'missing'})[0]
    const x=workbook([missing,...Array(10000).fill(rows[0])],'按开始时间')
    const xml=strFromU8(unzipSync(x)['xl/worksheets/sheet1.xml'])
    expect(xml.match(/<row r=/g)).toHaveLength(10002)
    expect(xml).toContain('10000 / 10001').toContain('超限 2026-12-10').toContain('>0004<').toContain('=A1&amp;&lt;测试&gt;')
    expect(xml).not.toContain('<f>')
  })
})

it('跨期进行中保留在明细和导出，汇总、趋势、构成和排名按开始时间计次',()=>{
  const live=selectRows(rows,{q:'',state:'live'})
  expect(live.length).toBe(3)
  expect(summary(live,live)).toEqual({alarm:1,fault:1,live:3,average:null})
  const stats=analyze(live,live,data.mines,from,to)
  expect(stats.carried).toBe(1)
  expect(stats.mix[0]).toMatchObject({gas:1,other:0})
  expect(stats.points.map(p=>p.count)).toEqual([1,1])
  expect(stats.pairs.map(p=>p.count)).toEqual([2])
  const xml=strFromU8(unzipSync(workbook(live,'进行中'))['xl/worksheets/sheet1.xml'])
  expect(xml).toContain('跨期进行中').toContain('导出 3 / 3 条')
})

it('非整点起始时刻之前的报警不混入第一小时，排名跳到时间最新的记录',()=>{
  const active={...base,ongoing:true,end:null,start:'2026-12-10 00:21:00'}
  const recent={...base,start:'2026-12-10 00:32:00',end:'2026-12-10 00:35:00'}
  const records=prepare(data,{rows:[active,recent,{...base,ongoing:true,end:null,carried:true}]})
  const stats=analyze(records,records,data.mines,'2026-12-10 00:20:00',to)
  expect(stats.trend[0].alarm).toBe(2)
  expect(stats.points[0].count).toBe(2)
  expect(stats.points[0].row.start).toBe(recent.start)
})

test('统计下钻按小时或自然日整点截断', async () => {
  const { periodStart } = await import('../src/utils/alarmCenter')
  expect(periodStart('2026-12-10 16:42:18', true)).toBe(periodStart('2026-12-10 16:00:00', true))
  expect(periodStart('2026-12-10 16:42:18', false)).toBe(periodStart('2026-12-10 00:00:00', false))
})
