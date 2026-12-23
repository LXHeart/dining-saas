/**
 * 自研基础组件库统一出口
 * 所有组件**只读 tokens.css 里的 CSS 变量**，不写死色值
 * → KDS 深色模式（.theme-kds）只需覆写变量，组件零改动。
 */
export { default as UiButton } from './UiButton.vue'
export { default as UiCard } from './UiCard.vue'
export { default as UiTag } from './UiTag.vue'
export { default as UiBadge } from './UiBadge.vue'
export { default as UiChip } from './UiChip.vue'
export { default as UiSwitch } from './UiSwitch.vue'
export { default as UiInput } from './UiInput.vue'
export { default as UiSelect } from './UiSelect.vue'
export { default as UiModal } from './UiModal.vue'
export { default as UiDrawer } from './UiDrawer.vue'
export { default as UiToastHost } from './UiToastHost.vue'
export { default as UiTable } from './UiTable.vue'
export { default as UiDataList } from './UiDataList.vue'
export { default as UiSkeleton } from './UiSkeleton.vue'
export { default as UiEmpty } from './UiEmpty.vue'
export { default as UiStat } from './UiStat.vue'
export { default as UiStepper } from './UiStepper.vue'
/* 图表：内联 SVG 面积图/柱图，零图表库（04 §A / 05 §A） */
export { default as TrendChart } from './TrendChart.vue'

/* 02 §8.2 要求补的复合组件 */
export { default as AppShell } from '@/layouts/AppShell.vue'
export { default as TopBar } from '@/layouts/partials/TopBar.vue'
export { default as SideBar } from '@/layouts/partials/SideNav.vue'
export { default as BottomTabBar } from '@/layouts/partials/BottomTabBar.vue'
export { default as MoreSheet } from '@/layouts/partials/MoreSheet.vue'
export { default as AvatarMenu } from './AvatarMenu.vue'
export { default as DataView } from './DataView.vue'
export { default as BatchProvider } from './BatchProvider.vue'
export { default as ActionBar } from './ActionBar.vue'
export { default as SelectBanner } from './SelectBanner.vue'
export { default as ConfirmSheet } from './ConfirmSheet.vue'
export { default as SearchInput } from './SearchInput.vue'
export { default as MaskedInput } from './MaskedInput.vue'
export { default as OfflineBanner } from './OfflineBanner.vue'
export { default as PermissionTree } from './PermissionTree.vue'

/* 04 §B / 05 §B·C 增量：唯一横幅槽 + PWA 安装引导 + 打印流程 */
export { default as BannerSlot } from './BannerSlot.vue'
export { default as InstallSheet } from './InstallSheet.vue'
export { default as PrintSheet } from './PrintSheet.vue'

export * from './tones.js'
