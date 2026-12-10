# CI/CD 与质量门禁

## 1. 当前 Workflow

### Backend CI

触发条件：

- 后端、Maven Wrapper、公共库或 Workflow 发生变化。
- PR 和 `main` 推送。

执行：

```text
./mvnw -B -ntp verify
```

### Frontend CI

触发条件：

- `apps/`、pnpm Workspace 或锁文件发生变化。

执行：

```text
pnpm install --frozen-lockfile
pnpm build
```

### Documentation CI

检查仓库内 Markdown 本地链接，不依赖外部链接可用性。

### Security CI

使用 GitHub Dependency Review 阻止高危依赖变更。

### Infrastructure Smoke

该 Workflow 只在合并到 `main` 后或手动派发时运行，不对 Pull Request 分支执行 Docker Compose。这样可以避免未经合并的 Compose 文件在共享 Runner 的 Docker daemon 上运行。

运行内容：

- 校验 Docker Compose 配置。
- 启动 MySQL、Redis 和 Kafka。
- 等待健康检查通过。
- 分别验证 MySQL、Redis、Kafka 可连接。
- 失败时输出容器日志并清理卷。

每次运行会生成临时的 MySQL root 和应用密码，不把真实密码写入 Workflow 或命令行。

### Full Stack Smoke

Pull Request 只执行脚本语法和 Compose 配置检查，不启动容器。完整 smoke
只在 `main` 合并后或手动派发时使用 `infra/compose/docker-compose.full.yml`
从空卷启动系统，属于可信的发布后验收。

维护者在受信任 Pull Request 上添加 `run-full-stack-smoke` 标签时，也可以显式触发同一套容器验收；未打标签的 PR 不会运行 Docker 服务。

运行内容：

- 使用临时 MySQL、应用、Grafana 密码和 JWT Secret。
- 构建两个后端和统一前端/Nginx 镜像。
- 从空库执行主服务和选课服务 Flyway。
- 创建 Kafka 主主题及 DLT。
- 通过 Nginx 创建合成教务数据、教学任务并发布课表。
- 建立 Redis 选课快照，完成一次 Kafka 异步选课。
- 验证个人课表、教务容量、Prometheus target 和 Grafana。
- 失败时输出容器日志，结束后删除所有临时卷。

### Dependabot

依赖更新采用低噪声策略：

- 每月检查一次。
- Maven、npm、GitHub Actions 各自最多一个开放 PR。
- 同一生态的 minor/patch 更新合并为一个分组 PR。
- major 更新不自动创建 PR，由负责人按发布说明单独建任务。
- 安全漏洞告警和私有漏洞报告保持启用。

## 2. 启用顺序

1. 先合并包含 Workflow 的 PR。
2. 在 GitHub Actions 页面确认 Workflow 已成功运行。
3. 将 `Backend verify`、`Frontend build` 和 `Local Markdown links` 配置为 `main` 必需检查。
4. 观察一次完整回归后，再考虑调整必需评审规则。

## 3. 失败处理

- 不允许通过跳过测试或删除断言修复 CI。
- 外部依赖下载失败可重跑；代码或配置失败必须修复。
- 依赖扫描失败时，先确认漏洞影响和兼容升级方案。
- 不在日志中输出 Token、Cookie、`.env` 或个人数据。

## 4. 分支保护目标

- 至少一名非作者审批。
- Backend、Frontend、Docs 检查通过。
- 禁止强推和删除 `main`。
- 要求线性历史。
