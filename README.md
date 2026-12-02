# 饭点引力 · 多门店外卖与订单可靠性平台

Java 17 / Spring Boot 3.3.13 / MySQL / Spring Security / Redis 协议缓存 / WebSocket / Apache POI。

顾客从菜品或套餐加入购物车、选择地址、提交订单和模拟支付；商家接单、配送、拒单退款并查看营业报表。套餐库存、请求重试、订单状态和库存流水使用同一套订单事务。

## 本机打开

双击根目录 **start-demo.cmd**，然后访问：

- 商家工作台：http://127.0.0.1:8793/
- 顾客点餐端：http://127.0.0.1:8793/customer.html
- 订单故障演练台：http://127.0.0.1:8793/lab.html

| 账号 | 角色 | 用途 |
|---|---|---|
| north / south | 北店 / 南店店长 | 各自门店经营与管理 |
| staff | 北店店员 | 接单、配送、拒单及查询 |
| viewer | 北店只读 | 查询订单、统计与库存 |
| alice / bob | 顾客 | 点餐、地址、支付、催单、收货 |

演示密码统一为 **TakeawayDemo!2026**。密码只在浏览器内存中使用，刷新后重新登录。所有地址和交易均为本地演示数据。

当前 v0.3 使用独立 MySQL 数据库；旧 8792 地址仍为 v0.2，H2 数据保留。当前完整应用为 **8793**。InsightAgent 继续独立运行，没有 Agent 或付费模型请求参与外卖下单。

## 已实现

| 模块 | 能力 |
|---|---|
| 顾客点餐 | 分类、菜品、套餐、可售量、按门店保存的购物车、地址簿、默认地址、备注、配送费与起送价 |
| 交易闭环 | 服务端核价、结算与清空餐袋同事务、模拟支付、接单制作、配送、收货、未付款取消、拒单模拟退款 |
| 历史订单 | 分页、地址与商品快照、按当前价格再来一单、催单去重与间隔限制 |
| 商家管理 | 分类启停、菜品价格/上下架、套餐组成、补货与报损、员工角色与启停、门店营业状态 |
| 运营 | 营业趋势、销量 Top10、收款/退款/净额、POI XLSX 导出、管理操作审计 |
| 实时通知 | 门店隔离的 WebSocket；短期一次性票据；事务提交后推送；持久事件可补查 |
| 可靠性 | 请求键绑定参数摘要、结果未知时保留原请求、固定顺序锁库存、套餐合并扣减、事务回滚、版本状态机、一次返还 |
| 库存台账 | 期初、补货/报损、下单、取消/拒单均记流水，核对流水结余与库存 |
| 缓存与任务 | 版本化菜单缓存、TTL、异常回退数据库；结算读取数据库；定时关闭过期订单 |
| 故障演练 | Outbox 与业务同事务；模拟确认丢失后的重投与消费去重；CSV 导出 |

默认支付、退款保留本地模拟；支付宝官方沙箱 SDK 已完成一笔 ¥32.00 实际沙箱付款、验签查询及全额退款，重复请求不重复退款或返库，见[平台验收报告](docs/external/ALIPAY_PLATFORM_ACCEPTANCE.md)。Outbox 已接入真实 RabbitMQ，保留旧模拟模式用于对照。Windows 实际运行 **Microsoft Garnet（Redis 协议兼容）**，使用标准 Spring Redis 客户端。未接微信授权/支付、小程序、真实骑手配送或生产压测。

## 构建与测试

本机便携工具位于工作区 .tools，没有修改全局 Java，也没有安装 Windows 系统服务。Python 3.11 仅用于启动依赖和 Java 进程，所有外卖业务由 Java 实现。

~~~powershell
Set-Location -LiteralPath 'D:\personal development\takeaway-lab'
.\build.cmd
python .\scripts\run-local.py --review --port 8793
python .\scripts\run-local.py --test-mysql
# 不启动 MySQL 的便携 H2 模式，另端口和数据文件
python .\scripts\run-local.py --profile h2 --port 8794
~~~

新电脑安装 JDK 17、Maven 后可在 order-service 执行 mvn package。H2 直接运行：
java -Duser.timezone=UTC -jar target/order-service-0.3.0.jar --server.port=8794。

MySQL 使用 mysql profile，配置 TAKEAWAY_DB_URL、TAKEAWAY_DB_USER、TAKEAWAY_DB_PASSWORD 和 Spring Redis 连接参数。本机 MySQL 为 127.0.0.1:13316，缓存为 127.0.0.1:6388。凭据、数据和日志位于被忽略的 .runtime，请勿上传。takeaway_v3_review 是演示库，takeaway_v3_test 是专用测试库。

当前验证：**默认测试共 57 项通过，MySQL＋Redis 协议缓存共 16 项、真实 RabbitMQ 专项 6 项通过**；其中 MySQL 组含 15 项业务跨库重跑和 1 项缓存专项，不能把三组数量相加宣传为独立业务场景。

## 阅读与验收

- [完整验收步骤](docs/ACCEPTANCE.md)
- [与苍穹外卖的功能对照](docs/FEATURE_MATRIX.md)
- [代码地图与面试讲解](docs/PROJECT_MAP.md)
- [验证记录](docs/VERIFICATION.md)

## 开源来源与实际新增

参考 [yshop-drink](https://github.com/guchengwuyue/yshop-drink)，固定提交 2e9455a7975e2db0c9792b74590425b9b02d3416，保留原作者和 MIT LICENSE。

1. **原仓库取消流程补丁**：加锁后复核状态和归属，检查删除影响行数。原订单模块新增 5 个 Mockito 测试通过，原模块及依赖 38 个模块编译通过。
2. **新增独立 Java 应用**：order-service 的顾客与商家流程、运营页面、可靠性实现和自有 MySQL/H2 表结构。

不能把原 yshop 的全量业务算作新增，也不把新增应用的 MySQL 验证当作原系统全套联调。补丁在 patches/yshop-cancellation.patch，出处见 [THIRD_PARTY.md](THIRD_PARTY.md)。

项目由 Codex 辅助开发。源码包含应用、测试、生成图片、验收报告与上游取消流程补丁；本机数据、便携工具、支付密钥和运行日志不随源码发布。

[2026-12-02 发布前复核](docs/release/RELEASE_CHECK.md)记录品牌更新后的 10 项隔离 HTTP 验收，以及历史外部平台验收的范围。

## 简历与来源核查

[本轮项目核查](docs/AUDIT_20261201.md)记录完成度、已知开源来源、应用层贡献、补充测试与尚未验收的部分。

## 外部组件与支付沙箱

[接入状态、验收页面和支付宝开通配置步骤](docs/EXTERNAL_ACCEPTANCE.md)。主演示页：http://127.0.0.1:8793/integrations.html ，独立沙箱页：http://127.0.0.1:8795/customer.html 。RabbitMQ 与支付宝沙箱支付、退款已实际验收；沙箱使用虚拟余额，尚不代表生产商户上线。

最近修复：[沙箱支付页面接线与57项回归](docs/external/PAYMENT_UI_FIX.md)。

## 饭点引力品牌改版

原名餐序，现为“饭点引力 / MEAL ORBIT”。[品牌设计、素材清单与UI验收记录](docs/brand/REBRAND.md)。顾客端、商家端、菜品和套餐均已接入对应的本地生成示意图。
