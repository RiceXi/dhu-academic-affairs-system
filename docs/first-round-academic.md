# 第一次选课的教务身份与冻结资格

学生提交志愿时，选课服务从验签后的 JWT 取 `sub`，用自己的只读服务凭据请求 campus-core 的 `GET /api/v1/internal/academic/enrollment/student-binding?username=...`。campus-core 确认绑定缺失后返回 `COMMON_404`，学生端收到 403。服务凭据无效、网络超时、网关返回的 404 或响应格式损坏时，学生端收到可重试的教务资料不可用错误。学生 Token 只用于选课服务入口验签。

资格判定和抽签共用选课服务库中的 `fr_academic_snapshot`。每个轮次只接受一次导入。提交时按轮次、学期、规则版本读取完整快照并核对 SHA-256，随后按该学生与教学班的事实判定。经审核的完整轮次目录中确实缺少教学班时返回 404。缺少快照、学生事实或该生该班规则时返回 503。校验发现明确违反规则时返回 422。已有志愿按原回执重放。

## 开放前准备

1. 在选课服务的首次选课 schema 完成 Flyway 迁移，建立 `fr_round` 并确定学期、规则版本和开放时间。
2. 教务负责人准备一份 UTF-8 JSON 文件，用经批准的导出或轮次配置提供下表中的补充数据。保留来源版本和审核记录编号，原始导出及正式快照存放在受控位置。字段、数值类型和嵌套结构见[合成快照样例](../services/enrollment-service/src/test/resources/first-round/academic-snapshot.json)。
3. campus-core 与选课服务通过 `enrollment.first-round.academic-token` 配置相同的只读凭据，选课服务另设 `enrollment.first-round.academic-base-url`。凭据至少 32 个字符，建议由部署环境随机生成。服务读取仅限学生绑定和按学期/教学班查询事实两个内部 GET 路由。远程连接使用 HTTPS，本机回环支持 HTTP。
4. 为独立导入进程注入 `ENROLLMENT_FIRST_ROUND_JDBC_URL`、`ENROLLMENT_FIRST_ROUND_USERNAME`、`ENROLLMENT_FIRST_ROUND_PASSWORD`、`ENROLLMENT_FIRST_ROUND_ACADEMIC_BASE_URL`、`ENROLLMENT_FIRST_ROUND_ACADEMIC_TOKEN`。从仓库根目录执行以下命令，其中最后一个参数是受控输入文件的实际路径。

```powershell
.\mvnw.cmd -B -ntp -pl services/enrollment-service -am package -DskipTests
java "-Dloader.main=com.dhu.courseselection.enrollment.selection.academic.AcademicSnapshotImport" -cp "services/enrollment-service/target/enrollment-service-0.1.0-SNAPSHOT.jar" org.springframework.boot.loader.launch.PropertiesLauncher "<快照文件路径>"
```

导入器先逐班读取教务事实，再逐条学生/教学班规则核对该生的档案、培养方案学分和同一课表发布版本。全部一致后，在一个事务中锁定轮次并再次检查开放时间、版本和冻结状态。任一校验失败都不会写入快照。成功退出时打印 UTF-8 原文的 SHA-256。重复导入、已经开放、已经冻结、来源不一致或输入格式不完整会以非零状态退出。每次提交和抽签读取相同的快照。正式启用学生端点还需 `enrollment.first-round.enabled=true`。

| 数据 | 来源与含义 |
|---|---|
| 范围与来源 | `roundId`、`termId`、`ruleVersion`、UTC `capturedAt`。教务审核该轮次全部开放班次后声明 `catalogComplete=true`。登记目录、注册、已修、已选/预置、轮次政策的来源版本和 `operatorRef`。当前接口按单班读取，目录完整性由审核人确认。 |
| 教学班 | campus-core 校验学期、课程、任务状态、容量、专业说明及名单、直接先修编号与版本、课表发布版本和每个实际日期的起止时间。导入器逐项核对这些值。 |
| 注册与已有记录 | `students` 保存档案启用状态、入学年级及专业。学期注册资格、已修课程、同学期确认及预置课程、这些课程占用的时段、已占学分由登记的权威来源提供。`occupiedSeats` 是本轮开始前该班已占的名额，含预置和已有确认席位。 |
| 轮次规则 | 教务给出允许的任务状态、是否限面向专业、各班允许的入学年份（明确的空集合表示不限）、各学生学期学分上限。`rules` 以“学生 ID/班 ID”为键，保存教务确认的优先级（数值小的先处理）、课程学分及来源、是否允许重修。该优先级可体现已审核的专业、年级等政策。 |
| 学分 | 有适用培养方案时，导入器核对 `planId`、`creditSourceVersion` 和十进制 `courseCredits`。无适用方案或旧版教务尚未返回方案学分时，须提供 `planId=null` 和明确的轮次审核学分来源编号。 |
| 缺失事实 | 缺少授权的注册、已修、既有课程或课程学分来源时，省略对应学生或规则，相关申请将收到 503。仅在权威来源明确确认时填入空已修、空确认列表或零学分。 |

新志愿逐项检查在籍与注册、学期与任务、专业年级、先修、重修、重复确认或预置课程、十进制学分上限，以及冲突时段。时间冲突使用实际日期与左闭右开区间，同日一节课结束的时刻可作为下一节的开始时刻。志愿提交人数可超过容量。正式名额由截止后批处理使用冻结容量、已占席位和已有课程计算。

此版本采用整轮单份快照，允许的 UTF-8 文件大小上限为 16,777,215 字节；部署时 MySQL 的包大小还需能容纳该载荷。导入与审核应在开放前预留时间。归档时保留已审核来源与原始文件，正常运行的账号应只读快照表，导入账号仅对该表行使查询与插入权限。
