# 大学教务系统

四人小组企业 Java 课程项目，覆盖教务处管理、学生选课、教师课表、课程安排、专业教学计划和开课数据导入。

## 业务重点

- 第一次选课：提交志愿，满额后随机录取，结果与提交时间顺序无关。
- 第二次选课：非志愿实时选课，开场已有余量集中竞争，不启用延迟释放。
- 补退选：支持延迟释放和直接释放。
- 集中退课：异步处理、幂等、限流、对账和故障恢复。

## 高并发目标

以下场景使用 Redis Lua 原子预占、Kafka 异步持久化、MySQL 最终事实源和对账补偿：

1. 第二次选课开场抢余量。
2. 集中退课请求。

10,000 RPS 保留为生产多机扩容的设计参考和短时压力探针。本项目为个人电脑课程大作业，最终验收按本机本地仿真结果判定：已验证高并发保护、幂等、不超卖、故障恢复、实际落库速率和对账正确性，不将生产多机 10,000 RPS 持续容量作为个人电脑交付门槛。

## 技术栈

- Java 21
- Spring Boot 3.x、Spring Modulith、Spring Security
- MySQL 8.4、Redis 7.4、Kafka 4.x
- Vue 3、TypeScript、Element Plus
- Docker Compose
- Prometheus、Grafana；OpenTelemetry、Loki 为后续增强项

## 当前状态（最终交付）

项目已于 2026-12-16 收口，A/B/C/D 四人任务均已完成并通过最终交付验收：

- Maven 多模块后端：`campus-core`、`enrollment-service`、公共契约和公共 Web 基础设施。
- JWT 登录、RBAC、审计、统一响应、异常处理、Trace ID 和 OpenAPI。
- 第一次志愿提交、随机录取、第二次选课、候补、退课、异步请求查询和第二次开场余量交接。
- Redis Lua 原子预占、Kafka 投递、MySQL 落库、死信修复和容量对账代码。
- 学生端登录、培养方案、课程目录、教学班查询、首次志愿、实时选课、候补、退课、请求状态和个人课表。
- 教务端账号角色、基础数据、培养方案与先修、教学任务、排课发布、任意周课表、导入预览和批次回滚。
- 培养方案、开课目录、教学班和教务数据的采集、解析、幂等导入、回读对账与脱敏验收记录。
- MySQL、Redis、Kafka、Prometheus、Grafana、Nginx 和双实例 T21 压测环境的 Compose 配置。
- Backend、Frontend、文档、依赖安全、基础设施和可观测性 GitHub Actions。
- Playwright 全栈验收、Redis/Kafka/MySQL 故障恢复演练和空库一键演示。

最终验收边界：

- 个人电脑本地仿真最终通过：smoke、1,000/3,000 RPS 无意外错误且对账通过；10,000 RPS 短峰值触发保护并完整核对已受理事件，详见[实时压测报告](docs/realtime-performance.md)。
- 生产多机 10,000 RPS 持续容量属于后续扩展目标，不作为本次个人电脑课程交付失败项。
- 教务数据验收采用所有可获得的公开来源；校方未返回、源字段冲突和需要授权会话才能取得的记录已登记为已知限制，不伪造缺失数据。
- 所有真实账号、成绩、个人课表、Cookie、Token 和生产密钥均未进入仓库。

最终交付索引见[最终交付说明](docs/final-delivery.md)。

## 一键全栈演示

本地演示环境包含学生端、教务端、Nginx、两个后端服务、MySQL、Redis、Kafka、Prometheus 和 Grafana。

```powershell
pnpm demo:up
pnpm demo:smoke
```

默认入口：

- 学生端：`http://127.0.0.1:8088/`
- 教务端：`http://127.0.0.1:8088/admin/`
- Swagger UI：`http://127.0.0.1:8088/swagger-ui.html`
- Grafana：`http://127.0.0.1:3000/`

该环境只使用合成数据。完整说明见[全栈部署指南](docs/deployment-guide.md)、[空库演示](docs/demo-guide.md)和[故障排查](docs/troubleshooting.md)。

## 本地开发

准备环境：

- Java 21
- Node.js 22.13+
- pnpm 11
- Docker Desktop 或兼容 Compose 的容器运行时

复制本地环境变量：

```powershell
Copy-Item .env.example .env
```

`.env` 会被 Docker Compose 读取；直接运行 Spring Boot 时，需要由终端、IDE 或启动器显式加载这些环境变量。

启动基础设施：

```powershell
docker compose --env-file .env -f infra/compose/docker-compose.yml up -d
```

运行后端：

```powershell
.\mvnw.cmd -B -ntp install -DskipTests
```

首次安装会把同仓库的公共模块写入本地 Maven 仓库。随后在两个终端分别启动：

```powershell
# 终端 1，默认端口 8080
.\mvnw.cmd -pl services/campus-core spring-boot:run
```

```powershell
# 终端 2，默认端口 8081
.\mvnw.cmd -pl services/enrollment-service spring-boot:run
```

`enrollment-service` 的第一次志愿与实时选课功能默认关闭，启用条件和快照准备分别见[第一次志愿联调说明](docs/first-round-intent-contract.md)和[实时选课联调说明](docs/realtime-enrollment-guide.md)。

运行前端：

```powershell
pnpm install
pnpm dev:student
pnpm dev:admin
```

后端基础地址为 `http://localhost:8080`，接口文档为 `http://localhost:8080/swagger-ui.html`。

API 文档：

- `POST /api/v1/auth/login`
- `POST /api/v1/auth/refresh`
- `POST /api/v1/auth/logout`
- `GET /api/v1/auth/me`
- `GET /api/v1/admin/ping`
- `GET /api/v1/admin/audit-logs`
- `GET/POST /api/v1/admin/identity/users`
- `GET/PATCH /api/v1/admin/identity/users/{userId}`
- `PUT /api/v1/admin/identity/users/{userId}/password`
- `GET /api/v1/admin/identity/roles`
- [认证与令牌 API](docs/api/auth.md)
- [管理员身份管理 API](docs/api/identity-admin.md)
- [前端联调接口与请求示例](docs/api/frontend-integration.md)
- [教务基础数据接口与维护顺序](docs/api/academic-reference-data.md)
- [第一次志愿 OpenAPI](docs/first-round-intents.yaml)
- [实时选课 OpenAPI](docs/realtime-enrollment.yaml)
- Swagger UI：`http://localhost:8080/swagger-ui.html`

开发环境账号由 `.env` 中的 `BOOTSTRAP_ADMIN_*` 和 `BOOTSTRAP_STUDENT_*` 配置。不要把真实密码写入仓库。

JWT Access Token 为短期令牌，Refresh Token 每次刷新都会轮换并使旧 token 失效。接口说明见[认证与令牌 API](docs/api/auth.md)和[管理员身份管理 API](docs/api/identity-admin.md)。

验证：

```powershell
.\mvnw.cmd test
pnpm build
```

## 成员分工

| 成员 | 主责 |
|---|---|
| A [RiceXi](https://github.com/RiceXi) | 项目负责人、仓库管理员、平台、认证、DevOps、安全 |
| B [sonetto619](https://github.com/sonetto619) | 第二次选课、集中退课、Redis、Kafka、压测、对账 |
| C [carrotxty](https://github.com/carrotxty) / [carrot-xty](https://github.com/carrot-xty) | 教务业务、培养方案、数据采集与导入、排课 |
| D [HaloYoreJade](https://github.com/HaloYoreJade) | 学生端、教务端、导入控制台、E2E、文档与演示 |

## 文档

- [开发计划、技术栈与任务清单](docs/development-plan.md)
- [工程与协作开发指南](docs/engineering-collaboration-guide.md)
- [任务分工与贡献统计](docs/task-division-and-statistics.md)
- [团队成员与角色](docs/team-roster.md)
- [东华大学本科教务系统参考分析](docs/dhu-reference-analysis.md)
- [东华大学数据源登记](docs/data-sources/dhu.md)
- [GitHub 建库与配置清单](docs/github-setup.md)
- [当前集成与风险快照](docs/contributions/integration-02.md)
- [最终交付说明](docs/final-delivery.md)
- [实时选课与集中退课压测报告](docs/realtime-performance.md)
- [T21 独立压测环境](docs/t21-load-lab.md)
- [全栈部署与空库演示](docs/deployment-guide.md)
- [合成数据演示](docs/demo-guide.md)
- [部署故障排查](docs/troubleshooting.md)
- [开发与协作入口](CONTRIBUTING.md)
- [安全策略](SECURITY.md)

## 仓库安全

公开仓库不得包含密码、Token、Cookie、个人成绩、个人课表、真实数据库导出和未授权教务数据。原始采集与标准化数据默认只保存在本地，不进入 Git。

AI 工具可以参与开发，但必须遵守数据分级、PR 披露、人工验证和禁止自动合并规则。

## 许可证

本项目使用 [MIT License](LICENSE)。
