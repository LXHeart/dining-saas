# v4.0.30 · 结账与退款授权拆分

IF-OPT-02 v1 / T-OPT02 / OPT-REPAIR-01。字典加法和存量授权映射分开执行。当前未读取真实业务库，也未核定任何真实租户角色的授权来源。

## 范围与执行前提

- 字典保留 ID 6 / `order:refund`，名称改为“订单退款”；新增 ID 23 / `order:settle`。源码截至 v4.0.29 的商户权限最大 ID 为 22。若目标库有 ID/代码/元数据冲突，脚本拒绝，不能自动另取 ID。
- 新安装 DDL 的示例收银员有结账、没有退款；店长保留原有效结账和退款两项。实际新商户开通只创建空角色，不复制示例授权。
- `admin_role_permission` 没有授权来源。角色名、固定种子 ID、完整权限集合都不能证明是默认授权；来源不明角色需要有权配置者核定，或仅按已冻结的原有效能力选择 preserve-both，并明确它不能证明退款已获独立业务确认。`unchanged` 代表未迁移，旧 refund 将不能结账；不得将此租户宣称迁移合规。
- 执行 owner 冻结本批授权编辑，核定准确数据库及角色清单；先保存带哈希的快照/映射和回滚材料。仅在关闭流量的发布窗口切换后端、前端和权限，不与“refund 可结账”旧服务混跑。正式数据库执行需另有运行授权；本批隔离库演练由 QA owner 操作。
- 工具只执行只读快照或生成 SQL，不自动执行生成的写入；不上传数据、不传密码参数、不连接默认数据库。

## 可运行步骤

1. 在准确选定的数据库运行 `migrate-v4.0.30-order-settle.sql`，只有权限字典变化，现存角色 grant 不变。该脚本不包含 `USE`。字典冲突整次拒绝，正常重跑不重复添加。
2. 为已选定角色导出一致快照。MySQL defaults 文件由运行 owner 提供，需 0600，包含目标 host/port/user/password。`--roles` 每项是**商户主键:角色主键**，角色名只展示。

```sh
python3 docs/db/migrations/order-settle-v430.py snapshot \
  --mysql /absolute/path/to/mysql \
  --defaults-file /private/owner/mysql.cnf \
  --database approved_isolated_schema \
  --roles 1001:2001,1001:2002 \
  --out /private/owner/snapshot.json
```

快照读取选定角色全行、完整 grant、所有绑定用户的授权字段、这些用户的完整角色/门店绑定、两项字典及可用角色审计引用。用户口令、手机号不导出；登录时间等与授权无关字段不作为迁移漂移条件。`exportedAt`、角色主键和 SHA-256 固定本批输入。审计引用有无不自动决定来源，仍须核其原始事件。

3. 人工核定同一批精确映射，保存 JSON。所有冻结角色必须恰有一行；pending、缺行、空依据、重复新 grant ID 均拒绝。示例是文件格式，不是任何真实角色的授权结论：

```json
{
  "snapshotSha256": "由snapshot.json取得的完整sha256",
  "reviewedBy": "本批有权核定人员及记录编号",
  "grantTimestamp": "2026-12-03 18:00:00.000",
  "roles": [
    {"merchantId":1001,"roleId":2001,"mode":"preserve-both","settleGrantId":900001,"evidence":"冻结前refund已同时允许结账；本批保留两项原有效能力，见核定记录"},
    {"merchantId":1001,"roleId":2002,"mode":"settle-only","settleGrantId":900002,"evidence":"仅用于已证默认测试种子或具体角色撤退款核定记录"}
  ]
}
```

| mode | 本批效果与限制 |
|---|---|
| preserve-both | 仅冻结前有 refund、尚无 settle 的角色新增 settle，保留 refund |
| settle-only | 对上述角色新增 settle、精确删除原 refund grant；撤权须有该角色依据 |
| refund-only | 保留原 refund，不给 settle；精确决定其失去旧共用权限中的结账能力 |
| unchanged | 不改此角色；用于已有新权限或明确暂不迁移的对象，不声称拆分合规 |

本工具只迁移被冻结的旧共用权限持有人。后续新获得 refund 的角色不在原快照中，不会被重跑补得 settle；新能力授权使用正式账号权限流程。新 grant 主键由 owner 预留精确 ID，生成时和执行时都查冲突。

4. 生成 SQL 与前后态 JSON，并交运行 owner 审阅。

```sh
python3 docs/db/migrations/order-settle-v430.py render \
  --snapshot /private/owner/snapshot.json \
  --mapping /private/owner/mapping.json \
  --out /private/owner/apply.sql
```

输出 `apply.sql` 和 `apply.states.json`（前/后态、哈希、受影响用户）。审阅以原文件为准，不编辑生成 SQL；若要变更，重新核定快照/映射。生成 SQL 用短期命名存储过程，正常结束删除；出错可能保留该过程，运行 owner 核对后删除，不保留业务表或调度任务。

5. 在同一准确数据库执行生成 SQL。RC 事务依次锁商户父行→绑定用户→角色→关联和 grant→字典；验证完整授权投影。全批等于冻结前态才写入；全批等于预期后态则返回 `already-applied`；混合态、权限/绑定/版本漂移、主键冲突、表非 InnoDB 均回滚拒绝。映射中 preserve-both、settle-only、refund-only 角色的每个绑定用户只增加一次 `token_version` 和 `authorization_version`。用户必须重新登录；旧 token 不兼容放行新权限。
6. 重新只读导出并按 `apply.states.json` 对账，保存执行输出和新快照。验证受限收银登录→正常结账→退款拒绝、独立 refund-only 人员结账拒绝、旧 token 失效、异店拒绝、未选角色不变。

## 演练要求与恢复

隔离库至少执行：字典首跑/重跑/ID冲突；精确映射首跑/重跑（版本不再增加）；改一项原 grant、用户绑定或 token_version 后整批漂移拒绝；后续新授 refund 的未选角色不受重跑影响；缺映射在生成阶段拒绝。纯 Python 测试只证明生成器输入验证及前后态计算，不能替代 MySQL SQL、锁和事务实测。

`refund-only` 的 grant 集合虽然保持不变，结账能力随新代码关闭，因此同样增加授权版本并使旧 token 失效。共享多个变更角色的用户只增加一次。`unchanged` 不增加版本，代表该对象未在本批迁移。

失败在流量尚未开放时按本批已保存前态恢复，先核实际终态，不能盲重放。开放后不回滚到共用权限旧程序；使用明确前向修复，保留后续合法授权与审计。备份恢复脚本由获权运行 owner 按真实快照制定；本工具不假冒正式恢复操作。
