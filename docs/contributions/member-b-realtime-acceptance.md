# 成员 B 实时选退课综合验收

2026-12-11 在一台 Windows 主机上，从 `535d02c` 的隔离源码副本构建 enrollment-service 并启动随机 HTTP 端口。副本包含本次零学分 Lua 修复、Kafka 消费位点配置和验收测试。JDK 21.0.13.1、WSL Redis 7.0.15、Apache Kafka 4.4.0（KRaft 单节点）和 MySQL 8.0.46 使用临时端口和新建数据。主主题及 DLT 各一分区，消费线程数为 1。应用经 Flyway 建表，测试使用专用合成账号、临时签名密钥和实际 HTTP 请求。

## T14、T15、T16 的结果

Maven 执行 `RealtimeStackIntegrationTest` 的五项用例，5 项通过，失败、异常和跳过均为 0。测试核对 HTTP 回执、Redis 余量、MySQL 占用和有效选课数，并要求已完成事件的 `redis_synced` 为真。[验收用例](../../services/enrollment-service/src/test/java/com/dhu/courseselection/enrollment/realtime/events/RealtimeStackIntegrationTest.java)

| 场景 | 已观察的结果 |
|---|---|
| SECOND 直接释放与候补 | 首人获得最后一席，重放返回相同请求 ID。第二人收到满额，加入候补后查询到候补资格，取消后数据库候补记录归零。首人退课后余量立即为 1，数据库没有产生延迟释放记录。第二人随后获得该席。 |
| ADJUST 延迟释放 | 退课确认后，有效选课为 0，占用仍为 1，Redis 余量为 0。到期前另一人申请返回满额。到达配置的释放时间后，MySQL 和 Redis 的释放标记完成，余量变为 1，另一人成功选入。 |
| 真实 DLT 与容量修复 | 测试仅从合成 SQL 基线移除一条授权，产生已受理但暂时不能落库的事件。Kafka 重试后将事件送入 DLT，修复表记录真实 DLT 坐标，学生查询到 `NEED_RECONCILE`。补齐授权后，同一事件完成落库、Redis 回写和修复结案。随后人为引入一席 Redis 偏差，运行中对账记录差异，暂停受理并锁定原快照版本后，对账才修正余量并结案。 |
| 零学分拒绝补偿 | Redis 允许申请，但 SQL 冻结规则明确拒绝。结果为 `REJECTED`，拒绝事件已同步，学生没有有效选课，唯一席位恢复并可由另一人取得。 |
| 新消费组冷启动 | 启动应用前向主主题和 DLT 各写入一条合成无效记录。主主题中的记录经过重试进入 DLT，原 DLT 记录也被消费。MySQL 最终留存两个独立的 `INVALID_EVENT` 坐标。 |

延迟释放和修复场景在测试中直接调用生产定时任务方法，以控制到期前后的采样时刻。消息生产、消费、重试和 DLT 归档均由实际运行的 Kafka 链路完成。该用例直接构造冻结基线，覆盖业务受理后的实时链路。网关、浏览器、首次快照导入和多实例故障切换不在本次运行范围。

## 本次修复与已有数据

首次运行中，直接退课和延迟退课均已写入 MySQL，但零学分记录的 Redis 回写持续失败。Redis 7.0.15 的 Lua 会把 `-cost` 在零学分时传为 `-0`，`HINCRBY` 拒绝该参数。旧脚本在此之前已移除学生的活动选课索引。修复在学分大于零时才执行扣减，零学分退课和拒绝补偿随后均通过。[Redis 状态转换脚本](../../services/enrollment-service/src/main/resources/realtime/transition.lua)

修复前已部分写入的记录仍需单独核对。对已运行过旧版本的测试库，可按事件核对 MySQL 的终态及 `redis_synced`、Redis 的原快照版本、活动选课索引、撤销锁和待结算集合。本次从空库验证，未演练历史数据修复。

另一轮冷启动中，HTTP 已受理的记录先于 Kafka 首次分区分配写入。消费者当时实际采用 `latest`，主主题从位点 4 开始，最早 4 个已受理事件仍待结算。独立回归测试在新组启动前写入主主题和 DLT，复现了同样的跳过行为。现在将 `earliest` 和关闭自动提交配置到实际消费者工厂。Kafka 对已有有效提交位点的组继续从其已提交位置恢复；修复前已越过的记录，应按受理、落库及保留中的主题记录核对，配置变更不会自动回退已有位点。[消费者配置](../../services/enrollment-service/src/main/java/com/dhu/courseselection/enrollment/realtime/events/DeliveryConfiguration.java)

## 复现

准备专用空 MySQL 测试库、独立的本机 Redis 和可创建主题的测试 Kafka。Redis 端口须能从运行 Maven 的主机访问。测试会迁移指定的 SQL 库并建立新主题，开始造数时要求该库没有教学班且 Redis 没有活动快照。应用和测试账号的凭据只通过本机环境传入。

| 环境变量 | 内容 |
|---|---|
| `T16_STACK_REDIS_PORT` | 独立 Redis 在 127.0.0.1 的端口。设置后启用此验收。 |
| `SPRING_DATA_REDIS_PASSWORD` | 测试 Redis 启用密码时提供。 |
| `T16_TEST_BROKER` | 测试 Kafka 的 bootstrap 地址。 |
| `T16_TEST_MYSQL_URL` | 专用空库的 JDBC URL。 |
| `T16_TEST_MYSQL_USER`、`T16_TEST_MYSQL_PASSWORD` | 该库建表和读写所需的测试账号。 |

```powershell
.\mvnw.cmd -B -ntp -pl services/enrollment-service -am '-Dtest=RealtimeStackIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

不设置 `T16_STACK_REDIS_PORT` 时，该测试按条件跳过。核验证据应包含 Surefire 的测试数、失败数、异常数和跳过数。既有 `DeliveryBrokerIntegrationTest` 使用真实 Kafka、MySQL 和模拟 Redis 故障边界；本次集成测试启动真实 Redis。[既有故障注入用例](../../services/enrollment-service/src/test/java/com/dhu/courseselection/enrollment/realtime/events/DeliveryBrokerIntegrationTest.java)

## T20 与 T21 的验收边界

本次为 T20 提供成员 B 的后端 HTTP 集成与故障恢复证据。完整空库演示还涉及 campus-core、网关、前端、Prometheus 和 Grafana。其 CI 作业名为 `Empty database full-stack demo`，PR 通过 `run-full-stack-smoke` 标签启用。本次未在本机运行完整 Docker Compose 演示。[全栈工作流](../../.github/workflows/full-stack-smoke.yml) · [演示脚本](../../scripts/full-stack-smoke.py)

T21 的独立场景、历史吞吐量、错误率和正式环境要求见压测报告。本次仅有一台物理机，未执行正式峰值和后续稳定期。[T21 压测报告](../realtime-performance.md)
