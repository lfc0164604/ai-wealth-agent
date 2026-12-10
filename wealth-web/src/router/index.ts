import { createRouter, createWebHashHistory } from 'vue-router'
import ChatView from '../views/assistant/ChatView.vue'
import ObserveView from '../views/console/ObserveView.vue'
import ConfigView from '../views/console/ConfigView.vue'

// 页面分两类：/ 下是投顾使用的助手，/console 下是运营和审计人员使用的核查台
export const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/', name: 'chat', component: ChatView },
    { path: '/console/sessions/:traceId?', name: 'observe', component: ObserveView },
    { path: '/console/config', name: 'config', component: ConfigView },
  ],
})

/** 服务入口：统一入口由系统自动判断专家，其余入口预置该专家的示例问题 */
export const ENTRIES = [
  { key: 'auto', label: '统一入口', examples: ['广发沪深300ETF联接A的管理费是多少', '最近市场有什么热点', '帮我做一次持仓诊断'] },
  { key: 'product', label: '产品洞察', examples: ['广发沪深300ETF联接A的管理费是多少', '比较一下易方达蓝筹精选混合和华夏成长混合', '广发沪深300ETF联接A近一年的收益怎么样'] },
  { key: 'allocation', label: '资产配置', examples: ['这个客户的持仓情况怎么样', '30万、6个月、只求稳，有合适的产品吗', '这个客户适合买南方原油证券投资基金A类吗'] },
  { key: 'research', label: '财富投研', examples: ['最近市场有什么热点', '当前宏观环境对债券市场有什么影响', '有哪些值得关注的行业主题'] },
] as const

export type EntryKey = (typeof ENTRIES)[number]['key']
