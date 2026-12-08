# 会话与通行密钥认证

**会话与通行密钥认证**模块使用磁盘持久化的服务器端会话（`OSCAR_SESSION`），对浏览器、Passkey/FIDO2、可选的 OpenID Connect（OIDC）企业单点登录（SSO）、已验证的零信任隧道以及限定权限的联邦令牌请求进行身份认证。

## 核心术语说明

| 术语 | 含义 |
| --- | --- |
| **保持登录状态（`0` 超时）** | 将**空闲超时**和**绝对超时**设为 `0`，可使工作站在浏览器重启、宿主机重启及执行 `oscar upgrade` 后继续保持登录，直至用户点击**退出登录**或管理员禁用该账号。 |
| **通行密钥（Passkey，WebAuthn / FIDO2）** | 使用 Windows Hello、Touch ID、Face ID 或 USB/NFC FIDO2 安全密钥（如 YubiKey）的抗钓鱼登录方式——在物理隔离的局域网内 100% 离线可用，无需互联网访问。 |
| **批量二维码邀请（`/login/enroll?token=oscar_inv_...`）** | 在**用户与访问 -> 用户与角色 -> 批量注册（CSV / 粘贴）**中生成的一次性引导链接与可打印二维码，让新操作员和审计员一步完成 Passkey 或本地密码设置（同时提供适用于无手机设施的可读备用码）。 |
| **OSCAR 与零信任中心凭据隔离** | OSCAR 本地密码/Passkey 与自托管零信任中心凭据（运行在 Docker Compose 上、集成 Headscale + Caddy + Authentik 的 `ORNL/oscar-federation-hub`）属于彼此独立的层级（现场节点通过 `oscar.sh remote-access enable` / `oscar.bat remote-access enable` 主动外连）。修改本地 OSCAR 密码**无需**修改 Authentik 密码；在 Authentik 中禁用或移除用户会立即在 Caddy 层撤销远程访问，而局域网内的本地离线 Passkey 始终保持 100% 独立可用。 |
| **本地回退 + 组织 OIDC SSO** | 组织可通过 OIDC 或前向认证按需对接 Okta、Microsoft Entra ID、Keycloak 或自托管的 [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub)（Docker Compose 上的 Headscale + Caddy + Authentik：`./oscar-hub.sh init --domain hub.example.org` 和 `./oscar-hub.sh add-site <slug>`），同时在局域网内保留 100% 独立的本地密码与 Passkey 账号，以保障广域网中断时的即时韧性与无手机设施的正常使用。 |
| **联邦服务令牌（`oscar_fed_...`）** | 可撤销、遵循最小权限原则的 `Viewer` 或 `Operator` 令牌：**（1）**在目标站点的**用户与访问（`/users`）-> 联邦令牌**中创建；**（2）**在监控站点的**服务器（`/servers`）-> 添加服务器 -> 认证方式：联邦服务令牌**中粘贴，从而无需共享人工密码即可为**国家级视图**与**多次通行车辆检索**提供数据。 |

## 配置参考

- **会话 Cookie 名称**：保存不透明会话令牌的浏览器 Cookie 名称（`OSCAR_SESSION`）。
- **空闲超时 / 绝对超时（秒）**：设为 `0`（默认）可保持登录直至主动退出登录；对于共享终端，可配置正整数秒数以自动过期。
- **重启后保留会话**：将 `SHA-256` 会话摘要存储在 `.moduledata/oscar-identity.json`（权限 `0600`）中，确保服务重启不会导致操作员退出登录。
- **WebAuthn 依赖方 ID（RP ID）**：可选的 Passkey 显式域名（留空则使用当前生效的 HTTPS 主机名，例如 `oscar.local`）。
- **组织 OIDC SSO**：可选的 HTTPS 签发方 URL、客户端 ID/密钥、权限范围、可选自定义 PEM CA 证书路径（`oidcTrustedCaCertificatePath`，适用于私有/实验室 PKI）、组到角色映射（`oscar-admins`、`oscar-operators`，回退角色 `viewer`）以及可选的**外部 SSO 管理控制台 URL**（`externalIdentityConsoleUrl`，在 `/users` 页面显示为**打开联邦用户控制台**）。
- **可信隧道 SSO**：可选的已验证隧道或 Authentik 前向认证用户名请求头（`X-Authentik-Username`）与用户组请求头（`X-Authentik-Groups`，支持竖线、逗号、分号分隔或 JSON 数组），受长度 `>= 16` 个字符的 `X-Oscar-Tunnel-Secret` 共享密钥保护（可适配任意可信反向代理），且不会覆盖 `local` 本地账号。
