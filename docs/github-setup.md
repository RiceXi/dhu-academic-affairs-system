# GitHub 公开仓库创建与配置清单

> 主责：成员 A
> 当前状态：仓库、协作、分支保护、GitHub Actions 和 Projects 均已启用；本文件转为维护和复核清单。

## 1. 创建仓库前

- [ ] 确认仓库名称、简介和可见性。
- [ ] 确认许可证。当前默认使用 MIT；团队如不同意，必须在首次公开发布前修改。
- [ ] 检查 Git 分支为 `main`。
- [ ] 检查 `git status`，不提交 `.env`、原始数据、日志和个人信息。
- [ ] 完成首次本地提交。

推荐仓库简介：

```text
大学教务系统：第一次志愿随机录取、第二次实时选课、集中退课、课表与教务管理。
```

## 2. 创建公开仓库

- 创建空的公开仓库，不要额外生成 README、许可证或 `.gitignore`。
- 添加本地 `origin`。
- 将本地 `main` 推送为远程 `main`。
- 确认 GitHub 上只出现预期文件，没有 `tmp/`、`data/raw/`、数据库导出和本地配置。

## 3. 邀请成员

- [x] 邀请 A：`RiceXi`，仓库所有者。
- [x] 邀请 B：`sonetto619`，Write 权限。
- [x] 邀请 C 主账号：`carrotxty`，Write 权限。
- [x] 邀请 C 备用账号：`carrot-xty`，Write 权限。
- [x] 邀请 D：`HaloYoreJade`，Write 权限。
- [x] 记录成员与 A/B/C/D 的对应关系。
- [x] 更新 `.github/CODEOWNERS`。

## 4. 分支保护

对 `main` 启用：

- [x] 禁止直接 Push。
- [x] 禁止 Force Push。
- [x] 禁止删除分支。
- [x] 合并前必须创建 Pull Request。
- [x] 至少一名非作者审批。
- [x] 新提交后自动撤销旧审批。
- [x] 所有评审对话解决后才能合并。
- [x] 要求线性历史。

当前必需状态检查：

- [x] `Backend verify`
- [x] `Frontend build`
- [x] `Local Markdown links`
- [x] `Dependency review`

## 5. 合并策略

- 允许 Squash Merge。
- 默认关闭 Merge Commit 和 Rebase Merge，减少历史分叉。
- 合并后自动删除功能分支。
- `main` 保持可运行。

## 6. Issues 与 Projects

启用：

- Issues。
- Projects。

可以暂不启用：

- Wiki。
- Discussions。

首批 Projects 字段见 [任务分工与贡献统计](task-division-and-statistics.md)：

```text
Task ID
Status
Priority
Size
Owner
Reviewers
Area
AI Usage
Evidence
Reopened
Blocked
```

## 7. 标签

建库后创建以下标签，Issue 模板才能完整生效：

```text
type:feature
type:bug
type:tech
type:test
type:docs
priority:p0
priority:p1
priority:p2
size:s
size:m
size:l
area:platform
area:enrollment
area:academic
area:data
area:frontend
area:qa
ai-assisted
needs-data
security
blocked
```

## 8. CODEOWNERS

四名成员已确认，`.github/CODEOWNERS` 使用：

```text
* @RiceXi @sonetto619 @carrotxty @carrot-xty @HaloYoreJade
```

含义：

- 四人中任意一人可满足 CODEOWNERS 审批。
- 不固定专属 Reviewer。
- 所有 PR 只需任意一名非作者评审通过。

## 9. 安全设置

- [ ] 启用 Secret Scanning。
- [ ] 启用 Dependabot Alerts。
- [ ] 启用 Private Vulnerability Reporting。
- [ ] 检查 Actions 权限默认最小化；Actions 未启用时保持关闭。
- [ ] 不把学校账号、Cookie、数据库导出和个人页面截图上传到公开仓库。

## 10. GitHub Actions 当前流程

已启用：

- `backend-ci`：格式、编译、单元测试。
- `frontend-ci`：类型检查与生产构建。
- `security-ci`：Dependency Review。
- `docs-ci`：Markdown 链接与模板检查。
- `infra-smoke`：基础设施 Compose 启动验证。
- `observability-smoke`：Prometheus、Grafana 和告警配置验证。
- `full-stack-smoke`：PR 配置检查；`main` 或手动派发时执行空库全栈验收。

完整容器验证不得在未合并的 Pull Request 上运行不可信代码。

## 11. 建库完成标准

- 远程 `main` 与本地一致。
- 另外三人已加入。
- 分支保护生效。
- CODEOWNERS 使用真实账号。
- Issues、Projects 和标签可用。
- 安全功能已启用。
- README、CONTRIBUTING、SECURITY 和 LICENSE 可访问。
- 仓库中没有个人信息、凭据和原始采集数据。
