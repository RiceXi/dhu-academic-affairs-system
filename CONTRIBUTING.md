# 开发与协作入口

本仓库是四人课程项目，采用 GitHub Issue、Pull Request、代码评审和任务验收协作。所有成员必须先阅读：

- [工程与协作开发指南](docs/engineering-collaboration-guide.md)
- [任务分工与贡献统计](docs/task-division-and-statistics.md)
- [团队成员与角色](docs/team-roster.md)
- [开发计划、技术栈与任务清单](docs/development-plan.md)
- [东华大学教务系统参考分析](docs/dhu-reference-analysis.md)
- [GitHub 建库与配置清单](docs/github-setup.md)
- [安全策略](SECURITY.md)

## 快速规则

当前成员：

- A：[RiceXi](https://github.com/RiceXi)
- B：[sonetto619](https://github.com/sonetto619)
- C：[carrotxty](https://github.com/carrotxty) / [carrot-xty](https://github.com/carrot-xty)（同一成员双账号）
- D：[HaloYoreJade](https://github.com/HaloYoreJade)

1. `main` 分支始终保持可运行、可演示。
2. 禁止直接向 `main` 推送或强推已有共享分支。
3. 每个改动必须有 Issue 或任务编号；分支名包含任务编号。
4. 每位成员同一时间最多保留一个主要实现 PR 和一个评审 PR。
5. PR 合并前必须通过当前质量门禁，并获得另外三名成员中任意一名非作者评审；GitHub Actions 启用后，CI 自动成为必过门禁。
6. 所有 PR 只需任意一名非作者评审通过即可合并。高风险 PR 建议优先由了解相关模块的成员评审，但不再强制第二名评审。
7. 任务只有在满足完成条件、验收证据和文档要求后才能进入 Done。
8. 不使用代码行数、提交次数或 AI 生成量评价贡献。
9. AI 可以参与开发，但最终提交必须由人类理解、验证、评审和承担责任。
10. 禁止向 AI 工具或公开仓库发送密码、Token、Cookie、个人成绩、个人课表、未公开数据库数据等敏感信息。
11. PR 大小按有效评审量衡量；大型任务允许一次开发，但应拆成按契约、后端、前端、测试和发布组织的可评审 PR。

## 常用流程

```text
Issue/任务确认
  -> 创建分支
  -> 实现与测试
  -> 提交 PR
  -> 人工评审
  -> 质量门禁通过（Actions 启用后包含 CI）
  -> Squash Merge
  -> 验收并更新统计
```

## 命名

分支：

```text
feat/T14-realtime-capacity
fix/123-withdrawal-idempotency
docs/T06-data-source-register
test/T21-load-baseline
chore/T02-ci-bootstrap
```

提交信息：

```text
feat(enrollment): implement idempotent withdrawal
fix(scheduling): reject room conflict on odd weeks
test(enrollment): cover delayed seat release
docs(team): define AI usage disclosure
```

PR 标题：

```text
[T14] feat(enrollment): implement realtime seat reservation
[T06] docs(data): register public teaching plan sources
```

## AI 使用声明

只要 AI 实质参与代码、测试、SQL、配置、采集脚本或文档内容，PR 的“AI 使用声明”必须填写：

- 使用的工具。
- 影响范围。
- AI 生成或修改的内容。
- 人工验证方式。
- 是否涉及第三方代码、依赖或许可证检查。
- 是否存在未解决的问题。

AI 不能作为 Reviewer、Code Owner 或最终验收人。AI 评审只能作为附加检查，不能替代人类评审。

## 数据与公开仓库边界

公开仓库中不得提交：

- 账号、密码、Token、Cookie、私钥和 `.env`。
- 学生成绩、个人课表、身份证号、联系方式等个人信息。
- 未经授权的教务系统页面、数据库导出和内部日志。
- 真实生产密钥、数据库连接串或学校内部服务凭据。
- 版权或许可证不明确的第三方代码和大文件。

采集数据必须记录来源、获取时间、内容哈希、解析器版本和脱敏处理。

## 遇到争议

- 业务规则有争议：由 C 整理教务依据，团队确认后写入 ADR。
- 并发与性能有争议：由 B 提供测试或压测证据。
- 平台与安全有争议：由 A 提供威胁、权限和部署影响分析。
- 前端体验有争议：由 D 提供可运行原型和可用性检查。
- 仍无法达成一致时，记录方案、证据和取舍，由指导教师或课程要求决定。
