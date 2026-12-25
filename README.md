# Mobile Agent

一个面向个人自用与极客玩家的 **Android 原生混合型 Agent 工具**（BYOK）：**优先通过远程 MCP 工具直达任务，遇到无开放接口的封闭 App 时自动回退到跨 App GUI 操屏**。

## 核心特性（规划）

- **纯端侧大脑（无强制后端）**：Agent 编排循环运行在手机本地，直连用户自填的大模型 API 与远程 MCP 服务。
- **工具优先 + 操屏兜底**：原生集成远程 MCP 客户端（Streamable HTTP / SSE），并内置跨 App GUI 自动化原语。
- **双引擎操屏抽象**：默认基于 `AccessibilityService` 开箱可用，可选接入 `Shizuku` 高权限增强后端。
- **混合屏幕感知**：默认使用裁剪后的精简可交互 UI 树（低延迟、省 Token），遇到复杂界面或语义缺失时按需升级为 Set-of-Mark（SoM）编号截图。
- **安全护栏与人工接管（HITL）**：对支付/下单/发送/删除与敏感 MCP 工具进行弹窗审批；遇到登录、验证码或 `FLAG_SECURE` 隐私页自动暂停交由人工处理，完成后一键继续。
- **多供应商与可选双模型路由**：支持 OpenAI-Compatible、Gemini、Anthropic，默认单多模态模型开箱即用，支持拆分规划模型与视觉模型。
- **悬浮窗与可观测性**：支持悬浮球唤起、轻量语音转写、运行态步骤条一键急停，以及本地 Room 执行轨迹回放（Trace Inspector）。

## 文档

- 完整架构设计与里程碑规划：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)

## 当前状态

已完成 **Milestone 1（端侧大脑 + 远程 MCP 工具闭环）**：

- 多模块 Gradle 工程骨架（`:core:model`、`:core:llm`、`:core:mcp`、`:core:safety`、`:core:agent`、`:core:data`、`:automation`、`:app`）；
- 多供应商大模型路由（OpenAI-Compatible、Gemini 原生、Anthropic 原生）与「默认规划模型 / 可选视觉模型」双模型配置；
- 远程 MCP 客户端（Streamable HTTP + `Mcp-Session-Id` 与 Legacy HTTP+SSE 自动回退、自定义鉴权 Headers、工具注解风险推导）；
- `ToolRegistry`、`SafetyGuard` 高危审批拦截与 ReAct 编排引擎；
- Room 本地持久化 + Android Keystore AES-256-GCM 凭据加密存储；
- Jetpack Compose 主界面（多会话流式对话、高危工具确认弹窗、执行轨迹回放 Trace Inspector、模型配置页、MCP 管理页）。

## 本地构建与测试

```powershell
# 运行纯 JVM 单元测试
.\gradlew.bat test

# 构建 Android Debug APK（需提前在 local.properties 配置 sdk.dir）
.\gradlew.bat :app:assembleDebug
```
