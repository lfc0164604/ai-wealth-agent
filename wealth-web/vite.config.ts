import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发时页面跑在 Vite 的端口上，/api 请求转发到智能体服务，页面与接口保持同源
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      '/api': { target: 'http://127.0.0.1:8082', changeOrigin: true },
    },
  },
})
