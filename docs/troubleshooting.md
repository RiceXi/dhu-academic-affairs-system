# 全栈部署故障排查

## 1. 先看配置和状态

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml config

docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml ps
```

查看单个服务日志：

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml logs --tail=200 mysql
```

把最后的服务名替换为 `mysql-init`、`kafka`、`kafka-init`、`campus-core`、`enrollment-service` 或 `edge`。

## 2. Compose 无法解析

症状：`config` 报变量或 YAML 错误。

检查：

- Compose 是否至少为 2.20。
- 是否使用 `-f infra/compose/docker-compose.full.yml`。
- `--env-file` 是否指向实际存在的文件。
- 密码中是否包含需要引用的 shell 特殊字符。

## 3. MySQL 或 Flyway 失败

检查：

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml logs mysql mysql-init campus-core enrollment-service
```

常见原因：

- 旧数据卷中的迁移历史与当前代码不兼容。
- `MYSQL_USER`、`MYSQL_PASSWORD` 和 `ENROLLMENT_DATABASE` 被部分覆盖。
- 磁盘空间不足或 MySQL 尚未通过健康检查。

本地演示可显式重建：

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml down -v
```

不要对包含需要保留数据的卷执行该命令。

## 4. Enrollment Service 不健康

检查 Redis 和 Kafka：

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml exec redis redis-cli ping

docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml exec kafka \
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
```

应当存在：

- `enrollment.realtime.v1`
- `enrollment.realtime.v1.DLT`

JWT 配置不一致时，campus-core 签发的 Token 无法被 enrollment-service 接受。确认两个服务获得完全相同的 `JWT_SECRET` 和 `JWT_ISSUER`。

## 5. 实时选课返回 `ENROLLMENT_UNAVAILABLE`

常见原因：

- Redis 没有 `dhu:rt:active`。
- 当前代没有 `ready=1`。
- 轮次、教学班、授权、学生学分或可用余量缺失。
- `dhu:rt:admissions-paused` 仍然存在。
- Kafka/SQL 未结请求达到上限。

演示环境直接重跑：

```bash
COMPOSE_ENV_FILE=.env.full-stack.example \
  python scripts/full-stack-smoke.py
```

脚本会创建新的 Redis 演示代并重置对应的合成 SQL 基线。

## 6. Nginx 返回 502

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml ps edge campus-core enrollment-service
```

只有两个应用均为 healthy 后，edge 才应进入稳定可服务状态。再检查：

```bash
curl -v http://127.0.0.1:8088/healthz
curl -v http://127.0.0.1:8088/actuator/health/readiness
```

## 7. 教务端页面资源 404

教务端构建在 `/admin/` 路径下。确认访问的是 `/admin/` 而不是直接打开 `dist/index.html`，并检查 edge 镜像是否通过 `infra/docker/web.Dockerfile` 重新构建。

## 8. Windows 无法执行 smoke

smoke 只依赖 Python 标准库。确认 `python --version` 为 3.12 或更高版本，并确保 `docker` 命令已加入 `PATH`。

## 9. 清理和重新开始

```bash
docker compose \
  --env-file .env.full-stack.example \
  -f infra/compose/docker-compose.full.yml down -v --remove-orphans
```

然后重新执行部署指南中的 `up` 命令。
