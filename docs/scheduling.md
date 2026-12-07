# T12 排课草稿、校验和发布

排课以 T05 学期和该学期的 T11 教学班为基础。每个学期的草稿保存一份校历、节次、教室和排课配置。节次及教室设置随版本一起保存，修改草稿后，已发布课表仍读取原发布版本。

## 管理接口

以下接口要求 `academic:write`，请求结构见 `campus-core` 的 OpenAPI 文档 `/v3/api-docs`。

- `PUT /api/v1/admin/schedule/{termCode}/draft` 保存完整的学期草稿。首次提交 `baseRevision=0`，后续使用当前草稿版本。内容相同的重复请求复用该草稿，内容不同的过期请求返回 HTTP 409。
- `GET /api/v1/admin/schedule/{termCode}/draft` 读取草稿配置、当前版本和已发布版本。
- `POST /api/v1/admin/schedule/check` 接收 `termCode` 和 `revision`，返回时段数及冲突清单，包括冲突类别、教学班、日期、节次和关联资源。
- `POST /api/v1/admin/schedule/publish` 接收相同参数，锁定学期后重新校验，再在一个事务中写入发布记录、周课表和审计。发现冲突时返回 HTTP 409、错误码 `SCHEDULE_409_CONFLICTS` 及冲突清单。重复发布当前已发布版本会复用已有结果。
- `PUT /api/v1/admin/schedule/accounts/{username}` 用 `kind` 和项目的教师或学生编号关联账号。账号必须已启用并拥有对应的 `TEACHER` 或 `STUDENT` 角色。

## 校历和冲突规则

- `calendar.firstMonday` 取学期开始日所在周的周一。`calendar.weeks` 覆盖学期结束日。停课日填写在 `closedDates`，按实际日期跳过该日的安排。
- `periods` 以节次编号和当地钟表时间定义。各节次按编号排序后时间必须递增且互不重叠。`rooms` 记录教室编号、校区、类型和容量。
- `classes` 通过内部 `teachingClassId` 关联 T11 教学班。每段安排选择教室、起止周、单双周、星期和节次。间隔节次展开为独立时段。选课容量不得超过教室容量。指定教室类型的课程须使用匹配类型。
- `classGroupCodes` 配置需参加该课的行政班。`unavailable` 可标记指定日期及节次的教师或教室不可用。设置 `campusTransferMinutes` 后，同一教师或行政班的跨校区行程也参与冲突检查。
- 发布必须覆盖该学期所有已登记的教学班，每班须有有效教师及至少一段能展开为实际上课日期的安排。草稿可以先保存，后续依据冲突清单补齐。

## 周课表

`GET /api/v1/timetables/me?termCode=20262027A&week=1` 按登录账号查已发布周课表。教师读取自己的授课记录。

在 campus-core 设置 `TIMETABLE_ENROLLMENT_BASE_URL` 为选课服务的 HTTP(S) 源地址后，学生课表按本人已确认的教学班读取。选课服务须开启实时选课功能并加载该学生的选课数据。课表按请求学期的发布版本和周次过滤，已退课程在退课落库后移除。没有有效选课时返回空课表，来源暂不可用时返回 HTTP 503。首次选课录取和预置课程应由选课模块写入有效选课数据。

未配置选课服务源地址的环境继续提供行政班课表。启用后沿用现有登录方式和响应结构。[本人已确认选课](realtime-enrollment-guide.md#本人已确认选课)
