# 当前构建与验证入口

后端唯一入口 `dining-saas/scripts/verify-backend.py`；使用 catalog 中精确类/方法选集及不存在的新 run-dir。compile/logic 不连接外部数据库，仍完整编译 main/test；MySQL 用例需要登记的独占环境。不能裸 Maven 落入默认库，不能把旧环境记录视为当前存活。

```sh
python3 dining-saas/scripts/verify-backend.py --layer compile --run-dir .e2e/unified-platform-20261208/compile-NEW
python3 dining-saas/scripts/verify-backend.py --layer logic --tests 'ExactReviewedTest' --run-dir .e2e/unified-platform-20261208/logic-NEW
npm --prefix dining-admin run test:logic
npm --prefix dining-platform run test:logic
npm --prefix dining-miniapp run test:logic
npm --prefix dining-admin run build
npm --prefix dining-platform run build
VITE_USE_MOCK=true npm --prefix dining-miniapp run build:mp-weixin
python3 docs/tools/inventory.py --check
python3 docs/tools/check_docs.py
```

ExactReviewedTest 是占位，实施时从 backend-test-layers.json 选择已审定用例；不能直接复制占位执行。新增用例须记录其真实依赖及不覆盖边界。Maven 独占锁、运行源码快照、日志、退出码和 Surefire 原件由 runner 留存。

文档检查检查当前链接，不把 history 递归当现行需求；归档 manifest 按原字节验证。源码导出默认排除完整历史树，但实际测试依赖的固定夹具必须保留并验证。GUI、真实HTTP/SQL、真机、外部支付与部署分别记录，单测/构建不能替代。
