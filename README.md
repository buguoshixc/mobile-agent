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

目前处于架构设计与工程初始化阶段，即将进入 **Milestone 1（端侧大脑 + 远程 MCP 客户端闭环）** 开发。
