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
const [out, seconds = '86400', channel = 'chrome'] = process.argv.slice(2)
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
symlinkSync(resolve(root, 'node_modules'), resolve(dir, 'web/node_modules'), 'dir')
const server = await createServer({ root: resolve(dir, 'web'), cacheDir: resolve(dir, 'vite-cache'), resolve: { preserveSymlinks: true }, configFile: false, plugins: [vue()], logLevel: 'error',
  server: { host: '127.0.0.1', port: 0, hmr: false, watch: null, open: false } })
let browser
try {
  await server.listen()
  browser = await chromium.launch({ channel, headless: true, args: ['--mute-audio'] })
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
  await page.goto(`${origin}?mock=1`)
  await page.mouse.move(5, 5)
  await page.locator('.roster .row').first().waitFor({ state: 'attached', timeout: 20000 })
  const cdp = await page.context().newCDPSession(page)
  const start = performance.now()
  log({ event: 'start', revision, mode: 'dev-mock-home', channel, version: browser.version(), duration })
  let previous, unchanged = 0, maxInterval = 0, last = start
  for (;;) {
    const stamp = await page.locator('.upd b').first().innerText({ timeout: 10000 })
    if (!/^\d{2}:\d{2}:\d{2}$/.test(stamp)) throw new Error('未刷出数据时刻')
    const heap = await cdp.send('Runtime.getHeapUsage')
    const dom = await cdp.send('Memory.getDOMCounters')
    const now = performance.now()
    const elapsed = Math.floor(now - start)
    if (previous === stamp) unchanged++
    maxInterval = Math.max(maxInterval, Math.round(now - last))
    log({ event: 'sample', elapsed, stamp, ...heap, ...dom, errors, unchanged, maxInterval })
    previous = stamp
    last = now
    if (elapsed >= duration) break
    await wait(duration - elapsed <= 70000 ? duration - elapsed + 100 : 60000)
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
