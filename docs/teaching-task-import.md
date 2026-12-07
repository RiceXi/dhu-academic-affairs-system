# T11 教学任务与教学班草稿

教学任务按学期、课程编号和开课学院唯一标识。一份请求包含该课程任务的全部教学班。创建前先登记 T05 学期和学院。有授课关系或面向专业时，使用已登记的教师和专业代号。

## 管理接口

以下接口均要求 `academic:write` 权限。字段类型和返回结构见 `campus-core` 的 OpenAPI 文档 `/v3/api-docs`。

- `POST /api/v1/admin/academic/teaching/tasks` 在同一事务内保存任务、教学班、关系、上课安排和审计记录。新草稿返回 HTTP 201。相同业务内容重提返回 HTTP 200，复用已有数据和来源。同一范围的草稿内容有差异，或选课序号已在同一学期使用时返回 HTTP 409。
- `GET /api/v1/admin/academic/teaching/tasks?termCode=20262027A` 按学期分页查询。可选 `courseCode` 精确筛选，`page` 从 1 开始，`size` 上限 100。
- `GET /api/v1/admin/academic/teaching/tasks/{id}` 返回任务及来源。班次在 `classes` 中，每项含内部 `id`、`version` 和 `section`。班次版本从 `0` 开始。
- `PUT /api/v1/admin/academic/teaching/tasks/{taskId}/classes/{classId}` 编辑指定教学班草稿。用详情返回的 `version` 填 `baseVersion`，并填写 `capacity`、`teacherCodes`、`majorCodes` 和 `meetings`。`majorPriority` 可省略。列表填空数组即可清空对应配置。
- 编辑保留教学班 ID、选课序号、班级序号、已采集人数和来源位置。保存成功返回班次和新版本。请求内容与当前配置相同会复用当前版本。过期版本提交不同配置、学期已发布课表或任务已离开草稿阶段时返回 HTTP 409。
- 教学班编辑和课表发布共用同一学期写锁。重新导入原草稿会返回当前教学任务，并保留已保存的人工编辑。

## 数据规则

- 选课序号或班级序号至少填写一个。选课序号在学期内唯一，班级序号在任务内唯一。编号使用字符串，保留前导零。
- 容量、申请人数和已录人数为非负整数。已录人数不得超过容量。缺失的两类人数保留空值，作为来源统计保存。
- 每段安排保存起止周、全周或单双周、星期、节次列表和可选的校区与地点。官网未安排上课时，草稿保留空安排。存在时间但缺地点时，地点保留为空。
- 教师和专业代号通过 T05 引用校验。优选专业原文保存在 `majorPriority`，供业务审核时核对。
- [离线导入工具](../tools/dhu-importer/README.md#生成教学任务草稿请求)可从已校验的 HTML 或 CSV 结果生成请求，保留来源、内容哈希和原行位置。排课冲突校验和发布见 [T12 排课说明](scheduling.md)。
