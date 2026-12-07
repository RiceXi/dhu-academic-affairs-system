# 学生端实时选课与集中退课联调

成员 D 可直接导入[实时选课 OpenAPI](realtime-enrollment.yaml)。第一次志愿提交另见[志愿接口](first-round-intent-contract.md)。实时选课服务使用 campus-core 签发的 Bearer JWT，默认端口为 8081。生产启用前需要发布同一学期的轮次、资格、容量和既有选课快照，详见[快照格式](realtime-snapshot.md)。

## 提交一次选课

以合成轮次 101、教学班 205 为例。生成一次 `crypto.randomUUID()` 作为 `Idempotency-Key`，将它和提交内容保留至得到明确结果。请求仅含业务目标，学生身份由服务端从已验签的 JWT 中取得。

```http
POST /api/v1/enrollment/registrations
Content-Type: application/json
Idempotency-Key: example-click-1
Authorization: Bearer <开发环境学生令牌>

{"roundId":101,"teachingClassId":205}
```

新提交收到 HTTP 202 表示 Kafka 已确认接收。同键重试会返回原回执。收到非终态时，读取响应的 `Location` 或拼接 `/api/v1/enrollment/requests/{requestId}` 轮询本人请求。示例回执如下。

```json
{
  "code": "OK",
  "message": "success",
  "data": {
    "requestId": "example-receipt",
    "operation": "REGISTER",
    "roundId": 101,
    "teachingClassId": 205,
    "enrollmentId": "example-receipt",
    "status": "ACCEPTED",
    "releaseAt": null
  },
  "traceId": "example-trace"
}
```

错误响应的 `code` 用于程序判断，`message` 可直接展示给学生。例如，满额时返回 `ENROLLMENT_FULL` 和“教学班名额已满”。

| 场景 | 页面行为 |
|---|---|
| 请求已发送，出现网络中断或 HTTP 503 | 保留同一幂等键、轮次和目标，按 `Retry-After` 退避重试。即使响应丢失，服务端也可能已经预占。 |
| 查询返回 `PROCESSING` 或 `ACCEPTED` | 保持处理中，逐步延长轮询间隔。在刷新页面后可按回执继续查询。 |
| `CONFIRMED` | 已持久化，可以刷新“我的选课”或候补状态。重复提交也可能直接拿到此状态。 |
| `REJECTED` | 本次操作最终未生效，停止轮询，刷新当前选课或候补状态。同键重试可能直接拿到此状态。 |
| `NEED_RECONCILE` | 显示“正在核对”，保留请求编号和 traceId，降低轮询频率。 |
| 409 `ENROLLMENT_FULL` | 显示满额，允许学生主动尝试候补。候补确认后可查看、取消。正式的自动补位顺序需教务规则明确。 |
| 409 `ENROLLMENT_WAITLIST_DISABLED`、`ENROLLMENT_ROUND_CLOSED` | 分别显示本轮未开放候补、轮次关闭。 |
| 409 `ENROLLMENT_CONFLICT` | 检查是否已有选课、已有候补、另一笔操作处理中，或同一幂等键被用于不同目标。刷新状态。 |
| 422 `ENROLLMENT_INELIGIBLE` | 提示资格、学分、课程冲突或本轮退课权限限制。 |
| 429 `ENROLLMENT_RATE_LIMITED` | 按 `Retry-After` 等待，随后复用原键。 |
| 400 / 401 / 403 / 404 | 分别对应输入无效、需登录、无权或目标不可见。查询他人请求与不存在请求均返回 404。 |

## 候补与退课

- 加入候补与取消候补分别向 `/api/v1/enrollment/waitlist` 和 `/api/v1/enrollment/waitlist/cancellations` POST 同样的轮次、教学班。每次独立操作生成自己的键。GET `/api/v1/enrollment/waitlist/{roundId}/{teachingClassId}` 返回已确认的 `waiting` 布尔值。
- 向 `/api/v1/enrollment/withdrawals` POST `{"roundId":101,"enrollmentId":"example-receipt"}`。退课确认后学生关系取消。配置为集中释放的补退选轮次返回 ISO 8601 格式的 `releaseAt`，后台到点结算后座位重新可选。余量需从服务端刷新。
- 第二次选课直接竞争公开余量，注册回执的 `releaseAt` 为空。轮次配置决定是否允许退课。学生主动加入候补不会扣减余量。
- 学生写入需要 `ROLE_STUDENT` 和 `enrollment:write`，查询需要 `ROLE_STUDENT` 和 `enrollment:read`。

## 本人已确认选课

`GET /api/v1/enrollment/me/teaching-classes` 从选课服务的已提交数据返回 `data.teachingClassIds`，其中包含当前仍有效的教学班 ID。返回的 ID 是全局标识，课表服务按学期的排课发布版本筛选。接口要求 `ROLE_STUDENT` 和 `enrollment:read`，身份取自 JWT 的 `sub`。已加载且当前没有有效课程时返回空数组。学生数据尚未加载或数据库暂不可用时返回 HTTP 503。

## 教务核对

`ROLE_ADMIN` 和 `enrollment:read` 可查询 `/api/v1/admin/enrollment/classes/{classId}/capacity` 与同路径下的 `roster`。容量取自已提交 SQL，包括总容量、已占、可用、有效选课数和待释放数。Redis 已预占、消费尚未提交时，两端可能短暂不同。名单页的 `nextCursor` 作为下一次 GET 的 `after`，每页 1–100 条。名单仅提供有效选课 ID 和平台主体，教务端按既有权限展示。教师本人教学班授权需另接教务教学任务关系。

## 启动条件

运行选课服务时启用 `enrollment.realtime.enabled=true`，配置独立的 `enrollment.realtime.jdbc-url`、`username`、`password`，Spring Redis 和 Kafka 连接，以及平台一致的 `JWT_SECRET`、`JWT_ISSUER`。运行 Flyway 的账号需能创建选课服务自己的表。客户端访问该服务的代理应转发 `/api/v1/enrollment/**` 与 `/api/v1/admin/enrollment/classes/**`。配置值由本地环境或部署密钥提供。开发者使用合成数据，学校系统和真实学生数据不参与联调。
