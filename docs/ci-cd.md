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
