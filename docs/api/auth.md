# 认证与令牌 API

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
- Refresh 端点仍需在上线前增加用户/IP 级限流和异常告警。
