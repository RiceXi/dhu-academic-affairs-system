# 全栈部署指南

## 1. 交付范围

[infra/compose/docker-compose.full.yml](../infra/compose/docker-compose.full.yml) 提供一条命令启动的本地演示环境：

- Nginx：学生端、教务端、Swagger 和 API 的统一入口。
- `campus-core`：认证、RBAC、审计、教务基础数据、排课和课表。
- `enrollment-service`：Redis 实时容量、Kafka 异步落库和退课链路。
- MySQL 8.4：两个独立数据库和 Flyway 空库初始化。
- Redis 7.4：单主实时账本。
- Kafka 4.4：主主题和死信主题。
- Prometheus 与 Grafana：应用指标、告警规则和预置面板。

本次部署只面向本地合成数据演示，不是生产部署模板。

## 2. 前置条件

- Docker Desktop、Docker Engine 或兼容 Docker Compose v2 的运行环境。
- Compose 2.20 或更高版本，以支持 `--wait`、`service_completed_successfully` 和健康依赖。
- 建议至少 8 GiB 可用内存和 10 GiB 可用磁盘。
- 本地执行 smoke 时还需要 Python 3.12 或更高版本。

检查版本：

```bash
docker compose version
```

## 3. 本地配置

仓库内的 [.env.full-stack.example](../.env.full-stack.example) 只包含不可用于生产的本地默认值。需要改端口或密码时，复制为被 Git 忽略的本地文件：

```bash
cp .env.full-stack.example .env.full-stack
```

至少修改：

- `JWT_SECRET`
- `DEMO_ADMIN_PASSWORD`
- `DEMO_STUDENT_PASSWORD`
- `MYSQL_PASSWORD`
- `MYSQL_ROOT_PASSWORD`
- `GRAFANA_ADMIN_PASSWORD`

不得把真实学校密码、Cookie、Token、个人课程表或数据库导出写入这些文件。

## 4. 从空库启动

```bash
pnpm demo:up
```

首次启动会：

1. 创建 MySQL 主库和选课库。
2. 让 `enrollment-service` 创建 Kafka 主主题及 DLT。
3. 由两个应用分别执行 Flyway 空库迁移。
4. 创建本地演示管理员和学生账号。
5. 启动 Nginx、Prometheus 和 Grafana。

入口：

| 用途 | 地址 |
|---|---|
| 学生端 | `http://127.0.0.1:8088/` |
| 教务端 | `http://127.0.0.1:8088/admin/` |
| Swagger UI | `http://127.0.0.1:8088/swagger-ui.html` |
| Prometheus | `http://127.0.0.1:9090/` |
| Grafana | `http://127.0.0.1:3000/` |

默认本地演示账号来自 `.env.full-stack.example`：

| 角色 | 用户名 |
|---|---|
| 管理员 | `admin` |
| 学生 | `student` |

密码以环境文件为准，不在日志和文档中重复输出。

## 5. 端到端 smoke

完整 smoke 会通过公开 HTTP API 创建合成学期、院系、专业、班级、学生、教师、课程、教学任务和课表，随后准备一条实时选课基线并确认一次选课。

```bash
pnpm demo:smoke
```

成功时会打印：

```text
Full-stack synthetic demo passed.
```

该脚本还会验证：

- 学生端和教务端静态入口。
- `campus-core` readiness。
- 管理员和学生登录。
- 排课冲突检查和发布。
- Redis 预占、Kafka 投递、MySQL 最终落库。
- 请求状态查询。
- 已确认选课对应的个人课表。
- 教务容量查询。
- Prometheus readiness 和 Grafana 数据库健康。

## 6. Nginx 路由

| 路径 | 上游 |
|---|---|
| `/` | 学生端 SPA |
| `/admin/` | 教务端 SPA |
| `/api/v1/enrollment/**` | `enrollment-service:8081` |
| `/api/v1/admin/enrollment/**` | `enrollment-service:8081` |
| `/api/**` | `campus-core:8080` |
| `/actuator/**`、`/v3/api-docs`、`/swagger-ui*` | `campus-core:8080` |
| `/healthz` | Nginx 自身 |

本项目当前只需要 Nginx 边缘入口。没有引入 Ingress、Gateway API 或 Istio，避免在单机课程项目里增加无对应运维收益的组件。

## 7. 健康检查与观测

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml ps
```

关键检查：

```bash
curl -fsS http://127.0.0.1:8088/healthz
curl -fsS http://127.0.0.1:8088/actuator/health/readiness
curl -fsS http://127.0.0.1:9090/-/ready
```

Prometheus 通过容器服务名抓取 `campus-core:8080` 和 `enrollment-service:8081`，不依赖宿主机端口。

## 8. 停止与重建

停止但保留数据：

```bash
pnpm demo:down
```

完全重建空库演示：

```bash
pnpm demo:reset
```

`down -v` 会删除 MySQL、Redis、Kafka、Prometheus 和 Grafana 的本地卷。只应在确认没有需要保留的合成数据时执行。

## 9. 生产边界

当前 Compose：

- 单 MySQL、单 Redis、单 Kafka 和单实例应用，只适合本地演示。
- 使用本地默认密码，部署到共享环境前必须改由秘密管理系统注入。
- Kafka 未配置多副本、TLS 或 SASL。
- MySQL、Redis 和 Kafka 端口只绑定 `127.0.0.1`，不能直接暴露公网。
- Nginx 没有公网 TLS、WAF、统一限流或学校 SSO。
- 生产多机 10,000 RPS 持续容量参考不由此单机 Compose 承诺；课程交付采用本机仿真与故障恢复验收口径。
