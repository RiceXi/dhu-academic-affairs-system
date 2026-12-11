# T13 首轮录取、发布与开场余量

首轮以教学班为单位录取。志愿可以超额，提交时间用于受理回执。学校公开通知给出了超额随机录取规则；本项目用下面的算法处理并列和跨班约束。教务负责确认每轮规则和优先组。[教务依据](dhu-reference-analysis.md) · [开发计划 §6.5](development-plan.md) · [志愿契约](first-round-intent-contract.md)

## 执行批次

| 时点 | 操作 | 可核对的结果 |
|---|---|---|
| 开放前 | 创建 `fr_round`，导入该轮完整教务快照。 | 保存学期、规则版本、来源版本、采集时间、审核引用和原始 JSON 的 SHA-256。 |
| 截止 | 既有冻结任务设置 `fr_round.frozen_ms`。 | 同一轮次行锁使已提交成功的志愿进入 `fr_frozen_candidate`。空集合也可冻结。 |
| 抽签 | 教务调用 `POST /api/v1/admin/enrollment/first-rounds/{roundId}/draw`。 | 事务读取冻结的志愿与经核验快照，保存种子、每一条决定和每班余量；成功返回 `STAGED`。 |
| 复核 | 教务分页读取 `GET /api/v1/admin/enrollment/first-rounds/{roundId}/preview`。 | 每班给出总容量、原占用、新录取、剩余数。尚未发布时，学生查询返回 `published=false` 和空结果。 |
| 发布 | 教务调用 `POST /api/v1/admin/enrollment/first-rounds/{roundId}/publish`。 | 一次提交写入发布人、发布时间，整批结果同时可见。 |
| 学生查询 | 学生读取 `GET /api/v1/enrollment/first-rounds/{roundId}/results`。 | 身份来自已验签主体，`published=true` 后只展示本人各教学班的决定与原因。 |

抽签和发布同样锁定轮次行。并发调用和成功后的重试复用已有批次；已发布批次再次调用抽签，仍返回原发布信息。写任何一条决定失败都会回滚本次暂存事务。重启后可直接重试失败操作。每轮只支持一个已提交的抽签批次，项目未实现撤销发布或替换已完成批次。

### 输入与审计

教务快照属于选课服务，位于 `fr_academic_snapshot`。导入器按学期与规则版本核验教务接口可提供的教学班、容量、学分来源、先修与已发布排课。注册、成绩、已确认选课、预置占用及优先组采用快照中有版本的授权来源。学期内同一份基线必须同时覆盖班级的原占用与学生的既有选课、学分、时段。每一项预置选课在容量中计入一次。运营方在教务侧保留原始来源、采集时间及核准凭据，真实数据保存在受控环境。

抽签时重新验证快照的哈希与版本，按其中的注册、先修、重复、学分、时段规则复核每条冻结志愿。某学生确实不符时，记录 `REJECTED / ACADEMIC_INELIGIBLE`。缺班、缺学生或规则、快照损坏均使整批失败。开放后来源有更正时，教务须先处理版本差异再决定发布，运行中的批次按原始冻结版本重放。班级容量为零或已由预置选课占满均可形成候补。

`fr_draw` 记录轮次、规则版本、志愿冻结时间、候选数、候选集合 SHA-256、教务快照 SHA-256、256 位随机种子、算法版本、抽签人和时间、发布人和时间。`fr_draw_result` 留存每个候选业务键、优先组（资格失败时为空）、抽签排序键和决定。`fr_draw_class` 留存包括无人申请班级在内的容量基线与新录取数。私有快照和结果的归档及备份由选课服务运维管理。

### 复算算法 class-sha256-tier-v1

1. 对输入使用稳定的数字业务键。候选摘要为前缀 ASCII `T13-CANDIDATES-v1`、一个零字节、轮次 ID、候选数，以及按学生 ID、教学班 ID 升序的候选对的 SHA-256。各数字编码为有符号 64 位大端整数。
2. 从安全随机源取得 32 字节种子。同一轮所有教学班按 `SHA-256(0x01 || seed || roundId || classId)` 升序处理；摘要相同时按教学班 ID 升序。此顺序为同时勾选的多个可选班提供可复算的选择顺序。
3. 对每班通过资格校验者，按授权规则的 `priorityTier` 升序分组。组内以 `SHA-256(0x02 || seed || roundId || classId || studentId)` 升序排序，并以学生 ID 升序解决摘要相同的情况。这里的 ID 同样采用 64 位大端格式，摘要按无符号字节排序。
4. 按上述顺序处理，每名学生的可用学分扣除其本批次已录取学分，已录取课程与时段参与后续判断。跨班同课、学分超额和同日时间重叠分别记录 `DUPLICATE_COURSE`、`CREDIT_LIMIT` 和 `TIME_CONFLICT`。相邻时段端点相接可同时选择。
5. 有余量时记录 `ADMITTED / ALLOCATED` 并减少一席；符合条件而满班时记录 `WAITLISTED / CAPACITY`。候补表示该志愿在处理时的容量结果，未占名额，后续递补须重新校验当时的资格、课表和余额。

例如全零种子、轮次 101、教学班 205、学生 93001 的候选排序键为 `9ac9c66c3d4bba896c674a7a2bbbab706dda74df6bcec73c346c73980a070c04`。归档快照与种子足以重算所有决定。同一轮所有有效志愿当前均无个人志愿顺序字段。

## 第二轮开场交接

发布后使用教务端点取得同一轮的两份分页数据。游标 `after` 初值为 0，`limit` 为 1 至 500，下一页传前一页末条 ID，空页结束。

- `GET /api/v1/admin/enrollment/first-rounds/{roundId}/handoff` 按教学班 ID 升序导出容量，响应含 `ruleVersion` 和 `snapshotSha256`。逐班核对 `remaining = capacity - occupiedBeforeDraw - admitted`。
- `GET /api/v1/admin/enrollment/first-rounds/{roundId}/classes/{classId}/winners` 按内部学生 ID 升序导出本批次新增的有效录取。逐班核对人数等于 `admitted`，按轮次、班级、学生业务键幂等归集。

开场负责人以冻结快照和已确认选课账本提供原占用明细，将新增录取映射到相同的授权主体，合并学分、课程和占用时段；同一条预置记录保持原选课 ID。发布后的容量调整、其他生效选课、第二轮退课权限和释放日历分别取自各自负责人确认的来源。在第二轮专用库和 Redis 导入同一套有效选课与余量后，按既有协议验证清单并切换。快照哈希、规则版本、人数或余量不一致时保持该轮未开放。[实时开场快照与校验](realtime-snapshot.md)

## 验证

`FirstRoundAllocationTest` 用独立 H2 库验证迁移、已知随机排序向量、候选重排、规则优先组、缺失输入、跨班约束、暂存不可见、按班交接和事务回滚。`FirstRoundAllocationMysqlTest` 使用 `T13_TEST_MYSQL_URL`、`T13_TEST_MYSQL_USER`、`T13_TEST_MYSQL_PASSWORD` 指向隔离的 MySQL 测试库，验证同轮并发抽签、重复发布与余量。测试会创建表并写入合成数据。
