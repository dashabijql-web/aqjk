import { HOUR, tick, stamp } from './history'

function day(value) {
  const t = tick(value+' 00:00:00')
  if (!Number.isFinite(t) || stamp(t).slice(0,10)!==value) throw new Error('试算日期无效')
  return t
}
export const kinds = { A: '突升', B: '尖峰', C: '持续变化' }
export function checkTrial(view, code) {
  const b = view.batch
  const daily = view.dailyTarget != null
  const days = daily ? 1 : 30
  const target = daily ? day(view.dailyTarget) : null
  if (b && (day(b.end)-day(b.start)!==days*24*HOUR || daily && day(b.start)>target ||
    ![b.rawDays,b.statDays].every(x=>Number.isInteger(x) && x>=0 && x<=days) ||
    ![b.pairs,b.triples,b.windows].every(x=>Number.isSafeInteger(x) && x>=0))) throw new Error('试算范围无效')
  if (view.mineCode !== code || b && (b.mineCode !== code || !Array.isArray(b.rows) || b.rows.some(r =>
    !r.sensorCode?.startsWith(code) || !Object.hasOwn(kinds,r.kind) || !['CH4','CO'].includes(r.gas) ||
    ![r.margin,r.threshold,r.change,r.before,r.value].every(Number.isFinite) || r.margin < r.threshold ||
    (r.margin === r.threshold) !== r.equal || (r.kind !== 'A' && !Number.isFinite(r.after)) ||
    r.time.slice(0,10) < b.start || r.time.slice(0,10) >= b.end))) throw new Error('回放记录与当前矿井或窗口不符')
  return b ?? null
}
export function evidence(r) {
  const unit = r.gas === 'CO' ? 'ppm' : '%'
  if (r.kind === 'B') return `峰值 ${r.value}${unit}，前后段均值 ${r.before}、${r.after}${unit}`
  if (r.kind === 'C') return `前 6 小时均值 ${r.before}${unit}，随后两小时 ${r.value}、${r.after}${unit}`
  return `从 ${r.before}${unit} 升到 ${r.value}${unit}，当次提取的报警上限 ${r.limit}${unit}`
}
