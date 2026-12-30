<p align="center">
  <img src="docs/assets/banner.svg" alt="Mobile Agent Banner" width="100%" />
</p>

<p align="center">
  <a href="README.md">English</a> | <strong>简体中文</strong>
</p>

<p align="center">
  <a href="https://github.com/buguoshixc/mobile-agent/actions/workflows/ci.yml">
    <img src="https://github.com/buguoshixc/mobile-agent/actions/workflows/ci.yml/badge.svg" alt="CI 状态" />
  </a>
  <a href="https://github.com/buguoshixc/mobile-agent/releases/latest">
    <img src="https://img.shields.io/github/v/release/buguoshixc/mobile-agent?label=Download%20APK&color=1A56DB&logo=android&logoColor=white" alt="下载最新正式签名 APK" />
  </a>
  <img src="https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-3DDC84?logo=android&logoColor=white" alt="Android 11+" />
  <img src="https://img.shields.io/badge/Protocol-MCP%20(HTTP%20%2B%20SSE)-0F766E" alt="MCP 协议" />
  <img src="https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.1" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-Apache_2.0-blue.svg" alt="Apache 2.0 许可" />
  </a>
</p>

<p align="center">
  一个面向个人自用与极客开源社区的 <strong>Android 原生纯端侧混合型 Agent 工具（BYOK）</strong>：<strong>优先通过远程 MCP 工具直达任务，遇到无开放接口的封闭 App 时自动回退到跨 App GUI 自动化操屏</strong>。
</p>

---

## 核心特性与设计亮点

不同于依赖电脑中转或把所有任务都交给盲点像素的方案，**Mobile Agent** 将完整的 ReAct 编排循环运行在手机本地 `ForegroundService` 中，无需自建强制后端：

| 核心能力 | 实现与亮点 |
| :--- | :--- |
| **纯端侧大脑（BYOK）** | 支持 Android 11+（`minSdk = 30`，`targetSdk = 35`）。所有 API Key 与 MCP 鉴权 Header 仅在本机使用 **Android Keystore（AES-256-GCM）** 加密存储，不经过任何第三方中转服务器。 |
| **工具优先 + 操屏兜底** | 原生集成远程 **MCP 客户端**（首选 **Streamable HTTP + `Mcp-Session-Id`**，自动兼容回退 **Legacy HTTP + SSE**）；仅在无对应 API 时回退至 `device.*` 跨 App 操屏。 |
| **Accessibility + Shizuku 双后端 & 后台虚拟屏** | 默认开箱使用 Android **无障碍服务**，可选 **Shizuku UserService** 增强后端，并支持 **Headless Virtual Display 后台虚拟屏操屏**（主屏正常使用手机、悬浮条实时小预览、遇安全页一键切回主屏接管，ROM 受限或掉线自动平滑降级）。 |
| **Skills 技能包 + 参数化零 Token 快捷宏** | 支持结构化 **Skills**（触发词/包名按需注入、JSON & Markdown 一键导入导出），并可在 Trace 回放页将成功任务固化为支持 `{{query}}` 动态变量的确定性 **MacroPlan**——支持弹窗填参或对话传参（如 `美团搜索 霸王茶姬`）走零 Token 快路径重放（全程受安全审批/急停约束），遇广告弹窗或界面变化自动无缝交回 LLM 纠偏。 |
| **双向 MCP（局域网 + USB 回环 + Resources）** | 除作为远程 MCP 客户端调用外部服务外，还支持按需开启轻量嵌入式 Ktor **手机 MCP Server（`/mcp`）**，提供 **Wi-Fi 局域网** 与 **USB `adb forward`（`127.0.0.1` 零局域网暴露）** 双绑定模式，强制 Keystore 随机 Bearer Token、Origin/Host 防 DNS 重绑定校验、标准只读 **MCP Resources**（当前屏幕 / 已装应用 / 技能目录）、实时远程调用审计日志与本机安全审批，让桌面端 Claude Code / Cursor / Antigravity 安全操控真机。 |
| **智能上下文压缩、思考流与防震荡循环检测** | 内置四阶段 `ContextWindowCompactor` 与端侧零 Token `device.scroll_to_text` 查找原语，大幅降低长链路操屏 Token 成本；原生支持 DeepSeek-R1 / Gemini（含 Gemini 2.5/3 `thoughtSignature` 透传回环）/ Claude 实时深度思考流、三协议 Prompt Cache Token 统计、`Retry-After` 限流退避以及静态卡死 + A-B-A-B 震荡 + 重复工具调用多信号防循环检测。 |
| **Android 系统级深度融合** | 内置系统下拉 **快捷开关磁贴（Quick Settings Tile）** 一键切换悬浮球、支持从任意 App 通过 **系统分享面板（`ACTION_SEND`）** 直传链接/文本至对话输入框、桌面图标长按 **快捷方式（App Shortcuts）** 及一键导出经 `TraceSanitizer` 脱敏的 **对话 Markdown**。 |
| **混合屏幕感知与 SoM 标注** | 默认使用裁剪扁平化的精简 UI 树（低延迟、省 Token）；遇到 WebView / Flutter / 节点缺失或连续卡死时按需升级为编号 **Set-of-Mark（SoM）标注截图**，并自动裁剪历史图片防 Token 爆炸。 |
| **分级安全护栏与人工接管（HITL）** | 对支付、下单、发送、删除及高危 MCP 工具弹出审批确认卡；遇到 `FLAG_SECURE` 隐私页、密码框、验证码/OTP 或模型主动求助时自动暂停等待人工接管，完成后一键重采屏幕继续。 |
| **可视化 Trace 与脱敏排错导出** | 按步骤类型筛选查看思考过程、格式化 MCP 报文、可过滤 UI 树、双指缩放 SoM 截图与耗时/Token 统计，支持一键复制/保存/分享经 `TraceSanitizer` 自动脱敏的 JSON 日志。 |
| **一键预设与 GUI 专精模型模板** | 内置 OpenAI、Gemini、Claude、OpenRouter、DeepSeek、SiliconFlow、智谱 GLM / AutoGLM-Phone、通义千问 Qwen-VL、UI-TARS 预设模板，粘贴 API Key 即可弹窗内一键测试连通。 |

---

## 5 分钟快速上手

1. **直接下载安装已签名正式 APK**  
   前往 [**GitHub Releases**](https://github.com/buguoshixc/mobile-agent/releases/latest) 下载最新已签名的 `mobile-agent-v*.apk`（附 `SHA256SUMS.txt` 校验值），在 Android 11+ 手机上直接安装即可。
2. **从预设模板快速配置大模型（「模型」Tab）**  
   在顶部「从预设模板快速添加」卡片中点选任意供应商或 GUI 视觉专精模型，自动填充协议、Base URL、推荐 Model ID 与视觉/角色设置，只需粘贴 API Key 即可点击 **「测试连通」** 并保存。
   - **单模型模式（最省心）**：选择任意通用多模态模型（如 `gemini-2.5-flash`、`gpt-4o`、`claude-sonnet-4`）设为默认 Planner。
   - **双模型路由模式（推荐极客）**：使用强工具调用模型（如 DeepSeek / Claude / GPT）作为 **Planner**，搭配 GUI 专精模型（AutoGLM-Phone / Qwen-VL / UI-TARS）作为独立 **Vision** 模型。
3. **连接远程 MCP 服务（「MCP」Tab，可选）**  
   添加支持 Streamable HTTP 或 SSE 的远程 MCP Server，刷新工具列表，可按单个工具设置「始终免确认 / 始终需确认」。
4. **权限体检与国产 ROM 保活（「操屏」Tab）**  
   开启 **无障碍服务**（或授权 **Shizuku**）、通知权限、悬浮窗权限与电池优化白名单，并按页内自动识别的 **国产 ROM 保活引导**（HyperOS/MIUI、HarmonyOS/MagicOS、ColorOS、OriginOS、Flyme、One UI）完成后台保活设置。
5. **随时唤醒执行与回放排错**  
   在任意 App 中点击贴边悬浮球展开快捷浮层（文字输入 / 按住说话 / 勾选激活的 MCP 集合），或直接 **长按悬浮球** 发起语音输入；任务结束后可在对话气泡下方点击「查看执行轨迹」进入 Trace Inspector 回放每一步并导出脱敏日志。

---

## 内置模型供应商与 GUI 视觉专精模型预设

| 分类 | 预设模板 | 协议类型 | 推荐 Model ID | 推荐角色 |
| :--- | :--- | :--- | :--- | :--- |
| 常用供应商 | **OpenAI** | OpenAI-Compatible | `gpt-4o` / `gpt-4.1` | Planner + Vision |
| 常用供应商 | **Google Gemini (Native)** | Gemini 原生 | `gemini-2.5-flash` / `gemini-2.5-pro` | Planner + Vision（可复用语音 ASR） |
| 常用供应商 | **Anthropic Claude (Native)** | Anthropic 原生 | `claude-sonnet-4-20250514` | Planner + Vision |
| 常用供应商 | **OpenRouter** | OpenAI-Compatible | `anthropic/claude-sonnet-4` | Planner + Vision |
| 常用供应商 | **DeepSeek** | OpenAI-Compatible | `deepseek-chat` / `deepseek-reasoner` | 仅 Planner（搭配 Vision） |
| 常用供应商 | **SiliconFlow（硅基流动）** | OpenAI-Compatible | `Qwen/Qwen2.5-VL-72B-Instruct` | Planner + Vision |
| 常用供应商 | **智谱 GLM** | OpenAI-Compatible | `glm-4.5v` | Planner + Vision |
| GUI 视觉专精 | **智谱 AutoGLM-Phone** | OpenAI-Compatible | `autoglm-phone` | 独立 Vision |
| GUI 视觉专精 | **通义千问 Qwen-VL（DashScope）** | OpenAI-Compatible | `qwen-vl-max-latest` / `qwen2.5-vl-72b-instruct` | 独立 Vision |
| GUI 视觉专精 | **UI-TARS（OpenAI-Compatible）** | OpenAI-Compatible | `doubao-1-5-ui-tars-250428` / 自托管 vLLM | 独立 Vision |

> **GUI 专精模型坐标规范与提示词兼容说明**：Mobile Agent 内置所有坐标型操屏原语（`device.click_point` / `device.long_press` / `device.swipe`）统一采用 **`[0, 1000]` 归一化整数坐标系**（左上角 `(0, 0)`，右下角 `(1000, 1000)`），由 `SomCoordinateMapper` 精确映射至设备像素。检测到 GUI 专精视觉模型时，编排器会自动附加兼容约束，优先按 SoM 编号角标执行 `device.click_node(node_id=...)`，无节点区域再回退至 `[0, 1000]` 归一化坐标。

---

## 真机演示截图与 GIF 展示区

> 脱敏真机界面图与录屏统一存放于 [`docs/assets/screenshots/`](docs/assets/screenshots/README.md)，欢迎社区补充不同机型与国产 ROM 的脱敏演示图！

| 三态悬浮球与语音输入 | 一键模型预设配置 | SoM 操屏与高危审批 | Trace 回放与脱敏导出 |
| :---: | :---: | :---: | :---: |
| *待补充 — 详见[拍摄与脱敏说明](docs/assets/screenshots/README.md)* | *待补充 — 详见[拍摄与脱敏说明](docs/assets/screenshots/README.md)* | *待补充 — 详见[拍摄与脱敏说明](docs/assets/screenshots/README.md)* | *待补充 — 详见[拍摄与脱敏说明](docs/assets/screenshots/README.md)* |

---

## 里程碑进度

- [x] **Milestone 1**：端侧大脑 + 多供应商 LLM 路由 + 远程 MCP 客户端 + Room 持久化与主界面
- [x] **Milestone 2**：跨 App GUI 操屏（Accessibility / Shizuku）+ 混合 UI 树/SoM 感知 + 悬浮状态条 + 安全审批与人工接管恢复
- [x] **Milestone 3**：三态贴边悬浮球与快捷输入浮层 + `VoiceInputEngine`（系统/Whisper/Gemini）+ 增强版 Trace Inspector 与脱敏日志导出 + 轻量记忆管理与按需注入 + 权限体检与国产 ROM 保活引导
- [x] **v0.1.1 开源体验打磨**：打通 GitHub Release 正式签名 APK 发布链路、内置 10 组主流供应商与 GUI 专精模型一键预设与弹窗测连、中英文双语门面与矢量视觉资产
- [x] **v0.2.0 核心差异化升级**：Shizuku 后台虚拟屏操屏模式（实时预览窗 / 切回主屏接管 / 平滑降级）、结构化 Skills 技能包与轨迹固化宏重放（零 Token 快路径 + 失败无缝交回 LLM）、可选局域网「手机 MCP Server 模式」（Ktor Streamable HTTP + Keystore Bearer Token + NSD + 本机安全审批）
- [x] **v0.3.0 生产级效能、安全与交互升级**：四阶段上下文智能压缩（历史 UI 树折叠 + 原子滑窗）与三协议实时深度思考流（DeepSeek-R1 / Gemini / Claude）、参数化零 Token 快捷宏（模板变量 + 内联传参 + 填参弹窗）、受 `UrlSafetyPolicy` 保护的 `device.open_url` 深链直达（含虚拟屏支持）、手机 MCP Server Origin/Host 防 DNS 重绑定与 USB `adb forward` 回环模式、对话消息快捷操作/会话搜索与本地运行/Token 统计看板
- [x] **v0.4.0 硬拦截自治引擎、MCP Resources 与系统深度融合**：新增不可绕过的 `SafetyDecision.BLOCKED` 危险协议硬拦截、升级 `StuckDetector`（A-B-A-B 震荡与重复工具调用检测）、新增端侧零 Token `device.scroll_to_text` 滚动查找原语并打通宏固化重放、支持 Gemini 2.5/3 `thoughtSignature` 多轮透传与三协议 Cache Token 统计、手机 MCP Server v2（`resources/list`、`resources/read` 与实时审计日志卡片）、系统快捷开关磁贴（`TileService`）、系统分享接收（`ACTION_SEND`）、桌面快捷方式与脱敏对话 Markdown 一键导出

完整架构设计文档请参阅：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)

---

## 模块结构

```text
mobile-agent/
├── docs/
│   ├── ARCHITECTURE.md      # 完整架构设计与状态机说明
│   └── assets/              # 矢量 Logo/Banner 与真机截图目录
├── app/                     # Android 入口、Compose 5-Tab 主界面、三态悬浮窗、语音引擎、ROM 保活引导、DI
├── automation/              # DeviceController（Accessibility + Shizuku）、UI 树裁剪器与 SoM 渲染器
└── core/
    ├── model/               # 纯 Kotlin 领域模型、ModelPresetCatalog、SomCoordinateMapper、TraceSanitizer
    ├── llm/                 # 多供应商 LLM 客户端、双模型路由、ModelPresetSupport、WavAudioEncoder 与 RemoteAsrClient
    ├── mcp/                 # 远程 MCP 客户端（Streamable HTTP & Legacy HTTP+SSE）
    ├── safety/              # 高危语义拦截与人工接管判定规则引擎
    ├── agent/               # ReAct 编排器、ToolRegistry、上下文裁剪、卡死升级、MemoryPromptInjector
    └── data/                # Room 数据库、Keystore AES-256-GCM 凭据加密存储与偏好仓储
```

**技术栈**：Kotlin 2.1 + Jetpack Compose (Material 3) + Coroutines/Flow + Room + Ktor 3 + Koin 4 + Shizuku

---

## 从源码构建与签名发版

需要 **JDK 17** 与 **Android SDK（API 35）**，在根目录未跟踪的 `local.properties` 中配置 `sdk.dir` 后执行：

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

> **Release 签名与自动发版说明**：
> - 未配置签名参数时，`:app:assembleRelease` 会产出未签名的 `app/build/outputs/apk/release/app-release-unsigned.apk`；
> - 如需本地产出已签名的 `app-release.apk`，可在环境变量或未被 Git 跟踪的 `local.properties` 中配置以下 4 项（环境变量优先，**严禁提交任何 `.jks`/`.keystore` 文件或明文密码**）：
>   - 环境变量：`RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`
>   - `local.properties`：`release.storeFile`、`release.storePassword`、`release.keyAlias`、`release.keyPassword`
> - **GitHub Actions 自动发版**：推送 `v*` 标签（如 `git tag v0.1.1 && git push origin v0.1.1`）将触发 [`.github/workflows/release.yml`](.github/workflows/release.yml) 自动运行测试、构建 Release APK 并创建 GitHub Release；在仓库 Secrets 中配置 `RELEASE_KEYSTORE_BASE64`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 后，将直接产出可安装的已签名 `mobile-agent-v*.apk` 及 `SHA256SUMS.txt`。

---

## 参与贡献、隐私安全与开源许可

- **参与贡献**：欢迎提交 Issue 与 Pull Request！开发环境配置、多模块分工与提交规范请参阅 [CONTRIBUTING.md](CONTRIBUTING.md)。
- **安全与隐私**：BYOK 本地加密架构、权限隐私边界及漏洞上报方式请参阅 [SECURITY.md](SECURITY.md)。
  - 所有 API Key、MCP Token、会话历史、记忆与 SoM 截图均仅保存在本机（凭据经 Android Keystore AES-256-GCM 加密），不经过任何第三方中转服务器。
  - Trace Inspector 导出的排错日志默认经过 `TraceSanitizer` 自动脱敏（清理 API Key、Bearer Token、密码字段、验证码、手机号、邮箱、身份证/卡号与设备绝对路径）。
- **开源许可**：本项目基于 [Apache License 2.0](LICENSE) 开源。
