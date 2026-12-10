<script setup lang="ts">
import { ref, watch } from 'vue'
import { listCustomers } from '../../api/chat'
import type { Customer } from '../../types'

const props = defineProps<{ modelValue: string }>()
const emit = defineEmits<{ (e: 'update:modelValue', value: string): void }>()

const customers = ref<Customer[]>([])
const failed = ref(false)

void listCustomers()
  .then((list) => {
    customers.value = list
  })
  .catch(() => {
    failed.value = true
  })

function onChange(e: Event) {
  emit('update:modelValue', (e.target as HTMLSelectElement).value)
}

// 页面打开时默认选中第一个风险等级齐全的客户；投顾选定客户后，问题里不必再写客户编号
watch(customers, (list) => {
  if (props.modelValue || list.length === 0) return
  emit('update:modelValue', (list.find((c) => c.riskLevel !== '') ?? list[0]).customerId)
})
</script>

<template>
  <label class="picker">
    <span class="label">当前服务客户</span>
    <select v-if="customers.length > 0" :value="props.modelValue" @change="onChange">
      <option v-for="c in customers" :key="c.customerId" :value="c.customerId">
        {{ c.name }}（{{ c.customerId }}，风险等级 {{ c.riskLevel }}）
      </option>
    </select>
    <span v-else class="muted">{{ failed ? '客户清单加载失败' : '加载中…' }}</span>
  </label>
</template>

<style scoped>
.picker {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.label {
  font-size: 13px;
  color: var(--ink-2);
}

select {
  max-width: 360px;
  padding: 4px 8px;
  border: 1px solid var(--line);
  border-radius: 6px;
  background: #fff;
  font-family: inherit;
  color: var(--ink);
}
</style>
