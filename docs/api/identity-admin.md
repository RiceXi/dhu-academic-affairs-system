# 管理员身份管理 API

管理员身份管理接口位于 `/api/v1/admin/identity`。读取接口要求同时具备 `ROLE_ADMIN` 和 `identity:read`，写入接口要求同时具备 `ROLE_ADMIN` 和 `identity:write`。

## 用户与角色

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/users` | 查询全部用户及其角色、权限 |
| `GET` | `/users/{userId}` | 查询单个用户 |
| `POST` | `/users` | 创建用户 |
| `PATCH` | `/users/{userId}` | 更新显示名称、启用状态和角色 |
| `PUT` | `/users/{userId}/password` | 重置密码并撤销 Refresh Token |
| `GET` | `/roles` | 查询系统角色和权限定义 |

创建用户示例：

```json
{
  "username": "teacher.one",
  "displayName": "Teacher One",
  "password": "ChangeMePassword123!",
  "enabled": true,
  "roleCodes": ["TEACHER"]
}
```

更新用户示例：

```json
{
  "displayName": "Teacher One",
  "enabled": true,
  "roleCodes": ["TEACHER", "STUDENT"]
}
```

用户名只允许小写字母、数字、点、下划线和连字符，长度为 3 至 64。密码长度为 12 至 128 个字符，并且 UTF-8 编码后不得超过 BCrypt 的 72 字节上限。角色代码不区分输入大小写，但必须存在于系统角色中。

## 安全约束

- 密码使用 BCrypt 哈希存储，接口和审计日志都不返回密码或哈希。
- 同一用户的管理写入使用数据库悲观锁串行化，避免资料更新、角色调整和密码重置互相覆盖。
- 禁用用户、修改角色或重置密码会撤销该用户当前有效的 Refresh Token。
- 已签发的 Access Token 最长仍可使用到其 15 分钟有效期结束；需要立即失效权限时，应进一步缩短 Access Token TTL 或引入令牌版本机制。
- 系统必须保留至少一个启用的 `ADMIN`。禁用最后一个管理员或移除其 `ADMIN` 角色会返回 `IDENTITY_LAST_ADMIN`。
- 用户创建、更新和密码重置都会写入审计日志，不记录密码、哈希或 Refresh Token。
- 用户不执行物理删除；毕业、离职或停用场景应将 `enabled` 设置为 `false`，以保留审计和历史引用。
- 角色和权限定义仍由 Flyway 参考数据维护；本接口只负责角色分配，不提供角色定义 CRUD。

## 错误码

| 错误码 | HTTP | 说明 |
|---|---:|---|
| `COMMON_400` | 400 | 字段格式、密码长度或角色集合无效 |
| `IDENTITY_ROLE_INVALID` | 400 | 包含未知角色 |
| `AUTH_403` | 403 | 当前用户不是管理员或缺少身份管理权限 |
| `COMMON_404` | 404 | 用户不存在 |
| `IDENTITY_USERNAME_CONFLICT` | 409 | 用户名已存在 |
| `IDENTITY_LAST_ADMIN` | 409 | 操作会导致系统没有启用的管理员 |
