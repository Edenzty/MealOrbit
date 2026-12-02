# v0.3 验证记录

核查日期：2026-12-02。新增应用与原 yshop 补丁分别记录。新增[支付宝平台实际付款与退款验收](external/ALIPAY_PLATFORM_ACCEPTANCE.md)。

## 最终构建

mvn package 成功，生成 order-service/target/order-service-0.3.0.jar。

| 测试组 | 数量 | 失败 / 错误 / 跳过 |
|---|---:|---|
| OrderServiceTest：订单核心、并发、回滚、事件重投 | 20 | 0 / 0 / 0 |
| CommerceTest：顾客与商家完整业务、权限、地址、退款与报表 | 15 | 0 / 0 / 0 |
| NoticeSocketTest：真实 HTTP/WS、隔离、回滚无推送、失效票据 | 3 | 0 / 0 / 0 |
| NoticeAuthorizationTest：连接激活时复核权限与待授权连接不推送 | 2 | 0 / 0 / 0 |
| SandboxPaymentsTest：离线沙箱状态与API边界 | 10 | 0 / 0 / 0 |
| AlipayGatewayContractTest：官方SDK适配契约 | 4 | 0 / 0 / 0 |
| AlipaySignatureTransportTest：真实SDK与本地HTTP签名响应 | 3 | 0 / 0 / 0 |
| MySqlCommerceIT：专用 MySQL 库与真实缓存 | 16 | 0 / 0 / 0 |
| RabbitMqIT：实际RabbitMQ往返、确认、重投和死信 | 6 | 0 / 0 / 0 |

原基础四组 40 项加沙箱和签名 17 项，默认共 57 项。另有真实 RabbitMQ 6 项；MySQL 组包含前述 15 项业务的跨库重跑和 1 项缓存专项，不能简单相加作为独立业务场景数量。MySQL 专项需显式启动，不在默认 H2 构建中悄悄跳过或假通过。实际支付宝平台交易单独记录，不增加这里的自动测试数量。

本轮审查新增两项确定性授权测试，修复前均失败：握手通过后、连接启用前停用员工仍可能发出 READY，且待授权连接可提前收到广播。修复将会话登记、数据库复核与激活状态分开，未通过复核的会话不能接收通知；完整构建及 MySQL 重跑均通过。

MySQL Community 8.4.13.1 与 Microsoft Garnet v2.2.14（Redis 协议兼容）实际运行在本机回环地址。缓存首次 miss、再次 hit、改价切换版本以及结算重新核价均通过验证。没有把 Garnet 说成原生 Redis。

## 页面与运行验收

通过实际浏览器操作完成：

1. north 登录商家工作台，WebSocket 连接成功。
2. alice 点牛肉饭安心套餐，总价 ¥34，使用虚构示例地址与备注。
3. 勾选“提交成功后丢失响应”，页面保留原请求；核查后只有一单，库存只扣一次。
4. 顾客模拟支付、催单，商家收到实时通知。
5. 商家接单并配送，顾客确认收货，状态变为 COMPLETED。
6. N01 与 N03 各扣一份，库存台账无差异。
7. N05 在页面改价成功，营业报表显示订单、收款和完成情况。

最终应用重启后，只读 check-live.py 再验证：运行版本、公开页面和脚本、实际 MySQL 与缓存、库存台账、已完成订单持久化、HTTP XLSX 下载与公式，全部通过。

浏览器下载事件等待未完成，不将其算作浏览器下载验收；文件下载接口已通过 HTTP 实取和 XLSX 内容核对。示例文件见 [example-report.xlsx](v3/example-report.xlsx)。

摘要及九组原始测试文本保存在 [v3/verification-summary.json](v3/verification-summary.json) 与同目录。

## 原 yshop 的独立证据

固定提交 2e9455a7975e2db0c9792b74590425b9b02d3416。此前原订单模块及依赖共 38 个 Maven 模块编译通过；TakeawayCancellationTest 的 5 项 Mockito 测试通过。本轮未修改这些文件，也未重复运行原系统测试。

实际补丁：活动订单行加锁，在库存与优惠券回退前复核当前状态和归属，检查删除影响行数；补丁和原/修改后 SHA-256 清单保留。Mockito 不等同于原 yshop/MySQL 并发集成，原系统 Vue 与支付全套联调仍未运行。

## 范围

- 主 MySQL 演示的默认支付/退款仍为模拟；独立 H2 沙箱已完成支付宝官方平台实际付款、查询与全额退款，重复请求不重复返库。Outbox 已有真实 RabbitMQ 专项及本次支付/退款通知验收，不接生产商户。
- 本地账号与 H5，不接微信授权和小程序。
- 定时自动完成配送是演示规则，不使用真实骑手回执。
- 并发测试验证业务不变量，不代表已测线上吞吐量或生产可用性。
- 外卖业务不调用付费模型；最新发布复核见 [2026-12-02 检查](release/RELEASE_CHECK.md)。
