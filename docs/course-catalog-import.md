# 开课课程目录批次

教务人员先复核开课预览，再用[离线导入工具](../tools/dhu-importer/README.md#生成开课目录入库请求)生成 JSON 批次。排除的行应保留在本地复核报告中。目录可用于课程代码和开课学院查询。教学班、容量和排课明细由教学任务接口维护。

`POST /api/v1/admin/academic/catalog/batches` 接受 `termCode`、`source` 和 `courses`。学期须已在教务基础数据中登记。来源字段与[培养方案导入](curriculum-draft-import.md)相同。 `courses` 最多 5,000 条，每条包含字符串 `courseCode`、`courseName`、`credits`、`department` 和可选的 `sourceLocation`。来源位置用 `table` 和 `row`。

录入成功返回 HTTP 201 和 `batchId`、`termCode`、`courseCount`、`reused`、`rolledBackAt`。相同来源和相同内容重试返回 HTTP 200，复用已有批次，并返回其回滚时间（未回滚时为空）。新增、更新或省略部分课程后的提交会形成一个独立批次。目录保留课程和学院的源名称，课程库已有的名称会继续用于原有业务。

`GET /api/v1/admin/academic/catalog/batches/{batchId}?page=1&size=20` 返回学期、来源以及 `courses` 分页对象，包含 `items`、`total`、`page` 和 `size`。每页最多 100 条。接口要求 `academic:write`。

## 导入控制台

- `GET /api/v1/admin/academic/catalog/batches?termCode=20262027A&page=1&size=20` 按学期分页列出所有批次，最新批次 ID 在前。分页从 1 开始，`size` 为 1 至 100。每项包含 `batchId`、`termCode`、`sourceId`、`courseCount`、`createdAt`、`rollbackSupported`、`rolledBackAt` 和 `current`。详情返回相同的状态字段，可分页查看入库结果和完整来源。
- `POST /api/v1/admin/academic/catalog/batches/preview?baseBatchId=21` 接收与保存相同的 JSON。基线须来自同一学期。省略基线时将所有有效行列为新增。响应包含 `baseBatchId`、`added`、`modified`（含 `before` 和 `after`）、`missing`、`unchanged` 和 `reviewItems`。差异为本次请求的完整结果。行号变化不算课程内容变更，`missing` 只用于人工核对。
- `reviewItems` 非空时禁用提交。每项有 `field`、`reason` 和可能为空的 `sourceLocation`。例如 `{"field":"courses[3].courseCode","reason":"DUPLICATE_COURSE_CODE","sourceLocation":{"page":null,"table":1,"row":5}}`。字段类型、长度或必填校验用 `INVALID_FIELD`。原始文件解析异常从导入工具的本地预览报告取得，保留原表和行号。
- 目录接口接收预处理后的 `application/json`，每次 1 至 5,000 门。PDF、HTML 和 CSV 先使用导入工具在本地解析。直接发送文件返回 HTTP 415（`COMMON_415`）。当前 Compose 网关的整个请求体限制为 20 MiB。网关 HTTP 413 可能没有业务 JSON，前端提示“请求体超过网关限制，请缩小单次范围”。
- 所有操作使用 `academic:write`。按 `{code,message,data,traceId}` 读取业务响应。错误常见为 400 `COMMON_400`（格式、学期或分页）、403 `AUTH_403`（权限）、404 `COMMON_404`（指定批次不存在）。保存成功使用 `data.reused` 区分 201 新建与 200 复用。

### 回滚与更正

教务人员确认后调用 `POST /api/v1/admin/academic/catalog/batches/{batchId}/rollback`。HTTP 200 返回 `batchId`、`rolledBackAt`、`currentBatchId` 和 `alreadyRolledBack`。再次提交返回原回滚时间，`alreadyRolledBack` 为 `true`，并提供调用时同学期的当前批次。写操作与该学期的导入串行执行。首次回滚在同一事务写入 `COURSE_CATALOG_ROLLBACK` 审计。

每学期按批次 ID 选择最新未回滚的批次，适用批次的 `current` 为 `true`。回滚当前批次后，上一有效批次成为当前批次。全数回滚时 `currentBatchId` 为空。历史批次仍可读取和显式用于差异对比，回滚时间可查，`rollbackSupported` 为 `false`。

回滚的范围是学期目录版本。课库中的共享课程编码、教学班、已发布课表和培养方案由各自的业务流程维护。更正时使用复核后的输入新建批次。重送相同的旧请求只返回历史批次，采用新来源版本或更正内容才能建立新批次。
