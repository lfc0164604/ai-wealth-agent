<script setup lang="ts">
import { onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ENTRIES } from './router'
import { app, loadRecent, modeLabel, refreshHealth } from './stores/app'

const route = useRoute()
const router = useRouter()

onMounted(() => {
  void refreshHealth()
  void loadRecent()
})

// 入口和“新建对话”都通过路由参数通知对话页；t 保证重复点击同入口时也会新开对话
function openEntry(key: string) {
  router.push({ path: '/', query: { entry: key, t: String(Date.now()) } })
}

function openSession(sessionId: string) {
  router.push({ path: '/', query: { session: sessionId } })
}
</script>

<template>
  <div class="shell">
    <aside class="sidebar">
      <div class="brand">财富智能助手</div>
      <nav class="nav">
        <button class="nav-item" @click="openEntry('auto')">＋ 新建对话</button>
        <div class="nav-group">服务入口</div>
        <button
          v-for="e in ENTRIES"
          :key="e.key"
          class="nav-item sub"
          :class="{ active: route.path === '/' && route.query.entry === e.key }"
          @click="openEntry(e.key)"
        >
          {{ e.label }}
        </button>
        <div class="nav-group">核查</div>
        <router-link class="nav-item sub" :class="{ active: route.path.startsWith('/console/sessions') }" to="/console/sessions">
          观测核查台
        </router-link>
        <router-link class="nav-item sub" :class="{ active: route.path === '/console/config' }" to="/console/config">
          意图与技能
        </router-link>
      </nav>
      <div class="nav-group">最近对话</div>
      <div class="recent">
        <button v-for="s in app.recent" :key="s.sessionId" class="nav-item sub" :title="s.title" @click="openSession(s.sessionId)">
          {{ s.title }}
        </button>
        <div v-if="app.recent.length === 0" class="status" style="border: 0">暂无对话记录</div>
      </div>
      <div class="status">
        服务状态：
        <span v-if="app.health.status === 'UP'">{{ modeLabel(app.health.mode) }}</span>
        <span v-else style="color: #ff9b8a">未连接</span>
      </div>
    </aside>
    <main class="content">
      <router-view />
    </main>
  </div>
</template>
