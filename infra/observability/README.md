# 本地可观测性

两个后端服务均暴露 Prometheus 指标：

- `campus-core`：`http://localhost:8080/actuator/prometheus`
- `enrollment-service`：`http://localhost:8081/actuator/prometheus`

启动本地 Prometheus：

```powershell
docker compose -f infra/observability/docker-compose.yml up -d
```

访问：

- Prometheus：`http://localhost:9090`
- 健康检查：`/actuator/health`
- 应用信息：`/actuator/info`

当前仅提供基础指标采集。Grafana 面板和告警规则随部署环境完善。
