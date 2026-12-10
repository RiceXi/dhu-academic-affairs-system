# T10 培养方案导入与发布

培养方案按入学年级、专业和版本唯一标识。专业编号来自 T05。版本可使用字母、数字、点、下划线和短横线，以字母或数字开头，最长 64 个字符。请求中的专业编号、版本、课程编号和建议学期会统一为大写。

[导入工具](../tools/dhu-importer/README.md#生成培养方案草稿请求)可将已复核的培养方案批次转换为单个方案请求。请求字段和返回结构见 `campus-core` 的 OpenAPI 文档 `/v3/api-docs`。

## 预览与草稿保存

以下接口均要求 `academic:write` 权限。

- `POST /api/v1/admin/academic/curriculum/plans/preview` 校验来源、专业、重复课程、课程性质和方案日期。返回复核项，以及与已保存同版本相比的新增、修改前后值和待确认缺失课程。基础格式错误通过 HTTP 400 返回字段路径。
- `POST /api/v1/admin/academic/curriculum/plans` 接收同一请求。新版本在一个事务中保存草稿、课程名称和学分的版本快照、课程类别、学时、来源、行位置及审计记录，返回 HTTP 201。相同业务内容重提返回 HTTP 200 和原草稿。若同版本已有不同内容，返回 HTTP 409，可按预览结果检查差异，再使用独立的版本编号保存修订。
- `GET /api/v1/admin/academic/curriculum/plans/{id}` 返回任意状态的方案及其课程和来源。预览和保存保留已有版本。

整数型学时可留空，缺失值保留为空。建议学期为 `1A` 至 `4B`。课程性质支持必修 `REQUIRED`、选修 `ELECTIVE` 和限选 `RESTRICTED_ELECTIVE`。未知值进入复核。原表没有给出课程类别时可留空。

## 教务发布

- `GET /api/v1/admin/academic/curriculum/plans?majorCode=DEMO-CS&gradeYear=2026` 返回该专业和年级的版本列表。状态为 `DRAFT`（草稿）、`PUBLISHED`（已发布）或 `ARCHIVED`（已归档）。
- 教务核对草稿后，用 `POST /api/v1/admin/academic/curriculum/plans/{id}/publish` 发布。首次发布提交 `{"basePlanId":0}`，替换时提交当前 `PUBLISHED` 版本的 ID。成功返回 HTTP 200 和发布后的版本摘要。
- 同一专业和入学年级同时只有一个已发布版本。发布会立即生效，并在同一事务中归档旧版本、写入发布状态和审计。来源中的起止日期随版本展示。
- 重提当前已发布版本会返回原结果。基线已变化或目标已归档时返回 HTTP 409。需要恢复旧方案时，可用其内容保存一份新版本，再按同一流程发布。

## 学生查询

`GET /api/v1/curriculum/me` 使用登录学生账号及其行政班的专业和入学年级查找已发布方案。账号通过[排课账号绑定](scheduling.md#管理接口)关联到学生档案。未绑定、档案已停用或对应年级专业尚未发布时返回 HTTP 404。

`data.version` 包含版本摘要，`data.courses` 包含课程代码、名称、学分、建议学期、类别、性质及学时。来源文件字段和原行定位保留在教务详情里。
