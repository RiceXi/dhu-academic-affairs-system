# 开课课程目录批次

教务人员先复核开课预览，再用[离线导入工具](../tools/dhu-importer/README.md#生成开课目录入库请求)生成 JSON 批次。排除的行应保留在本地复核报告中。目录可用于课程代码和开课学院查询。教学班、容量和排课明细由教学任务接口维护。

`POST /api/v1/admin/academic/catalog/batches` 接受 `termCode`、`source` 和 `courses`。学期须已在教务基础数据中登记。来源字段与[培养方案导入](curriculum-draft-import.md)相同。 `courses` 最多 5,000 条，每条包含字符串 `courseCode`、`courseName`、`credits`、`department` 和可选的 `sourceLocation`。来源位置用 `table` 和 `row`。

录入成功返回 HTTP 201 和 `batchId`、`termCode`、`courseCount`、`reused`。相同来源和相同内容重试返回 HTTP 200，复用已有批次。新增、更新或省略部分课程后的提交会形成一个独立批次。目录保留课程和学院的源名称，课程库已有的名称会继续用于原有业务。

`GET /api/v1/admin/academic/catalog/batches/{batchId}?page=1&size=20` 返回学期、来源以及 `courses` 分页对象，包含 `items`、`total`、`page` 和 `size`。每页最多 100 条。接口要求 `academic:write`。
