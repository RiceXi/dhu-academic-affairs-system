# 认证与令牌 API

管理员用户、角色分配和密码重置接口见[管理员身份管理 API](identity-admin.md)。

## 登录

`POST /api/v1/auth/login`

返回：

- 短期 Access Token。
- 可轮换 Refresh Token。
- Access/Refresh Token 过期秒数。
- 用户名称和权限列表。

Refresh Token 只返回一次明文，数据库仅保存 SHA-256 哈希。

## 刷新

`POST /api/v1/auth/refresh`

```json
{
  "refreshToken": "..."
}
```

刷新成功后：

- 原 Refresh Token 立即撤销。
- 返回新的 Access Token 和 Refresh Token。
- 旧 Refresh Token 不能再次使用。

## 退出

`POST /api/v1/auth/logout`

```json
{
  "refreshToken": "..."
}
```

退出操作幂等。token 不存在或已撤销时仍返回成功。

## 安全约束

- 不在日志、响应日志或审计详情中保存 token 明文。
- Refresh Token 使用安全随机数生成。
- 数据库只保存哈希、过期时间和撤销状态。
- 用户被禁用后不能继续刷新。
- 登录和刷新端点使用按客户端 IP 的短期限流，超限返回 HTTP 429。
- 只有 `AUTH_TRUSTED_PROXY_CIDRS` 中配置的直接代理地址才允许提供 `X-Forwarded-For`；其他请求直接使用 TCP 对端地址，防止伪造转发头绕过限流。
- 单实例限流使用 Caffeine 有界过期缓存；跨实例部署时仍需在网关或 Redis 层增加全局限流。
- 定时任务清理过期 token 和超过保留期的已撤销 token。

## 配置

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `JWT_ACCESS_TOKEN_TTL` | `15m` | Access Token 有效期 |
| `REFRESH_TOKEN_TTL` | `7d` | Refresh Token 有效期 |
| `REFRESH_TOKEN_CLEANUP_RETENTION` | `30d` | 撤销 token 保留时间 |
| `REFRESH_TOKEN_CLEANUP_CRON` | `0 0 3 * * *` | 清理任务执行时间 |
| `LOGIN_RATE_LIMIT` | `20` | 单窗口登录尝试上限 |
| `REFRESH_RATE_LIMIT` | `30` | 单窗口刷新尝试上限 |
| `AUTH_RATE_LIMIT_WINDOW` | `1m` | 限流窗口 |
| `AUTH_TRUSTED_PROXY_CIDRS` | 空 | 可信反向代理 CIDR，逗号分隔；为空时忽略转发头 |

生产代理示例：Nginx 与 `campus-core` 不在同一主机时，将该 Nginx 的实际出口地址或私网 CIDR 写入 `AUTH_TRUSTED_PROXY_CIDRS`，例如 `10.20.0.0/24`。只应配置受控代理网段，不能填写 `0.0.0.0/0`。`campus-core` 已关闭 Spring 自动转发头重写，客户端地址解析由上述可信代理列表控制。
