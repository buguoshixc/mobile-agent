# 贡献指南（Contributing to Mobile Agent）

感谢你关注并愿意参与 **Mobile Agent** 的共建！本文档涵盖本地开发环境搭建、多模块职责划分、测试与构建校验命令以及 Pull Request 规范。

---

## 1. 开发环境搭建

### 基础依赖
- **JDK**：JDK 17（推荐使用 Eclipse Temurin 17）
- **Android SDK**：`compileSdk = 35`、`targetSdk = 35`、`minSdk = 30`（Android 11+）
- **Android Studio**：Ladybug (2024.2) 或更新版本（支持 AGP 8.7.3 与 Kotlin 2.1.0）
- **Gradle Wrapper**：仓库内置 Gradle 8.9，无需全局安装 Gradle

### 本地配置
1. 克隆仓库并在根目录创建 `local.properties`（已被 `.gitignore` 忽略，**切勿提交**）：
   ```properties
   sdk.dir=/path/to/your/Android/Sdk
   ```
   （Windows 示例：`sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk`）
2. （可选）如需在本地产出**已签名** Release APK，可通过环境变量或 `local.properties` 注入签名信息（未配置时仍可正常产出未签名 `app-release-unsigned.apk`）：
   ```properties
   release.storeFile=/path/to/your/release.jks
   release.storePassword=your_store_password
   release.keyAlias=your_key_alias
   release.keyPassword=your_key_password
   ```
   或使用环境变量：`RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`。
   > **安全红线**：严禁向仓库提交 `.jks` / `.keystore` 文件、明文密码、API Key 或包含本机绝对路径的临时配置文件。

---

## 2. 多模块分工

本仓库采用分层多模块架构，核心逻辑尽可能沉淀为纯 JVM Kotlin 模块，以便在无模拟器环境下高速运行单元测试：

| 模块 | 类型 | 职责范围 |
| :--- | :--- | :--- |
| `:app` | Android Application | Compose 5-Tab 主界面、三态系统悬浮窗、语音输入引擎、Trace Inspector UI、国产 ROM 保活引导、ForegroundService 与 Koin DI 组装 |
| `:automation` | Android Library | `DeviceController` 抽象、Accessibility 与 Shizuku（AIDL UserService）双后端、UI 树裁剪与 Set-of-Mark（SoM）截图渲染 |
| `:core:model` | Pure Kotlin JVM | 领域模型、语音模型、`TraceSanitizer` 脱敏器、`TraceAttachmentCacheManager` LRU 缓存管理 |
| `:core:llm` | Pure Kotlin JVM | 多供应商 LLM 客户端（OpenAI-Compat / Gemini / Anthropic）、Planner/Vision 双模型路由、WAV 编码与远程 ASR 客户端 |
| `:core:mcp` | Pure Kotlin JVM | 远程 MCP 客户端（Streamable HTTP + `Mcp-Session-Id` 与 Legacy HTTP+SSE 回退）、JSON-RPC 编解码 |
| `:core:safety` | Pure Kotlin JVM | 高危操作语义拦截、支付/删除/发送审批规则与人工接管（HITL）判定引擎 |
| `:core:agent` | Pure Kotlin JVM | ReAct 编排器、`ToolRegistry`、上下文图片窗口裁剪、卡死升级策略、`MemoryPromptInjector` |
| `:core:data` | Android Library | Room 数据库实体/DAO、`AndroidKeystoreSecretStore`（AES-256-GCM 凭据加密）及各业务 Repository |

更深入的状态机与数据流说明请参阅 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

---

## 3. 本地测试与校验命令

在提交 PR 前，请至少确保以下命令在本地全部通过（与 GitHub Actions CI 对齐）：

**Windows (PowerShell)：**
```powershell
# 1. 运行全模块单元测试
.\gradlew.bat test

# 2. 运行 Android Lint 检查
.\gradlew.bat :app:lintDebug

# 3. 构建 Debug APK
.\gradlew.bat :app:assembleDebug

# 4. 验证 R8 混淆与资源压缩 Release 构建
.\gradlew.bat :app:assembleRelease
```

**macOS / Linux：**
```bash
./gradlew test
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

---

## 4. 代码与提交规范

- **代码风格**：遵循官方 Kotlin 代码风格（`kotlin.code.style=official`），保持函数职责单一与协程取消安全（避免吞掉 `CancellationException`）。
- **测试要求**：
  - 修改 `:core:*` 或 `:automation` 逻辑时，补充或更新对应的纯 JVM 单元测试；
  - 涉及脱敏、安全护栏、协议解析或并发恢复的改动，需覆盖边界/异常用例。
- **R8 / 混淆注意**：如果新增了反射调用、`@Serializable` 外部类型、AIDL 接口、Room 实体或 Shizuku UserService 方法，请同步检查 `app/proguard-rules.pro` 并通过 `:app:assembleRelease` 验证。
- **Commit Message 规范**：推荐使用 [Conventional Commits](https://www.conventionalcommits.org/)：
  - `feat(scope): ...` 新功能
  - `fix(scope): ...` 缺陷修复
  - `refactor(scope): ...` 重构
  - `test(scope): ...` 测试补充
  - `docs(scope): ...` 文档更新
  - `ci(scope): ...` CI/CD 或构建脚本调整

---

## 5. Pull Request 流程

1. Fork 本仓库并从 `main` 拉取语义化分支（例如 `feat/mcp-oauth`、`fix/xiaomi-overlay-focus`）。
2. 保持 PR 聚焦单一目标，避免将无关格式化或大规模重构混入同一 PR。
3. 填写 `.github/PULL_REQUEST_TEMPLATE.md` 中的检查清单，说明变更背景、测试验证方式及（若涉及 UI/悬浮窗改动）实机截图或录屏。
4. 确认 GitHub Actions `CI` 工作流全部通过后再请求 Review。

再次感谢你的每一行代码、每一份 Issue 和每一条改进建议！
