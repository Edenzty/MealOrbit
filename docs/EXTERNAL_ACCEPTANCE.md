# RabbitMQ 与支付宝沙箱接入、验收

2026-12-02，external-v1。RabbitMQ 已有真实本机代理验证；支付宝沙箱已完成实际买家付款、官方 SDK 验签查询与 ¥32.00 全额退款，重复付款查询与退款不重复入账、返库，见[本次平台验收](external/ALIPAY_PLATFORM_ACCEPTANCE.md)。沙箱运行于独立 H2 文件库，主 MySQL 演示继续使用模拟支付，没有用模拟结果冒充平台交易。

## 1. 打开验收页

本机安装的便携组件位于工作区 `.tools`，不安装 Windows 系统服务。先运行：

```powershell
Set-Location -LiteralPath 'D:\personal development\takeaway-lab'
python scripts/run-local.py --review --rabbitmq --port 8793
```

访问 `http://127.0.0.1:8793/integrations.html`。普通演示可继续使用支付模拟；支付宝沙箱必须另外带 `--sandbox` 启用，且提供沙箱凭据。

消息部分使用 north / TakeawayDemo!2026 读取通知投影。下单生成事件后，Outbox 记录先落数据库，后台线程投递实际 RabbitMQ，收到 publisher confirm 后标记 SENT；消费者将接收回执和通知投影一起提交，之后才 basic.ack。SENT 表示代理确认，不代表消费完成。

## 2. RabbitMQ 实测范围

RabbitMQ 4.4.1、Erlang/OTP 27.3.4.20，均使用官方 GitHub 发布包并核对 release SHA-256。AMQP 仅监听 127.0.0.1:5678，管理接口 127.0.0.1:15678；用户与随机密码在被忽略的 `.runtime/broker-secrets.json`，不要提交。

实际消息路径：数据库 Outbox → 持久消息 → durable exchange / quorum queue → 消费者数据库事务 → manual ack。消费者重投通过唯一 event_id 去重；消息正文必须匹配持久 Outbox，不能借同一编号替换内容。连续处理失败受 broker delivery-limit=5 限制，超限和坏消息进入死信队列。单节点是本地验收配置，不宣传高可用集群。

```powershell
python scripts/run-local.py --test-rabbit
```

六项专项：真实往返与重复消息、消费者提交后确认丢失、代理接收后发布方结果未知、无法路由不标记 SENT、坏 JSON 死信、连续失败超过限额死信。确认丢失采用明确的故障注入，实际消息通过 AMQP；不是杀进程压测。

RabbitMQ 4.3 起，basic.nack(requeue=true) 不增加 quorum delivery-count；一般处理失败须用 basic.reject(requeue=true) 才能触发本配置的上限。本轮专项测试发现该区别后已修正。依据：[官方 quorum 文档](https://www.rabbitmq.com/docs/quorum-queues)、[发布与消费确认](https://www.rabbitmq.com/docs/confirms)。

## 3. 开通支付宝沙箱

1. 本人登录[支付宝开放平台](https://open.alipay.com/)，进入控制台的开发工具 / 沙箱，找到沙箱应用。平台页面路径可能调整，以“沙箱应用”为准。
2. 记录**沙箱 APPID**，使用官方密钥工具生成 RSA2 应用密钥对；保存应用私钥，将对应应用公钥配置到沙箱应用。
3. 从该沙箱应用取得**支付宝公钥**。它与“应用公钥”用途不同：应用私钥签请求，支付宝公钥验响应。
4. 从沙箱工具取得沙箱买家账号及客户端。当前官方说明提供 Android 沙箱客户端；它使用沙箱账号和虚拟余额，不使用普通支付宝资金。

官方依据：[沙箱快速接入说明](https://open.alipay.com/paymentServicer/paymentProvider.htm)、[官方 Java SDK](https://github.com/alipay/alipay-sdk-java-all)、[沙箱客户端说明](https://github.com/AlipayDocs/open-docs/blob/main/support/支付宝小程序/常用工具/沙箱环境中如何联调小程序.md)。

本项目固定网关 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`，没有生产网关切换选项。当前支付宝官方接口示例也使用此沙箱地址；平台以后更改地址时先核对官方文档再修改。[官方示例](https://aipay.alipay.com/article/6441)

## 4. 本机配置凭据

本机也支持项目私有配置：把 APPID 放入 `.runtime/alipay/config.json` 的 `ALIPAY_APP_ID`，把现有应用私钥保存为同目录 `app-private.pem`，支付宝公钥保存为 `alipay-public.pem`，启动器在沙箱模式自动读取。目录被忽略，不随源码包上传。可用 `python scripts/run-local.py --check-sandbox-config` 只检查配置存在情况，不调用平台、不打印密钥。已配置的密钥环境变量和文件路径仍优先于这两个默认文件。

支持三个环境变量 `ALIPAY_APP_ID`、`ALIPAY_PRIVATE_KEY`、`ALIPAY_PUBLIC_KEY`。为避免把长私钥放进命令历史，也可以把两份密钥存为本地文件，再设置路径：

```powershell
# 先自行将真实沙箱密钥放入下述文件，不要填示例或生产密钥。
# app-private.pem：应用私钥；alipay-public.pem：平台的支付宝公钥。
$sandboxKeyDirectory='D:\personal development\takeaway-lab\.runtime\alipay'
New-Item -ItemType Directory -Force -Path $sandboxKeyDirectory
# 用本机编辑器写入两份密钥；不要发到聊天，不要提交 GitHub。
[Environment]::SetEnvironmentVariable('ALIPAY_APP_ID', '填写你的沙箱APPID', 'User')
[Environment]::SetEnvironmentVariable('ALIPAY_PRIVATE_KEY_FILE', "$sandboxKeyDirectory\app-private.pem", 'User')
[Environment]::SetEnvironmentVariable('ALIPAY_PUBLIC_KEY_FILE', "$sandboxKeyDirectory\alipay-public.pem", 'User')
```

SDK 使用 RSA2 和 UTF-8。若旧的 `ALIPAY_PRIVATE_KEY` / `ALIPAY_PUBLIC_KEY` 仍存在，它们优先于 FILE 变量，需自行清除过期值。启动器只读取指定变量，不打印内容。

当前 8793 的演示服务可保留，另开独立 H2 沙箱库与端口进行平台验收：

```powershell
python scripts/run-local.py --profile h2 --sandbox --rabbitmq --port 8795
```

访问 `http://127.0.0.1:8795/integrations.html`。支付状态应显示 mode=alipay-sandbox 且 sandbox_configured=true。缺少凭据时返回明确 503，不退回模拟成功。H2 模式独立于原 MySQL 演示库；该端口的消息命名空间也应独立，启动器会按数据库与端口区分。

## 5. 平台验收步骤

1. 在该端口顾客端用 alice 下一个未支付订单，记录 order_id。
2. 验收页以 alice 读取自己的订单，生成沙箱二维码。金额由数据库订单取得，浏览器不能自行设置。
3. 普通支付宝不能用于扫描沙箱付款码；扫码需要沙箱支付宝客户端。推荐选择“生成电脑网页付款入口”，在电脑收银台选择账号方式，使用沙箱账号页中的买家账号及页面要求的登录/支付密码。本地点餐账号 alice 不是支付宝买家。订单自创建起 15 分钟有效，超时后重新下单，不反复扫描旧码。二维码与网页两种入口任选其一，切换支付产品时新建订单。网页签名使用官方 SDK 的 alipay.trade.page.pay；浏览器是否跳转或回传 paid=true 都不能作为付款依据。参见[官方沙箱支付注意事项](https://developer.alibaba.com/docs/doc.htm?articleId=105899&docType=1&treeId=270)。
4. 点击“向平台查询支付结果”。服务端调用 alipay.trade.query，核对签名、商户订单号、平台交易号、金额及 TRADE_SUCCESS / TRADE_FINISHED，再写支付记录和 PAID。重复查询只保留一条支付记录。
5. 切 north，申请拒单退款。调用 alipay.trade.refund，out_request_no 固定绑定该订单；请求超时保留 UNKNOWN 和 REFUND_PENDING，不先返库存。
6. 退款结果未知时点击“查询已有退款”，调用 alipay.trade.fastpay.refund.query；已在本地确认成功的退款直接返回已保存结果。平台确认后才写退款记录、返库并完成 REJECTED；重复请求不能再次返库。
7. 核对平台沙箱账单、本地支付/退款记录、订单事件和库存台账。保留脱敏的真实平台结果后，才能把“沙箱平台已验收”改为通过。

本地通过主动查询完成确认，不需要暴露本机回调端口。过期或已取消订单若收到平台已支付的查询结果，进入 REVIEW_REQUIRED，不擅自重新占库存；这类支付需要人工处置，不宣称已实现全部支付对账与自动补偿。

## 6. 测试的边界

默认构建覆盖支付状态、金额/归属、超时原编号重试、退款未知后查询、一次返库、模拟入口不能绕过、迟到支付复核、二维码归属及浏览器伪造结果。另用官方 SDK 对本地 HTTP 签名响应测试桩进行 RSA2 请求签名与响应篡改拒绝验证。

上述自动化测试不联系支付宝平台。另有第 5 节流程的真实沙箱验收：本人完成网页买家付款，服务端通过实际平台查询确认，并成功全额退款，原始业务结果及脱敏报告另存，不计入 57 项自动化测试数量。
