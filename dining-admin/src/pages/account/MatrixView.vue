<script setup>
/**
 * MatrixView · 权限点 × 角色矩阵（02 §2.7 区块 D）
 *
 * 三个 Segment（账号 / 角色权限 / 操作日志）与深链 `/account/matrix`
 * **共用这一个视图**，sticky 首列 / 列宽 ≥64 / 行高 ≥48 只写一次。
 *
 * ★ 这是全系统唯一允许在手机上横向滚动的表格（01 §6 规则 7 的豁免）：
 *   - 首列 `position:sticky; left:0` 白底 + 右侧 1px 边 + --sh-sm
 *   - 列宽 ≥64px（触控热区）、行高 ≥48px（戴手套也点得中）
 *   - **只读**：编辑走权限树（点 18×18 勾选框在手机上误触率极高）
 *
 * ★ 手机矩阵只读，必须给出口 —— 否则用户困在「看得见但改不了」。
 *   编辑路径恒为：账号列表 → 账号详情 → 分组权限树。
 */
import { computed } from 'vue'
import { USE_MOCK } from '@/api/index.js'
import { ROLE_PERMISSIONS } from '@/constants/permission.js'
import { ROLES, ROLE_LABEL } from '@/constants/menu.js'

const props = defineProps({
  groups: { type: Array, default: () => [] },
  loading: Boolean,
  roles: { type: Array, default: () => [] },
})

const emit = defineEmits(['go-accounts'])

const columns = computed(() => USE_MOCK ? ROLES.map(id => ({ id, name: ROLE_LABEL[id] })) : props.roles)
const has = (role, code) => {
  if (USE_MOCK) return role.id === 'super' || (ROLE_PERMISSIONS[role.id] || []).includes(code)
  if (role.isSuper === 1) return true
  const p = props.groups.flatMap(g => g.children).find(c => c.code === code)
  return p && (role.permIds || []).map(String).includes(String(p.id))
}
</script>

<template>
  <div class="mv">
    <!-- 只读出口：不给的话用户会困在「看得见但改不了」 -->
    <p class="mv__exit">
      动作权限来自角色配置，账号可分配已有角色。<button type="button" class="mv__exit-btn ui-focusable" @click="emit('go-accounts')">
        去账号列表 →
      </button>
    </p>

    <div v-if="loading" class="mv__loading">加载中…</div>

    <div v-else class="mv__scroll">
      <table class="mv__tbl">
        <thead>
          <tr>
            <th class="mv__first">权限点</th>
            <th v-for="r in columns" :key="r.id" class="mv__role">{{ r.name }}</th>
          </tr>
        </thead>
        <tbody>
          <template v-for="g in groups" :key="g.code">
            <tr class="mv__group">
              <th class="mv__first">{{ g.group }}</th>
              <td v-for="r in columns" :key="r.id" />
            </tr>
            <tr v-for="c in g.children" :key="c.code">
              <th class="mv__first">{{ c.label }}</th>
              <td v-for="r in columns" :key="r.id" class="mv__cell">
                <span
                  class="mv__tick"
                  :class="{ 'is-on': has(r, c.code) }"
                  role="img"
                  :aria-label="`${r.name}：${has(r, c.code) ? '有' : '无'} ${c.label} 权限`"
                >
                  <span v-if="has(r, c.code)" aria-hidden="true">✓</span>
                  <span v-else aria-hidden="true">—</span>
                </span>
              </td>
            </tr>
          </template>
        </tbody>
      </table>
    </div>

    <p class="mv__note">超级管理员默认拥有全部权限，不可修改。</p>
  </div>
</template>

<style scoped>
.mv {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* 只读出口：12px --n-600 + ghost 按钮 */
.mv__exit {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  margin: 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
.mv__exit-btn {
  padding: 4px 8px;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--brand-700);
  font-size: var(--fs-label);
  font-weight: 600;
  cursor: pointer;
}
.mv__exit-btn:active {
  background: var(--brand-50);
}

.mv__loading {
  padding: 32px 0;
  text-align: center;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}

/* 唯一的手机横向滚动豁免：给一个可见的滚动容器 */
.mv__scroll {
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.mv__tbl {
  border-collapse: separate;
  border-spacing: 0;
  min-width: 100%;
}
.mv__tbl th,
.mv__tbl td {
  height: 48px; /* 行高 ≥48 */
  padding: 0;
  border-bottom: 1px solid var(--divider);
  vertical-align: middle;
}
.mv__tbl thead th {
  height: 44px;
  background: var(--n-50);
  color: var(--n-700);
  font-size: var(--fs-label);
  font-weight: 600;
  white-space: nowrap;
}
/* 首列 sticky + 右侧 1px 边 + 阴影，滚动时能看出层级 */
.mv__first {
  position: sticky;
  left: 0;
  z-index: 1;
  min-width: 168px;
  padding: 0 12px;
  background: var(--card-bg);
  border-right: 1px solid var(--border);
  box-shadow: var(--sh-sm);
  text-align: left;
  font-size: var(--fs-body-sm);
  font-weight: 400;
  color: var(--n-800);
}
.mv__role {
  min-width: 64px; /* 列宽 ≥64 */
  padding: 0 8px;
}
.mv__group .mv__first {
  background: var(--n-50);
  font-weight: 700;
  color: var(--n-900);
}
.mv__group td {
  background: var(--n-50);
}
.mv__cell {
  min-width: 64px;
}
/* 勾选视觉 18×18，热区 44×44（单元格撑满） */
.mv__tick {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  font-size: var(--fs-label);
  /* 「○」是「未授予」的含义载体，不是装饰：要看得见才谈得上比对 */
  color: var(--n-600);
}
.mv__tick.is-on {
  color: var(--brand-600);
  font-weight: 700;
}
.mv__note {
  margin: 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}
</style>
