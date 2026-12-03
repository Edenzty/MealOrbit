# 代码导览

## 1. 顾客结算

CommerceController.checkout → CustomerService.checkout → OrderService.createQuoted。

确定顾客身份 → 锁该顾客该门店餐袋 → 查询请求回执 → 核对餐袋、地址版本和营业状态 → 数据库核价 → 套餐与单点聚合成 SKU → 排序锁库存并条件扣减 → 写订单、明细、流水、事件和 Outbox → 复核门店菜单版本 → 保存地址商品快照、清空餐袋、保存回执 → 一起提交 → 通知。

响应丢失不等于失败。前端必须用同一个请求键和原参数核查，不能重建购物车后再生成新请求。

套餐 B01 含一份 N01 和一份 N03。购买一份 B01 和一份 N01 时，库存扣减两份 N01 和一份 N03。订单金额为套餐价、单品价和配送费之和。

## 2. 拒单与模拟退款

ManagementService.reject：锁订单 → 当前门店、已有退款、版本、PAID 状态检查 → 更新 REJECTED → 返库存并记流水 → 写一次模拟退款与审计 → 提交后通知。

本版只允许未接单的已付款订单拒单，制作中不能走该分支；未付款取消使用另一条流程。

重复拒单时返回已有退款记录对应的事件，库存只返还一次。

## 3. 缓存与通知

CatalogService / CatalogCache：数据库中的 catalog_version 构成缓存键；修改菜单和版本提升同事务。旧缓存等 TTL 回收，结算始终重新读取数据库。

NoticeHub / SocketConfig：一次性短期票据的门店来自账号，不能由浏览器指定。停用员工的未使用票据失效；事务回滚不能推送成功事件。WebSocket 是提醒，持久事件和订单状态是核查依据。

## 文件职责

| 文件 | 负责 |
|---|---|
| SecurityConfig / AccountUser | 账号、角色、回环与同源写边界 |
| CommerceController | API 参数校验和顾客/商家入口 |
| CustomerService | 餐袋、地址、结算、历史、催单与再来一单 |
| CatalogService / CatalogCache | 可售性、套餐组成与缓存 |
| OrderService | 库存、回执、支付事件、状态、取消、Outbox |
| ManagementService | 商家管理、拒单、库存台账与审计 |
| ReportService | 明确定义的统计与 XLSX |
| NoticeHub / SocketConfig | WebSocket 票据和提交后推送 |
| OrderJobs | 过期订单和演示配送超时 |
| CommerceTest / MySqlCommerceIT | 同一业务场景的 H2 与 MySQL 验证 |
| NoticeSocketTest | 实际 HTTP/WS、门店隔离、回滚、失效票据 |
| NoticeAuthorizationTest | 握手后的账号停用、连接未激活时不广播 |
| OrderServiceTest | 并发、幂等、回滚和重投 |
