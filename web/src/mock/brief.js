import { mockPoints } from './points'
import { tick, stamp, HOUR } from '../utils/history'
export function mockBrief(data, date) {
  const now = tick(data.updateTime) - 7.5 * HOUR
  const dates = Array.from({ length: 30 }, (_,i) => stamp(now - (i + 1) * 24 * HOUR).slice(0,10))
  const day = date || dates[0]
  const n = dates.indexOf(day)
  const [a, b = a, c = b] = data.mines
  const point = mockPoints(a, data).points.find(p => p.kind === 'ch4')
  return { dates, due: dates[0], report: {
    date:day, mines:data.mines.length, missing:0, published:stamp(tick(day+' 07:30:00') + 24*HOUR), ai:false,
    overview:`共记录报警${68+n}次，故障${23+n}次。`,
    points:[
      { mineCode:a.code, sensorCode:point?.code, text:`${a.name}在 08:35 出现甲烷超限，峰值 1.12%，持续约 3 分钟。该测点已连续两天有超限记录。` },
      { mineCode:b.code, text:`${b.name}记录报警${14+n}次，较前一天增加 4 次。请核对同一测点反复报警的起止时间。` },
      { mineCode:c.code, text:`${c.name}有测点在 1 小时内上报 6 次断线，请对照分站记录核实上传情况。` },
    ], attention:['本日报警较前一天增加 5 次，前七天日均 61 次。故障较前一天减少 3 次，前七天日均 28 次。','今天交接班时，请回看气体超限前后的测点曲线，逐条核对矿方填写的原因、处置记录和实际结束时间。'],
  } }
}
