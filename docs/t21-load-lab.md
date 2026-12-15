# T21 独立压测环境

本环境把服务端和发压端分开。服务端运行两个 `enrollment-service` 实例，共享隔离的 MySQL、Redis 和 Kafka，由专用 Nginx 做最小连接数转发。发压端只运行 `perf/run.py`、k6 和造数/对账脚本。

## 服务端拓扑

| 组件 | 默认宿主端口 | 说明 |
|---|---:|---|
| Nginx | `18081` | 只代理 `/api/v1/enrollment/` 到两个应用实例 |
| MySQL | `19306` | 独立 `t21_perf` 数据库，用户 `t21` |
| Redis | `16379` | 独立 AOF 实例，不做容量驱逐 |
| Kafka | `19092` | 12 分区，两个实例各 6 个消费线程 |
| App A/B | 不暴露宿主端口 | 同一镜像、同一消费组，由 Nginx 负载均衡 |

该 Compose 仅用于隔离实验网络和合成数据，不得连接真实学校数据库，也不得复用真实 JWT 密钥。

## 首次启动

在服务端仓库根目录执行：

```powershell
.\scripts\t21-lab.ps1 init
.\scripts\t21-lab.ps1 up
```

`init` 只在本地创建：

- `.env.t21`：被 Git 忽略，包含 MySQL 随机密码和端口。
- `$HOME/.dhu-t21/jwt.key`：被 Git 忽略，作为压测 JWT 的独立密钥。

`up` 会临时把密钥注入服务进程环境，构建并启动双实例拓扑。默认端口绑定 `0.0.0.0`，便于实验网内的独立发压机访问；如只在本机运行，把 `.env.t21` 中的绑定地址改成 `127.0.0.1`。

## 连通性检查

先在服务端本机运行低负载：

```powershell
.\scripts\t21-lab.ps1 smoke-registration
.\scripts\t21-lab.ps1 smoke-withdrawal
```

成功后，每场应输出 `seed.json`、`k6.json`、`resources.json`、`audit.json` 和 `summary.json`，且 `audit.passed=true`。

## 独立发压机

发压机安装 Python 3.12+、k6 2.4.0 和依赖：

```powershell
python -m pip install -r perf/requirements.txt
```

复制代码后仍使用同一脚本。把服务端 `$HOME/.dhu-t21/jwt.key` 通过受控渠道复制到发压机，设置 `T21_KEY_FILE` 指向该文件，并通过 `T21_MYSQL_PASSWORD` 提供数据库密码；发压机不会自动生成另一把密钥。然后通过参数指向服务端实验地址：

```powershell
.\scripts\t21-lab.ps1 smoke-registration `
  -BaseUrl http://SERVER_PRIVATE_IP:18081 `
  -RedisHost SERVER_PRIVATE_IP -RedisPort 16379 `
  -MysqlHost SERVER_PRIVATE_IP -MysqlPort 19306
```

`T21_MYSQL_PASSWORD` 必须与 `.env.t21` 一致。纯发压机建议只使用环境变量，不复制服务端 `.env.t21`。

## 负载场景

每一阶必须使用新轮次，并等待上一阶 audit 完成。

```powershell
.\scripts\t21-lab.ps1 peak-registration -Run 8101
.\scripts\t21-lab.ps1 peak-withdrawal -Run 8102
```

默认参数：

- `10,000 RPS`
- `180 秒`
- `30,000` 学生、`1,500` 班
- `64` 初始 VU、`400` 最大 VU
- `180` 秒排空

生产多机参考峰值如下；个人电脑课程最终验收允许使用 30 秒短峰值证明保护、积压、恢复和对账，不把多机 180 秒持续容量作为个人设备硬门槛：

| 场景 | Run | Rate | Seconds |
|---|---:|---:|---:|
| 第二次选课 | 新编号 | 10,000 | 180 |
| 集中退课 | 新编号 | 10,000 | 180 |
| 选课稳定期 | 新编号 | 3,000 | 600 |

报告必须保留服务端和发压机资源、两个应用实例日志、Prometheus 指标、Kafka lag、MySQL 提交速率、Redis 未结算量以及对账结果。只凭客户端 P95/P99 不能证明数据正确或容量达标。

## 生产参考验收条件

- `matches_formal_peak_rate_and_duration=true`
- 计划 POST 全部投放且实际 HTTP 速率接近目标
- 意外错误率 `< 0.1%`
- 已受理写请求 P95 `< 300 ms`、P99 `< 800 ms`
- 所有抽样终态在 3 秒内可见
- Redis 与 MySQL 事件 ID 集合一致
- 排空后无未结算事件
- 每班容量、占用和 Redis 可用数一致
- 两场分别产出独立 `summary.json` 和主机/中间件指标

本次个人电脑最终验收结果见 [实时压测报告](realtime-performance.md)。smoke、1,000/3,000 RPS 阶梯和 10,000 RPS 短峰值的实际测量、保护响应、恢复和全部对账均已记录，因此课程项目 T21 视为通过；上述生产多机条件保留为后续扩容验收参考。

停止服务端但保留数据：

```powershell
.\scripts\t21-lab.ps1 down
```

若需要重新从空库开始，必须显式删除 `dhu-t21-lab` 的卷；不要在生产或共享环境执行。
