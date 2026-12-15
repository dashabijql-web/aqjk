import { afterEach, expect, test, vi } from 'vitest'
import { appendLive, canAdd, csvCell, downsample, mergeHistorySpans, period, reviewPeriod, reviewSegments, rangeError, stamp, tick } from '../src/utils/history'
import { fetchHistory, fetchReviews, AuthLost } from '../src/api'

const end = '2026-12-01 00:00:00'
const start = '2026-11-01 00:00:00'
const point = { code: 'a', analog: true, unit: 'ppm' }
const mine = { code: 'A' }
afterEach(() => vi.unstubAllGlobals())

test('业务时钟跨日、跨月、跨夏令时，最多 30 天', () => {
  expect(period(720, end)).toEqual([start, end])
  expect(tick('2026-11-01 08:00:00')).toBe(Date.UTC(2026, 10, 1))
  expect(rangeError(start, end)).toBe('')
  expect(rangeError(start, stamp(tick(end) + 1000))).toContain('30 天')
  expect(rangeError(end, end)).toBeTruthy()
  expect(rangeError('', end)).toBeTruthy()
})
test('从报警进来自动包含前后半小时，进行中右端取数据时刻', () => {
  const alarm = { start: '2026-11-30 23:00:00', end: '2026-11-30 23:55:00' }
  expect(period(0, end, alarm)).toEqual(['2026-11-30 22:30:00', end])
  expect(period(0, end, { start: alarm.start })[1]).toBe(end)
})
test('四点双单位，开关量单独画带', () => {
  const b = { ...point, unit:'%', code:'b' }, c = { ...point, code:'c' }, d = { code:'d',analog:false }
  expect(canAdd([point], point)).toBeTruthy()
  expect(canAdd([point,b], { ...c,unit:'℃' })).toContain('两种')
  expect(canAdd([point,b,c], d)).toBe('')
  expect(canAdd([point,b,c,d], { code:'e' })).toContain('4')
})
test('补点后仍按峰谷抽稀，等长时段及 2000 点边界', () => {
  const rows = Array.from({length:8640},(_,i) => ({time:stamp(tick(start)+i*300000),value:i===145?15:1,min:i===146?-1:0}))
  expect(downsample(rows.slice(0,2000),start,end)).toBeNull()
  const plot = downsample(rows,start,end)
  expect(plot.length).toBeLessThanOrEqual(1600)
  expect(plot).toEqual([...new Set(plot)].sort((a,b)=>a-b))
  expect(plot).toEqual(expect.arrayContaining([145,146]))
})
test('实时开关量延长、跳变、断线及相同时间不重复追加', () => {
  const p = { analog:false, switchValue:0, text:'停', status:0, valueTime:start }
  const append = (v, changes={}) => appendLive(v,{...p,...changes},start,end)
  let v = append({point:p,series:{rows:[]}})
  v = append(v)
  v = append(v,{valueTime:'2026-11-01 00:10:00'})
  expect(v.series.rows).toHaveLength(1)
  expect(v.series.rows[0].until).toBe('2026-11-01 00:10:00')
  v = append(v,{valueTime:'2026-11-01 00:10:10', text:'开',switchValue:1})
  v = append(v,{valueTime:'2026-11-01 01:10:10', text:'开',switchValue:1})
  expect(v.series.rows.map(r=>r.segment)).toEqual([0,0,1])
})
test('导出中的测点文字不作为公式，数值负号保留', () => {
  expect(csvCell('  =1+2')).toBe('"\'  =1+2"')
  expect(csvCell('A"B')).toBe('"A""B"')
  expect(csvCell(-1)).toBe('"-1"')
})
test('真接口不回退演示，拒绝不同测点响应，会话丢失交回登录页', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce({ok:true, status:200, json:async()=>({mineCode:'A',point:{code:'b'},from:start,to:end})})
    .mockResolvedValueOnce({status:401,json:async()=>({code:'EXPIRED'})}).mockResolvedValueOnce({status:503}))
  await expect(fetchHistory(false,mine,point,start,end)).rejects.toThrow('不一致')
  await expect(fetchHistory(false,mine,point,start,end)).rejects.toBeInstanceOf(AuthLost)
  await expect(fetchHistory(false,mine,point,start,end)).rejects.toThrow('503')
})

test('补点带回标校、伴生和反复记录，按事件标识核实结束与迟到矿报', async () => {
  const { updateEvents } = await import('../src/utils/history')
  const event = { id:'first', type:'001', start, ongoing:true, end:null }
  const view = { mineCode:'A', point, events:[event] }
  const snap = (...rows) => ({mineCode:'A',historyEvents:{a:rows}})
  const ended = { ...event, end, ongoing:false }
  expect(updateEvents(view,snap(ended),start,end)[0]).toMatchObject({end, ongoing:false})
  expect(updateEvents(view,snap(),start,end)[0]).toMatchObject({end:null, ongoing:false})
  expect(updateEvents(view,{...snap(ended),mineCode:'B'},start,end)).toEqual([event])
  expect(updateEvents(view,{mineCode:'A'},start,end)).toEqual([event])
  const second = {...event, id:'second', start:stamp(tick(start)+60000)}
  const cal = {...ended, id:'cal', type:'007'}
  const cutoff = {...second, id:'cut', type:'002',start:stamp(tick(start)+61000)}
  const result = updateEvents(view,snap(ended,second,cal,cutoff),start,end)
  expect(result.map(e=>e.id)).toEqual(['cut','second','first','cal'])
  expect(result[2].end).toBe(end)
  const mine = {...second,mergedFrom:event.id}
  expect(updateEvents(view,snap(mine),start,end).map(e=>e.id)).toEqual(['second'])
  expect(updateEvents({...view,events:[ended]},snap(event),start,end)).toEqual([ended])
  expect(updateEvents(view,snap({...ended,end:null}),start,end)[0]).toMatchObject({end:null,ongoing:false})
  expect(updateEvents(view,snap({...event,start:end,id:'later'}),second.start,end)).toEqual([])
})

test('只在历史刷新请求所选测点，编码保留，拒绝不同矿的响应', async()=>{
  const { fetchPoints } = await import('../src/api')
  const request = vi.fn().mockResolvedValue({status:200,ok:true,json:async()=>({mineCode:'B'})})
  vi.stubGlobal('fetch',request)
  await expect(fetchPoints(false,mine,{},null,['a','b+c'])).rejects.toThrow('矿井不一致')
  expect(request.mock.calls[0][0]).toBe('./api/mine/points?mineCode=A&eventSensor=a&eventSensor=b%2Bc')
})

test('复核时段保留前后半小时，长时间未更新默认看最近一天',()=>{
  expect(reviewPeriod({start,observed:'2026-11-01 00:30:00'})).toEqual(['2026-10-31 23:30:00','2026-11-01 01:00:00'])
  expect(reviewPeriod({start,observed:end})).toEqual(['2026-11-30 00:30:00','2026-12-01 00:30:00'])
})
test('恒值持续一整天时能查到开头半小时，分段衔接处不漏读也不重复', () => {
  const row = {rule:'STABLE',start,observed:'2026-11-02 00:00:00'}
  const latest = reviewPeriod(row)
  expect(reviewSegments(row)).toBe(2)
  const earlier = reviewPeriod(row,1)
  expect(earlier).toEqual(['2026-10-31 23:30:00', '2026-11-01 00:30:00'])
  expect(earlier[1]).toBe(latest[0])
  expect(latest[1]).toBe('2026-11-02 00:30:00')
})
test('复核时段连同余量正好一天仍为一段，多一秒才翻页', () => {
  expect(reviewSegments({start,observed:'2026-11-01 23:00:00'})).toBe(1)
  expect(reviewSegments({start,observed:'2026-11-01 23:00:01'})).toBe(2)
})
test('跨月的长线索每段最多 24 小时，首尾都有半小时余量', () => {
  const row = {rule:'POINT_GAP',start,observed:end}
  expect(reviewSegments(row)).toBe(31)
  const parts = Array.from({length:reviewSegments(row)},(_,i)=>reviewPeriod(row,i)).reverse()
  expect(parts[0][0]).toBe('2026-10-31 23:30:00')
  expect(parts.at(-1)[1]).toBe('2026-12-01 00:30:00')
  parts.forEach(([from,to],i) => {
    if (i) expect(from).toBe(parts[i-1][1])
    expect(tick(to) - tick(from)).toBeGreaterThan(0)
    expect(tick(to) - tick(from)).toBeLessThanOrEqual(86400000)
  })
})
test('复核结果混入其他矿拒绝显示',async()=>{
  vi.stubGlobal('fetch',async()=>({status:200,ok:true,json:async()=>[{mineCode:'B'}]}))
  await expect(fetchReviews(false,mine,{})).rejects.toThrow('复核矿井不一致')
})
test('演示恒值复核对应曲线从同一组读数生成', async () => {
  const { mockHistory } = await import('../src/mock/history')
  const r = {rule:'STABLE', start, observed:end, sensorCode:point.code, stableValue:.13}
  const view = mockHistory(mine, {...point, analog:true}, ...reviewPeriod(r), null, r)
  expect(view.events).toHaveLength(0)
  expect(view.series.rows.filter(p=>p.time<=end).every(p=>p.value===.13 && !p.calibration)).toBe(true)
  expect(view.series.rows.at(-1).value).not.toBe(.13)
})
test('局扇矿报演示仅在同时有局扇和甲烷的矿出现，曲线对应前后五分钟',async()=>{
  const { mockHistory } = await import('../src/mock/history')
  const m = {code:'A', sensors:2, sensorsOnline:2, stations:1}
  const data = {sensorKinds:['ch4','fanLocal'].map(key=>({key,name:key,mines:[{code:m.code,total:1}]})),updateTime:end,alarms:[]}
  const r = (await fetchReviews(true,m,data)).find(r=>r.rule==='FAN_GAS')
  const {series, events} = mockHistory(m,{code:r.sensorCode,analog:true},...reviewPeriod(r),null,r)
  expect(events).toHaveLength(0)
  const i=series.rows.findIndex(p=>p.time===r.start)
  expect(series.rows.slice(i-5,i+5).map(p=>p.value)).toEqual([.11,.11,.11,.11,.11,.14,.14,.14,.14,.14])
  for (const k of data.sensorKinds) expect((await fetchReviews(true,m,{...data,sensorKinds:[k]})).some(r=>r.rule==='FAN_GAS')).toBe(false)
})

test('演示保留报警前后半小时窗口，读数和故障不越过快照时刻', async()=>{
  const now='2026-11-30 23:40:00'
  const at='2026-11-30 23:30:00'
  const peak={ start:at,end:at,level:'alarm',durationEstimated:true,typeName:'超限',value:25 }
  const [a,b]=period(0,now,peak)
  for (const analog of [true,false]) {
    const view=await fetchHistory(true,mine,{...point,analog},a,b,peak,null,null,now)
    expect(view.to).toBe(now)
    expect(view.series.rows.at(-1).time<=now).toBe(true)
    expect(view.series.rows.every(r=>!r.until || r.until<=now)).toBe(true)
    expect(view.events).toEqual(expect.arrayContaining([expect.objectContaining({estimated:true,start:at,peak:25})]))
    const future=await fetchHistory(true,mine,{...point,analog},end,'2026-12-01 01:00:00',peak,null,null,now)
    expect(future.events).toHaveLength(0)
    expect(future.series.rows).toHaveLength(0)
  }
})

test('开关状态保持区间内的故障、标校及跨边界故障逐段断开，不改明细', async()=>{
  const { historyPlot } = await import('../src/utils/history')
  const time = n => tick(start) + n * 1000
  const row = {time:start, until:stamp(time(60)), value:1, segment:0}
  const src = { rows:[row] }
  const spans = [{level:'FAULT',a:time(10),b:time(15)}, {level:'FAULT',a:time(14),b:time(20)},
    {type:'007',a:time(30),b:time(40)}, {level:'FAULT',a:time(50),b:time(80)}]
  const draw = hide => historyPlot(src,spans,hide).map(p=>[(p.value[0]-time(0))/1000,p.value[1]])
  expect(draw(false)).toEqual([[0,1],[9,1],[10,null],[21,1],[49,1],[50,null]])
  expect(draw(true)).toEqual([[0,1],[9,1],[10,null],[21,1],[29,1],[30,null],[41,1],[49,1],[50,null]])
  expect(src.rows).toEqual([{time:start,until:stamp(time(60)),value:1,segment:0}])
  expect(historyPlot(src,[{level:'FAULT',a:time(-5),b:time(5)}],false)[1].value).toEqual([time(6),1])
})

test('色带相邻三十秒合并、伴生名称和短时持续秒数保留', () => {
  const t = n => tick(start) + n * 1000
  const merged = mergeHistorySpans([
    { name:'无风', level:'ALARM', a:t(0), b:t(10) },
    { name:'断电', level:'ALARM', a:t(12), b:t(26) },
    { name:'断电', level:'ALARM', a:t(28), b:t(40) },
    { name:'标校', level:'INFO', a:t(100), b:t(101) },
  ])
  expect(merged[0]).toMatchObject({ name:'无风 · 断电 ×2', shortSeconds:40 })
  expect(merged[1]).toMatchObject({ name:'标校', shortSeconds:1 })
})

test('滚动后从左端延续，保留开始时刻的来源说明，旧记录不改写',async()=>{
  const { statusText } = await import('../src/utils/history')
  const prior = {time:start,until:stamp(tick(start)+120000),value:1,status:0}
  const from = stamp(tick(start)+60000)
  const v = appendLive({point:{analog:false},series:{rows:[prior]}},null,from,end)
  expect(v.series.rows[0]).toMatchObject({time:from,carried:true,until:prior.until})
  expect(statusText(v.series.rows[0])).toContain('延续')
  expect(prior.time).toBe(start)
  expect(appendLive(v,null,stamp(tick(start)+180000),end).series.rows).toHaveLength(0)
})

test('实时右端恰好有新极值仍只用 800 段，故障空隙与无效值保持断线',async()=>{
  const { historyPlot } = await import('../src/utils/history')
  const rows = Array.from({length:2401},(_,i)=>({time:stamp(tick(start)+i*1000), value:i,segment:0}))
  const plot = downsample(rows,start,rows.at(-1).time)
  expect(plot).toHaveLength(1600)
  expect(plot.at(-1)).toBe(2400)
  const data = historyPlot({rows, plot:[0,10,20,30]},[{level:'FAULT',a:tick(start)+1000,b:tick(start)+2000}],false)
  expect(data.map(p=>p.value[1])).toEqual([0,null,10,20,30])
})

test('标校位在两个极值中间时仍留断口，标校和故障占据极值时恢复同段可见峰谷', async()=>{
  const { historyPlot } = await import('../src/utils/history')
  const time = i => tick(start) + i * 1000
  const rows = Array.from({length:8001},(_,i)=>({time:stamp(time(i)), value:3, segment:0}))
  const to = rows.at(-1).time
  Object.assign(rows[1], {value:2})
  Object.assign(rows[2], {calibration:true})
  Object.assign(rows[3], {value:8})
  Object.assign(rows[4], {value:90,calibration:true})
  Object.assign(rows[5], {value:0})
  const plot = downsample(rows,start,to)
  const shown = historyPlot({rows,plot},[{a:time(5),b:time(5),level:'FAULT'}],true,start,to)
  expect(shown.slice(0,3).map(p=>p.value[1])).toEqual([2,null,8])
  expect(shown.filter(p=>p.row).length).toBeLessThanOrEqual(1600)
  expect(plot.slice(0,2)).toEqual([4,5])
  expect(historyPlot({rows,plot},[],false,start,to)[0].value[1]).toBe(90)
})

test('自动放大不掩盖低限、断电或已有报警，标校隐藏不改变真实超限判断', async()=>{
  const { canZoomHistory } = await import('../src/utils/history')
  const view = {point:{...point,alarmMax:10},series:{rows:[{value:3,min:1}]},events:[]}
  expect(canZoomHistory(view)).toBe(true)
  expect(canZoomHistory({...view,point:{...view.point,alarmMin:1}})).toBe(false)
  expect(canZoomHistory({...view,point:{...view.point,cutoffMax:3}})).toBe(false)
  expect(canZoomHistory({...view,events:[{level:'ALARM'}]})).toBe(false)
  view.series.rows.push({value:10,calibration:true})
  expect(canZoomHistory(view)).toBe(false)
  expect(canZoomHistory({...view,series:{rows:[]}})).toBe(false)
})

test('四点查询最多并发两个，顺序、主点和缓存保持不变，取消后不再出队',async()=>{
  const { loadHistoryPoints } = await import('../src/utils/history')
  const points = ['a','b','c','d'].map(code=>({code}))
  const controller=new AbortController()
  let active=0, max=0
  const run=vi.fn(async(p,i)=>{
    max=Math.max(max,++active)
    await Promise.resolve()
    active--
    return {point:p,index:i}
  })
  const all=await loadHistoryPoints(points,[],controller.signal,run)
  expect(all.map(v=>v.index)).toEqual([0,1,2,3])
  expect(max).toBe(2)
  run.mockClear()
  expect(await loadHistoryPoints(points,all.slice(0,3),controller.signal,run)).toEqual(all)
  expect(run).toHaveBeenCalledExactlyOnceWith(points[3],3)
  run.mockClear()
  const pending=loadHistoryPoints(points,[],controller.signal,run)
  controller.abort()
  await expect(pending).rejects.toMatchObject({name:'AbortError'})
  expect(run).toHaveBeenCalledTimes(2)
})

test('短时低氧在两次采样之间，断开连线，保留矿报极值和实际读数', async()=>{
  const { unsampledAlarms, historyPlot } = await import('../src/utils/history')
  const time = i => stamp(tick(start)+i*1000)
  const e = {level:'ALARM',source:'MINE',low:true,peak:18,start:time(7),end:time(42)}
  const rows = [{time:start,value:18.8},{time:time(60),value:19.4}]
  const view = {from:start,to:end,events:[e],series:{mode:'RAW',rows}}
  const gaps = unsampledAlarms(view)
  expect(gaps).toEqual([e])
  expect(historyPlot(view.series,[],false,start,end,gaps).map(p=>p.value[1])).toEqual([18.8,null,19.4])
  expect(rows).toHaveLength(2)
  for (const at of [7,30,42]) {
    const series = {mode:'RAW',plot:[0,2],rows:[rows[0],{time:time(at),value:0},rows[1]]}
    expect(unsampledAlarms({...view,series})).toEqual([])
    series.rows[1].missing = true
    expect(unsampledAlarms({...view,series})).toEqual([e])
  }
})

test('未完整覆盖的矿报、统计、开关量与平台补检均不判断为采样空白', async()=>{
  const { unsampledAlarms } = await import('../src/utils/history')
  const e = {level:'ALARM',source:'MINE',start:'2026-11-10 00:00:00',end:'2026-11-10 00:00:05'}
  const view = {from:start,to:end,events:[e],series:{mode:'RAW',rows:[]}}
  for (const changed of [{source:'STAT'},{source:'REALTIME'},{ongoing:true},{end:null},{level:'FAULT'},{end:start}]) {
    expect(unsampledAlarms({...view,events:[{...e,...changed}]})).toEqual([])
  }
  for (const mode of ['STATS','SWITCH']) expect(unsampledAlarms({...view,series:{mode,rows:[]}})).toEqual([])
  expect(unsampledAlarms({...view,from:e.end})).toEqual([])
  expect(unsampledAlarms({...view,to:e.end})).toEqual([])
})

const reviewSample = async rule => {
  const m = {code:'A', sensors:4, sensorsOnline:4, stations:1}
  const data = {sensorKinds:[{key:'ch4',name:'甲烷',mines:[{code:m.code,total:4}]}],updateTime:end,alarms:[]}
  const r = (await fetchReviews(true,m,data)).find(x=>x.rule===rule)
  const sensor = {...point, code:r.sensorCode, alarmMax:1, value:.13}
  const history = (...times)=>fetchHistory(true,m,sensor,...times,null,null,r,end)
  return {r,history,view:await history(...reviewPeriod(r))}
}

test('演示测点未更新期间断开读数，不虚构断线矿报',async()=>{
  const {r,view}=await reviewSample('POINT_GAP')
  expect(view.events).toHaveLength(0)
  const rows=view.series.rows
  const i=rows.findIndex(p=>p.time===r.start)
  expect(i).toBeGreaterThan(0)
  expect(rows[i+1].time>r.observed).toBe(true)
  expect(rows[i+1].segment).not.toBe(rows[i].segment)
})

test.each([['BREAKS',6,'004'],['OVERS',5,'001']])('演示 %s 矿报与复核次数、读数和时段相符',async(rule,count,type)=>{
  const {r,view,history}=await reviewSample(rule)
  expect(view.events).toHaveLength(count)
  const starts=view.events.map(e=>e.start).sort()
  expect(starts[0]).toBe(r.start)
  expect(starts.at(-1)).toBe(r.observed)
  for(const e of view.events){
    expect(e.type).toBe(type)
    const samples=view.series.rows.filter(p=>p.time>=e.start&&p.time<e.end)
    if(rule==='BREAKS') expect(samples).toHaveLength(0)
    else expect(samples.some(p=>p.value===e.peak&&p.value>view.point.alarmMax)).toBe(true)
  }
  expect((await history(r.start,r.observed)).events).toHaveLength(count-1)
  expect((await history(stamp(tick(r.observed)+600000),end)).events).toHaveLength(0)
})


test('长曲线保留孤立的零值，断口及连续线段不加点', async () => {
  const { historySymbols, historyPlot } = await import('../src/utils/history')
  const rows = Array.from({length:64}, (_,i) => ({time:stamp(tick(start)+i*22*60000), value:0, segment:i}))
  const data = historyPlot({rows}, [], false)
  const symbols = historySymbols(data)
  expect(symbols.showSymbol).toBe(true)
  const shown = data.map((p,i) => symbols.symbol(p.value,{dataIndex:i}))
  expect(shown.filter(s => s === 'circle')).toHaveLength(64)
  expect(shown.filter(s => s === 'none')).toHaveLength(63)
  expect(historySymbols(data.slice(0,5))).toEqual({showSymbol:true,symbol:'circle'})
  const continuous = Array.from({length:76}, (_,i) => ({value:[i,0]}))
  expect(historySymbols(continuous).showSymbol).toBe(false)
  const mixed = [...continuous, {value:[76,null]}, {value:[77,0]}]
  const marks = historySymbols(mixed)
  expect(mixed.map((p,i)=>marks.symbol(p.value,{dataIndex:i})).filter(s=>s==='circle')).toHaveLength(1)
})

test('B.4 状态位显示中文徽标', async () => {
  const { statusText } = await import('../src/utils/history')
  expect(statusText({ status: 1 })).toBe('超限')
  expect(statusText({ status: 2 })).toBe('断电')
  expect(statusText({ status: 3 })).toBe('超限 · 断电')
  expect(statusText({ status: 128 })).toBe('故障')
  expect(statusText({ status: 4 })).toBe('标校')
})
