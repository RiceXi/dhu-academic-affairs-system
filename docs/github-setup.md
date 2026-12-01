# GitHub 公开仓库创建与配置清单

> 主责：成员 A
> 当前原则：先完成仓库、协作和工程骨架；GitHub Actions 在系统基本成型、构建命令稳定后再启用。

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

- [ ] 禁止直接 Push。
- [ ] 禁止 Force Push。
- [ ] 禁止删除分支。
- [ ] 合并前必须创建 Pull Request。
- [ ] 至少一名非作者审批。
- [ ] 新提交后自动撤销旧审批。
- [ ] 所有评审对话解决后才能合并。
- [ ] 要求线性历史。

当前阶段不强制状态检查。等 GitHub Actions 启用后，再增加：

- [ ] 后端构建与测试检查。
- [ ] 前端类型检查与构建检查。
- [ ] 依赖与敏感信息检查。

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

## 10. GitHub Actions 启用时机

GitHub Actions 不在建库时强制启用。满足以下条件后再创建流水线：

1. Maven/pnpm 工程骨架已经可构建。
2. 后端单元测试和前端类型检查命令稳定。
3. Docker Compose 配置可重复启动。
4. CI 不依赖个人机器、个人账号或未公开数据。
5. 团队已确认测试运行时间和缓存策略。

启用后优先添加：

- `backend-ci`：格式、编译、单元测试。
- `frontend-ci`：类型检查、Lint、构建。
- `security-ci`：依赖扫描和敏感信息检查。
- `docs-ci`：Markdown 链接与模板检查。

不要在工程尚未成型时提交空跑、永远失败或伪造结果的 Workflow。

## 11. 建库完成标准

- 远程 `main` 与本地一致。
- 另外三人已加入。
- 分支保护生效。
- CODEOWNERS 使用真实账号。
- Issues、Projects 和标签可用。
- 安全功能已启用。
- README、CONTRIBUTING、SECURITY 和 LICENSE 可访问。
- 仓库中没有个人信息、凭据和原始采集数据。
