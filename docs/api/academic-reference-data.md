# 教务基础数据接口

对应 T05 和 [Issue #5](https://github.com/RiceXi/dhu-course-selection-system/issues/5)。接口前缀为 `/api/v1/admin/academic`，需要 Bearer Token 和 `academic:write` 权限。

| 资源 | 业务表 | 附加必填字段 |
|---|---|---|
| `terms` | `academic_term` | `startsOn`、`endsOn` |
| `departments` | `department` | 无 |
| `majors` | `major` | `parentId` 为院系 ID |
| `class-groups` | `class_group` | `parentId` 为专业 ID，另填 `gradeYear` |
| `students` | `student` | `parentId` 为班级 ID |
| `teachers` | `teacher` | `parentId` 为院系 ID |

- `GET /{resource}` 返回 `items`、`total`、`page`、`size`。页码从 1 开始，默认每页 20 条，最多 100 条。可按 `?code=...` 精确筛选。
- `GET /{resource}/{id}` 查询单条记录。记录包含 `id`、`code`、`name`、`active`、`version` 及资源字段。
- `POST /{resource}` 新增并返回 HTTP 201。
- `PUT /{resource}/{id}` 更新或停用，提交上次读到的 `version`。版本冲突返回 HTTP 409。

写入必填 `code`、`name` 和 `active`。编号在同类资源中唯一，使用大写字母、数字、点、下划线或短横线，首字符为字母或数字，最多 40 字符。编号创建后保持稳定。日期使用 `yyyy-MM-dd`。停用保留 ID 和引用。审计与写入在同一数据库事务，只记录操作者、动作和资源 ID。学生和教师档案与认证账号在本批次分别管理。

新增一个合成院系的请求体示例

```json
{"code":"DEMO-CS","name":"演示计算机学院","active":true}
```

在教务端 `/#academic` 可登录后体验六类资源的维护。先建立院系，再建专业和班级，随后添加学生与教师。为相关记录填写其列表中显示的 ID。
