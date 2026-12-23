# 02 · 核心链路

> 四条主线的代码路径与设计要点。全部内容来自现有源码，不描述未实现的能力。

## 1) 下单：扫码入口 → 报价签名 → 幂等下单

```mermaid
sequenceDiagram
    participant U as 顾客（小程序）
    participant S as dining-saas
    participant D as MySQL
    U->>S: 扫码（桌码 qr_token / 店铺入口 token）
    S->>D: ShopEntryService 解析入口定位商户/门店/桌台
    U->>S: wx.login code → 统一 AppID 登录（stub 或 http 网关）
    S->>D: 建立/查询本商户会员身份（不跨商户合并）
    U->>S: 加购（加入购物车）
    S->>D: 生成报价：SettlementEngine 纯函数计算 + OrderQuoteProof 签名
    U->>S: 提交订单（Idempotency-Key + 签名报价）
    S->>S: IdempotentAspect 占位 → 校验报价签名与金额 → 落订单/支付单
    S->>D: 同事务写入提交凭证 idempotent_commit
    S-->>U: 订单号 + 支付参数
```

- 金额全部用 `long` **分**；`MoneyMath` 用 `Math.addExact` 防溢出、`BigInteger` 做比例向下取整。
- 优惠顺序固定：会员价 → 券（1 张）→ 付费卡（1 张）→ 积分（≤20%）→ 储值（先本金后赠金）→ 微信补差。
- 客户端传的 `merchantId` 不参与授权，租户由 JWT 与入口 token 决定。

## 2) 支付回调：8 步校验 + 单事务确认

```mermaid
flowchart TD
    A[微信支付回调 / 本地签名替身] --> B[1 落原始报文日志 wxpay_notify_log]
    B --> C[2 按高熵 notify_token 定位商户]
    C --> D[3 验签，含 ±300s 时间戳窗口]
    D --> E[4 AES-256-GCM 解密<br/>支持上一版 APIv3 密钥解密历史通知]
    E --> F[5 mchid / sub_mchid / appid 交叉校验]
    F --> G[6 金额逐分比对]
    G --> H[7 幂等：支付单状态 0→1 条件更新]
    H --> I[8 PayConfirmTxService 单事务确认<br/>订单销账 / 储值入账 / 开卡]
    I --> J{业务结果}
    J -->|成功| K[返回 200 ACK]
    J -->|订单已取消等冲突| L[生成补偿退款单<br/>由重试任务原路退回]
    G -->|金额/主体不符| M[记 FAIL 日志并 ACK 防无限重推]
```

- 支付路由（直连/服务商、`sub_mchid`、凭据）在支付单上做**不可变快照**，之后换配置仍按原路由回调/退款。
- 错误分支部分返回 200 是为了避免微信重推风暴，同时记 FAIL 日志——「金额不符接入异常工作台」属于已知改进项（见 [03-tradeoffs-and-limits.md](03-tradeoffs-and-limits.md)）。

## 3) 退款：原路原路由 + 三段式状态机

```mermaid
flowchart LR
    A[退款申请] --> B[审批：申请人与审批人必须不同账号]
    B --> C[按原支付事实锁定<br/>通道、路由与凭据]
    C --> D[事务一：落退款单<br/>CREATED]
    D --> E[外呼微信退款受理<br/>不包进数据库事务]
    E -->|明确受理| F[事务二：记录受理事实]
    E -->|结果未知| G[保持 SEND_UNKNOWN<br/>只查原单，不换配置重发]
    F --> H[退款回调验签解密 → COMPLETED]
    G --> H
```

- 外部调用刻意不放进长事务；靠状态机 + 查询原单兜底，避免「超时重发导致重复退款」。
- 储值退款按 FIFO 拆段账本（`stored_refund_segment`），本金/赠金分别退回。

## 4) 店铺装修：草稿 → 预览 → 发布 → 顾客端渲染

```mermaid
flowchart LR
    A[商户后台：选模板/拖拽 12 列布局<br/>主题色/内容/商品] --> B[保存草稿<br/>shop_design_revision]
    B --> C[顾客视角预览]
    C -->|版本并发检查通过| D[发布：生成已发布版本]
    D --> E[小程序读取已发布配置渲染首页]
    E --> F[顾客进入点餐]
```

- 草稿与线上版本分离；发布带版本冲突检查与幂等回执；越店商品会被拒绝。
- 顾客端消费同一份已发布配置，不需要为每个商户单独提审小程序。

## 关键文件

| 链路 | 文件 |
|---|---|
| 多租户与鉴权 | `config/MybatisPlusConfig.java`、`security/AuthInterceptor.java`、`security/ShopScopeResolver.java` |
| 下单与结算 | `module/order/service/OrderService.java`、`module/order/engine/SettlementEngine.java` |
| 支付回调 | `module/pay/service/WxpayNotifyService.java`、`PayConfirmTxService.java` |
| 幂等 | `idempotent/IdempotentAspect.java` |
| 退款 | `module/order/service/RefundService.java` |
| 装修 | `module/decoration/`、`dining-admin/src/pages/design/` |
| 统一入口 | `module/mini/service/ShopEntryService.java` |
