# 教务系统前端联调指南

覆盖教务基础数据、培养方案、教学班、排课和已发布周课表。认证和选课接口分别由 campus-core 和 enrollment-service 提供。

## 连接后端

- 本地 `campus-core` 默认运行在 `http://localhost:8080`。启动方式见[项目本地开发说明](../../README.md#本地开发)。启动 Spring Boot 的环境需提供本地 MySQL 和 JWT 配置，`.env.example` 列出了变量名。
- 学生端 Vite 默认使用 `5173`，教务端使用 `5174`。开发时直接请求相对路径 `/api/v1/...`。学生端将 `/api/v1/enrollment/**` 转发到 `8081`。其余学生端 API 及教务端 API 转发到 `8080`。
- 后端启动后可在 `/swagger-ui.html` 调试，`/v3/api-docs` 返回 OpenAPI JSON。需要登录的请求使用 `Authorization: Bearer <accessToken>`，JSON 请求使用 `Content-Type: application/json`。

## 登录和统一响应

- `POST /api/v1/auth/login` 提交 `{ "username": "...", "password": "..." }`。从 `data` 读取 `accessToken`、`refreshToken`、`tokenType`、`expiresInSeconds`、`refreshExpiresInSeconds` 和 `user`。
- `POST /api/v1/auth/refresh` 和 `POST /api/v1/auth/logout` 均提交 `{ "refreshToken": "..." }`。刷新成功后替换前端持有的两个令牌，同一个会话只发起一次刷新请求。收到 `AUTH_401_REFRESH` 时重新登录。退出接口可重复调用。登录和刷新收到 HTTP 429 时稍后重试。[认证接口文档](auth.md)
- `GET /api/v1/auth/me` 返回 `{ username, displayName, authorities }`。前端按 `authorities` 显示管理入口，后端同时校验实际权限。管理教务、培养方案、教学班和排课需要 `academic:write`。
- 成功响应统一为 `{ code: "OK", message, data, traceId }`。分页结果在 `data` 下，字段是 `items`、`total`、`page`、`size`。页码从 1 开始，默认 20 条，上限 100 条。排查问题时记录 `traceId`。
- 普通失败响应的 `data` 为 `null`。`AUTH_401` 表示会话缺失或过期，可以回到登录页。登录时的 `AUTH_401_CREDENTIALS` 在表单内显示。权限不足为 `AUTH_403`，参数不合法为 `COMMON_400`，记录不存在为 `COMMON_404`，版本或内容冲突为 `COMMON_409`。排课发布冲突的响应会附带冲突数据。
- 内部 `id` 和版本号用数字。课程代码、选课序号、班级序号等业务编号用字符串，保留前导零。日期用 `YYYY-MM-DD`，节次钟表时间用 `HH:mm:ss`，带时区时间用 ISO 8601。可空字段在页面上保留空值，容量等字段的 `0` 可正常显示。
- `GET /api/v1/admin/ping` 可验证管理员访问。拥有 `audit:read` 的账号可用 `GET /api/v1/admin/audit-logs` 读取最近最多 100 条审计记录，`data` 直接是数组。

## 教务基础数据

接口前缀为 `/api/v1/admin/academic`。资源名有 `terms`、`departments`、`majors`、`class-groups`、`students` 和 `teachers`。

- `GET /{resource}?page=1&size=20&code=DEMO-CS` 分页查询，`code` 可省略。
- `GET /{resource}/{id}` 查询详情，`POST /{resource}` 创建并返回 HTTP 201，`PUT /{resource}/{id}` 修改或停用。
- 创建请求填写 `code`、`name`、`active` 和资源所需字段。更新时一并提交最近读取的 `version`。院系、专业、班级之间的 `parentId` 使用列表返回的内部数字 ID。
- 学期需要 `startsOn` 和 `endsOn`。专业和教师的 `parentId` 指向院系，行政班的 `parentId` 指向专业并另填 `gradeYear`，学生的 `parentId` 指向行政班。

各表单的必填字段和初始化顺序见[教务基础数据接口](academic-reference-data.md)。仓库中的[教务基础数据页面](../../apps/web-admin/src/AcademicPanel.vue)已有调用示例。

## 培养方案和教学班导入

### 培养方案

- `POST /api/v1/admin/academic/curriculum/plans/preview` 用草稿 JSON 预览。最外层必填 `gradeYear`、`majorCode`、`planVersion`、`source` 和 `courses`。
- 每门课必填 `courseCode`、`courseName`、`credits`、`suggestedTerm`。`source` 包含 `sourceId`、`sourceUrl`、`fetchedAt`、`contentHash`、`parserVersion`、`rawFileId`。使用离线工具生成的草稿时直接保留这些字段。
- 预览的 `data.reviewItems` 用于展示待复核字段和原行位置，`added`、`modified`、`missing` 用于展示差异。每条 `modified` 包含 `before` 和 `after`。建议学期使用 `1A` 至 `4B`。
- `POST /api/v1/admin/academic/curriculum/plans` 提交同一个草稿 JSON。新建返回 HTTP 201，重复提交相同业务内容返回 HTTP 200 和 `reused: true`。从 `data.draft.id` 取 ID，再用 `GET /api/v1/admin/academic/curriculum/plans/{id}` 读详情。
- `GET /api/v1/admin/academic/curriculum/plans?majorCode=DEMO-CS&gradeYear=2026` 的 `data` 是版本摘要数组，可按 `status` 区分草稿、已发布和已归档版本。发布草稿用 `POST /api/v1/admin/academic/curriculum/plans/{id}/publish`，首次传 `{"basePlanId":0}`，替换时传当前已发布版本的 ID。收到 HTTP 409 后刷新列表，重新确认发布目标。
- 学生页面用 `GET /api/v1/curriculum/me`。从 `data.version` 读取版本摘要，从 `data.courses` 展示课程和学时。收到 HTTP 404 时显示「暂未查询到适用于你的已发布培养方案」。

[培养方案字段和行为](../curriculum-draft-import.md)

### 课程先修关系

- `GET /api/v1/admin/academic/courses/{courseCode}/prerequisites` 返回 `courseCode`、`version` 和当前直接先修课编号 `prerequisiteCourseCodes`。未配置时版本为 `0`，列表为空。
- `PUT` 同一路径提交 `{"baseVersion":0,"prerequisiteCourseCodes":["010011","010012"]}`。空数组清空配置。课程须已登记。重复提交相同配置沿用当前版本。
- 收到 HTTP 409 时查看返回消息。版本冲突需要刷新后重试，循环先修需要修正配置。接口使用 `academic:write`。选课阶段的先修判定由选课规则及已修课程记录完成。

### 课程替代与学分抵充

教务端可按入学年级、专业、培养方案版本和原课程代码查询学院已确认的替代方案。一个方案可以包含多门必须共同修读的课程，多组方案之间任选一组。写入和撤销使用 `baseVersion`，并保留学院认定依据。接口与示例见[课程替代规则](../course-substitutions.md)。

### 教学班

- `GET /api/v1/admin/academic/teaching/tasks?termCode=20262027A&page=1&size=20` 分页查询，可加 `courseCode` 筛选。
- `POST /api/v1/admin/academic/teaching/tasks` 保存一门课在同一学期、同一学院下的教学任务。必填 `termCode`、`courseCode`、`courseName`、`departmentCode` 和 `classes`。每个班填写 `capacity`，以及 `selectionNo` 或 `classNo`。教师和专业使用已登记的代号。
- `appliedCount` 和 `enrolledCount` 可以留空。如果填写，均使用非负整数，且 `enrolledCount` 不得超过 `capacity`。未排课的教学班可以先保存草稿。
- 新建返回 HTTP 201，相同内容重提返回 HTTP 200 和 `reused: true`。任务 ID 位于 `data.draft.task.id`。用 `GET /api/v1/admin/academic/teaching/tasks/{id}` 取详情。详情的 `data.classes[]` 每项形如 `{ id, version, section }`，排课要用这里的 `id` 作为 `teachingClassId`。
- 教务修改教学班用 `PUT /api/v1/admin/academic/teaching/tasks/{taskId}/classes/{classId}`。将详情返回的 `version` 作为 `baseVersion`，同时提交容量、教师、面向专业和分段上课安排。HTTP 409 时重新读取详情和学期发布状态。

离线导入工具会生成 `curriculum-draft-*.json` 和 `teaching-draft-*.json`。前端可以读取这两类 JSON，将对象作为请求体提交。PDF、HTML 和 CSV 的解析在[离线导入工具](../../tools/dhu-importer/README.md)完成。[教学班字段和行为](../teaching-task-import.md)

### 开课课程目录

审核后的课程目录可通过 `POST /api/v1/admin/academic/catalog/batches` 整批保存。控制台可按学期查询批次，在保存前比较同学期历史批次并读取结构化错误。通过返回的 `batchId` 分页读取课程和来源，根据 `current` 和 `rolledBackAt` 显示批次状态。确认回滚后调用 `POST /api/v1/admin/academic/catalog/batches/{batchId}/rollback`，用返回的 `currentBatchId` 展示新的当前批次。目录中的学院保留原表名称。教学班继续通过教学任务接口维护。[开课目录导入控制台](../course-catalog-import.md#导入控制台)

## 排课维护和发布

1. 读取教学任务和班次 ID，再用 `GET /api/v1/admin/schedule/{termCode}/draft` 加载学期草稿。首次尚无草稿时，接口返回 HTTP 404，可以展示空编辑器。
2. 用 `PUT /api/v1/admin/schedule/{termCode}/draft` 保存整体配置。首次传 `baseRevision: 0`，编辑时传最新 `data.revision`。保存返回新的 `revision` 及已有的 `publishedRevision`。
3. 用 `POST /api/v1/admin/schedule/check` 提交 `{ "termCode": "20262027A", "revision": 1 }`。HTTP 200 时仍需检查 `data.conflicts`。前端可按冲突项的 `teachingClassId`、`otherClassId`、`date`、`period` 和 `resourceCode` 定位。
4. 用 `POST /api/v1/admin/schedule/publish` 提交同一版本。后端会重新校验。成功时用 `data.publication.revision` 刷新页面。收到 HTTP 409 和 `SCHEDULE_409_CONFLICTS` 时，用 `data.check.conflicts` 渲染冲突，草稿继续用于编辑。收到版本冲突 `COMMON_409` 时重新读取草稿和当前版本。

以下是学期草稿请求的演示结构。例中的学期从 2026-09-07 开始，2026-10-04 结束，`101` 和 `DEMO-G1` 分别替换成实际教学班 ID 和行政班代号。

```json
{
  "baseRevision": 0,
  "plan": {
    "calendar": {
      "firstMonday": "2026-09-07",
      "weeks": 4,
      "closedDates": ["2026-09-21"]
    },
    "periods": [
      { "number": 1, "startsAt": "08:00:00", "endsAt": "08:45:00" }
    ],
    "rooms": [
      { "code": "ROOM-101", "campusCode": "SONG", "type": "NORMAL", "capacity": 60 }
    ],
    "classes": [
      {
        "teachingClassId": 101,
        "classGroupCodes": ["DEMO-G1"],
        "meetings": [
          {
            "roomCode": "ROOM-101",
            "firstWeek": 1,
            "lastWeek": 4,
            "weekPattern": "ODD",
            "dayOfWeek": 1,
            "periods": [1]
          }
        ]
      }
    ]
  }
}
```

`dayOfWeek` 从周一 `1` 到周日 `7`。`weekPattern` 支持 `ALL`、`ODD`、`EVEN`。可选字段 `unavailable` 用于教师或教室的不可用时间，`campusTransferMinutes` 用于跨校区通勤约束。实际发布前应覆盖该学期已登记的全部教学班。[排课规则](../scheduling.md)

教务端用 `GET /api/v1/admin/schedule/{termCode}/published-week?week=1&page=1&size=20` 查询已发布的安排，可选 `courseCode` 精确筛选。返回学期、周次、已发布版本和 `lessons` 分页，草稿修改不会改变此查询。缺少 `academic:write` 返回 HTTP 403，未发布返回 HTTP 404。

## 学生和教师周课表

- 管理端用 `PUT /api/v1/admin/schedule/accounts/{username}` 绑定项目账号，提交 `{ "kind": "STUDENT", "code": "DEMO-S01" }` 或 `{ "kind": "TEACHER", "code": "DEMO-T01" }`。
- 学生和教师页面统一请求 `GET /api/v1/timetables/me?termCode=20262027A&week=1`。后端从当前登录账号识别本人。未绑定有效课表身份时返回 HTTP 403，学期尚未发布课表时返回 HTTP 404。
- `data.lessons` 返回当前发布版。 `data.changes.added` 和 `data.changes.removed` 分别列出该周相对上一已发布版本的新安排和原安排，每项采用与 `lessons` 相同的字段。日期、节次、时间、校区或教室有变化时，页面分别显示调整后的安排和原安排。首次发布时两个列表均为空。两个版本都按当前账号可见的教学班过滤。
- 返回 `data.termCode`、`data.revision`、`data.week` 和 `data.lessons`。每个时段含 `teachingClassId`、`courseCode`、`courseName`、`date`、起止节次、起止时间、教室和校区。发布后某周无课时，`lessons` 为空数组。

教师按授课关系读取课表。配置选课服务后，学生课表随确认选课及退课结果更新，选课数据暂不可用时返回 HTTP 503。[部署和联调说明](../scheduling.md)

## 选课接口

独立的 `enrollment-service` 默认端口为 `8081`，可以用 `GET /api/v1/enrollment/ping` 检查连通性。学生端选课联调见[首次志愿提交](../first-round-intent-contract.md)和[实时选课、退课及候补](../realtime-enrollment-guide.md)。

## 学生端页面

学生端登录后可查看个人培养方案，提交首次志愿、读取录取结果，并通过实时选课页面办理选课、候补、取消候补及退课。页面保留异步请求编号，用于查询最终状态。超时、限流或网关故障可在当前页面用相同编号重试同一操作，该操作继续使用同一幂等键。

学生和教师用自己的项目账号进入周课表。学期代码和周次由本人填写，课表显示已发布版本、日期、节次、校区和教室。跨节课程占用对应时段，重叠时段有文字提示。

学生以 `STUDENT` 角色和 `enrollment:read` 权限调用 `GET /api/v1/terms` 列出可查询的有效学期。学生可以通过 `GET /api/v1/courses?termCode=…&keyword=…&page=1&size=20` 查课程，再通过 `GET /api/v1/teaching-classes?termCode=…&courseCode=…&page=1&size=20` 查班次。这两个列表使用 `items`、`total`、`page` 和 `size` 封装，班次显示配置容量。提交选课须使用班次的 `teachingClassId`，轮次仍会检查资格和容量。

首次选课轮次通过 `GET /api/v1/enrollment/first-rounds?termId=…&limit=20` 查询。后续页面用上页最后一个 `id` 作为 `after`。接口详情见[首次选课批次 OpenAPI](../first-round-batches.yaml)。实时轮次通过 `GET /api/v1/enrollment/realtime-rounds?termCode=…` 查询，可使用 `teachingClassId` 筛选。列表显示开放和截止时间。未生成查询索引的旧快照返回 503，已公布的轮次仍可手动填写。
学生开课查询使用该学期最近的有效目录批次，并纳入独立登记的教学任务。回滚当前批次后，下次查询使用上一有效批次；所有目录批次都已回滚时，仍可查询登记过教学任务的课程。

## 教务公告、教材意向和统计

- 管理员通过 `POST /api/v1/admin/academic/notices` 发布学期公告，需要 `academic:write`。发送 `termCode`、`requestId`（UUID）、`title`、`body`。同学期复用编号和相同内容返回原公告，内容不同返回 409。学生和教师通过 `GET /api/v1/notices?page=1` 查询，可选 `termCode` 过滤。正文按纯文本展示。
- `GET /api/v1/textbooks/me?termCode=…` 查询本人在目标学期已确认选课的教学班。响应含 `teachingClassId` 和 `wantsTextbook`（布尔值，未登记为空）。`PUT /api/v1/textbooks/me/{classId}` 接收 `{ "wantsTextbook": true }` 或 `false`。接口只能由有 `enrollment:read` 的学生对本人已确认的教学班使用。调用已确认选课接口失败时返回 503。
- 管理员使用 `GET /api/v1/admin/academic/statistics?termCode=…&page=1` 查询课程汇总。需要 `academic:read`。汇总包含班数、配置容量、全部班次均填写时的导入人数、教材请求登记数。教材登记统计包含已退课的历史登记。实时查询使用 `GET /api/v1/admin/enrollment/classes/{classId}/capacity`，返回实时服务持久化的容量、占用、余量、确认人数和待释放席位。
- `GET /api/v1/admin/academic/statistics/export?termCode=…` 导出同一统计口径的学期汇总 CSV，使用 UTF‑8 BOM。CSV 没有学生粒度字段。公告与统计列表均按一页 20 条返回。前端保持 `int64` 编号精度。
