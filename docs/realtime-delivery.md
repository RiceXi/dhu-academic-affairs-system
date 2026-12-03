# 实时选退课的投递、落库与恢复

对应 [Issue #14](https://github.com/RiceXi/dhu-academic-affairs-system/issues/14) 和 [Issue #15](https://github.com/RiceXi/dhu-academic-affairs-system/issues/15)。规则及任务验收见 [开发计划第 6、7、14 节](development-plan.md)，Redis 发布契约见 [开场快照](realtime-snapshot.md)。

## 启动与数据准备

实时功能默认关闭。启用时设置 `enrollment.realtime.enabled=true`、`enrollment.realtime.jdbc-url`、`enrollment.realtime.username`、`enrollment.realtime.password`、`spring.kafka.bootstrap-servers` 和 `spring.data.redis.*`。密码从部署环境注入。分配独立的空 MySQL 8 schema，数据库用户需要执行 Flyway 迁移及业务 DML 的权限。启用服务时，专用连接池会执行 `db/enrollment` 迁移及 V2 标识符、候补轮次升级，使用 `rt_schema_history`。关闭功能时不初始化该连接池和监听器。迁移中的 MySQL DDL 隐式提交，升级已有数据前备份并停用旧实例。

预建 `enrollment.realtime.v1` 和 `enrollment.realtime.v1.DLT`。主主题默认使用三个消费线程，应至少分配三个分区。默认消费组 `enrollment.realtime.writer.v1`，死信消费组追加 `.repairs`。覆盖主题和组使用 `enrollment.realtime.topic` 和 `enrollment.realtime.group`。单 broker 的 ACK 只证明该实例接受记录。多副本部署时须验证复制因子、`min.insync.replicas` 和持久磁盘配置。保留期应覆盖最长故障排查和重放周期。

在关闭受理期间，把同一已发布结果、预置占用及资格快照同时写入 Redis 与本服务 schema。不要直接跨模块读取教务表。SQL 的教学班 ID 在当前学期数据集内唯一，多个实时轮次共享该教学班的占用数。规则基线在有未决事件期间保持不变。下例为合成夹具，容量 2，既有选课占 1，可以再报名 1 人。

```sql
START TRANSACTION;
INSERT INTO rt_class(class_id,round_id,capacity,occupied,credit_cost) VALUES (701,2,2,1,200);
INSERT INTO rt_student(student_id,max_credits,used_credits)
VALUES ('fixture-a',1200,200),('fixture-b',1200,0);
INSERT INTO rt_permission(student_id,class_id,can_register,can_withdraw)
VALUES ('fixture-a',701,TRUE,TRUE),('fixture-b',701,TRUE,TRUE);
INSERT INTO rt_class_token(class_id,conflict_token) VALUES (701,'course-demo'),(701,'slot-demo');
INSERT INTO rt_enrollment(enrollment_id,student_id,round_id,class_id,active)
VALUES ('fixture-first-round-a','fixture-a',1,701,TRUE);
COMMIT;
```

`credit_cost`、`used_credits` 和 `max_credits` 单位均为百分之一学分。学生已有课程须计入已用学分并登记有效选课。预置人数也必须有可审计的逐项占用关系。首轮模拟数据、开场基线和真实教务发布适配器的接入状态见对应模块说明。各快照采用相同的学生标识、教学班 ID、冲突令牌、课程权限和原选课 ID。

## 消息与事务

本层负责投递和落库。学生 HTTP 入口由其上层 [PR #56](https://github.com/RiceXi/dhu-academic-affairs-system/pull/56) 接入。注册、退课和候补共用同一条路径，先在 Redis 预占，再等待 Kafka 确认。消息的键和值均使用 UTF-8 字符串；应用配置显式指定 Kafka 字符串序列化器及反序列化器。

1. Redis 原子写入预占、幂等收据及待发送项。生产者发送版本 1 的 JSON 信封，字段为 `eventId`、`eventType`、`eventVersion`、`occurredAt`、`traceId`、`aggregateId` 和 `payload`。同一请求的 `eventId=requestId`，Kafka 分区键为教学班 ID。事件类型为 `EnrollmentAccepted`、`WithdrawalAccepted`、`WaitlistAccepted`、`WaitlistCancellationAccepted`。无请求上下文的后台重发以请求 ID 作为追踪标识。
2. 生产者强制启用 Kafka 幂等生产与 `acks=all`，等待 broker 确认后再标记 Redis 已发送。等待超时或回写异常时，客户端收到临时不可用并使用原键重试。后台按原事件 ID 重发。未确定的发送结果会保留预占。
3. 消费者在同一事务内插入唯一事件审计行，依次锁定学生、教学班，执行带前置条件的扣减或状态变更。MySQL 校验选课权限、有效重复关系、冲突令牌、学分及容量。退课要求原选课 ID、学生、教学班及有效标志匹配。加入候补按受理时资格、学生/轮次/教学班唯一键保存，取消须匹配原加入 ID。重复事件只比较不可变业务输入，不能再次扣减或删除后来建立的候补。
4. 直接退课在同一事务减少占用。延迟退课取消有效选课并新建 `rt_release`，保留占用和原 `due_at`。到期任务条件更新 `sql_released` 并在同一事务归还 SQL 占用，之后按退课事件 ID 释放 Redis 对应持有。重复执行可重试。
5. SQL 提交后幂等确认 Redis，再返回监听器提交消费位点。Redis 回写失败时 `rt_event.redis_synced=FALSE` 保留重试依据，轮询可通过所属学生的最终记录查询。事件 JSON、首次有效处理的 Trace ID 和提交时间保存在 `rt_event`。消息积压上限与暂停方法见快照文档。

## 重试与审计

V3 在 `rt_event` 保存终态拒绝标志，已有事件默认为已确认。部署时先停旧版写入与消费实例，完成 Flyway 迁移并统一升级后再恢复受理。回滚前须暂停并核实拒绝记录，旧消费者无法识别新终态。

当已发布的 SQL 授权行明确禁止该操作时，同一事务记录 `REJECTED`，不执行业务扣减。缺少基础数据、发送超时、数据库故障和容量差异继续进入重试或核对流程。终态通过事件主键唯一确定；重投只比较原始业务字段，保留首次决定的 Trace ID 和时间戳。后台根据持久化终态幂等确认或撤销 Redis 预占，Redis 暂不可用时从未同步记录恢复。

若死信经人工核实必须终止，运维可在选课服务库将对应未结算的 `rt_repair` 行从 `DELIVERY` 改为 `REJECT_REQUESTED` 并将 `retry_after` 置零。更新时按完整 `repair_key`、`event_id` 和 `resolved=FALSE` 限定范围。修复任务与迟到的正常消费竞争同一事务主键，先提交的决定生效。已成功落库的请求保持确认。核验 `rt_event.rejected`、`redis_synced` 和学生回执后完成处置。只对确认应撤销的原请求使用这一操作。

- 源主题消费默认退避 500 ms，最多额外重试三次。只有 DLT 写入得到 broker ACK 后，源消息才可跳过。死信消费者持久化 `rt_repair` 后才确认死信位点。格式无效的消息按死信坐标登记 `INVALID_EVENT`，不把任意原文复制到业务审计或日志。
- 有效信封若遇到缺失基线或 SQL 状态前提不满足，产生 `DELIVERY` 修复任务，所属学生可查 `NEED_RECONCILE`。后台定期重试原事件，失败后间隔一分钟。按源数据核实并修正错误权限、缺失记录等前提后，重试可以完成并保留已解决记录。持续不匹配时应停用受影响的受理入口，人工核实未决预占。禁止按超时或重试次数加回容量。
- 默认每 1.5 秒重发及重试缓存回写，每 10 秒检查死信修复和一页教学班，每页最多 100 项。每个应用实例可参与，SQL 唯一键、行锁、条件转移及 Redis 幂等脚本处理竞争。轮询配置为 `enrollment.realtime.retry-ms` 与 `enrollment.realtime.reconcile-ms`。
- 数量核对在教学班 SQL 行锁内比较 `occupied = active enrollments + unreleased holds`。只有 Redis 报告班级无在途操作时才比较可抢数。发现差异时写入带数量的 `CAPACITY_DRIFT`。持续业务流量或缺失缓存不能证明数量一致。已核准的暂停代可以对已存在的 Redis 余额做条件修复，操作步骤见 [快照文档](realtime-snapshot.md)。SQL 自身不一致时先查实业务事实；自动修复不会修改选课关系。
- `rt_release` 的 `sql_released=TRUE AND redis_released=FALSE`、`rt_event` 的未同步项和 `rt_repair` 的未解决项都应监控。默认只对死信坐标记告警日志。结果查询已提供持久化终态，本版没有面向通知服务发布结果事件。

Redis 整库丢失时先暂停新受理，恢复持久化备份，再对齐 Kafka 重放位置、SQL 终态、未决预占、幂等收据与延迟持有。尚未发至 Kafka 的 Redis 记录依赖 Redis 持久性。SQL 与 Kafka 无法还原仅存在于丢失 Redis 中的客户端原幂等键。本版未提供无人值守的整库重建，不能仅从 SQL 总数计算可抢数后直接开放。

## 回归入口

常规 Maven 测试运行 `DeliveryStoreTest`。真实 MySQL/Kafka 故障用例为 `DeliveryBrokerIntegrationTest`，需要单独的可迁移测试 schema 和允许创建测试主题的 broker。设置 `T16_TEST_MYSQL_URL`、`T16_TEST_MYSQL_USER`、`T16_TEST_MYSQL_PASSWORD`、`T16_TEST_BROKER` 后运行：

```powershell
.\mvnw.cmd -B -ntp -pl services/enrollment-service -am test '-Dtest=DeliveryStoreTest,DeliveryBrokerIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

真实 broker 用例每次创建独立源主题和 DLT，创建合成数据库记录，注入 Redis 确认故障，验证 SQL 已提交、死信回放与重复投递。在专用测试资源上运行，并按测试环境保留策略清理。真实 Redis Lua 与 HTTP 压测证据分别见快照测试和 T21 报告。


2026-12-03 在 Windows、Temurin 21、MySQL 8.0.46 及单节点 Kafka 4.4.0 上运行上述两组测试，8 项通过（7 项 H2/组件测试、1 项真实 MySQL/Kafka 集成测试）。测试库验证了 Flyway V1/V2、学生标识的 utf8mb4_0900_bin 排序规则以及 9 个外键。集成用例在测试替身上注入 Redis 回写故障。
