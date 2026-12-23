# 当前接口契约

[路由快照](接口路由.generated.md)由当前 Controller 生成，共312条直接方法/路径。源码映射不代表全链运行验收。

| 接口 | 当前行为 |
|---|---|
| `POST /mini/auth/login` | code/channel/entryToken 与 X-AppId；服务端入口定位商户，AppID只核平台应用；无入口拒绝默认商户登录 |
| `POST /mini/auth/refresh` | 从签名刷新凭证恢复原租户，再核应用/身份/版本，不借刷新切商户 |
| `POST /admin/shop/{shopId}/entry` | `home:config`＋当前门店范围，签发或复用随机店铺入口与平台小程序页面路径 |
| `POST /admin/shop/{shopId}/entry/rotate` | 同权限，轮换入口使旧店铺token失效；不修改桌码 |
| `GET/PUT /admin/pay/onboarding` | `pay:config`＋普通ADMIN；读取/版本保存加密进件资料；代操作身份禁止 |
| `POST /admin/pay/onboarding/media` | base64 JPG/PNG材料，服务端上传与验签；media_id按商户登记 |
| `POST /admin/pay/onboarding/submit` | expectedVersion，先持久化SUBMITTING与固定business_code再请求微信；未知结果只查原编号 |
| `POST /admin/pay/onboarding/refresh` | 以原凭据查询、验签；核申请号/起始版本/官方签约URL；平台核验产品权限后建立不可变路由 |
| `GET/PUT /admin/shop-design` | `home:config`＋shopId范围；保存含expectedVersion、requestId、design |
| `POST /admin/shop-design/preview` | 验证允许的主题与12列几何配置；回填本店可售单品，报告invalidRefs |
| `POST /admin/shop-design/publish` | expectedVersion＋requestId；同事务写线上版本、历史修订与回执 |
| `GET /admin/shop-design/requests/{id}` | operation为DECOR_SAVE/DECOR_PUBLISH；原操作者、租户及当前门店权限下查回执 |
| `GET /mini/home/design` | 已认证当前租户的可用shopId；只读发布版本，重新过滤已下架/越店商品 |
| 支付/回调/查单/退款 | PARTNER走原服务商/子商户快照；旧NULL/DIRECT保留直连解释与主体核对 |

结果沿用 Result envelope；业务Long ID按字符串传输。装修请求范围为门店，收款申请范围为商户；敏感明文只向拥有pay:config的本人ADMIN展示用于编辑，凭据不回显。进件目前支持企业/个体工商户、法人担任管理员、身份证；其他证件和授权经办人不在本入口支持范围。

编辑器内模板、主题及草稿恢复在客户端；服务器对布局和商品独立验证。收款提交不因网络超时生成新申请编号。微信签约完成与产品准入是不同状态，商户不能从接口写sub_mchid或平台密钥。
