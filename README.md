# Mobile Agent

[![CI](https://github.com/buguoshixc/mobile-agent/actions/workflows/ci.yml/badge.svg)](https://github.com/buguoshixc/mobile-agent/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-3DDC84.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF.svg)

一个面向个人自用与极客开源社区的 **Android 原生混合型 Agent 工具**（BYOK）：**优先通过远程 MCP 工具直达任务，遇到无开放接口的封闭 App 时自动回退到跨 App GUI 自动化操屏**。

> **最低平台要求**：Android 11+（`minSdk = 30`，`targetSdk = 35`）  
> **技术栈**：Kotlin 2.1 + Jetpack Compose (Material 3) + Coroutines/Flow + Room + Ktor 3 + Koin 4 + Shizuku

---

## 核心特性

- **纯端侧大脑（无强制后端）**：Agent ReAct 编排循环运行在手机本地 `ForegroundService` 中，直连用户自填的大模型 API 与远程 MCP 服务；API Key 与鉴权 Header 使用 Android Keystore（AES-256-GCM）本地加密存储。
- **多供应商大模型与双模型路由**：原生支持 **OpenAI-Compatible**、**Gemini 原生**、**Anthropic 原生**，默认单多模态模型开箱即用，也支持拆分「主规划模型 (Planner)」与「视觉模型 (Vision)」。
- **工具优先 + 操屏兜底**：
  - 原生集成远程 MCP 客户端（**Streamable HTTP + `Mcp-Session-Id`** 首选，自动回退 **Legacy HTTP + SSE**），支持按会话/浮层动态勾选激活的 MCP Server 集合。
  - 内置 `device.*` 跨 App 操屏原语，支持 **AccessibilityService**（默认）与 **Shizuku UserService**（可选高权限增强）双后端无缝切换。
- **混合屏幕感知与 Set-of-Mark（SoM）**：默认使用裁剪扁平化后的精简 UI 树（低延迟、省 Token）；遇到 WebView/Flutter/节点缺失或连续卡死时按需自动升级为带编号角标的 SoM 标注截图，并裁剪历史多模态图片窗口防 Token 爆炸。
- **分级安全护栏与人工接管（HITL）**：对支付、下单、发送、删除与破坏性 MCP 工具弹出高危确认卡；遇到 `FLAG_SECURE` 隐私页、密码框、验证码/OTP 或模型主动求助时自动暂停交由人工处理，完成后一键重采屏幕继续。
- **三态系统悬浮窗与语音输入**：
  - **收起态（贴边悬浮球）**：拖动自动吸附左右边缘，点击展开快捷输入浮层，**长按直接语音输入**；
  - **输入态（快捷浮层）**：文字输入 + **按住说话**语音转写 + 最近指令 + 勾选当前激活的 MCP Server 集合；
  - **运行态（极简状态条）**：实时步骤进度、暂停/继续、红色一键急停、原地展开高危审批与人工接管卡片，并在截图与手势执行前自动避让。
- **双模式语音转写引擎（`VoiceInputEngine`）**：默认调用系统 `SpeechRecognizer`（零额外费用），可选切换远程 ASR API（**OpenAI Whisper `/v1/audio/transcriptions`** 或 **Gemini 音频转写**，支持复用已有模型 Key），仅在首次使用语音时按需动态申请 `RECORD_AUDIO`，拒绝后仍可顺畅使用纯文字模式。
- **可视化执行轨迹回放（Trace Inspector）**：按步骤类型筛选（LLM / MCP 报文 / GUI 操屏 / 审批接管 / 错误），逐步展开查看思考过程、格式化 MCP 请求/响应报文、可过滤的 UI 树快照、支持双指缩放的 SoM 标注截图预览（本地附件按 200MB / 14 天 LRU 自动清理）、耗时与 Token 统计，以及**一键复制/保存/分享自动脱敏的 JSON 排错日志**。
- **轻量记忆与按需注入**：支持全局 Markdown 个人偏好（始终注入 `<user_preferences>`）与按 `packageName` 的 App 操作提示词（支持已安装应用选择器，仅在前台命中包名或指令提及该应用时动态按需注入 `<app_hints>`）。
- **权限体检与国产 ROM 保活引导**：内置权限健康总览、电池优化白名单申请、悬浮球开关、SoM 附件缓存管理，以及自动识别小米（HyperOS/MIUI）、华为/荣耀（HarmonyOS/EMUI/MagicOS）、OPPO/一加/真我（ColorOS）、vivo/iQOO（OriginOS）、魅族（Flyme）、三星（One UI）的分步保活清单与一键直达跳转。

---

## 里程碑进度

- [x] **Milestone 1**：端侧大脑 + 多供应商 LLM 路由 + 远程 MCP 客户端 + Room 持久化与主界面
- [x] **Milestone 2**：跨 App GUI 操屏（Accessibility / Shizuku）+ 混合 UI 树/SoM 感知 + 悬浮状态条 + 安全审批与人工接管恢复
- [x] **Milestone 3**：三态贴边悬浮球与快捷输入浮层 + `VoiceInputEngine`（系统/Whisper/Gemini）+ 增强版 Trace Inspector 与脱敏日志导出 + 轻量记忆管理与按需注入 + 权限体检与国产 ROM 保活引导

完整架构设计文档请参阅：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)

---

## 模块结构

```text
mobile-agent/
├── docs/ARCHITECTURE.md     # 完整架构设计与状态机说明
├── app/                     # Android 入口、Compose 5-Tab 主界面、三态悬浮窗、语音引擎、ROM 保活引导、DI
├── automation/              # DeviceController（Accessibility + Shizuku）、UI 树裁剪器与 SoM 渲染器
└── core/
    ├── model/               # 纯 Kotlin 领域模型、VoiceModels、TraceSanitizer、TraceAttachmentCacheManager
    ├── llm/                 # 多供应商 LLM 客户端、双模型路由、WavAudioEncoder 与 RemoteAsrClient
    ├── mcp/                 # 远程 MCP 客户端（Streamable HTTP & Legacy HTTP+SSE）
    ├── safety/              # 高危语义拦截与人工接管判定规则引擎
    ├── agent/               # ReAct 编排器、ToolRegistry、上下文裁剪、卡死升级、MemoryPromptInjector
    └── data/                # Room 数据库、Keystore AES-256-GCM 凭据加密存储与偏好仓储
```

---

## 快速上手

### 1. 构建与安装

需要 JDK 17 与 Android SDK（API 35），在根目录 `local.properties` 配置 `sdk.dir` 后执行：

```powershell
# 运行全模块单元测试
.\gradlew.bat test

# 运行 Android Lint 检查
.\gradlew.bat :app:lintDebug

# 构建 Debug APK（产物位于 app/build/outputs/apk/debug/app-debug.apk）
.\gradlew.bat :app:assembleDebug

# 构建开启 R8 混淆与资源压缩的 Release APK
.\gradlew.bat :app:assembleRelease
```

> **Release 签名配置（可选）**：
> - 未配置签名参数时，`:app:assembleRelease` 仍可正常构建并产出未签名的 `app/build/outputs/apk/release/app-release-unsigned.apk`；
> - 如需本地产出已签名的 `app-release.apk`，可在环境变量或未被 Git 跟踪的 `local.properties` 中配置以下 4 项（环境变量优先，**切勿提交任何 `.jks` 文件或明文密码**）：
>   - 环境变量：`RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`
>   - `local.properties`：`release.storeFile`、`release.storePassword`、`release.keyAlias`、`release.keyPassword`
> - **自动发版（GitHub Actions）**：推送 `v*` 标签（如 `git tag v0.3.0 && git push origin v0.3.0`）将触发 `.github/workflows/release.yml` 自动运行测试、构建 Release APK 并创建 GitHub Release；若仓库 Secrets 中已配置 `RELEASE_KEYSTORE_BASE64`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`，将自动产出已签名 APK。

### 2. 手机端首次配置建议

1. **配置大模型（「模型」Tab）**：添加至少一个 OpenAI-Compatible、Gemini 或 Anthropic Profile，设为默认规划模型；如需拆分看图模型可额外指定视觉模型。如需更准确的语音识别，可在此页配置 OpenAI Whisper 或 Gemini 远程 ASR。
2. **连接远程 MCP（「MCP」Tab，可选）**：添加支持 Streamable HTTP 或 SSE 的远程 MCP Server，测试连通并刷新工具列表，可按单个工具设置「始终免确认 / 始终需确认」。
3. **配置个人偏好与 App 规则（「记忆」Tab，可选）**：编写全局 Markdown 偏好，并可从已安装应用列表中挑选包名添加按需注入的 App 操作提示。
4. **权限体检与保活（「操屏」Tab）**：
   - 开启**无障碍服务**、**通知权限**与**电池优化白名单**；
   - 授予**悬浮窗权限**后开启「常驻贴边悬浮球」；
   - 按页内自动识别的**国产 ROM 保活引导**完成自启动、后台无限制与最近任务加锁设置；
   - 可点击「测试抓取当前屏幕」即时校验 UI 树感知。
5. **日常使用与排错**：
   - 在任意 App 中点击贴边悬浮球展开快捷浮层（可打字、按住说话、勾选本次激活的 MCP 集合），或直接**长按悬浮球**发起语音输入；
   - 任务结束后可在对话气泡下方点击「查看执行轨迹」进入 Trace Inspector，查看每步 MCP 报文、UI 树、SoM 标注截图与 Token/耗时统计，并一键导出脱敏 JSON 排错日志。

---

## 参与贡献与安全说明

- **参与贡献**：欢迎提交 Issue 与 Pull Request！开发环境配置、多模块分工与提交规范请参阅 [CONTRIBUTING.md](CONTRIBUTING.md)。
- **安全与隐私**：BYOK 本地加密架构、权限隐私边界及漏洞上报方式请参阅 [SECURITY.md](SECURITY.md)。
- **开源许可**：本项目基于 [Apache License 2.0](LICENSE) 开源。
- 所有 API Key、MCP Token、会话历史、记忆与 SoM 截图均仅保存在本机（凭据经 Android Keystore AES-256-GCM 加密），不经过任何第三方中转服务器。
- Trace Inspector 导出的排错日志默认经过 `TraceSanitizer` 自动脱敏（清理 API Key、Bearer Token、密码字段、验证码、手机号、邮箱、身份证/卡号与设备绝对路径）。
