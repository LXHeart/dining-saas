<script setup>
/**
 * MaskedInput · 脱敏输入（01 §5.5 / 02 §2.8）
 * - 默认回显脱敏串（如 `16******89`），**永不回显密钥原文**
 * - 右侧「显示 / 隐藏」眼睛 44×44；显示时等宽字体 + letter-spacing .04em + 可复制
 * - 未配置字段显示 1px dashed 虚线框 + 「未配置」warning Tag（禁止留空，否则分不清「没配」还是「没加载出来」）
 */
import { computed, ref } from 'vue'
import UiInput from './UiInput.vue'
import UiTag from './UiTag.vue'
import { Eye, EyeOff } from '@/icons.js'

const props = defineProps({
  modelValue: { type: String, default: '' },
  label: { type: String, default: '' },
  placeholder: { type: String, default: '未配置' },
  /** 脱敏函数，默认保留首尾各 2 位 */
  mask: { type: Function, default: null },
  /** 未配置（空值）→ 虚线框 + warning Tag */
  unconfigured: Boolean,
  hint: { type: String, default: '' },
  disabled: Boolean,
})

const emit = defineEmits(['update:modelValue'])

const revealed = ref(false)

const masked = computed(() => {
  const v = String(props.modelValue || '')
  if (!v) return ''
  if (props.mask) return props.mask(v)
  if (v.length <= 4) return v.slice(0, 1) + '***'
  return `${v.slice(0, 2)}${'*'.repeat(Math.max(4, v.length - 4))}${v.slice(-2)}`
})

const shown = computed(() => (revealed.value ? props.modelValue : masked.value))
const isEmpty = computed(() => !props.modelValue)
</script>

<template>
  <div class="mi" :class="{ 'is-empty': isEmpty }">
    <UiInput
      :model-value="shown"
      :label="label"
      :placeholder="placeholder"
      :hint="hint"
      :disabled="disabled"
      :class="{ 'is-mono': revealed }"
      @update:model-value="revealed && emit('update:modelValue', $event)"
    >
      <template #suffix>
        <button
          v-if="modelValue"
          type="button"
          class="mi__eye"
          :aria-label="revealed ? '隐藏' : '显示'"
          @click="revealed = !revealed"
        >
          <EyeOff v-if="revealed" :size="20" />
          <Eye v-else :size="20" />
        </button>
      </template>
    </UiInput>

    <UiTag v-if="unconfigured || isEmpty" tone="warning" size="sm">未配置</UiTag>
  </div>
</template>

<style scoped>
.mi {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: flex-start;
}
/* 未配置：1px dashed 虚线框（禁止留空） */
.mi.is-empty :deep(.ui-input) {
  border-style: dashed;
  border-color: var(--n-400);
}
.mi__eye {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--n-600);
  cursor: pointer;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .mi__eye:hover {
    background: var(--n-100);
  }
}
</style>
