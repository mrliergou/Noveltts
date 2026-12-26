# Agent Note: 开源构建体系接入与文档瘦身

Status: implemented

## Problem

此前仓库只公开 Kotlin 产品源码与文档，Gradle 构建脚本（`build.gradle.kts`、`settings.gradle.kts`、`gradle.properties`、`app/build.gradle.kts`）与测试源码（`app/src/test/`、`app/src/androidTest/`）长期被 `.gitignore` 忽略，本机构建依赖私有 `.tooling/` 目录且缺失标准 Gradle Wrapper，导致外部克隆无法直接构建或运行测试。同时，测试资源包含两份已出版小说节选且 `OnlinePackTest` 存在未加条件跳过保护的本机语音包读取，不满足开源分发与干净环境复现要求；此外 `docs/ARCHITECTURE.md` 膨胀至 68 KB，增加了人类维护者与新会话接手时的首读负担。

## Decision

### 开源协议与标准构建边界

- 根目录新增标准 [Apache License 2.0](../../../../LICENSE)，与 AndroidX、Compose、Kotlin、OkHttp、SnakeYAML 及闭源微软 Speech SDK 依赖零冲突。
- 生成标准 Gradle 9.6.0 Wrapper（`gradlew`、`gradlew.bat`、`gradle/wrapper/gradle-wrapper.jar`、`gradle/wrapper/gradle-wrapper.properties`，并将 `networkTimeout` 调整为 `60000`、`retries` 设为 `2` 提升慢速网络容错），彻底取代对本机 `.tooling/` 的构建依赖。
- 修改 `.gitignore` 放开根/模块 Gradle 脚本、`gradle/wrapper/`、`app/src/test/` 与 `app/src/androidTest/`，同时新增 `*.jks`、`*.keystore`、`signing.properties` 忽略规则；`.tooling/`、`local.properties`、`app/src/main/jniLibs/`、`.tmp/`、`test-fixtures/`、个人工具缓存与本机交接文档继续严格忽略。
- `app/build.gradle.kts` 清理 `jniLibs` 本机联调注释；缺少 `jniLibs/` 时仍可完整编译打包并运行全部在线音源，微软离线原生库保留为本地可选放入项。
- 新增 [.github/workflows/ci.yml](../../../../.github/workflows/ci.yml)（最小权限 `contents: read` + 并发取消），在 `push`（`main`）、`pull_request` 与手动触发时并行执行 `verify-notes`（Node 24 + `AGENT_NOTE_ARCHIVE_BASE_REF`）与 `android-build-and-test`（JDK 17 + Gradle 9.6.0 Wrapper 运行 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug`，失败时保留单测报告）；暂不配置正式发布签名。

### 测试源码排雷与多风格原创样本

- 将 `OnlinePackTest` 拆分为无条件执行的 `baiduNewManifestIsDistinctAndBounded` 与带 `Assume.assumeNotNull` 保护的 `originalBaiduGetsExactPackIdentity`，消除缺少 `test-fixtures/` 目录时的空指针失败。
- 移除两份版权小说节选，在 `app/src/test/resources/samples/` 新增 3 份原创多风格测试样本（玄幻修仙 `xuanhuan-dialogue.txt`、现代恋爱 `romance-dialogue.txt`、古风宅院 `mansion-discovery.txt`，合计 8.4 KB），覆盖连贯续说、混合引号、情绪反应、听者排除、分段流式人物发现与修饰词剥离，并同步更新对应单测与 `docs/DEVELOPMENT.md`。

### 文档瘦身与阅读减负

- [ARCHITECTURE.md](../../../../docs/ARCHITECTURE.md) 收敛为“源码布局地图 + 核心数据流 + 架构红线”（保留全部既有跨文档标题锚点），不再重复描述代码与单测中已清晰体现的细碎 UI 行为与历史演进。
- [DEVELOPMENT.md](../../../../docs/DEVELOPMENT.md) 与 [README.md](../../../../README.md) 切换为标准 `./gradlew` / `.\gradlew.bat` 构建与测试入口，移除过时的 `.tooling` 手工命令与“克隆无法构建”声明；本机交接文档收敛为当前基线与最近里程碑。

## Related decisions

[Android 安装包体积与 16 KB 提案](../../proposed/process/2026-12-16-android-apk-size-and-16kb.md)评估发布构建、离线 SDK 来源与原生库裁剪，沿用这里的公开仓库边界。

按 构建、Gradle、gitignore、开源、文档精简、测试样本 检索活跃及 rejected 笔记：

- 延续并更新[交接治理](2026-11-30-handoff-note-governance.md)与[仓库精简](../../archived/simplification/2026-12-06-codebase-and-docs-streamlining.md)：继续保持单点事实源与本机/公开边界，但将原先忽略的 Gradle 构建配置、标准 Wrapper 与排雷后的测试源码升格为公开仓库资产。
- 延续[测试资料与替换评估](../testing/2026-12-07-local-fixtures-and-replacement-assessment.md)：真实第三方语音包、小说与替换原件仍严格留在被忽略的 `test-fixtures/`，所有读取该目录的测试均使用条件跳过，不阻断公开单测。
- 无过时提案或需要归档的活跃笔记。

## Alternatives considered

- **继续把 Gradle 脚本与测试代码留在本地忽略，仅公开 `app/src/main/`**：维护本机私密边界最省事，但外部克隆无法构建或验证 PR，仓库也不具备真正的可复现开源工程形态。改用公开标准 Wrapper 与排雷后的测试，仅隔离专有二进制与私人数据。
- **选用 GPL-3.0 作为开源协议**：能更强约束闭源套壳，但工程直接依赖闭源微软 `client-sdk:1.37.0`，纯 GPL-3.0 存在链接兼容性争议；本次采用 Apache-2.0，与现有全部依赖兼容并提供明确专利与商标条款。
- **完整删除历史细节或直接删减 `.agents/notes/`**：可进一步缩小仓库体积，但会丢失非平凡决定的背景与备选方案；改用压缩入口文档（`ARCHITECTURE.md` / `DEVELOPMENT.md`）+ 保留 `.agents/notes/` 按关键词按需检索的方案。

## Verification

- `.\gradlew.bat --console=plain :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug` 脱离 `.tooling/` 独立执行通过；52 套件共 393 项测试中 392 项通过、1 项本机替换评估按配置跳过，0 失败、0 错误。
- `git check-ignore` 核验全部 12 类开源构建与测试路径及 `.github/workflows/ci.yml` 均可跟踪，全部 22 类本机工具、签名密钥、专有 `jniLibs`、`.tmp/` 与交接文档仍严格忽略。
- `npm run verify-notes`（Node 24）校验全部 39 篇笔记树、格式与相对链接通过，跨文档锚点与 `git diff --check` 均通过；CI 工作流尚未推送到 GitHub 远端实跑，实际云端执行结果需首次 push 后在 Actions 核对。

## Consequences

仓库升级为可克隆即构建、即跑测试的完整 Apache-2.0 开源 Android 工程，同时将核心架构文档体积压缩超过一半，显著降低后续人类贡献者与 AI 会话接手的首读成本。

代价是 `app/build.gradle.kts` 纳入版本跟踪后，后续调整测试包版本号需显式纳入变更管理；不含 `jniLibs/` 的开源默认构建不包含微软离线原生扩展库，离线微软音色需按开发手册自行补齐同版本 `.so`。
