<script setup>
/**
 * SearchInput · 搜索框（02 §2.2）
 * 胶囊 999px、前置放大镜 20px warm-500；手机全宽**不吸顶**，平板桌面 240/320px
 */
import UiInput from './UiInput.vue'
import { Search } from '@/icons.js'

defineProps({
  modelValue: { type: String, default: '' },
  placeholder: { type: String, default: '搜索' },
})
const emit = defineEmits(['update:modelValue'])
</script>

<template>
  <UiInput
    :model-value="modelValue"
    :placeholder="placeholder"
    search
    @update:model-value="emit('update:modelValue', $event)"
  >
    <template #prefix>
      <Search :size="20" />
    </template>
  </UiInput>
</template>
