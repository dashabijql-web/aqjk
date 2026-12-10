import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 登录前不露数据（A1a）：登录页用的代码打进入口 assets/index-*.js（公开），首页、演示数据等登录后才用的
// 全部分到 assets/app/（后端要登录才给）。这个插件在打包时检查：入口里不许有演示数据、首页；
// 入口以外的 js 都必须在 assets/app/ 里。不合格直接打包失败，免得哪天顺手一个 import 把数据带进公开的包
const PRIVATE = ['/src/mock/', '/src/Home.vue', '/src/layouts/', '/src/api/index.js']
function checkPublicEntry() {
  return {
    name: 'aqjk-check-public-entry',
    apply: 'build',
    generateBundle(_, bundle) {
      const bad = []
      for (const f of Object.values(bundle)) {
        if (f.type !== 'chunk') continue
        const ids = f.moduleIds || Object.keys(f.modules || {})
        if (f.isEntry) {
          for (const id of ids) if (PRIVATE.some((p) => id.replaceAll('\\', '/').includes(p))) bad.push(`入口 ${f.fileName} 里有登录后才该给的 ${id}`)
        } else if (!f.fileName.startsWith('assets/app/')) {
          bad.push(`${f.fileName} 不在 assets/app/ 里（入口以外的代码都要登录才给）`)
        }
      }
      if (bad.length) this.error('登录前不露数据的检查没过：\n  ' + bad.join('\n  '))
    },
  }
}

// 开发时 /api 转给本机后端（server，端口 18080）；后端没开时页面照旧直接进首页（演示数据）。
// 打包后用相对路径，放到任意目录都能打开
export default defineConfig({
  base: './',
  plugins: [vue(), checkPublicEntry()],
  server: {
    port: 5180,
    proxy: { '/api': 'http://localhost:18080' },
  },
  build: {
    chunkSizeWarningLimit: 2000,
    rolldownOptions: {
      output: { chunkFileNames: 'assets/app/[name]-[hash].js' },
    },
  },
})
