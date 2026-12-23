# CR02 固定测试输入

周期 `DEV-CR02-20261202-01`，2026-12-02。

- `coupon-cases.json`：原样复制自 `docs/history/20261208-before-unified/docs/development/overall-audit-20261201/tests/fixtures/coupon-cases.json`，原件保留。版本 1.0.0，依据 IF-A12-02/03，独立字面预期、Asia/Shanghai，供 `test-audit12-coupon-rules.mjs` 使用；不再依赖开发运行目录。SHA-256 `0640e27beae6bea0ee486ee573777df7ee82b8618803480d87c9165eaed5dcb1`。
- `cr02/menu-service.json`：原样复制自 `docs/history/20261208-before-unified/docs/development/overall-audit-20261202/tests/backend-author/visible-menu/menu.json`。来源是后端 `ShopViewService` 在受控 mapper 下执行、序列化的完整 Result 响应，不是前端手填菜单。源目录含后端命令、测试与 manifest。SHA-256 `a59d7393558ad071eab53014d64cddc42ad0bae99918cb5e67c84c405ea22307`。
- 最早的 `backend-author/lifecycle-02/producer-fixtures/menu.json` 没有分类，无法经过真实列表按钮；旧原件及作者失败日志保留，另存 `tests/mini-author/before/menu-service-invisible.json`。新菜单由后端作者补齐实际 Category mapper 后重新生成，前端未补造分类。
- `test-cr02-sku-chain.mjs` 的首项使用上述响应原件；其余价差、多个/禁用/无效 SKU 用例是明确的契约变体。测试实际执行 HTTP 包装、API 适配、Vue 编译模板事件、Pinia cart 与确认提交；M14 回包、身份与付款边界受控，不代表真实服务、SQL、原生或支付验收。
