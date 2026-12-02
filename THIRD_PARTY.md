# 开源来源与新增范围

上游 [guchengwuyue/yshop-drink](https://github.com/guchengwuyue/yshop-drink)，固定提交 2e9455a7975e2db0c9792b74590425b9b02d3416。保留上游 LICENSE 与 licenses/YSHOP-MIT.txt。

上游既有商品、订单、会员、多门店和 Vue 后台属于原作者。实际修改的是原取消服务与 mapper，并增加五项针对性 Mockito 测试，补丁和摘要清单保留。

order-service 为新增独立 Java 应用。v0.2 用 H2 验证订单可靠性，v0.3 增加完整顾客与商家流程、MySQL、缓存、WebSocket、台账与 XLSX。新增应用已在 MySQL 验证，不代表原 yshop 全套 MySQL/Redis/Vue 已联调。

依赖通过 Maven 获取：Spring Boot/Security/Data Redis、MySQL Connector/J、H2、Apache POI、JUnit，遵守各自许可。MySQL Community 和 Microsoft Garnet 位于本机 .tools，未随源码包重新发布。Garnet 为 Redis 协议兼容服务，不称为原生 Redis。Google Java Format 从 Google 官方 GitHub 发布页获取，用于格式整理。

项目由 Codex 辅助开发，用户需验收和掌握后准确描述参与。发布内容保留原作者署名、MIT 许可副本、补丁和新增实现边界。

## external-v1 外部组件

新增 Spring AMQP/RabbitTemplate（Spring 官方）、RabbitMQ 4.4.1（MPL-2.0）、Erlang/OTP 27.3.4.20（Apache-2.0）、支付宝官方 Java SDK 4.40.1097.ALL 与 ZXing core 3.5.3（Apache-2.0）。签名、AMQP 协议和二维码算法由这些库提供，不宣称为本项目发明。RabbitMQ/Erlang 便携发行包在工作区 .tools，仅用于本机，不随源码包分发；保留各发行包许可。支付响应测试使用临时生成的测试密钥和本地HTTP服务，不是平台账号。
