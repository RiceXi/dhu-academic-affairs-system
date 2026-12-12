# T14、T15 实时容量快照

仅对专用单主 Redis 使用以下格式。同一代覆盖一个学期内需要共享学分、占用和教学班的所有实时轮次。学生来自已验证的身份主体，格式与授权系统一致。教学班、轮次均使用十进制正整数文本。Redis 中的真实业务状态属于非公开数据。

## 输入与发布

由成员 B 从 T13 已发布结果、教务容量和 C 的资格结果准备输入。源文件和版本应独立留存，记录学期、源文件 SHA-256、规则版本、数据库 / 事件截止位置和生成时间。当前仓库提供 Redis 消费端和切换脚本；学校数据来源和业务规则映射需要在部署时接入。程序启动时不会生成教学班、授权或容量。

选取唯一代号 `v`（ASCII 字母、数字、下划线或连字符）。下表将 `dhu:rt:v:<v>:` 简写成 `p`。轮次、教学班、资格和发布来源的元数据在发布后只读。余额、已占用学分和关联关系是由脚本更新的运行状态。

| Redis 键（均含前缀 p） | 类型、字段及含义 |
|---|---|
| `manifest` | HASH。至少含 `term`、`cutoff`、`sourceSha256`。来源哈希为 64 位十六进制。首次开账另需 `initialEntries`，从独立来源清单计算业务 HASH 字段数、SET 成员数和 ZSET 成员数的总和，排除 manifest、标志及校验进度。 |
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

首次开账时，导入方根据同一来源清单和 SQL 截止位置逐项核对教学班、余额、学生、授权、有效选课、已计学分、占用与候补。把该清单的总条目数写入 `manifest.initialEntries`。总数可发现漏导整类数据，无法代替来源逐项对账。每个已导入轮次须列出至少一个教学班，HOLD 轮次须有释放日历。允许某个教学班没有任何学生获授权。

运行中更换快照时，先执行 `SET dhu:rt:admissions-paused 1`。工作进程继续发送、确认和释放旧记录。等未结请求和待释放占用清零后，从同一学期的最终事实生成新代。**热切换仅用于等价重建**，须保留原有轮次、规则、学生学分上限、授权、释放日历、实时余额、有效关系、历史选课归属、占用和候补。余额偏差先走下文的受控修复。需要变更轮次、教务规则或学期时，另行组织停服迁移，由教务核准来源，按新规则重算并对账，再验收开放。本命令不会执行该迁移。保留旧代、全局幂等映射和收据，禁止通过删除 active 指针冒充首次发布。

导入完成后用 `SET <p>ready 1` 封存新代。校验和发布期间，导入方必须停止写该代。导入方只写表中列出的键；`cutover`、`cutover-keys`、`cutover-seen` 和 `round-directory` 为校验脚本专用。轮次索引由校验脚本从实际轮次生成，发布后用于按学期和班次查询。索引不计入 `initialEntries`，已发布的旧代若没有索引，选课页仍能用教务公布的编号提交。校验证明格式为 `3`；旧版 `format=2` 的 `VERIFIED` 证明即使尚未发布也必须重新校验并生成索引。首次开账和热切换均先重复执行：

```sh
redis-cli --eval services/enrollment-service/src/main/resources/realtime/validate-cutover.lua , old_version new_version
```

首次开账时将两个命令中的 `old_version` 都替换为 `''`。返回 `MORE` 表示进度已保存。脚本每次扫描一个键空间页和至多一个集合页（Redis 的 `COUNT 100` 是提示值，紧凑编码可能一次返回整个集合）。首次发布校验数据格式、关联键与初始清单条目数。热切换同时从旧代检查键是否遗漏，从新代检查多余键、类型、字段数及每个字段值、集合成员和释放时间分值。旧代已排空的请求计数及发布标记由运行时管理，新代不得预置锁或在途计数。返回 `MISMATCH` 时保留原状态，依据权威事实另建新代。校验后若旧代发生新的受理或受控余额修复，发布时会核对修订号并拒绝过期证明。

只有得到 `VERIFIED` 后才执行：

```sh
redis-cli --eval services/enrollment-service/src/main/resources/realtime/publish-snapshot.lua , old_version new_version
```

返回 `OK` 才完成发布。脚本原子核对当前代、暂停条件、来源声明、积压和本版校验证明，然后切换并恢复受理。返回 `BUSY` 时等待未结事件和延迟占用处理完成。旧代永不复用。健康的新进程可使用同一个 Redis 延续热账本、幂等键和 outbox。Redis 整库丢失时，须先恢复 Redis 持久化镜像、收据、未结事件及释放持有人的映射，再用 SQL 和可重放事件对账；当前不包含整库丢失的自动重建器。

## 合成夹具示例

以下 Redis CLI 命令对应一名合成学生与一个无预置选课的空班。示例时间为毫秒，运行者按测试窗口设置 opens/closes。生产导入还需要在同一次数据交接中建立 SQL 基线。

```text
HSET dhu:rt:v:demo1:manifest term synthetic cutoff fixture-1 sourceSha256 0000000000000000000000000000000000000000000000000000000000000000 initialEntries 12
HSET dhu:rt:v:demo1:round:1 phase SECOND opens 0 closes 4102444800000 withdraw DIRECT waitlist 1
SADD dhu:rt:v:demo1:classes:1 21
HSET dhu:rt:v:demo1:class:21 cost 150 tokens course-DEMO,week01-mon-1
HSET dhu:rt:v:demo1:available 21 1
HSET dhu:rt:v:demo1:student:synthetic-A used 0 max 600
HSET dhu:rt:v:demo1:allow:21 synthetic-A RW
SET dhu:rt:v:demo1:ready 1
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
