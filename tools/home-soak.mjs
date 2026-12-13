// 独立开发副本的首页观测，不访问线上、不用登录信息。用法见 README。不要在现场展示机上运行。
import { appendFileSync, existsSync } from 'node:fs'
import { createRequire } from 'node:module'
import { setTimeout as wait } from 'node:timers/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { execFileSync } from 'node:child_process'

const root = resolve('web')
const { chromium } = createRequire(import.meta.url)('playwright')
const web = createRequire(resolve(root, 'package.json'))
const { createServer } = await import(pathToFileURL(web.resolve('vite')))
const vue = (await import(pathToFileURL(web.resolve('@vitejs/plugin-vue')))).default
const [out, seconds = '86400', channel = 'chrome', mode = 'home'] = process.argv.slice(2)
if (!['home', 'drill', 'full'].includes(mode)) throw new Error('模式仅支持 home、drill 或 full')
if (!['chrome', 'msedge'].includes(channel)) throw new Error('浏览器参数只支持 chrome / msedge')
const duration = Number(seconds) * 1000
if (!out || existsSync(out) || !Number.isFinite(duration) || duration < 10000) throw new Error('指定新的输出文件和至少 10 秒的观测时长')
const log = data => appendFileSync(out, JSON.stringify({ at: new Date().toISOString(), ...data }) + '\n')
const revision = execFileSync('git', ['rev-parse', 'HEAD'], { encoding: 'utf8' }).trim()
const archive = execFileSync('git', ['archive', '--format=tar', revision, 'web'], { maxBuffer: 64 * 1024 * 1024 })
const { mkdtempSync, symlinkSync, rmSync } = await import('node:fs')
const { tmpdir } = await import('node:os')
const dir = mkdtempSync(resolve(tmpdir(), 'aqjk-edge-'))
execFileSync('tar', ['-xf', '-', '-C', dir], { input: archive })
symlinkSync(resolve(root, 'node_modules'), resolve(dir, 'web/node_modules'), process.platform === 'win32' ? 'junction' : 'dir')
const server = await createServer({ root: resolve(dir, 'web'), cacheDir: resolve(dir, 'vite-cache'), resolve: { preserveSymlinks: true }, configFile: false, plugins: [vue()], logLevel: 'error',
  server: { host: '127.0.0.1', port: 0, hmr: false, watch: null, open: false } })
let browser
try {
  await server.listen()
  browser = await chromium.launch({ channel, chromiumSandbox: true, headless: true, args: ['--mute-audio'] })
  const page = await browser.newPage({ viewport: { width: 1920, height: 1080 } })
  const origin = `http://127.0.0.1:${server.httpServer.address().port}/`
  await page.route('**/*', route => {
    const url = route.request().url()
    if (!url.startsWith(origin) || url.startsWith(`${origin}api/`)) return route.abort()
    return route.continue()
  })
  let errors = 0
  page.on('pageerror', e => { errors++; console.warn(e.name, e.message.slice(0, 120)) })
  page.on('response', r => { if (r.status() >= 400) console.warn(r.status(), new URL(r.url()).pathname.slice(0,100)) })
  await page.goto(`${origin}?mock=1${mode !== 'home' ? '&lite=1&cases=rt,report' : ''}`)
  await page.mouse.move(5, 5)
  await page.locator('.roster .row').first().waitFor({ state: 'attached', timeout: 20000 })
  const cdp = await page.context().newCDPSession(page)
  const start = performance.now()
  log({ event: 'start', revision, mode: `dev-mock-${mode}`, channel, version: browser.version(), duration })
  let previous, unchanged = 0, maxInterval = 0, last = start
  let turns = 0
  const tour = [
    ['单矿', '.roster .row', '.overview .main'],
    ['测点', '.overview .view-all', '.points .point'],
    ['历史', '.points .point', '.history-chart canvas'],
    ['首页', '.trail .close', '.center-link'],
    ['明细', '.center-link', '.alarm-center .line button'],
    ['统计', '.alarm-center nav button:last-child', '.analysis canvas'],
    ['高频曲线', 'button.rank', '.history-chart canvas'],
    ['返回统计', '.trail .prev', '.analysis canvas'],
    ['首页', '.trail .close', '.center-link'],
  ]
  if (mode === 'full') tour.push(
    ['复核入口', '.roster .row:has-text("新安")', '.overview .main'],
    ['异常复核', 'button:text-is("异常复核")', '.reviews article'],
    ['局扇曲线', '.reviews article:has-text("局扇矿报后甲烷上升") button', '.history-chart canvas'],
    ['返回复核', '.trail .prev', '.reviews article'],
    ['突变试算', 'button:text-is("突变试算")', '.trial article'],
    ['统计尖峰', '.trial .kinds button:nth-child(2)', '.trial .caution'],
    ['试算曲线', '.trial article button:not(.inspect)', '.history-chart canvas'],
    ['首页', '.trail .close', '.center-link'],
    ['简报', '.brief-link', '.daily .point'],
    ['首页', '.daily .exit', '.center-link'],
  )
  async function visit() {
    const [name, entry, visible] = tour[turns++ % tour.length]
    const link = page.locator(entry).first()
    if (name === '单矿' || name === '复核入口') await link.dblclick({ timeout: 15000 })
    else await link.click({ timeout: 15000 })
    await page.mouse.move(5, 5)
    await page.locator(visible).first().waitFor({ timeout: 15000 })
    if (name === '突变试算') {
      // 演示突升有两条，第一条刚好达线，第二条严格超过。选中后切类别不能被旧筛选覆盖。
      const trial = page.locator('.trial')
      const second = trial.locator('article').nth(1)
      const time = await second.locator('time b').innerText({ timeout: 5000 })
      await second.locator('.inspect').click()
      await trial.locator('.sample h4').filter({ hasText:time }).waitFor({ timeout: 5000 })
      await trial.locator('input[type=checkbox]').check()
      if (await trial.locator('article').count() !== 1 || await trial.locator('time b').innerText() !== time) {
        throw new Error('严格超过筛选未保留预期候选')
      }
    }
    if (name === '统计尖峰') {
      await page.locator('.trial .sample h4').filter({ hasText:'尖峰依据' }).waitFor({ timeout: 5000 })
      if (!await page.locator('.trial input[type=checkbox]').isChecked()) throw new Error('切换试算类别丢失严格超过条件')
    }
    if (mode === 'full' && (name === '统计' || name === '返回统计')) {
      const expanded = name === '统计'
      await page.locator('.brief-strip .summary').click({ timeout: 15000 })
      await page.waitForFunction(open => {
        if (document.querySelector('.brief-strip .summary')?.getAttribute('aria-expanded') !== String(open)) return false
        const plots = [...document.querySelectorAll('.analysis .plot')]
        return plots.length === 2 && plots.every(p => {
          const chart = p.querySelector('canvas')
          return chart && p.clientHeight > 0 && Math.abs(p.clientHeight - chart.clientHeight) <= 1
        })
      }, expanded, { timeout: 5000 })
    }
    if (name === '首页' && await page.locator('.overview,.daily').count()) throw new Error('浮层未关闭')
    return name
  }
  for (;;) {
    const screen = mode !== 'home' ? await visit() : '首页'
    const stamp = await page.locator('.upd b').first().innerText({ timeout: 10000 })
    if (!/^\d{2}:\d{2}:\d{2}$/.test(stamp)) throw new Error('未刷出数据时刻')
    const heap = await cdp.send('Runtime.getHeapUsage')
    const dom = await cdp.send('Memory.getDOMCounters')
    const now = performance.now()
    const elapsed = Math.floor(now - start)
    if (previous === stamp) unchanged++
    maxInterval = Math.max(maxInterval, Math.round(now - last))
    log({ event: 'sample', screen, elapsed, stamp, ...heap, ...dom, errors, unchanged, maxInterval })
    previous = stamp
    last = now
    if (elapsed >= duration) break
    const interval = mode !== 'home' && duration < 180000 ? 1600 : 60000
    await wait(Math.min(interval, duration - elapsed + 100))
  }
  log({ event: 'end', errors, unchanged, maxInterval })
} catch (e) {
  log({ event: 'interrupted', reason: e.name })
  throw e
} finally {
  await browser?.close()
  await server.close()
  rmSync(dir, { recursive: true, force: true })
}
