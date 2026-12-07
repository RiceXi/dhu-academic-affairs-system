# 集成快照：integration-01

> 快照日期：2026-12-07
> 对应提交：`52cda7c`
> 统计人：A / RiceXi
> 状态：集成过程快照，不是最终课程贡献评分

## 说明

本快照记录当前 `main` 中已有合并证据的工作，以及仍在评审或验收中的任务。已合并不等于课程验收通过；在负责人完成验收、确认质量系数和补齐证据前，不计算最终交付点和贡献百分比。

## 合并交付

| 成员 | 任务 | 合并证据 | 当前状态 |
|---|---|---|---|
| A / RiceXi | T02 平台基础与 Compose 验证 | PR #29、#51 | 已合并，待最终验收 |
| A / RiceXi | T03 统一 API、Trace、OpenAPI、健康检查 | PR #29 | 已合并，待最终验收 |
| A / RiceXi | T04 JWT、Refresh Token、限流、客户端 IP 和审计 | PR #29、#48、#50 | 已合并，待最终验收 |
| A / RiceXi | T04 管理员用户与角色管理 | PR #61 | 评审中 |
| A / RiceXi | T22 Prometheus、Grafana、告警与烟雾测试 | PR #33、#53 | 已合并，待最终验收 |
| A / RiceXi | T25 CI 质量门禁 | PR #33 | 已合并，待最终验收 |
| B / sonetto619 | T13 第一次志愿契约与 HTTP 适配 | PR #32、#46、#52 | 部分交付，随机录取和持久化仍待完成 |
| B / sonetto619 | T14/T15 Redis 原子预占、退课和候补 | PR #54、#56 | 已合并，待最终验收 |
| B / sonetto619 | T16 Kafka 异步落库、死信修复和对账 | PR #55、#56 | 已合并，待最终验收 |
| B / sonetto619 | T21 压测脚本、逐班对账和实测报告 | PR #57 | 已合并；持续 10,000 RPS 目标未达标，任务未关闭 |
| D / HaloYoreJade | T18 第一次志愿学生端流程 | PR #59；原 #58 由 #59 替代 | 部分交付，课程目录和第二轮页面仍待完成 |

C 当前没有已合并到 `main` 的功能交付，数据采集、培养方案、排课和导入任务仍在开放 Issue 中。

## 协作记录

| 成员 | 已记录证据 |
|---|---|
| A / RiceXi | 审核并合并 PR #52、#54、#55、#56、#57；维护仓库规则、Projects、CI、可观测性和 PR 替换处理 |
| B / sonetto619 | 完成实时选退课、投递与压测实现；响应 Copilot 并发、幂等和迁移意见 |
| C / carrotxty / carrot-xty | 审批 PR #50、#51、#53；数据与教务任务尚待合并 |
| D / HaloYoreJade | 实现第一次志愿学生端；原始 fork PR #58 因不可维护者编辑，由 PR #59 替代 |

## 风险与未完成项

- T04 管理员身份管理仍等待非作者评审。
- T13 随机录取、批次处理和正式持久化尚未完成。
- T18 课程目录、第二轮选课、退课和课表页面尚未完成。
- T21 仅证明了脚本和单机边界，未达到正式 10,000 RPS 持续 3 至 5 分钟目标。
- C 的数据采集、培养方案、教学班、排课和导入任务仍为 P0 关键路径。
- T24 全栈 Compose、Nginx、空库部署和演示材料尚未开始实现，由 Issue #62 跟踪。
- 当前任务分布明显偏向 A/B，后续集成评审应优先为 C/D 减少阻塞并重新平衡任务量。

## 证据入口

- 任务与质量规则：[任务分工与贡献统计](../task-division-and-statistics.md)
- 开发计划：[开发计划](../development-plan.md)
- CI：[ci-cd.md](../ci-cd.md)
- 可观测性：[observability-runbook.md](../observability-runbook.md)
- 实时选课：[realtime-enrollment-guide.md](../realtime-enrollment-guide.md)
- 压测报告：[realtime-performance.md](../realtime-performance.md)
