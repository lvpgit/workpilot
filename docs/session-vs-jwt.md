# Redis Session 与 JWT 登录校验对比

## 背景

WorkPilot 当前是企业内部知识库与工单协同 Agent 平台，权限控制、操作审计、管理员可控性比完全无状态扩展更重要。

因此当前登录态采用 Redis Session 方案：

```text
用户登录 -> 后端生成 sessionId -> Redis 保存 sessionId 对应的用户身份
前端请求 -> 携带 X-Session-Id -> 后端查 Redis 恢复当前用户和角色
```

需要注意：项目中另有一个独立的 Redis Checkpoint 服务，用于保存 LangGraph thread 的短期记忆。
它不参与登录校验。两个 Redis 的职责不同：

| Redis | 用途 |
|---|---|
| Session Redis | `sessionId -> 当前用户身份和角色` |
| Checkpoint Redis | `thread_id -> LangGraph checkpoint 历史` |

## 当前方案：Redis Session

Redis Session 的核心思想是：登录状态保存在后端。

登录成功后，后端生成一个随机 `sessionId`，并将当前用户信息保存到 Redis：

```text
workpilot:session:{sessionId} -> { username, displayName, roleCode }
```

前端只保存并携带 `sessionId`：

```http
X-Session-Id: 7c0f3c0e-xxxx-xxxx-xxxx-xxxxxxxxxxxx
```

当前前端还会把登录响应中的 `CurrentUser` 保存到 `localStorage`。这样刷新页面时，可以恢复当前用户、恢复 `X-Session-Id` 请求头，并重新拉取初始数据。

后端收到请求后：

1. 从请求头读取 `X-Session-Id`。
2. 查询 Redis 是否存在对应会话。
3. 如果不存在，返回未登录或会话过期。
4. 如果存在，恢复当前用户和角色。
5. 对标注了 `@RequireRole` 的接口做角色校验。
6. 审计日志从当前会话中读取操作者。

如果 Redis 中的 session 已过期或不存在，后端返回 `401`。前端收到 `401` 后会清理 `localStorage` 中的登录态，并提示用户重新登录。

## JWT 方案是什么

JWT 的核心思想是：登录状态由客户端携带，后端通过验签确认可信。

典型流程：

```text
用户登录 -> 后端签发 access token -> 前端保存 token
前端请求 -> Authorization: Bearer <token>
后端验签 -> 读取 token 中的 userId / role / exp
```

JWT token 里通常会包含：

```json
{
  "sub": "user-id",
  "username": "admin",
  "role": "ADMIN",
  "exp": 1770000000
}
```

后端不需要每次查 Redis，只要验证签名和过期时间，就能判断 token 是否可信。

## 主要区别

| 维度 | Redis Session | JWT |
|---|---|---|
| 登录状态保存位置 | 后端 Redis | 客户端 token |
| 后端是否有状态 | 有状态 | 通常无状态 |
| 每次校验方式 | 查 Redis | 验签并读取 claims |
| 退出登录 | 删除 Redis session 即可 | 需要黑名单或等待 token 过期 |
| 强制下线 | 容易 | 相对麻烦 |
| 修改用户角色后生效 | 可以立即生效 | 旧 token 可能继续携带旧角色 |
| 服务横向扩展 | 需要共享 Redis | 共享签名密钥即可 |
| 实现复杂度 | 较低 | 较高 |
| 适合场景 | 企业后台、权限可控系统 | 开放 API、无状态服务、多端访问 |

## 为什么当前项目先用 Redis Session

当前 WorkPilot 更偏企业后台系统，而不是开放式 API 平台。

这个阶段选择 Redis Session 的原因：

1. 登录态可控。管理员可以通过删除 Redis session 让用户立即下线。
2. 权限变化更容易即时生效。角色变更后，可以清理旧 session，避免旧权限继续生效。
3. 审计更可靠。后端会话是当前用户身份的可信来源，不再依赖前端传 `X-Username` 或 `X-User-Role`。
4. 实现成本低。对于 MVP 来说，Redis Session 能快速完成安全性更好的登录闭环。
5. 和企业后台习惯匹配。后台系统通常更重视会话管理、强制下线、权限回收和审计。

## JWT 的优势

JWT 的优势主要在无状态扩展：

1. 后端服务不需要保存会话。
2. 多个服务只要共享签名密钥或公钥，就可以独立验证 token。
3. 适合开放 API、移动端、多服务网关场景。
4. 对 Redis 的运行依赖更低。

如果后续 WorkPilot 拆成多个服务，或者需要对外提供开放 API，可以考虑引入 JWT。

## JWT 的常见补充机制

成熟 JWT 方案通常不只是一个 access token，还会配套：

```text
access token：短有效期，用于接口访问
refresh token：较长有效期，用于换取新的 access token
token blacklist：用于登出、封禁、强制失效
tokenVersion：用于角色变更或密码修改后让旧 token 失效
```

也就是说，JWT 虽然“无状态”，但一旦要支持登出、强制下线、权限即时回收，通常又会重新引入 Redis 或数据库状态。

## 当前项目的判断

当前阶段建议继续使用 Redis Session。

后续可以在以下条件出现时再评估 JWT：

1. 需要支持移动端或第三方 API 调用。
2. 后端拆成多个独立服务，并希望服务间减少 Redis 查询。
3. 引入 API Gateway，由网关统一做 token 验证。
4. 需要和外部身份提供方对接，例如 OAuth2、OIDC、企业 SSO。

## 一句话总结

Redis Session 是“后端说你是谁”，JWT 是“客户端拿着后端签过名的身份证”。

对 WorkPilot 当前的企业后台 MVP 来说，Redis Session 更符合权限可控、审计可靠、实现简单的目标。
