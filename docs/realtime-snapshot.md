# T14、T15 实时容量快照

仅对专用单主 Redis 使用以下格式。同一代覆盖一个学期内需要共享学分、占用和教学班的所有实时轮次。学生来自已验证的身份主体，格式与授权系统一致。教学班、轮次均使用十进制正整数文本。Redis 中的真实业务状态属于非公开数据。

## 输入与发布

由成员 B 从 T13 已发布结果、教务容量和 C 的资格结果准备输入。源文件和版本应独立留存，记录学期、源文件 SHA-256、规则版本、数据库 / 事件截止位置和生成时间。当前仓库提供 Redis 消费端和切换脚本；学校数据来源和业务规则映射需要在部署时接入。程序启动时不会生成教学班、授权或容量。

选取唯一代号 `v`（ASCII 字母、数字、下划线或连字符）。下表将 `dhu:rt:v:<v>:` 简写成 `p`。轮次、教学班、资格和发布来源的元数据在发布后只读。余额、已占用学分和关联关系是由脚本更新的运行状态。

| Redis 键（均含前缀 p） | 类型、字段及含义 |
|---|---|
| `manifest` | HASH。至少含 `term`、`cutoff`、`sourceSha256`。来源哈希为 64 位十六进制。 |
| `round:<round>` | HASH。 `phase=SECOND/ADJUST`，`opens`、`closes` 为左闭右开区间的 Unix 毫秒。 `withdraw=DIRECT/HOLD/DISABLED`，`waitlist=0/1`。SECOND 禁止 HOLD。可选 `rateLimit` 是每个主体首次新请求起一秒内的请求上限，默认 60。有效的同键重放优先返回原收据。 |
| `classes:<round>` | SET，本轮开放的教学班 ID。可在同一学期多轮共享同一教学班。 |
| `class:<class>` | HASH。`cost` 是学分乘 100 后的非负整数。`tokens` 是互斥项列表，以逗号分隔，元素使用字母、数字、点、短横或下划线。没有互斥项时显式写空串。教务依据决定同课互斥和周次节次冲突的具体编码。 |
| `available` | HASH，字段是教学班 ID，值是可抢整数。源容量减去有效选课（含预置课程）、待释放及尚未计入确认的预占，归集时排除重复项。 |
| `student:<subject>` | HASH。`used` 和 `max` 使用与 cost 相同的单位。used 包含有效选课和已预占学分。 |
| `allow:<class>` | HASH。字段是学生主体，值允许 `R`、`W`、`RW` 或空串，分别给出选课和退课权限。缺少授权时拒绝；禁止使用全员默认授权。 |
| `enrollment:<enrollmentId>` | HASH。已确认选课的 `student`、`class`。既有选课必须同时置入 SQL 最终事实，导入所用 ID 对齐。实时注册生成的选课 ID 即注册收据 ID。 |
| `active:<subject>` | HASH，字段是教学班 ID，值是有效选课 ID。每条既有有效选课还需计入该学生 used。 |
| `occupied:<subject>` | HASH，字段是互斥 token，值是持有选课 ID。管理范围内的既有占用须逐项导入。跨班和跨轮检查共享这份占用。 |
| `wait:<round>:<subject>` | HASH，每班最多一个已确认候补。字段为教学班 ID，值为候补加入记录 ID。已存在的候补须和 SQL 同步。 |
| `releases:<round>` | ZSET，score 和 member 均为一个集中释放的 Unix 毫秒时刻。按教务批准的日历导入。每次退课固化当时 Redis 服务端时间之后首个时刻；没有下一时刻时拒绝受理。 |
| `ready` | STRING。`1` 表示导入方已验证完整性，可供发布。只有部分数据时不得置位。 |

替换当前代前先 `SET dhu:rt:admissions-paused 1`。工作进程继续发送、确认和释放旧记录。等未结请求、待释放占用清零后，按同一最终事实截止位置生成和校验新代。检查教学班容量、有效关系、学分、冲突占用、轮次时间和 SQL 初始基线；确认所有写入成功，用 `SET <p>ready 1` 封存。首次发布可以直接执行发布命令。替换已有代时先重复调用校验脚本，直到返回 `VERIFIED`：

```sh
redis-cli --eval services/enrollment-service/src/main/resources/realtime/validate-cutover.lua , old_version new_version
```

每次 `MORE` 都保留本次检查进度。脚本分页对照旧代每名学生的已计学分、有效选课、互斥占用、已确认候补，以及新代选课 ID 的学生和教学班归属。缺失的学生状态会返回 `MISMATCH`，请从权威事实另建一个新代并重新校验。检查过程中恢复受理或更正余额后，后续写入会改变修订号，旧证明无法用于发布。完成后执行：

```sh
redis-cli --eval services/enrollment-service/src/main/resources/realtime/publish-snapshot.lua , old_version new_version
```

第一次发布时用空字符串代替 old_version。返回 `OK` 才完成切换。脚本检查原版本、暂停标志、快照声明及积压，以一次操作切换和恢复受理。若返回 `BUSY`，保留旧代直到未结事件和延迟占用得到处理。旧代永不复用。健康的新进程可使用同一个 Redis 延续热账本、幂等键和 outbox。Redis 整库丢失时，须先恢复 Redis 持久化镜像、收据、未结事件及释放持有人的映射，再用 SQL 和可重放事件对账；当前不包含整库丢失的自动重建器。

## 合成夹具示例

以下 Redis CLI 命令对应一名合成学生与一个无预置选课的空班。示例时间为毫秒，运行者按测试窗口设置 opens/closes。生产导入还需要在同一次数据交接中建立 SQL 基线。

```text
HSET dhu:rt:v:demo1:round:1 phase SECOND opens 0 closes 4102444800000 withdraw DIRECT waitlist 1
SADD dhu:rt:v:demo1:classes:1 21
HSET dhu:rt:v:demo1:class:21 cost 150 tokens course-DEMO,week01-mon-1
HSET dhu:rt:v:demo1:available 21 1
HSET dhu:rt:v:demo1:student:synthetic-A used 0 max 600
HSET dhu:rt:v:demo1:allow:21 synthetic-A RW
```

## 决策和恢复边界

- 选择、退课、候补加入和取消按学生与操作隔离幂等键。已受理参数发生变化时返回冲突。即使换键，已有选课、退课锁和候补锁也能阻止重复受理。Redis 原子写入收据、事件 ID、预占和 outbox。
- 候补配置开启且满班时可显式加入；候补不占座。加入确认后可查询，取消确认后移除。首期没有自动递补。直接退课在数据库确认后对 Redis 放量，延迟退课要等数据库持久化释放决定，再经 Redis 核对同一收据的截止时间并释放。重复调用均只生效一次。
- Redis 持久化、无逐键淘汰（`maxmemory-policy noeviction`）、充足剩余内存和独占命名空间是部署依赖。客户端使用单主读写连接。运维不能在线直接修改已发布规则、余额或内部队列。限流仅用于已验证身份的服务端热路径；主机级保护和网关限流由 A 提供。
- 已确认收据和幂等映射保留以支持查询和重放。本实现未设自动清理时限。归档需配合学期、业务保留期和最终数据库状态。Kafka/SQL 积压达到 `enrollment.realtime.max-outstanding` 时新受理返回不可用，已有收据仍可查；人工恢复不能跳过仍在途的收据。
- 可用名额对账读取只在该班未结请求和延迟占用为零时提供值。跨系统采样之间出现的新请求要在对账端处理，报告差异后应核实来源和截止位置。

## 已知偏差的受控修复

容量审计锁住教学班的 SQL 行，并核对 `occupied == 有效选课数 + 未释放占用数`。日常运行只记录偏差。运维确认该代和数据库基线一致且需修复后，设置 `SET dhu:rt:admissions-paused 1`，并用 `SET dhu:rt:repair-generation <v>` 明确授权当前代号。只有目标教学班没有在途请求或持有、原余额仍等于观察值、预期值为非负整数时，脚本才按 SQL 更正既有余额。缺失键、代号过期或单纯暂停都不能触发修复。核对审计状态后，先删 `dhu:rt:repair-generation`，再删 `dhu:rt:admissions-paused`，恢复受理。

## 真实 Redis 回归

设置 `REALTIME_REDIS_SERVER` 指向本地 redis-server 可执行文件，运行 `mvn -pl services/enrollment-service -am test -Dtest=RedisRealtimeLedgerTest -Dsurefire.failIfNoSpecifiedTests=false`。测试启动随机本地端口的专用 Redis，在 JUnit 临时目录中运行。
