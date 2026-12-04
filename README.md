# 大学教务系统

四人小组企业 Java 课程项目，覆盖教务处管理、学生选课、教师课表、课程安排、专业教学计划和开课数据导入。

## 业务重点

- 第一次选课：提交志愿，满额后随机录取，结果与提交时间顺序无关。
- 第二次选课：非志愿实时选课，开场已有余量集中竞争，不启用延迟释放。
- 补退选：支持延迟释放和直接释放。
- 集中退课：异步处理、幂等、限流、对账和故障恢复。

## 高并发目标

以下场景分别进行 10,000 RPS 设计和压测：

1. 第二次选课开场抢余量。
2. 集中退课请求。

技术方案使用 Redis Lua 原子预占、Kafka 异步持久化、MySQL 最终事实源和对账补偿，不允许超卖或重复退课。

## 技术栈

- Java 21
- Spring Boot 3.x、Spring Modulith、Spring Security
- MySQL 8.4、Redis 7.4、Kafka 4.x
- Vue 3、TypeScript、Element Plus
- Docker Compose
- OpenTelemetry、Prometheus、Grafana

## 当前状态

当前已建立：

- Maven 多模块后端：`campus-core`、`enrollment-service`、公共契约和公共 Web 基础设施。
- JWT 登录、RBAC、审计、统一响应、异常处理、Trace ID 和 OpenAPI。
- 学生端、教务端 Vue 3 + TypeScript + Vite 基础工作区。
- MySQL、Redis、Kafka 的 Docker Compose 配置。

GitHub Actions 将在 Maven/pnpm 工程基本成型、构建和测试命令稳定后启用；此前使用本地构建、测试和人工评审门禁。

## 本地开发

准备环境：

- Java 21
- Node.js 22.12+
- pnpm 11
- Docker Desktop 或兼容 Compose 的容器运行时

复制本地环境变量：

```powershell
Copy-Item .env.example .env
```

启动基础设施：

```powershell
docker compose --env-file .env -f infra/compose/docker-compose.yml up -d
```

运行后端：

```powershell
.\mvnw.cmd -pl services/campus-core spring-boot:run
```

运行前端：

```powershell
pnpm install
pnpm dev:student
pnpm dev:admin
```

后端基础地址为 `http://localhost:8080`，接口文档为 `http://localhost:8080/swagger-ui.html`。

基础接口：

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
- [开发与协作入口](CONTRIBUTING.md)
- [安全策略](SECURITY.md)

## 仓库安全

公开仓库不得包含密码、Token、Cookie、个人成绩、个人课表、真实数据库导出和未授权教务数据。原始采集与标准化数据默认只保存在本地，不进入 Git。

AI 工具可以参与开发，但必须遵守数据分级、PR 披露、人工验证和禁止自动合并规则。

## 许可证

本项目使用 [MIT License](LICENSE)。
