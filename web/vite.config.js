import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发时 /api 转给本机后端（后端写好后用）；打包后用相对路径，放到任意目录都能打开
export default defineConfig({
  base: './',
  plugins: [vue()],
  server: {
    port: 5180,
    proxy: { '/api': 'http://localhost:8090' },
  },
  build: { chunkSizeWarningLimit: 2000 },
})
