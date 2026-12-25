# 安全与隐私策略（Security Policy）

**Mobile Agent** 是一款以 **纯端侧主控 + BYOK（Bring Your Own Key）** 为核心原则的 Android 自动化工具。由于项目涉及大模型 API Key、MCP 鉴权凭据以及跨 App 屏幕感知与辅助功能权限，我们将本地数据安全与用户隐私视为最高优先级。

---

## 1. BYOK 本地加密架构

- **无中转后端**：Mobile Agent 不包含任何官方后端服务器、账号体系、遥测统计或云端凭据同步服务。你的指令、屏幕上下文与工具调用仅在设备本地由 ReAct 编排引擎处理，并直接发往你自行配置的 LLM / MCP / ASR 服务端点。
- **Android Keystore 加密（AES-256-GCM）**：
  - 所有模型 API Key、远程 ASR Key 与 MCP 鉴权 Headers 均通过 `:core:data` 中的 `AndroidKeystoreSecretStore` 使用 **Android Keystore 托管的 256 位 AES-GCM 密钥**加密后再存入应用私有存储（`MODE_PRIVATE`）。
  - 系统备份已明确禁用（`android:allowBackup="false"`），防止加密存储或本地数据库通过 ADB/云备份意外外泄。
  - **密钥自愈与安全降级**：若因系统升级、锁屏方式重置或 TEE 异常导致 Keystore 密钥失效，应用会自动重建密钥别名并重试；若底层 Keystore 彻底不可用，则安全降级为**仅内存会话缓存**，**绝不以明文形式落盘**。

---

## 2. 隐私边界与运行时安全护栏

### 数据驻留范围
- **仅保存在本机**：加密凭据、Room 会话与轨迹数据库、个人偏好与 App 提示词记忆、以及 `files/traces/` 下的本地 SoM 截图附件（默认执行 **200 MB / 14 天 LRU 自动清理**，并支持在「操屏」Tab 一键清空）。
- **发往外部服务的数据**：仅在任务执行或语音转写期间，将必要的文本上下文、裁剪后的 UI 树、按需升级的 SoM 截图或音频流发送至**用户自行配置的**大模型 API、远程 MCP Server 或远程 ASR 端点。请注意审查所选第三方服务商的数据留存政策。

### 敏感操作与隐私页面防护
- **高危动作二次确认**：对支付、下单、转账、发送消息、删除内容及标记为破坏性的 MCP 工具，强制通过安全护栏弹出人工确认卡，未经授权不会自动执行。
- **敏感页面自动人工接管（HITL）**：当检测到 `FLAG_SECURE` 受保护窗口（银行、支付、密码页）、密码输入框、验证码/OTP 或模型主动求助时，Agent 会自动暂停并隐藏截图，等待用户手动处理完成后再由用户决定是否恢复。
- **按需权限最小化**：`RECORD_AUDIO` 仅在用户主动触发语音输入时动态申请，拒绝后完全不影响纯文字与自动化功能；Shizuku 为完全可选的增强后端。

### 排错日志自动脱敏（`TraceSanitizer`）
通过 Trace Inspector 导出/分享排错 JSON 日志时，内置的 `TraceSanitizer` 会自动对以下高敏模式执行脱敏替换（`[REDACTED]` 等）：
- OpenAI (`sk-...`)、Google (`AIza...`)、GitHub (`ghp_...` / `github_pat_...`)、AWS (`AKIA...`)、Slack (`xox...`) 等常见令牌与 JWT；
- HTTP 敏感 Header（`Authorization`、`Cookie`、`X-API-Key`、`X-Goog-Api-Key`、`Mcp-Session-Id` 等）、Bearer/Basic 认证串、PEM 私钥与 URL 查询参数中的敏感字段；
- 验证码/OTP、中国大陆手机号、邮箱地址、身份证号、银行卡号及设备本地绝对路径。

> **提醒**：正则脱敏无法保证 100% 覆盖任意自定义格式或截图画面中的文字，在公开提交 Issue 前仍请快速复查导出的 JSON 内容，并切勿公开上传包含隐私信息的截图。

---

## 3. 受支持版本

| 版本 | 是否接收安全修复 |
| :--- | :--- |
| `main` 分支 / 最新 Release | ✅ 是 |
| 历史旧版本 | ❌ 否（请升级至最新版本） |

---

## 4. 安全漏洞上报方式

如果你在 Mobile Agent 中发现了安全漏洞（例如：凭据泄露、脱敏绕过、Shizuku/无障碍命令注入、安全护栏绕过、意图劫持等），**请勿直接提交公开 Issue 或 Pull Request**。

请通过以下私密渠道向维护者报告：
1. **GitHub Security Advisories（推荐）**：访问仓库的 **Security → Advisories → Report a vulnerability**（`https://github.com/buguoshixc/mobile-agent/security/advisories/new`）提交私密漏洞报告。
2. 在报告中请尽量提供：
   - 漏洞类型与影响范围（如受影响的模块或权限级别）；
   - 最小复现步骤或 PoC；
   - 测试设备型号、Android 版本与 App 版本（Commit SHA 或版本号）；
   - （可选）你建议的修复思路。

### 响应预期
- 我们将在 **72 小时内** 确认收到你的报告；
- 在核实问题后，我们将评估严重等级并与你同步修复计划；
- 修复发布后，除非你希望保持匿名，我们将在 Release Notes / Security Advisory 中致谢你的贡献。
