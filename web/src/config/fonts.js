// 字体统一在这里改：CSS 里用 var(--title) / var(--num)，ECharts 里用 NUM_FONT。
// 选型和授权结论见 docs/改版计划.md 第 2 项。
import '@fontsource/barlow-condensed/latin-500.css'
import '@fontsource/barlow-condensed/latin-600.css'
import '@fontsource/barlow-condensed/latin-700.css'
import '../styles/fonts.css'

const TITLE_FAMILY = 'AlimamaShuHeiTi'
const NUM_FAMILY = 'Barlow Condensed'

export const TITLE_FONT = `'${TITLE_FAMILY}', 'PingFang SC', 'Microsoft YaHei', sans-serif`
export const NUM_FONT = `'${NUM_FAMILY}', 'DIN Alternate', 'Bahnschrift', sans-serif`

// 页面挂载前先把字体加载好：ECharts 画在画布上，字体没到就会用回退字体画出来。
// 最多等 3 秒，字体文件坏了或加载慢也照样打开页面。
export function loadFonts(timeout = 3000) {
  const root = document.documentElement.style
  root.setProperty('--title', TITLE_FONT)
  root.setProperty('--num', NUM_FONT)
  const jobs = [`16px '${TITLE_FAMILY}'`, ...[500, 600, 700].map((w) => `${w} 16px '${NUM_FAMILY}'`)]
    .map((f) => document.fonts.load(f, '徐矿0'))
  return Promise.race([Promise.allSettled(jobs), new Promise((r) => setTimeout(r, timeout))])
}
