import { mockPoints } from './points'
import { HOUR, tick, stamp } from '../utils/history'
export function mockTrial(mine, data) {
  const points = mockPoints(mine,data).points
  const end = tick(data.updateTime.slice(0,10)+' 00:00:00')
  const rows = []
  for (const [kind,gas,h,before,value,after,margin,threshold] of [
    ['A','CO',4,2,7,null,5,5], ['B','CH4',9,.12,.41,.16,.25,.2], ['C','CH4',20,.19,.11,.12,.07,.05],
    ['A','CH4',31,.08,.35,null,.27,.2],
  ]) {
    const p = points.find(x => x.kind === gas.toLowerCase())
    if (!p) continue
    const at = end-h*HOUR
    rows.push({ kind, gas, sensorCode:p.code, address:p.address, time:stamp(at), configTime:data.updateTime,
      start:stamp(at-({A:1,B:5,C:360})[kind]*60000), observed:stamp(at+({A:0,B:10,C:120})[kind]*60000),
      before,value,after,margin,threshold,limit:p.alarmMax,change:kind==='C'?-.08:margin,equal:margin===threshold,
      average:kind==='B'?.21:null, original:kind==='B'?stamp(at):null })
  }
  return {mineCode:mine.code,batch:{mineCode:mine.code, start:stamp(end-720*HOUR).slice(0,10),end:stamp(end).slice(0,10),
    rawDays:30,statDays:30,pairs:41000,triples:8500,windows:628,unreliable:['郭家河','新安','张双楼'].includes(mine.name),rows}}
}
