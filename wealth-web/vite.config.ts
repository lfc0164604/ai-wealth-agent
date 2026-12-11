import { existsSync, readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发时页面跑在 Vite 的端口上，/api 请求转发到智能体服务，页面与接口保持同源
const projectDir = fileURLToPath(new URL('.', import.meta.url))

/** 智能体服务开启了接口鉴权时使用的密钥。页面没有登录功能，密钥只保存在本机，由 Vite 转发请求时附上。 */
function devApiKey(env: Record<string, string>): string {
  const fromEnv = env.WEALTH_AGENT_APIKEY?.trim()
  if (fromEnv) return fromEnv
  // 环境变量没有设置时，读取 scripts\start.local.ps1：与启动脚本共用同一份本机参数
  const localSettings = fileURLToPath(new URL('../scripts/start.local.ps1', import.meta.url))
  if (!existsSync(localSettings)) return ''
  const match = readFileSync(localSettings, 'utf8').match(/^\s*\$Env:WEALTH_AGENT_APIKEY\s*=\s*"([^"]*)"/m)
  return match ? match[1].trim() : ''
}

export default defineConfig(({ mode }) => {
  const apiKey = devApiKey(loadEnv(mode, projectDir, ''))
  return {
    plugins: [vue()],
    server: {
      port: 5173,
      proxy: {
        '/api': {
          target: 'http://127.0.0.1:8082',
          changeOrigin: true,
          // 未配置密钥时不加请求头，与之前的行为一致
          ...(apiKey ? { headers: { 'X-API-Key': apiKey } } : {}),
        },
      },
    },
  }
})
