# 当前用例索引

完整业务验收按 F01–19 子需求，当前新增重点为 F03 AC01/03/06/08、F05 AC01/a与AC02/a、F06 AC04/a–c、F11 AC07/c与AC10/a、F12 AC06/a–d与AC08/b、F19 SP01–08。

用例执行前固定两商户/两门店及本人/他人身份，保存数据前态和版本；正常与负向覆盖见[测试计划](test-plan.md)。用例存在不代表已执行，实际结果只见[验收记录](acceptance-report.md)。


| 本轮用例组 | 执行定位 | 观察 |
|---|---|---|
| ID01–06 | UnifiedShopEntryTest | 平台应用、随机入口、跨商户及失效范围 |
| ID07–14 | test-unified-entry.mjs内部8断言 | 无默认店、解析、代次、晚登录、最近使用清场、分享不泄露桌码 |
| PAY/DECOR-P01–09 | UnifiedPlatformProtocolTest | 本地真实请求/响应签名、双子商户、原退款、路由/字段/URL/几何负向 |
| STATE01–10 | UnifiedPlatformStateTest | 加密隔离、版本、未知结果、完成与权限分离、撤权、回执、发布、官方EDITTING |
| DB01–06 | UnifiedPlatformMysqlTest | 实际SQL、FOR SHARE、唯一归属竞争、迟到状态、并发保存、发布与商品撤销 |
| ROUTE | BizConfigurationRouteRepairTest新增用例 | 实际JWT/拦截器/AOP：SET员工按权限访问装修，待开通商户访问进件 |
| UI01 | ui/requests.json及截图 | 模板、拖拽、尺寸、保存/预览/发布、资料草稿；控制API范围 |
| MINI01 | mini-direct-entry.jpg | 微信开发者工具直接打开扫码提示；没有真实登录/支付声明 |

每条方法名、失败/成功原始结果和时间在[验证报告](acceptance-report.md)指向的Surefire或Node日志中，可按代码方法直接追溯。独立业务验收用例仍需真实环境执行，不以此表机械代替完整F01–19矩阵。
