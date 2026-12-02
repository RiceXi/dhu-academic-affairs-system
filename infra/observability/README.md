# 本地可观测性

两个后端服务均暴露 Prometheus 指标：

- `campus-core`：`http://localhost:8080/actuator/prometheus`
- `enrollment-service`：`http://localhost:8081/actuator/prometheus`

## 启动

```powershell
Copy-Item .env.example .env
# 修改 .env 中的本地 Grafana 凭据
docker compose -f infra/observability/docker-compose.yml up -d
```

访问：

- Prometheus：`http://localhost:9090`
- Prometheus 告警规则：`http://localhost:9090/rules`
- Grafana：`http://localhost:3000`
- Grafana 总览面板：`Dashboards / Academic Affairs / Academic Affairs System Overview`
- 健康检查：`/actuator/health`
- 应用信息：`/actuator/info`

## 已供应内容

- Prometheus 采集 `campus-core` 和 `enrollment-service`。
- `alerts.yml` 提供服务不可用、5xx 比例、P95 延迟、429 限流、JVM 堆压力和数据库连接池告警。
- Grafana 自动供应 Prometheus 数据源和只读总览面板，无需手工导入。
- `.github/workflows/observability-smoke.yml` 使用 `promtool`、Compose、Prometheus API 和 Grafana API 验证配置。

告警阈值是课程演示环境的初始基线。压测或试运行后应根据实际环境、数据规模和业务 SLO 调整，不能把初始阈值写成生产结论。

## 配置

可观测性相关环境变量位于 `.env.example`：

- `PROMETHEUS_PORT`、`PROMETHEUS_IMAGE`
- `GRAFANA_PORT`、`GRAFANA_IMAGE`
- `GRAFANA_ADMIN_USER`、`GRAFANA_ADMIN_PASSWORD`

真实密码只能放在未跟踪的 `.env` 或部署平台的 Secret 中，禁止提交到 Git。
