# T20 浏览器验收、故障演练与答辩操作

以下步骤使用隔离的 T24 合成数据。每次只暂停一个依赖，完成恢复与对账后再开始下一个场景。

## 浏览器验收

启动前记录 `git rev-parse HEAD`，确认项目使用新的合成数据卷。用 `pnpm install --frozen-lockfile` 安装依赖，再运行 `pnpm exec playwright install chromium`。

| 套件 | 启动与运行 | 覆盖 |
| --- | --- | --- |
| 学生端受控 HTTP | 一个终端运行 `pnpm dev:student`，另一个运行 `pnpm exec playwright test` | 401 刷新、403、404 后重试、409、422、429、503、重复点击与幂等键、请求状态、窄屏与空周 |
| 教务端受控 HTTP | 一个终端运行 `pnpm dev:admin`，另一个设置 `$env:E2E_MODE = 'admin'` 后运行 `pnpm exec playwright test` | 基础数据空态、网关 HTML 413、会话过期、窄屏。使用 5174 端口 |
| 全栈浏览器 | 按下文顺序启动和播种，设置 `$env:E2E_MODE = 'demo'` | 使用 Nginx、MySQL、Redis 与 Kafka，经真实 HTTP API 复验教务发布、学生两轮、候补、退课、课表及目录回滚 |

可用 `E2E_BASE_URL` 指向同一次验收的本地端口。切换套件时重新设置或清除 `E2E_MODE` 和 `E2E_BASE_URL`。受控响应的页面结果与真实全栈结果分开记录。

### 全栈运行顺序

1. 运行 `pnpm demo:up`。用[工作流的首轮叠加步骤](../.github/workflows/full-stack-smoke.yml)生成仅供本次使用的内部 TLS 证书和导入凭证，启动 `docker-compose.first-round-e2e.yml` 并重启 `edge`。保留同一个 `COMPOSE_PROJECT_NAME`。临时凭证只放本地环境，证据仅保存测试结果。
2. 运行 `python scripts/full-stack-smoke.py --seed-e2e`。初始数据包含有余量班 `000001` 和满额班 `000002`。
3. 在 `E2E_MODE=demo` 下运行 `pnpm exec playwright test --grep 'edits demo prerequisites'`，先完成管理员浏览器排课和发布。失败时检查阻断原因，再准备首轮数据。
4. 运行 `python scripts/full-stack-smoke.py --first-round-env <合成轮次文件>`，把文件里的 `E2E_FIRST_ROUND_ID` 和 `E2E_FIRST_ROUND_CLASS_ID` 导出到 Playwright 所在终端，立即运行 `pnpm exec playwright test --grep-invert "edits demo prerequisites"`。只准备首轮时可用 `--grep "submits a first-round intent"` 单独复验该用例。首轮到期后，以新的合成环境重跑。
5. 记录通过、失败、跳过数量。首轮缺少夹具时会跳过，记录为待复验。测试期间保持 `demo:smoke` 停止，避免重建正在验证的实时选课状态。

### 保存证据

在合成环境设置 `$env:E2E_CAPTURE = '1'` 后运行 Playwright。套件会保存教务周课表、学生窄屏课表或空周以及教务 413 画面。建议将两次全栈运行写到不同 `--output` 目录，避免 Playwright 清除上次输出。另存文本报告或 `--reporter=json` 输出，在记录中写明 SHA、环境、套件、跳过项与可复验命令。

画面仅录业务页面。分享前检查截图、录屏和报告，排除登录输入、请求头、Cookie、内部地址及真实档案。演示材料只引用审核过的记录，原始日志留在隔离环境中。

## 故障注入

在干净的本地 T24 环境运行 `pnpm demo:up`，再运行 `python scripts/full-stack-smoke.py --fault-drills`。脚本先确认合成学生已选中课程，随后逐个停止和恢复依赖。Kafka 恢复后用原幂等键重放退课，再验证 MySQL 恢复后的培养方案和服务重启后的同一退课请求。终端输出可见响应、追踪号和恢复后的合成请求号。GitHub 上为 T20 PR 添加 `run-full-stack-smoke` 可以执行同一套脚本。浏览器用例可通过 `run-browser-e2e` 单独运行。

```powershell
function Invoke-DemoCompose {
    docker compose --env-file .env.full-stack.example -f infra/compose/docker-compose.full.yml @args
}
Invoke-DemoCompose ps
```

| 场景 | 操作 | 观察与恢复 |
| --- | --- | --- |
| Redis 不可用 | `Invoke-DemoCompose stop redis`，提交新实时请求 | 记录错误码、追踪号与原请求状态。用 `Invoke-DemoCompose start redis` 恢复，使用同一幂等键重试原操作。 |
| Kafka 不可用 | `Invoke-DemoCompose stop kafka`，提交新实时请求 | 记录暂不可用、处理中等实际状态。如已获得请求号，恢复 Kafka 后优先查原请求并核对状态是否推进。 |
| MySQL 不可用 | `Invoke-DemoCompose stop mysql`，查询培养方案和选课状态 | 记录页面实际响应。恢复 MySQL 后等待健康检查，核对请求状态、课表和班级容量。 |
| 服务重启 | `Invoke-DemoCompose restart enrollment-service` | 保留已记录的请求编号。恢复后读取同一请求并核对落库结果。 |

依赖恢复后，若应用仍不健康，先记录状态，再重启受影响的应用。`demo:smoke` 会重建 Redis 演示快照，故障演练尚在跟踪原请求时先保留现场。记录提交 SHA、场景、失败和恢复时间、HTTP 或页面状态、合成请求编号及最终业务结果。

## 答辩操作顺序

1. 管理员查看合成培养方案、先修规则和教学班版本，检查并发布测试学期排课。
2. 打开导入控制台，用重复课程展示错误清单。修正后保存第一批次，再以第一批次为基线预览学分变更并保存第二批次。打开第二批次查看来源版本，点击“回滚批次”，再点击“确认回滚”。确认第二批次仍可读取且标记为已回滚，从结果中打开恢复为当前批次的第一批次，核对原学分。
3. 教师登录查看自己的周课表并切换周次。教务用合成课表重新发布一次教室调整后，重新查询该周，核对“调整后的安排”和“上一版本的原安排”。学生展示首轮志愿、待发布状态和已发布结果，再演示实时选课、候补及退课。
4. 核对受理、确认、拒绝和待对账的页面提示。展示一项故障的恢复动作及恢复后原请求的最终状态。

## 实际演练记录

2026 年 12 月 12 日，GitHub Actions 在两套独立的 Compose 环境分别执行浏览器测试及停服恢复。验证分支的 [全栈运行记录](https://github.com/HaloYoreJade/dhu-academic-affairs-system/actions/runs/48928474927) 显示真实全栈 Playwright 5 项、受控浏览器用例 8 项及后端集成测试 64 项通过。管理员通过浏览器预览并发布了培养方案和学期排课。学生通过浏览器核对了抽签发布前后的首次志愿状态，完成了满额班候补和实时选退课。教师账号通过浏览器建立并绑定合成教师档案后，查询了连续两周的授课安排。教务导入用例通过重复课程检查、差异预览、来源版本查询和更正批次保存。桌面与窄屏用例检查了学生课表和教务周课表的横向溢出。

课程目录回滚加入后，真实 MySQL 环境的 Playwright 用例确认了取消与确认回滚、恢复上一有效批次、查询已回滚批次和 390 像素宽布局。该次运行通过 5 项全栈浏览器测试、8 项受控浏览器测试和 69 项后端集成测试，其中 5 项覆盖目录接口。Redis、Kafka、MySQL 和选课服务重启演练均通过。[回滚验收记录](https://github.com/HaloYoreJade/dhu-academic-affairs-system/actions/runs/48933397510)

课表调整验收重新发布了合成教学班的教室。Playwright 在教师周课表中核对了同一周的原教室和新教室，以及 390 像素宽布局。集成测试另外核对了学生和教师读取相同调整、未关联班级看不到调整、未改动周次保持空差异。[课表调整验收](https://github.com/HaloYoreJade/dhu-academic-affairs-system/actions/runs/48978937678)

| 场景 | 停止后观测 | 恢复验证 |
| --- | --- | --- |
| Redis | 退课 HTTP 503，原选课仍为 `CONFIRMED` | 原请求可继续查询 |
| Kafka | 退课 HTTP 503 | 使用原幂等键重放，返回同一请求编号，状态最终为 `CONFIRMED` |
| MySQL | 查询培养方案收到 HTTP 500 或网关 HTTP 504 | 恢复后再次返回同一已发布培养方案 |
| 选课服务重启 | 进程完成重启 | 仍能读取同一退课结果，个人课表已移除相应教学班 |

受控 HTTP 响应的浏览器用例独立于上述实际演练。
