import { expect, test } from 'vitest'
import { checkTrial, evidence } from '../src/utils/gasTrial'
import { mockTrial } from '../src/mock/gasTrial'
import { mockHistory } from '../src/mock/history'
import { reviewPeriod, tick, HOUR } from '../src/utils/history'
const mine = {code:'620823009201',name:'新安',stations:1,sensors:2,sensorsOnline:2}
const data = {updateTime:'2026-12-13 01:00:00',sensorKinds:['ch4','co'].map(key=>({key,name:key,mines:[{code:mine.code,total:1}]})),alarms:[]}
const view=mockTrial(mine,data)
test('回放窗口、矿和边界一致，区分达线与超过',()=>{
  const batch=checkTrial(view,mine.code)
  expect(batch.unreliable).toBe(true)
  expect(batch.rows.filter(r=>r.equal)).toHaveLength(1)
  expect(checkTrial({mineCode:mine.code,batch:null},mine.code)).toBeNull()
  for (const patch of [{time:'2026-12-13 00:00:00'}, {kind:'D'}, {equal:false}, {sensorCode:'other'}]) {
    expect(()=>checkTrial({...view,batch:{...batch,rows:[{...batch.rows[0],...patch}]}},mine.code)).toThrow()
  }
})
test('演示三类明细与时段内的原始曲线逐点对应',()=>{
  for (const r of view.batch.rows) {
    const [from,to]=reviewPeriod(r)
    const {series,events}=mockHistory(mine,{code:r.sensorCode,analog:true,alarmMax:r.limit},from,to,null,{...r,rule:'GAS_TRIAL'})
    expect(events).toHaveLength(0)
    const at = series.rows.findIndex(v=>v.time===r.time)
    expect(series.rows[at].value).toBe(r.value)
    expect(series.rows[at-1].value).toBe(r.before)
    expect(evidence(r)).toContain(String(r.value))
    if (r.kind==='B') {
      expect(series.rows[at+5].value).toBe(r.after)
      expect(series.rows.slice(at,at+5).reduce((s,x)=>s+x.value,0)/5).toBeCloseTo(r.average)
    }
    if (r.kind==='C') {
      expect(tick(to)-tick(from)).toBe(9*HOUR)
      expect(series.rows[at+60].value).toBe(r.after)
    }
  }
})
test('每日试算独立核对自然日，允许旧批，并拒绝混入月度窗口和未来日',()=>{
  const batch={...view.batch,start:'2026-12-12',rawDays:1,statDays:1,rows:view.batch.rows.slice(0,3)}
  const daily={...view,batch,dailyTarget:'2026-12-12'}
  expect(checkTrial(daily,mine.code)).toBe(batch)
  expect(checkTrial({...daily,dailyTarget:'2026-12-13'},mine.code)).toBe(batch)
  expect(checkTrial({...daily,batch:null},mine.code)).toBeNull()
  for (const patch of [{dailyTarget:null},{dailyTarget:'2026-12-11'},{dailyTarget:'2026-02-30'},
    {batch:view.batch},{batch:{...batch,rawDays:2}},{batch:{...batch,windows:-1}}]) {
    expect(()=>checkTrial({...daily,...patch},mine.code)).toThrow()
  }
})
