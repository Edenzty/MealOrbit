# 支付宝沙箱平台付款与退款验收

2026-12-02。本次使用本人沙箱应用、本人输入的沙箱买家凭据和虚拟余额，未使用生产支付。付款由本人在电脑收银台完成；服务端独立查询与验签后确认，不信任页面 URL 中的 SUCCESS。

## 结果

| 检查项 | 实际结果 |
|---|---|
| 订单 | ORD-2fc460c1af9042d3，牛肉饭安心套餐，3200 分 |
| 付款确认 | 官方 SDK 调用支付宝查询；验签、商户订单号、平台交易号及金额校验通过，UNPAID → PAID |
| 重复付款查询 | replayed=true，付款确认事件只有 1 条 |
| 全额退款 | 官方 SDK 调用支付宝沙箱退款，校验已验签响应的订单号、退款请求号与 3200 分金额，返回 SUCCEEDED |
| 退款状态 | PAID → REFUND_PENDING → REJECTED；REJECTED 为本项目的商家拒单且退款完成状态 |
| 重复退款 | 使用相同订单和固定退款请求号，含再次点击退款的重复提交，返回 replayed=true；退款记录和确认事件各 1 条 |
| 库存 | N01 与 N03 各有 -1 下单流水、+1 沙箱退款流水；各返还一次，订单净库存变化为 0，北店全部库存对账差异为 0 |
| 消息 | 该订单创建、支付确认、退款确认的 Outbox 均 SENT；真实 RabbitMQ 消费通知各出现一次 |

脱敏数据：[alipay-platform-acceptance.json](alipay-platform-acceptance.json)。可视报告：[alipay-platform-acceptance.html](alipay-platform-acceptance.html)。完整本地业务结果留在忽略目录 `.runtime/alipay/acceptance-ORD-2fc460c1af9042d3.json` 与 `paid-order-lifecycle.json`；密钥、买家凭据和签名收银台链接不进入源码包。

## 复核命令

~~~powershell
python scripts/accept-sandbox.py verify-paid --confirm-sandbox --order-id ORD-2fc460c1af9042d3
python scripts/accept-sandbox.py refund --confirm-sandbox --order-id ORD-2fc460c1af9042d3
python scripts/accept-sandbox.py verify-refund --confirm-sandbox --order-id ORD-2fc460c1af9042d3
~~~

以上按付款后、退款前的顺序执行；本次订单已经完成退款，不应把全额退款后的平台交易关闭状态误判为“从未付款”。`--order-id` 针对已有顾客订单单独保存历史，不覆盖早先 1 分测试订单。未指定参数的原 1 分准备流程仍保留。

## 验收范围

本次线上流程使用独立 H2 文件库、8795 端口、真实本机 RabbitMQ 和支付宝沙箱。8793 的主 MySQL 演示继续使用模拟支付，不能把两种数据库的运行结果混为一套平台全链路测试。

真实平台正常付款、主动查询、即时退款、重复请求及消息/库存链路已通过。本次退款接口直接成功返回，退款结果未知后的平台查询恢复分支没有人为制造真实服务故障，其边界另有离线测试。生产商户、异步通知公网接入和过期订单迟到付款的自动补偿不在本次通过范围。

Java 57 项、MySQL/缓存 16 项、RabbitMQ 6 项测试结果沿用此前通过记录，本次平台交易单独记录，不增加自动化测试数量。没有新增付费模型请求，没有上传 GitHub。
