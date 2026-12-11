# T13 第一次志愿提交契约

成员 D 实现第二次选课、候补、集中退课和请求轮询时，请使用[实时选课联调说明](realtime-enrollment-guide.md)及其 OpenAPI。

本次交付是 [#11](https://github.com/RiceXi/dhu-course-selection-system/issues/11) 的领域逻辑，入口为 `FirstRoundIntents.submit`。教学班契约仍依赖成员 C 的 [#7](https://github.com/RiceXi/dhu-course-selection-system/issues/7)。当前实现可在独立的选课服务内测试。

| 输入 | 来源与约束 |
|---|---|
| 学生标识 | HTTP 适配器从已认证主体解析。学生提交表单仅选择轮次和教学班。 |
| 轮次 | 服务端加载第一次选课轮次，其中包含所属学期、冻结规则版本和半开时间窗口。 |
| 教学班与资格 | B 的 `AcademicEligibility` 适配器按学生、学期、教学班和规则版本读取教务契约。核对教学班所属学期、注册、限选、先修、学分、冲突及已有选课。数据缺失或版本不可用时返回 `UNAVAILABLE`，仅在有依据时返回 `INELIGIBLE`。 |
| 提交回执 | 业务键由轮次、学生、教学班组成。回执包含原规则版本和服务端受理时间，供审计和首次提交重放使用。 |

提交先按业务键查历史回执。新志愿在窗口内完成资格校验后再次核对截止时间，再调用存储端口。重复提交返回原回执，包括截止后的重试。申请人数可以超过容量，提交路径不扣减名额。后续批次使用冻结输入抽签，禁止将回执时间作为优先级。此回执描述首次提交，后续撤回、修改或再次申请需要独立的状态迁移。

## 教务侧读取接口

教务人员的两个查询接口位于 campus-core，要求 `ROLE_ADMIN` 和 `academic:read`。选课服务使用相同响应结构的 `/api/v1/internal/academic/enrollment/` 前缀，并凭独立服务凭据访问。账号解析使用选课服务验签后的 `sub`。教学班和学生 ID 使用教务系统的内部数字标识。

- `GET /api/v1/admin/academic/enrollment/student-binding?username=<sub>` 返回 `data.studentId`。账号未启用、角色非学生或课表身份未绑定时返回 HTTP 404。
- `GET /api/v1/admin/academic/enrollment/terms/{termId}/teaching-classes/{teachingClassId}?studentId=<id>` 返回教学班所属学期、课程、开课学院、任务状态、容量、专业优先说明和面向专业代码。传入 `studentId` 时另返教务档案启用状态、专业和入学年级。请求的学期内找不到教学班时返回 HTTP 404。指定学生档案缺失或教务数据库暂不可用时返回 HTTP 503。

`publishedSchedule` 包含该学期最新发布版本中的教学班时段，字段为 `revision` 和 `slots`。每个时段提供 `date`、`startsAt`、`endsAt`、`week`、`firstPeriod` 和 `lastPeriod`。周次和节次从 1 开始，末节包含在占用区间内。该版本没有可用时段时返回空值。

`prerequisites` 包含课程编号 `courseCode`、配置版本 `version` 和直接先修课编号列表 `prerequisiteCourseCodes`，无需传入学生 ID。未配置时版本为 `0`，列表为空。已清空的配置保留更新后的版本。选课服务准备轮次时应将版本和列表一起存入冻结快照。混合部署时，如果旧教务实例缺少整个 `prerequisites` 字段，按规则数据暂不可用处理。

`curriculumCredit` 在指定学生时提供其年级和专业对应的已发布培养方案中该课程的学分，返回 `planId`、`planVersion` 和十进制 `credits`。未传学生、没有已发布方案、或该课程不在适用方案中时为空。草稿学分、毕业总学分和学期学分上限有各自的含义。

### B 的冻结输入

- 用 `roundId`、`termId`、`ruleVersion` 标识快照，并记录构建时间和输入来源版本。后续提交和抽签读取已冻结值；教务接口随发布或编辑更新，适合构建快照。
- 教务事实保留教学班 ID、课程代码、容量、先修编号与版本、学生档案的启用状态及年级和专业、面向专业代码、详细课表和发布版本。轮次规则解释面向专业约束。优先说明原文供复核。
- 课程学分优先使用 `curriculumCredit`，课程不在适用方案时需有教务审核的该轮次学分来源。采用十进制比较。应同时冻结同学期已有确认课程和当前学分、该轮次上限、学生注册资格及已修课程列表和来源版本。目前教务读取接口提供档案启用标志。已修课程和注册资格仍需获准的权威来源，学分上限由轮次规则提供。
- 时间冲突使用已发布的实际授课日期，包括调课和单双周。两段在同一天且 `left.startsAt < right.endsAt && right.startsAt < left.endsAt` 时冲突。边界相接允许。跨多次读取构建同一快照时，要核对同一学期课表版本一致。需要检查的事实为空或未取得时，适配器返回 `UNAVAILABLE`。权威来源明确提供的空已修列表才代表无已修记录。
- [合成资格快照和测试用例](../data/fixtures/first-round-academic-snapshot.json) 可用于 B 的适配器联调。它提供了通过、缺少先修、超学分、时间冲突和来源缺失这五种输入。

## 学生端本地 HTTP 联调

在项目根目录执行以下命令。使用 Java 21，并让选课服务与本地 campus-core 使用相同的开发环境 `JWT_SECRET` 和 `JWT_ISSUER`。先通过已有登录接口取得开发学生账号的 accessToken，随后由前端按 Bearer 方式调用选课接口。身份来自 JWT 的 sub，提交同时要求 ROLE_STUDENT 和 enrollment:write。

```powershell
.\mvnw.cmd -B -ntp -pl services/enrollment-service -am install -DskipTests
.\mvnw.cmd -pl services/enrollment-service spring-boot:test-run "-Dspring-boot.run.main-class=com.dhu.courseselection.enrollment.api.FirstRoundFixtureServer"
```

默认地址为 `http://127.0.0.1:8081/api/v1/enrollment/intents`。学生端开发代理应把选课请求转发到 8081，把登录请求转发到 campus-core。按 [OpenAPI](first-round-intents.yaml) 发送 JSON。测试服务只绑定本机回环地址（默认配置），只将开发学生账号 `BOOTSTRAP_STUDENT_USERNAME`（默认 `student`）映射到合成学生。重启会清空测试回执。

| roundId | teachingClassId | 可验证的页面行为 |
|---|---|---|
| 101 | 205 | 首次成功，重试得到同一份业务回执 |
| 100 | 205 | 轮次关闭，HTTP 409 |
| 101 | 206 | 资格不符，HTTP 422 |
| 101 | 207 | 教务资料暂不可用，HTTP 503 |
| 101 | 999 | 教学班不存在，HTTP 404 |

## 学生端验证（T18，关联 #16）

启动 campus-core 和上面的选课联调服务后，在仓库根目录运行 `pnpm install --frozen-lockfile` 和 `pnpm dev:student`，打开终端显示的学生端地址。使用本地项目的合成学生账号登录，在表单中输入上表的轮次编号、教学班编号。编号目前由使用者提供，待教务目录接口就绪后再接入可选列表。Vite 将选课流量转发到 8081，其余 API 转发到 8080。部署静态页面时需要网关提供相同的同源路由。

1. 提交 101 / 205，核对等待发布、规则版本、首次受理时间和请求追踪号。改选其他教学班后再提交 101 / 205，首次受理时间应保持一致。
2. 分别用 206、207、999 和已关闭轮次检查拒绝原因、手动重试和编号更正。超时后可原样重试，只有收到与当前请求一致的成功回执时才展示成功。
3. 使用缺少学生权限的本地账号检查无权限提示。选课服务返回 401 时须重新登录；退出登录或切换账号后，前一账号的回执和输入应清空。
4. 在窄屏（例如 375px）下检查单列表单，通过键盘提交并检查加载中的按钮和输入框。运行 `pnpm --filter @dhu/web-student test` 执行请求适配层测试（Node 24，与前端 CI 一致）。

## 正式环境接入条件

首次志愿的正式存储由选课服务维护。配置 `enrollment.first-round.jdbc-url` 指向独立的空 MySQL 8 schema，用 `enrollment.first-round.username` 和 `enrollment.first-round.password` 注入连接凭据。这个配置启用 Flyway 迁移（历史表 `fr_schema_history`）、轮次查询、志愿回执存储和到期冻结任务。数据库用户需要建表和建视图权限。存储可独立于实时选课运行。

教务确认轮次、学期、规则版本和开放窗口后，在该库的 `fr_round` 新增一行，填入 `round_id`、`term_id`、`rule_version`、`opens_ms`、`closes_ms`，时间均为 UTC Unix 毫秒。轮次配置导入后保持不可变，窗口按左闭右开处理。运行时仅由选课服务写入志愿和冻结状态。

提交在锁定轮次行后重查原回执、窗口和规则版本。并发重复提交共用原回执，截止之后也可重放。任务默认每 5 秒扫描到期轮次（可通过 `enrollment.first-round.freeze-interval-ms` 调整），重复扫描保留首次冻结时间。新志愿在截止时即停止受理，无需等扫描。重启后继续处理已到期轮次。提交与冻结共用轮次行锁，多实例需保持时钟同步。

冻结任务固定候选业务键及规则版本，空轮次同样可以冻结。抽签服务锁定 `fr_round`，读取冻结视图 `fr_frozen_candidate` 以及同版本的资格和容量快照，用持久化种子生成可复算的录取批次。回执时间仅用于审计。教务可预览暂存结果，发布成功后学生即可查询本人的决定。操作步骤、输入摘要和第二轮交接见[录取与发布说明](first-round-allocation.md)，请求及响应见[批次 OpenAPI](first-round-batches.yaml)。

正式启用 `enrollment.first-round.enabled=true` 前，在 campus-core 和 enrollment-service 的部署环境注入同一份随机生成的专用凭据 `ENROLLMENT_FIRSTROUND_ACADEMICTOKEN`（Spring 属性 `enrollment.first-round.academic-token`）。选课服务配置 `enrollment.first-round.academic-base-url` 为教务服务 HTTPS 源站，本机联调可使用回环 HTTP。生产环境应限制内部路由的网络访问并协调两服务轮换凭据。此凭据只授权内部学生绑定与教学班事实两个 GET 接口。学生 JWT 只在选课入口验签。

轮次开放前，按[冻结资格快照操作说明](first-round-academic.md)准备并导入经核准的资料。缺少可靠来源时返回 503；确认无学生绑定返回 403；已知不满足规则返回 422。对账使用来源版本和摘要。
