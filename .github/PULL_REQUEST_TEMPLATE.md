## 变更概述
请简要说明本 PR 解决的问题、实现思路及核心改动。

- 关联 Issue：Fixes #（如有）

## 涉及模块
- [ ] `:app`（UI / 悬浮窗 / 语音 / 服务 / DI / 构建配置）
- [ ] `:automation`（Accessibility / Shizuku / UI 树 / SoM）
- [ ] `:core:model`
- [ ] `:core:llm`
- [ ] `:core:mcp`
- [ ] `:core:safety`
- [ ] `:core:agent`
- [ ] `:core:data`
- [ ] 文档 / CI 工作流

## 本地验证清单
请确认提交前已在本地运行并通过以下检查：
- [ ] `.\gradlew.bat test` / `./gradlew test` 全部通过
- [ ] `.\gradlew.bat :app:lintDebug` / `./gradlew :app:lintDebug` 无阻塞性 Error
- [ ] `.\gradlew.bat :app:assembleDebug` / `./gradlew :app:assembleDebug` 构建成功
- [ ] `.\gradlew.bat :app:assembleRelease` / `./gradlew :app:assembleRelease` R8 混淆构建通过（如涉及代码、反射、AIDL、Room、序列化或依赖变更）

## 安全与隐私自查
- [ ] 未提交任何 Keystore（`.jks`/`.keystore`）、明文密码、API Key 或本机绝对路径
- [ ] 未削弱 Android Keystore 加密、高危审批拦截、`FLAG_SECURE` 人工接管或 `TraceSanitizer` 脱敏逻辑
- [ ] 如新增反射/序列化/AIDL/Shizuku 入口，已同步更新 `app/proguard-rules.pro`

## 实机测试与截图（如涉及 UI / 操屏 / 悬浮窗）
请补充测试机型、ROM 版本与效果截图（如有）。
