# 可观测性与故障排查手册

## 1. 统一排查入口

每个请求响应包含 `X-Trace-Id`，响应体也包含 `traceId`。排查问题时先获取 Trace ID，再检索服务日志。

日志格式包含：

- 时间。
- 级别。
- 线程。
- Trace ID。
- 日志来源。
- 消息。

## 2. 健康检查

- `GET /actuator/health`
- `GET /actuator/health/liveness`
- `GET /actuator/health/readiness`

健康检查失败时，先检查：

1. MySQL、Redis、Kafka 是否可用。
2. JWT、数据库连接和 Flyway 配置是否完整。
3. 最近是否修改鉴权、迁移或基础设施配置。

## 3. 指标

Prometheus 指标入口：

- `GET /actuator/prometheus`

本地可观测性服务：

- Prometheus：`http://localhost:9090`
- Grafana：`http://localhost:3000`
- 总览面板：`Academic Affairs System Overview`

重点关注：

- HTTP 请求量、错误率和延迟。
- JVM 内存、GC 和线程数。
- HikariCP 连接池。
- Redis/Kafka 客户端指标。
- 选课热点容量、请求状态和积压。

初始告警规则位于 `infra/observability/alerts.yml`：

| 告警 | 默认条件 | 初步处置 |
|---|---|---|
| `AcademicAffairsServiceDown` | 连续 2 分钟无法抓取 | 检查进程、端口、健康检查和网络 |
| `AcademicAffairsHighServerErrorRate` | 5 分钟 5xx 比例超过 5% | 按 Trace ID 定位异常请求和依赖故障 |
| `AcademicAffairsHighP95Latency` | 5 分钟 P95 超过 1 秒 | 检查数据库、Redis、Kafka 和线程池 |
| `AcademicAffairsRateLimitRejections` | 429 超过 1 次/秒并持续 5 分钟 | 判断攻击、误配置或真实容量不足 |
| `AcademicAffairsJvmHeapPressure` | 堆使用率超过 90% 并持续 10 分钟 | 检查内存泄漏、GC 和堆配置 |
| `AcademicAffairsDatabasePoolSaturation` | 连接等待持续 5 分钟 | 检查慢 SQL、连接泄漏和池容量 |

这些阈值是本地演示环境的初始基线。压测和试运行后应根据实际 SLO、数据规模和机器规格调整，并在报告或 ADR 中记录依据。

两个服务显式导出 HTTP 请求直方图，P95 告警和面板不使用未导出的指标。`observability-smoke.yml` 会启动合成指标服务，验证两个 Prometheus target 为 `up`、直方图序列可查询、规则语法、Grafana 面板 JSON、Compose 启动和 Grafana 面板供应。

Prometheus 和 Grafana 默认只绑定回环地址。Grafana 管理员密码未设置时 Compose 会失败关闭，不存在可预测的默认密码。告警规则加载成功仍不等于业务阈值已经得到生产验证。

## 4. 日志与审计

- 登录、权限拒绝和管理写操作进入 `audit_log`。
- 日志不得包含密码、Token、Cookie、个人成绩、个人课表等敏感信息。
- 生产或演示故障排查不得直接公开数据库导出和个人页面截图。

## 5. 常见故障

### 数据库不可用

- 检查 MySQL 容器或实例。
- 检查 `MYSQL_*` 环境变量。
- 检查 Flyway 迁移失败日志。

### Redis 不可用

- 第二次选课和容量控制应快速失败或降级，不得继续非原子写容量。
- 检查热点键、Lua 脚本和幂等状态。

### Kafka 积压

- 检查消费者 lag、死信主题和重试队列。
- 必要时执行限流和背压。
- 恢复后通过对账修复 Redis/MySQL 偏差。

### 认证异常

- 检查 `JWT_SECRET`、Issuer、Token 过期时间和系统时间。
- 检查用户是否启用、角色与权限关联是否正确。
- 使用 Trace ID 查找登录失败审计。

## 6. 恢复原则

- 先保护数据，再恢复服务。
- 不通过强制覆盖 Redis 或数据库“消除”异常。
- 修复后必须执行对账、回归测试和故障记录。
