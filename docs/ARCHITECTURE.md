# Mobile Agent 架构设计文档

> **文档状态**：v0.4.0（含硬拦截安全引擎、多信号防震荡检测、`device.scroll_to_text`、Gemini `thoughtSignature`、手机 MCP Resources 与 Android 系统深度融合架构）  
> **目标平台**：Android 11+（`minSdk = 30`）  
> **技术栈**：Kotlin + Jetpack Compose + Coroutines/Flow + Room + Ktor Client & Server (CIO)/OkHttp + Shizuku

---

## 1. 项目概述与设计原则

### 1.1 核心定位

本项目是一个面向个人自用与极客开源社区的 **Android 原生混合型 Agent 工具**（BYOK 模式）：

- **工具优先（Tool / MCP First）**：优先通过外部 MCP（Model Context Protocol）服务器与基础系统动作直接完成任务，追求低延迟、高确定性和低 Token 消耗。
- **操屏兜底（GUI Automation Fallback）**：当目标能力位于没有开放 API 的封闭 App（如微信、美团、淘宝等）时，无缝回退到跨 App GUI 自动化（混合屏幕感知 + 模拟操作）。
- **端侧主控（On-Device Sovereignty）**：Agent 编排大脑运行在手机 App 本地，直连用户自填的云端大模型 API 与远程 MCP 服务，无强制后端依赖，无账号体系与商业化包袱。

### 1.2 MVP 范围与非目标（Non-Goals）

**MVP 核心目标**：
1. 多供应商大模型接入（OpenAI-Compatible + 原生 Gemini / Anthropic），支持可选「主规划模型 / 视觉模型」分离路由。
2. 远程 MCP 客户端（Streamable HTTP + SSE），动态发现并调用外部工具。
3. 统一操屏执行层（默认 `AccessibilityService`，可选 `Shizuku` 高权限后端）+ 混合屏幕感知（精简 UI 树 + 按需 Set-of-Mark 标注截图）。
4. 主 App 对话/配置 + 系统悬浮窗（悬浮球唤起、实时步骤条、暂停/急停、轻量「按住说话」语音转写）。
5. 分级安全审批与人工接管恢复（Human-in-the-Loop）。
6. 本地 Room 持久化：会话历史、完整每步执行轨迹审计（Trace Inspector）、轻量个人偏好与 App 提示记忆。

**明确的非目标（MVP 不做）**：
- 不支持 iOS（受限于跨 App 操屏权限模型）。
- 不搭建云端中转后端、用户账号或计费系统。
- MVP 暂不内置日历、通知监听、本地文件读写等零碎系统权限工具，聚焦 MCP + GUI 操屏两条核心链路。
- MVP 暂不接入端侧本地小模型（SLM）推理或全双工实时语音协议（Realtime/Live）。

---

## 2. 总体系统架构

### 2.1 分层架构图

```mermaid
flowchart TB
    subgraph UI["交互与呈现层 (UI & Overlay)"]
        MainUI["Jetpack Compose 主 App\n(对话 / 轨迹回放 / MCP管理 / 模型与记忆配置)"]
        Overlay["系统悬浮窗引擎 (LifecycleService + WindowManager)\n悬浮球 | 快捷输入(文字+语音) | 运行态步骤条 | 审批/接管弹窗"]
        Voice["语音转写引擎\n(System SpeechRecognizer / Remote ASR API)"]
    end

    subgraph Runtime["端侧 Agent 编排层 (ForegroundService)"]
        Orchestrator["Agent Orchestrator\n(ReAct 循环 / 状态机 / 上下文裁剪 / 防死循环)"]
        MacroEngine["MacroReplayEngine\n(零 Token 确定性宏重放 + 异常自动交回 LLM)"]
        ToolRegistry["统一工具注册中心 (ToolRegistry)\ndevice.* + mcp.<server>.*"]
        Safety["安全护栏与接管引擎 (SafetyGuard)\n风险分级 / 高危拦截 / 接管恢复"]
        Memory["记忆与 Skills 注入器\n全局偏好 + App 提示 + 结构化 Skills"]
    end

    subgraph Capabilities["模型与双向 MCP 协议层"]
        LLMRouter["多供应商 LLM 路由\nOpenAI-Compat | Gemini | Anthropic\n(Planner Model + 可选 Vision Model)"]
        MCPClient["远程 MCP 客户端\nStreamable HTTP / SSE\n工具发现 / 鉴权 / 超时重连"]
        PhoneMCPServer["手机 MCP Server (可选, 默认关闭)\nKtor CIO 局域网 /mcp + Bearer 鉴权 + NSD"]
    end

    subgraph Automation["Android 操屏与感知层"]
        Perception["混合屏幕感知器 (HybridPerception)\nUI 树裁剪扁平化 + Set-of-Mark 截图绘制"]
        Controller["DeviceControllerRouter\n(MAIN_SCREEN / VIRTUAL_DISPLAY / AUTO + 降级)"]
        A11y["AccessibilityDeviceController\n(默认: 无障碍多屏节点/手势/API30+截屏)"]
        Shizuku["ShizukuDeviceController\n(可选增强: UserService + Headless VirtualDisplay)"]
    end

    subgraph Storage["本地存储与安全层"]
        Room["Room Database (v2)\nSessions / Messages / Runs / Steps / Memory / Skills"]
        Files["本地轨迹附件缓存\n(SoM 截图缩略图 + LRU 自动清理)"]
        Keystore["Android Keystore (AES-256-GCM)\n(API Keys / MCP Tokens / Phone MCP Bearer)"]
    end

    MainUI <--> Orchestrator
    Overlay <--> Orchestrator
    Voice --> Overlay
    Voice --> MainUI

    Orchestrator <--> MacroEngine
    Orchestrator <--> LLMRouter
    Orchestrator <--> ToolRegistry
    Orchestrator <--> Safety
    Orchestrator <--> Memory
    Orchestrator --> Room
    Orchestrator --> Files

    PhoneMCPServer --> Safety
    PhoneMCPServer --> Perception
    PhoneMCPServer --> Controller
    PhoneMCPServer --> Keystore

    ToolRegistry --> MCPClient
    ToolRegistry --> Perception
    ToolRegistry --> Controller

    Perception --> Controller
    Controller --> A11y
    Controller --> Shizuku

    LLMRouter --> Keystore
    MCPClient --> Keystore
    Memory --> Room
```

### 2.2 技术栈选型

| 层级 | 选型 | 选型理由 |
| :--- | :--- | :--- |
| **语言与并发** | Kotlin 2.x + Coroutines / StateFlow | Android 原生生态最佳选择，协程天然适合异步工具调用、状态机与流式响应 |
| **UI 框架** | Jetpack Compose + Material 3 | 声明式 UI 开发效率高，且可通过 `ComposeView` 直接复用在系统悬浮窗中 |
| **网络与流式通信** | Ktor Client（或 OkHttp + SSE）+ `kotlinx.serialization` | 原生支持 SSE / Streamable HTTP、超时控制、协程取消和零反射 JSON 解析 |
| **持久化** | AndroidX Room + DataStore | 强类型 SQL 查询，适合存储会话与多步执行轨迹 |
| **敏感凭据** | Android Keystore + Tink / EncryptedSharedPreferences | 本地加密存储 API Key 与 MCP 鉴权 Header |
| **依赖注入** | Hilt（或 Koin） | 解耦模块、便于在纯 JVM 测试中替换 Mock 实现 |
| **高权限扩展** | Shizuku API（`dev.rikka.shizuku`） | 免 Root 获取 Shell 级权限，通过 `UserService` 避免频繁 fork 进程 |
| **最低系统版本** | `minSdk = 30`（Android 11） | 原生支持 `AccessibilityService.takeScreenshot()`，无需 `MediaProjection` 反复弹窗 |

---

## 3. 核心模块详细设计

### 3.1 Agent 编排引擎与状态机（`:core:agent`）

Agent 编排器运行在绑定的 `ForegroundService` 作用域内，保证主 App 切到后台执行跨 App 操屏时不被系统冻结或回收。

#### 运行状态机

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> PLANNING : 用户提交指令
    PLANNING --> EXECUTING_TOOL : 模型请求调用 MCP / 非操屏工具
    PLANNING --> EXECUTING_GUI : 模型请求操屏 / 感知屏幕
    PLANNING --> COMPLETED : 模型输出最终回复
    PLANNING --> FAILED : 不可恢复错误 / 超过步数上限

    EXECUTING_TOOL --> WAITING_APPROVAL : 命中敏感工具策略
    EXECUTING_GUI --> WAITING_APPROVAL : 命中高危 UI 动作(支付/发送/删除)
    EXECUTING_GUI --> WAITING_HUMAN_TAKEOVER : 命中登录/验证码/FLAG_SECURE/模型主动求助

    WAITING_APPROVAL --> EXECUTING_TOOL : 用户批准工具调用
    WAITING_APPROVAL --> EXECUTING_GUI : 用户批准操屏动作
    WAITING_APPROVAL --> PLANNING : 用户拒绝(将拒绝原因作为 Tool Result 反馈模型)

    WAITING_HUMAN_TAKEOVER --> PLANNING : 用户手动完成并点击“继续”(重采屏幕状态)

    EXECUTING_TOOL --> PLANNING : 返回工具结果
    EXECUTING_GUI --> PLANNING : 等待界面稳定并返回新屏幕状态

    PLANNING --> PAUSED : 用户点击悬浮条暂停
    EXECUTING_GUI --> PAUSED : 用户点击悬浮条暂停
    PAUSED --> PLANNING : 用户点击恢复

    PLANNING --> CANCELLED : 用户点击急停
    EXECUTING_TOOL --> CANCELLED : 用户点击急停
    EXECUTING_GUI --> CANCELLED : 用户点击急停
    WAITING_APPROVAL --> CANCELLED : 用户取消任务
    WAITING_HUMAN_TAKEOVER --> CANCELLED : 用户取消任务
    PAUSED --> CANCELLED : 用户结束任务
```

#### 核心防失控机制

1. **步数预算（Step Budget）**：单次任务默认上限 25 步（可在设置中调整），接近上限时提醒模型收敛或询问用户是否继续延长步数。
2. **卡死检测（Stuck / Loop Detection）**：若连续 3 步执行动作后屏幕签名（当前包名 + 顶层 Activity + 关键节点哈希）无实质变化，自动触发以下策略：
   - 第 1 次升级：若当前仅使用 UI 树，自动升级为 **SoM 视觉截图感知**重新定位；
   - 第 2 次升级：向模型注入提示词，建议尝试返回、滚动、换路径或请求人工接管。
3. **上下文与图片窗口裁剪**：
   - 仅在最近 1~2 步的 LLM 请求中保留原始多模态截图字节，更早步骤的截图在上下文中替换为紧凑文字摘要（如 `[Historical screenshot omitted: com.xxx, clicked node #12]`），避免 Token 随步数线性爆炸；
   - 原始截图仍完整落盘至本地轨迹目录，供 Trace Inspector 回放查看。

---

### 3.2 统一工具注册中心（`ToolRegistry`）

所有可供模型调用的能力统一抽象为 `AgentTool`，避免模型区分底层实现细节，通过命名空间防冲突：

```kotlin
data class ToolDefinition(
    val name: String,              // 如 "device.click_node" 或 "mcp.notion.search_pages"
    val description: String,
    val inputSchema: JsonObject,   // JSON Schema
    val riskHint: ToolRiskHint     // READ_ONLY / MUTATING / DESTRUCTIVE
)
```

#### 内置设备与操屏原语（`device.*`）

| 工具名 | 作用 | 风险级别 |
| :--- | :--- | :--- |
| `device.get_screen` | 获取当前屏幕精简 UI 树（支持 `include_visual: Boolean = false` 按需附带 SoM 标注截图） | `READ_ONLY` |
| `device.list_apps` | 列出已安装可启动应用（支持按关键词过滤，返回包名与应用名） | `READ_ONLY` |
| `device.open_app` | 通过包名拉起目标 App | `MUTATING` |
| `device.open_url` | 通过 `ACTION_VIEW` 打开 `https://` 网页或应用深链（支持 Shizuku 虚拟屏 `--display` 定向路由），经 `UrlSafetyPolicy` 拦截危险协议并对支付/通信深链强制审批 | 经 `UrlSafetyPolicy` + `SafetyGuard` 判定 |
| `device.click_node` | 点击当前 UI 树中指定 `node_id` 对应的元素 | 经 SafetyGuard 动态判定 |
| `device.click_point` | 点击归一化坐标 `(x, y)`（`0..1000`，用于无 UI 节点的纯视觉场景） | 经 SafetyGuard 动态判定 |
| `device.long_press` | 长按指定节点或坐标 | 经 SafetyGuard 动态判定 |
| `device.input_text` | 向指定节点或当前焦点输入文本（可选 `submit: Boolean`） | 经 SafetyGuard 动态判定 |
| `device.swipe` | 滑动屏幕（支持语义方向 `up/down/left/right` 或精确起止坐标） | `MUTATING` |
| `device.scroll_to_text` | 端侧零 Token 自动循环滚动查找目标文本（到达边界或遇 `FLAG_SECURE` 自动早停），支持宏固化与参数化重放 | `MUTATING` |
| `device.navigate` | 系统导航键：`back` / `home` / `recents` | `MUTATING` |
| `device.wait` | 显式等待 `seconds`（1~10s）等待页面加载 | `READ_ONLY` |
| `device.request_human_takeover` | 主动暂停并请求用户人工接管（需提供给用户的清晰原因说明） | `HUMAN_TAKEOVER` |

> **工具路由引导**：在 System Prompt 中明确声明优先级策略——「如果已连接的 MCP 工具能直接查询信息或完成操作，必须优先调用 `mcp.*` 工具；仅当无对应 MCP 能力且任务必须操作手机端 App 时，再使用 `device.*` 操屏工具。」

---

### 3.3 多供应商模型层（`:core:llm`）

#### 统一抽象

```kotlin
interface LlmProvider {
    val providerType: ProviderType // OPENAI_COMPATIBLE, GEMINI_NATIVE, ANTHROPIC_NATIVE
    suspend fun complete(request: LlmRequest): LlmResponse
    fun stream(request: LlmRequest): Flow<LlmStreamEvent>
}
```

#### 模型配置与双路由策略

用户可配置多个 `ModelProfile`（名称、供应商类型、Base URL、API Key、Model ID、是否支持视觉、最大上下文、自定义 Header）：

- **默认单模型模式**：用户只配一个多模态模型（如 Gemini 2.5/3 Pro/Flash、Claude Sonnet、GPT-4o/5 等）即可同时承担对话规划、工具调用与 SoM 看图。
- **进阶双模型路由（可选）**：
  - `plannerModelId`：负责主对话、任务分解、MCP 工具调用与纯 UI 树决策（可选高推理能力或低价纯文本模型）。
  - `visionModelId`：仅在触发视觉感知或视觉坐标定位时启用（如专用 GUI 定位模型 Qwen-VL / UI-TARS，或更便宜的多模态模型），输出「屏幕视觉语义摘要 + 目标元素坐标/节点号」回传给主规划器，或直接接管该步决策。

---

### 3.4 远程 MCP 客户端（`:core:mcp`）

聚焦纯远程协议，适配极客自建的电脑端 MCP 网关（如 Tailscale/FRP 暴露）及云端托管 MCP 服务：

1. **传输协议支持**：
   - **Streamable HTTP**（首选，符合 MCP 最新规范：单一 `/mcp` 端点，支持 `POST` JSON-RPC 与 `Mcp-Session-Id` 会话头、按需升级 SSE 流）。
   - **Legacy HTTP + SSE**（兼容旧版远程 MCP 服务端：`GET /sse` 获取 `endpoint` 事件后向消息端点 `POST`）。
2. **鉴权与配置**：
   - 支持无鉴权、Bearer Token、自定义 HTTP Headers（加密存储于 Keystore）。
   - 支持单 Server 启停开关、单工具禁用、连接测试与延迟显示。
3. **风险级别继承**：
   - 遵循 MCP 规范解析工具元数据中的 `annotations`（`readOnlyHint`、`destructiveHint`、`idempotentHint`、`openWorldHint`）；
   - 未标注时默认视为 `MUTATING`，允许用户在 MCP 管理页手动将特定工具标记为「始终免确认」或「始终需确认」。
4. **工具数量控制**：
   - 当用户挂载多个 MCP Server 导致工具过多时，支持按 Server 开关或在会话级勾选激活的 MCP Server，避免工具 Schema 挤爆上下文窗口。

---

### 3.5 统一操屏执行层（`:automation:controller`）

#### `DeviceController` 抽象接口

```kotlin
interface DeviceController {
    val backendType: ControllerBackend // ACCESSIBILITY, SHIZUKU
    suspend fun isAvailable(): Boolean
    suspend fun getForegroundApp(): ForegroundAppInfo?
    suspend fun dumpUiNodes(): List<RawUiNode>
    suspend fun takeScreenshot(): ScreenshotResult // Success(Bitmap) | SecureScreenBlocked | Error
    suspend fun click(x: Int, y: Int): ActionResult
    suspend fun longPress(x: Int, y: Int, durationMs: Long = 600): ActionResult
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350): ActionResult
    suspend fun inputText(text: String, targetNodeKey: String? = null): ActionResult
    suspend fun pressKey(key: SystemKey): ActionResult
    suspend fun openApp(packageName: String): ActionResult
}
```

#### 双后端实现策略

| 能力 | `AccessibilityDeviceController`（默认） | `ShizukuDeviceController`（可选增强） |
| :--- | :--- | :--- |
| **节点获取** | `rootInActiveWindow` + 多窗口遍历（处理弹窗/输入法窗口） | 优先复用无障碍节点树（更快），无障碍受限时回退 `uiautomator dump` |
| **截屏** | `AccessibilityService.takeScreenshot(DISPLAY_DEFAULT)`（API 30+） | Shizuku `UserService` 内部调用 `screencap -p` 或 SurfaceControl 截屏 |
| **点击/滑动** | `dispatchGesture(GestureDescription)` | `UserService` 内执行 `input tap` / `input swipe`（穿透无障碍防注入页面） |
| **文本输入** | 优先 `ACTION_SET_TEXT`，不支持时回退「写剪贴板 + `ACTION_PASTE`」 | 支持 Unicode 输入法/剪贴板粘贴或 `cmd input` |
| **启动应用** | `PackageManager.getLaunchIntentForPackage` | `am start`（支持指定 Component / DeepLink Intent） |

> **关键工程细节**：
> 1. **悬浮窗避让**：在执行 `takeScreenshot()` 与 `click/swipe` 前，通过 `OverlayController.withHiddenForAction { ... }` 临时将悬浮状态条设为不可见或移出点击热区并加 `FLAG_NOT_TOUCHABLE`，操作完成后立即恢复，防止截进自家 UI 或误点自家悬浮条。
> 2. **界面稳定检测**：每次操屏动作后执行「最短等待（如 400ms）+ 监听 `TYPE_WINDOW_STATE_CHANGED` / `TYPE_WINDOW_CONTENT_CHANGED` 静默 350ms（总超时 2500ms）」再回采屏幕，避开过渡动画帧。

---

### 3.6 混合屏幕感知与 Set-of-Mark（`:automation:perception`）

#### Stage 1：UI 树裁剪与扁平化（默认模式）

Android 原始无障碍树动辄上千节点，直接序列化会浪费大量 Token 并降低模型精度。端侧管线按以下规则压缩：

1. **窗口过滤**：排除自家悬浮窗包名；合并活跃应用主窗口与前景弹窗（Dialog/PopupWindow）。
2. **可见性裁剪**：剔除 `isVisibleToUser == false`、宽高 ≤ 0、完全位于屏幕可视区域之外的节点。
3. **语义保留条件**：仅保留满足以下任一条件的节点：
   - 可交互：`isClickable` / `isLongClickable` / `isEditable` / `isCheckable` / `isScrollable`；
   - 有展示语义：`text` 或 `contentDescription` 非空。
4. **父子合并**：若可点击容器本身无文本，但其子节点包含纯展示文本（如卡片内的标题+价格），将子节点文本聚合到该可点击父节点，大幅减少冗余节点。
5. **紧凑输出格式**：给最终节点分配连续短整数 `id`（`1..N`），输出结构化精简格式（约 300~800 Token/屏）：

```text
App: 美团 (com.sankuai.meituan) | Screen: 1080x2400
[1] input "搜索商家或商品" (42,132,960,224)
[2] btn "外卖" (60,310,240,470)
[3] btn "美食" (300,310,480,470)
[4] text "猜你喜欢" (40,560,280,610)
[5] card "瑞幸咖啡(科技园店) | 4.9分 | 月售3000+" (40,640,1040,860) [clickable]
```

#### Stage 2：按需升级 Set-of-Mark（SoM）视觉感知

**触发条件（满足任一）**：
- 模型在调用 `device.get_screen(include_visual = true)` 时显式请求看图；
- 端侧启发式检测触发：当前屏可交互有效节点数过少（如 < 3 个且非桌面）、顶层包含 `WebView` / `FlutterView` / `SurfaceView`、或检测到大量无文本可点击图标；
- 连续操作未产生界面变化（卡死升级）。

**SoM 渲染流程**：
1. 截取当前屏幕（若遇到 `FLAG_SECURE` 拦截，立即返回 `SecureScreenBlocked` 触发人工接管，绝不盲点）。
2. 将截图等比缩放至长边 ≤ `1080px`（可配置，兼顾清晰度与上传速度/Token），压缩为 WebP/JPEG（质量 ~75）。
3. 在副画布上为 Stage 1 提取的每个可交互节点绘制高对比度边框与编号角标（编号与 UI 树 `id` 严格一致），并在发给 VLM 的提示词中说明坐标系为 `[0, 1000]` 归一化坐标，允许模型优先传 `click_node(id)`，若目标不在标注框内则传 `click_point(x, y)`。

---

### 3.7 安全护栏与人工接管（`:core:safety`）

#### 三级风险策略

| 级别 | 行为 | 典型触发场景 |
| :--- | :--- | :--- |
| **`SAFE`** | 自动执行，悬浮条仅展示进度 | 读取屏幕、滚动浏览、打开普通 App、调用 `readOnlyHint=true` 的 MCP 工具 |
| **`CONFIRM_REQUIRED`** | 暂停并在悬浮层弹出**高危确认卡片**（高亮展示目标操作、目标节点文本/参数），用户点击「允许本次 / 拒绝」 | 1. 点击节点或上下文包含高危语义词（支付、付款、确认订单、提交订单、转账、发送、发布、删除、清空、卸载、注销、授权登录）<br>2. 调用 `destructiveHint=true` 或用户标红的 MCP 工具 |
| **`HUMAN_TAKEOVER`** | 自动暂停并切换为**接管提示条**，释放屏幕控制权给用户；用户操作完点击「我已完成，继续」后重新感知屏幕恢复任务 | 1. 截屏返回 `FLAG_SECURE`（银行/支付密码页）<br>2. 界面检测到 `isPassword=true` 密码框、验证码/滑块/短信 OTP、指纹/人脸认证弹窗<br>3. 模型主动调用 `device.request_human_takeover` |

---

### 3.8 悬浮窗与语音输入（`:overlay`）

#### 悬浮窗三态设计

1. **收起态（悬浮球）**：贴边半透明小圆球，支持拖动吸附左右边缘，点击展开快捷输入面板；长按直接进入「按住说话」。
2. **输入态（快捷浮层）**：轻量底部/中部浮窗，支持文字输入、**按住说话**语音转写按钮、最近快捷指令、选择当前激活的 MCP 集合；提交后自动切换至运行态。
3. **运行态（极简状态条）**：贴顶或贴边细长胶囊，实时显示：
   - 当前状态图标 + 简短步骤描述（如 `正在调用 MCP: github.list_issues` 或 `第 4 步：点击「外卖」`）；
   - 一键 **暂停/继续** 按钮 + 红色 **急停** 按钮；
   - 触发审批或接管时原地展开为确认/接管卡片。

#### 语音转写引擎抽象

```kotlin
interface VoiceInputEngine {
    suspend fun startListening(): Flow<VoiceState> // Recording(amplitude) -> Partial(text) -> Final(text) | Error
    suspend fun stopListening()
    fun cancel()
}
```

- **默认实现**：`AndroidSpeechRecognizerEngine`（调用系统内置语音识别，零额外费用）。
- **可选增强**：`RemoteAsrEngine`（`AudioRecord` 录制 AAC/WAV 短音频，调用用户配置的 OpenAI `/v1/audio/transcriptions` 或 Gemini 音频理解接口，准确率远高于部分国产 ROM 系统识别）。
- 仅在用户首次点击语音按钮时动态申请 `RECORD_AUDIO` 权限，拒绝后仍可顺畅使用纯文字模式。

---

### 3.9 本地持久化、执行轨迹审计与轻量记忆（`:core:data` & `:core:memory`）

#### Room 数据模型概览

```mermaid
erDiagram
    SESSIONS ||--o{ MESSAGES : contains
    SESSIONS ||--o{ EXECUTION_RUNS : triggers
    EXECUTION_RUNS ||--o{ EXECUTION_STEPS : records

    SESSIONS {
        string id PK
        string title
        long createdAt
        long updatedAt
    }

    MESSAGES {
        string id PK
        string sessionId FK
        string role
        string content
        string runId
        long timestamp
    }

    EXECUTION_RUNS {
        string id PK
        string sessionId FK
        string status
        string plannerModel
        string visionModel
        int totalInputTokens
        int totalOutputTokens
        long startedAt
        long finishedAt
    }

    EXECUTION_STEPS {
        string id PK
        string runId FK
        int stepIndex
        string stepType
        string foregroundPackage
        string uiTreeSnapshot
        string screenshotPath
        string toolName
        string toolArgsJson
        string toolResultJson
        string safetyDecision
        long durationMs
        long timestamp
    }
```

#### 轨迹审计回放器（Trace Inspector）
- 用户在主 App 任意一条 Agent 回复下方点击「查看执行轨迹」，可按时间线展开每一步：
  - 查看当时提取的精简 UI 树文本与（若有）SoM 编号截图；
  - 查看模型原始 Thought/ToolCall 入参、MCP 返回值、安全判定结果、单步耗时与 Token 消耗；
  - 支持一键导出单次 Run 的脱敏 JSON 日志（方便开源社区提 Issue 排错）。
- 附件缓存策略：SoM 截图存放在 `context.filesDir/traces/`，定时按 LRU 清理（默认保留上限 200MB 或 14 天）。

#### 轻量记忆与规则（`MemoryEntry`）
- **全局个人偏好**：自由编辑的 Markdown 文本（例如常用习惯、语气要求、忌口等），始终注入 System Prompt 的 `<user_preferences>` 区块。
- **按应用提示规则（App Hints）**：关联特定 `packageName` 的操作提示（例如 `com.tencent.mm`：「除非用户明确说直接发送，否则发消息前必须确认」），仅当检测到该 App 处于前台或用户提及该 App 时按需注入，避免无关提示词占满上下文。

---

## 4. Android 权限矩阵与保活策略

| 权限 / 能力 | 是否必需 | 用途 | 申请时机 |
| :--- | :--- | :--- | :--- |
| `INTERNET` | 必需 | 连接云端大模型 API 与远程 MCP Server | 安装自动授予 |
| `BIND_ACCESSIBILITY_SERVICE` | 操屏必需 | 读取 UI 树、手势操作与 API 30+ 截屏 | 权限引导页，用户显式跳转系统设置开启 |
| `SYSTEM_ALERT_WINDOW` | 推荐（悬浮窗必需） | 悬浮球、运行态步骤条、审批与接管弹窗 | 权限引导页 / 开启悬浮窗时 |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` + `POST_NOTIFICATIONS` | 必需 | 操屏任务后台保活与通知栏急停入口 | 首次运行任务前 |
| `QUERY_ALL_PACKAGES`（侧载/开源允许） | 推荐 | 供 `device.list_apps` 解析中文应用名到包名 | Manifest 声明（仅限侧载开源分发） |
| Shizuku 授权 | 可选 | 启用高权限 `ShizukuDeviceController` 后端 | 设置页手动开启 |
| `RECORD_AUDIO` | 可选 | 悬浮窗「按住说话」语音转写 | 首次点击语音按钮时按需申请 |

**国产 ROM 稳定性设计**：
- 主 App 内置「权限与保活体检页」，实时检测：无障碍服务存活状态、悬浮窗权限、通知权限、电池优化白名单（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）、Shizuku 状态；
- 操屏任务启动时拉起 `ForegroundService` 并在通知栏提供「暂停 / 急停」Action 按钮作为悬浮窗被系统意外隐藏时的兜底。

---

## 5. 推荐代码库与 Gradle 模块结构

采用多模块结构，将**纯 Kotlin 核心逻辑**（Agent 循环、LLM 适配、MCP 客户端、UI 树裁剪、安全规则引擎）与 Android Framework 隔离，使得核心算法 100% 可在本地 JVM 毫秒级跑单元测试，无需依赖真机或模拟器：

```text
mobile-agent/
├── docs/
│   └── ARCHITECTURE.md          # 本文档
├── app/                         # Android 入口、Compose 主界面、Overlay、AccessibilityService、DI 装配
├── core/
│   ├── model/                   # 纯 Kotlin 领域模型（ToolDefinition, ScreenState, ExecutionStep 等）
│   ├── llm/                     # 纯 Kotlin 多供应商 LLM 客户端与双模型路由
│   ├── mcp/                     # 纯 Kotlin 远程 MCP 客户端（Streamable HTTP & SSE）
│   ├── safety/                  # 纯 Kotlin 风险评估与拦截规则引擎
│   ├── agent/                   # 纯 Kotlin Agent 状态机、ReAct 编排循环、上下文裁剪与防死循环
│   └── data/                    # Android Room 数据库、Keystore 加密配置、轨迹附件管理
├── automation/                  # Android DeviceController（Accessibility + Shizuku）与 SoM 感知器
├── gradle/
│   └── libs.versions.toml       # 统一版本目录
├── settings.gradle.kts
└── build.gradle.kts
```

---

## 6. 测试与验证策略

1. **纯 JVM 单元测试（快速反馈核心）**：
   - `:core:llm`：使用 Mock HTTP 验证 OpenAI-Compatible / Gemini / Anthropic 的 Tool Calling 与多模态报文编解码。
   - `:core:mcp`：使用本地测试服务器验证 Streamable HTTP 会话建立、SSE 流式事件解析、超时重连与工具 Schema 转换。
   - `:core:agent` & `:core:safety`：构造虚拟 `FakeDeviceController` 与 `FakeLlmProvider`，完整测试「工具优先 -> 操屏回退 -> 高危审批 -> 人工接管恢复 -> 卡死升级 SoM -> 急停取消」全状态机流转。
   - UI 树裁剪器：用真实导出的复杂 App 节点快照（JSON fixture）验证裁剪压缩率与 ID 映射稳定性。
2. **真机集成测试**：
   - 验证 Android 11–15 真机上的无障碍截屏、悬浮窗避让点击、`FLAG_SECURE` 拦截触发接管、以及 Shizuku `UserService` 绑定与释放。

---

## 7. 分阶段 MVP 里程碑

### Milestone 1：端侧大脑 + MCP 工具闭环（纯工具可用版）
- 搭建多模块 Gradle 骨架（Kotlin + Jetpack Compose + Room + Hilt/Koin）。
- 实现多供应商 LLM 客户端（先打通 OpenAI-Compatible + Gemini 原生，再补 Anthropic）。
- 实现远程 MCP 客户端（Streamable HTTP + SSE）与 MCP 管理配置页。
- 实现 Agent 编排基础循环 + 主 App 对话界面 + Room 会话与轨迹存储。
- **验收标准**：在手机上配置 API Key 与至少一个远程 MCP Server，通过自然语言多步调用外部工具并可在界面查看每步调用日志。

### Milestone 2：GUI 操屏 + 悬浮窗 + 安全接管闭环（完整混合版）
- 实现 `DeviceController` 抽象、`AccessibilityDeviceController` 默认后端与 UI 树裁剪压缩器。
- 实现按需 SoM 编号截图渲染 + 视觉模型路由升级逻辑。
- 实现 `ForegroundService` 保活 + 悬浮状态条（实时步骤、暂停/急停、操作前自动避让）。
- 实现 `SafetyGuard` 高危弹窗确认与人工接管暂停/继续恢复机制。
- 补齐 `ShizukuDeviceController` 可选高权限后端。
- **验收标准**：能端到端完成典型跨 App 任务（如「打开某 App 搜索并筛选信息，或遇到支付/登录页自动停下等待人工接管后继续」），且急停 1 秒内生效。

### Milestone 3：日常顺手度与排错体验打磨（开源发布版）
- 实现悬浮球快捷唤起面板 + 轻量「按住说话」语音转写（系统识别 + 远程 ASR 可选）。
- 完成可视化执行轨迹回放器（Trace Inspector：逐步查看 UI 树、SoM 截图、MCP 报文、耗时与 Token）与日志导出。
- 完善轻量偏好记忆与按包名 App 提示词管理、权限与国产 ROM 保活引导页。
---

## 8. v0.2.0 核心差异化升级架构

### 8.1 Shizuku 后台虚拟屏操屏模式（Headless Virtual Display）

在 `:automation` 现有 `ShizukuAutomationUserService` + `ShizukuDeviceController` + `DeviceControllerRouter` 基础上引入执行显示模式 `ExecutionDisplayMode`：

- **`MAIN_SCREEN`**（默认）：在物理主屏（Display 0）上执行全部操屏操作；
- **`VIRTUAL_DISPLAY`**：任务启动前通过 Shizuku Shell-UID `UserService`（`IShizukuAutomationService` AIDL v3）创建隔离的 `VirtualDisplay`（`ImageReader` 承载 Surface），并将任务动作按 `displayId` 定向路由：
  - 应用拉起：`am start --display <id> -n <component>`；
  - 触控/按键输入：`input -d <id> tap/swipe/text/keyevent`；
  - 屏幕感知：优先复用 Android 11+ `AccessibilityService.windowsOnAllDisplays.get(displayId)` 获取目标虚拟屏 UI 树（无障碍不可用时回退 `uiautomator dump --display-id <id>`），截屏优先从虚拟屏 `ImageReader` / `screencap -d <id>` 读取并经 `ScreenshotSecurityDetector` 校验 `FLAG_SECURE`；
  - 零闪烁体验：后台虚拟屏隔离于主屏，执行截屏和点击时无需隐藏主屏悬浮条。
- **`AUTO`**：Shizuku 已运行且授权时自动启用后台虚拟屏，否则平滑回退主屏模式。

#### 虚拟屏状态流转与平滑降级

```mermaid
flowchart LR
    Start["任务启动 prepareDisplayForRun()"] --> ModeCheck{"ExecutionDisplayMode"}
    ModeCheck -->|MAIN_SCREEN| Main["主屏模式 (Display 0)"]
    ModeCheck -->|VIRTUAL_DISPLAY / AUTO| ShizukuCheck{"Shizuku 可用且允许创建虚拟屏?"}
    ShizukuCheck -->|是| VD["后台虚拟屏模式 (Display #N)\n悬浮条可展开「小预览窗」"]
    ShizukuCheck -->|否 / ROM 限制| Fallback["平滑回退至主屏无障碍模式\n在 UI & 悬浮条明确提示降级原因"]
    VD -->|Shizuku 中途掉线| Fallback
    VD -->|命中 HUMAN_TAKEOVER| Takeover["一键「切回主屏人工接管」\nam start --display 0 移回主屏"]
    Takeover -->|用户点击我已完成继续| Resume["重采屏幕恢复执行"]
```

---

### 8.2 Skills 技能包 + 轨迹固化宏重放（Macro Replay with Agent Handoff）

1. **Room v2 数据扩展**：新增 `skills` 表（`MIGRATION_1_2` 无损迁移），存储结构化 `SkillDefinition`（`name`、`description`、`triggerKeywords`、`packageNames`、`instructionsMarkdown`、`mcpTools` 以及可选的 `macroPlanJson`）。
2. **Skills 编解码与按需注入（`SkillCodec` & `SkillPromptInjector`）**：
   - 支持单技能与 `SkillBundle` 的 **JSON** 与 **YAML Frontmatter Markdown**（含 `mobile-agent-macro` 代码块）无损一键导入导出；
   - 按前台 `packageName`、对话触发词或技能名精准匹配，渲染 `<active_skills>` 按需注入 System Prompt（并在跨 App 切换时动态增量注入）。
3. **轨迹固化与混合重放（`MacroPlanExtractor` & `MacroReplayEngine`）**：
   - 在 `TraceInspectorScreen` 中为 `COMPLETED` 的 `ExecutionRun` 提供「固化为快捷宏/技能」入口，自动解析历史精简 UI 树快照，将可复用操屏与 MCP 步骤提取为确定性 `MacroPlan`（记录目标包名、控件文本/`viewId`/角色、归一化坐标 `[0, 1000]` 及前后置页面校验特征）；
   - 再次触发时先走 **`MacroReplayEngine` 零 Token 确定性快路径**，每步仍严格受 `SafetyGuard` 高危审批、`HUMAN_TAKEOVER` 与急停/暂停控制；
   - 一旦某步目标控件缺失、页面校验不符或被广告弹窗遮挡，**保留已完成步骤进度并无缝交接给 `AgentOrchestrator`（同一 `runId` 延续 `stepIndex`）由 LLM 接管纠偏直到任务完成**。

---

### 8.3 双向 MCP：可选开启「手机 MCP Server 模式」

在 `:core:mcp` 新增嵌入式 Ktor CIO 服务器（`KtorPhoneMcpServer` + `PhoneMcpJsonRpcHandler` + `PhoneMcpBearerAuth`），默认关闭，用户可在「MCP -> 手机 MCP Server」子页按需启停：

- **标准 Streamable HTTP 协议**：仅绑定本机局域网 IPv4（跳过蜂窝 WAN 接口），在 `/mcp` 暴露标准 MCP JSON-RPC 2.0（`initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`，带 `Mcp-Session-Id` 会话管理与 `DELETE /mcp` 关闭会话）；
- **能力封装**：将本机 `DeviceController`（支持可选路由到后台虚拟屏）与 `HybridScreenPerceptor` 封装为标准 `device.*` MCP 工具集，调用 `device.get_screen(include_visual=true)` 时同时返回精简 UI 树文本块与 SoM 标注截图 `image` 内容块，供桌面端 Claude Code / Cursor / Antigravity 直接操控真机；
- **安全与本机主权**：
  - 强制随机 32 字节 URL-safe **Bearer Token**（常量时间校验，通过 `AndroidKeystoreSecretStore` 加密持久保存，支持一键重置与一键复制客户端配置 JSON）；
  - 可选注册 Android `NsdManager`（`_mcp._tcp.`）局域网服务发现；
  - 每次远程工具调用强制经本机 `SafetyGuard` 评估，高危操作弹出本机审批卡片等待人工放行，手机悬浮条实时显示远程调用状态并提供一键「急停/断开」开关。

---

## 9. v0.3.0 生产级效能、安全与体验升级架构

### 9.1 四阶段上下文压缩（`ContextWindowCompactor`）与三协议深度思考流

- **四阶段上下文压缩**：在每次出站 LLM 请求前按顺序执行：
  1. **历史截图裁剪**（`ContextImageTrimmer`）：仅保留最近 N 步视觉输入；
  2. **历史 UI 树压缩**：仅在最近 2 次含屏工具返回中保留完整 `compactTree`，更早步骤保留结构化状态字段（`foregroundPackage`、`nodeCount`、`screenSignature` 等）并折叠冗长 UI 树，显著降低多步操屏输入 Token 成本（原始快照仍完整落盘至 Room 供 Trace Inspector 审计）；
  3. **超大工具响应截断**：对超过 12,000 字符的非屏幕工具结果执行头尾保留截断；
  4. **原子轮次滑动预算**：基于当前模型 `maxContextTokens` 按保守字符预算丢弃最老的中间完整 `assistant(toolCalls) + tool` 原子轮次，绝不拆散工具调用对。
- **三协议推理思考流与抗退化重试**：
  - OpenAI-Compatible（`reasoning_content` / `reasoning`）、Gemini Native（`thought: true`）、Anthropic Native（`thinking_delta`）均实时发射 `LlmStreamEvent.ReasoningDelta`，在聊天运行态渲染可折叠「深度思考」面板，并在多轮工具调用时为 DeepSeek-R1 等模型自动回传 `reasoning_content`；
  - OpenAI-Compatible 流式请求遇旧网关拒绝 `stream_options`（400/422）自动去参数透明重试；`LlmRouter` 遵循 HTTP `Retry-After` 限流退避头。

### 9.2 参数化零 Token 快捷宏与受护栏保护的 `device.open_url`

- **参数化宏（`MacroParameter`）**：Trace 固化时可自动识别 `INPUT_TEXT` 步骤生成 `{{query}}` / `{{input_N}}` 模板参数，支持「对话框填写参数执行」和「对话内联参数触发」（如 `美团搜索 霸王茶姬`、`发消息 收件人=李四 内容="明天见"`），运行时自动替换模板并保持全链路 `SafetyGuard` 护栏及失败交回 LLM 纠偏（附带本次运行参数上下文）。
- **安全深链直达（`device.open_url` + `UrlSafetyPolicy`）**：一步打开网页或应用 Deep Link（Shizuku AIDL v5 `openUrlOnDisplay` 支持后台虚拟屏隔离打开），硬拦截 `javascript:` / `file:` / `content:` / `intent:` / `data:` 等危险协议，对支付/电话/短信/邮件/结算链接强制弹出高危确认。

### 9.3 手机 MCP Server 安全加固与 USB `adb forward` 回环模式

- **DNS Rebinding / CSRF 防护（`PhoneMcpOriginGuard`）**：依据 MCP Streamable HTTP 规范对入站请求校验 `Origin` 与 `Host` 头，阻断任意第三方域名的跨站请求（返回 `403 Forbidden`），同时对无 `Origin` 头的原生桌面 MCP 客户端保持零阻力兼容。
- **双绑定模式（`PhoneMcpBindMode`）**：除 Wi-Fi 局域网绑定（`LAN_IPV4`）外，新增 **USB 调试回环模式（`USB_LOOPBACK`，仅绑定 `127.0.0.1`）**，无需 Wi-Fi、零局域网暴露面，配合界面一键复制的 `adb forward tcp:<port> tcp:<port>` 即可稳定直连电脑端 Agent。

### 9.4 本地执行与 Token 统计看板（`RunUsageOverview`）

- 完全基于本机 Room `execution_runs` 表聚合最近 500 次运行的总任务数、成功率、零 Token 快捷宏次数、总输入/输出 Token 以及按模型分布的消耗排行，全程离线统计无云端上报。

---

## 10. v0.4.0 硬拦截自治、MCP Resources 与系统融合架构

### 10.1 不可绕过的硬拦截策略（`SafetyDecision.BLOCKED`）与多信号循环防护

- **硬拦截决策**：在 `SafetyGuard` 中对 `UrlSafetyPolicy` 判定的危险协议（`javascript:`、`file:`、`content:`、`intent:`、`data:` 等）先于 `ToolRiskOverride.ALWAYS_ALLOW` 执行不可绕过的 `SafetyDecision.BLOCKED` 硬拒绝；`AgentOrchestrator`、`MacroReplayEngine` 与 `PhoneMcpServerManager` 均直接阻断且绝不弹出用户确认框，同时写入 `SAFETY_CHECK / BLOCKED` 审计记录。
- **多信号防循环（`StuckDetector`）**：在原有连续静态屏幕签名检测基础上，新增 `A -> B -> A -> B` 双状态震荡检测（首次升级 SoM、再次注入定向跳出提示）以及连续相同工具+参数重复调用检测。
- **端侧零 Token `device.scroll_to_text`**：在设备端按 `max_swipes`（1..8）本地循环滚动并比对精简 UI 树，命中即返回 `matchedNodeId`，遇列表边界（连续签名不变）或 `FLAG_SECURE` 立即早停，避免多轮 LLM 盲滑浪费 Token，并完整支持 `MacroPlanExtractor` / `MacroReplayEngine` 固化重放。

### 10.2 Gemini 2.5/3 `thoughtSignature` 透传与三协议 Cache Token 统计

- `ToolCall` 新增向后兼容字段 `thoughtSignature`，`GeminiNativeProvider` 在流式与非流式响应中解析 `thoughtSignature` 并在后续多轮工具调用中完整回传，全面兼容 Gemini 2.5/3 思考模型多轮工具链。
- `TokenUsage` 新增 `cachedInputTokens`，统一解析 OpenAI（`prompt_tokens_details.cached_tokens`）、DeepSeek（`prompt_cache_hit_tokens`）、Gemini（`cachedContentTokenCount`）与 Anthropic（`cache_read_input_tokens` / `cache_creation_input_tokens`）。

### 10.3 手机 MCP Server v2（MCP Resources + 实时审计日志）

- `PhoneMcpJsonRpcHandler` 扩展 `PhoneMcpResourceHandler`，在 `initialize` 中宣告 `capabilities.resources` 并支持受 `Mcp-Session-Id` 保护的 `resources/list` 与 `resources/read`，暴露 `mobile://screen/current`（遇 `FLAG_SECURE` 自动脱敏阻断）、`mobile://apps/installed` 与 `mobile://skills/catalog`。
- `PhoneMcpServerManager` 实时记录最近 30 条远程工具与资源调用的 `PhoneMcpCallRecord`（含脱敏摘要、安全判定与耗时），在「MCP -> 手机 MCP Server」页以可折叠审计日志卡片直观展示。

### 10.4 Android 系统级入口与脱敏对话 Markdown 导出

- **系统快捷开关（`MobileAgentTileService`）**：下拉通知栏快捷设置一键切换贴边悬浮球，状态与前台运行态实时同步。
- **系统分享面板接收（`ACTION_SEND` `text/plain`）与桌面快捷方式（`shortcuts.xml`）**：`MainActivity`（`singleTop`）经 `ShareIntentParser` 与 `AppLaunchCommandBus` 将任意 App 分享的链接/正文直接预填至对话输入框，桌面长按图标支持「新建对话」与「切换悬浮球」。
- **脱敏对话导出（`ChatSessionExporter`）**：基于 `TraceSanitizer` 将任意对话会话导出为脱敏 GitHub-Flavored Markdown，并复用 `FileProvider` 与 `TraceExportCacheCleaner` 安全分享与定时清理。
