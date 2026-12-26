# Agent Note: 规则字段与备份设置转换的共同归属

Status: implemented

## Problem

原有 RulesRepository 与 RulesImport 各自实现规则字段编解码和分组读取，新增字段需要同步两份代码。MainViewModel 同时维护备份设置投影、恢复值归一化和界面更新，使存储转换依赖 UI 类。本篇承接[职责专项](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)的第 0～1 节，不包含后续页面状态、业务操作和播放生命周期拆分。

## Decision

[RuleJsonCodec](../../../../app/src/main/java/app/noveltts/data/config/RuleJsonCodec.kt) 在 data/config 内部维护角色、替换与分组字段、分组归一化与唯一 ID 分配。解码显式区分 STORAGE、IMPORT、DRAFT：存储的角色缺 ID 时回落裁剪后的名称，导入及草稿使用导入 ID；草稿允许不完整的模式/查找和原始名称。备份副本、文件锁与原子写归仓库；外部导入大小/数量限制、冲突预览和合并归 RulesImport。早期 `schema 1` 自动迁移、双写 `voiceId` 与替换 `order` 字段已在 [2026-12-06 仓库精简](../../archived/simplification/2026-12-06-codebase-and-docs-streamlining.md) 中移除，当前统一使用 `schema 2` 与 `voiceIds` 数组。

[BackupSettings](../../../../app/src/main/java/app/noveltts/data/backup/BackupSettings.kt) 承接设置投影和恢复归一化。SettingsStore 保留默认值、范围和提交；BackupManager 保留可迁移白名单与类型过滤；DataOperations 承接恢复事务和提交后 UI 更新，MainViewModel 协调跨域刷新。投影保留原字段集合及计数，不能用原始 preferences 快照替代；endpoint、转发监听、本地 URI 和在线 Key 的导出排除仍由白名单保证。缺字段与 JSON null 不覆盖现值，显式空字符串按现有规则处理。

本批不增加依赖、不改存储格式和凭据边界。恢复配置锁、提交失败传播、事务回滚和提交后主题更新顺序保持。归一化函数只转换传入值，不擅自填充缺键，也不能替代 BackupManager 的白名单和类型校验。后续操作迁出及旧入口裁剪归[页面、操作与播放所有权](2026-12-05-page-operations-and-playback-ownership.md)，下述 12-01 证据保留原范围。

替换规则的 YAML/ZIP 边界、批量验证、按内容冲突比较及可选来源字段由[替换导入与管理](../feature/2026-12-07-replacement-import-and-management.md)承接；字段仍经共同 codec 保存到 schema 2，完整备份维持原恢复语义。

## 历史笔记检索

[取消旧应用自动迁移](../simplification/2026-12-05-remove-legacy-app-migration.md)部分重叠：音色引用不再转换，应用备份只接受 schema 2；本篇继续持有共享 codec、规则字段缺省、设置白名单和恢复事务的归属决定。

活跃笔记检索 RulesRepository、RulesImport、备份设置、编解码、settingsSnapshot 仅命中[职责专项](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)，属于部分落地，双向关联且保留其 proposed 状态。长期架构候选与专项已互链，本批不改变其余方案；其余既有笔记继续保有筛选、Key、凭据恢复和音频契约，没有完全取代或需要归档的记录。

## Alternatives considered

- **把仓库编解码方法改为公开，导入直接调用**：改动少，复用现成实现；但会让纯转换依附 IO 仓库，且容易混同缺省 ID 和草稿政策。选择小型内部字段 codec，边界策略显式传入。
- **用 SettingsStore.snapshot 直接导出**：无需投影，字段自然跟随存储；但原始偏好值可能缺省、类型异常，且包含设备与实验配置，和现有有默认值的投影不等价。保留明确投影和白名单两层不同职责。

## Verification

2026-12-01 保存改动前 189 个主源码目录文件的 SHA-256 和目标文件副本；当前仅修改 RulesRepository、RulesImport、MainViewModel，新增上述两个内部协作者。备份投影与归一化函数体同原实现逐项对照一致，修改仅为迁出与返回表达式。

- 改动前：9 套件 / 72 项 JVM 通过，含新增 RuleCodecCompatibilityTest 的 7 项和 BackupSettingsCompatibilityTest 的 2 项；基线建立时修正了测试使用 Android 接口未提供方法的编译错误和误写的字段计数，没有据此改变产品行为。
- 抽取后：15 套件 / 111 项定向回归通过；新增 BackupSettingsTest 的 5 项检查整数范围、倍率有限值、缺键/空值、主题及旧端点政策。该 5 项是在转换迁出后新增，不能称为旧 Main 的运行时对照。
- 收敛构建：执行 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`，76 套件 / 605 项，零失败、错误或跳过；应用 APK 生成，测试 APK 打包任务复用既有产物并校验兼容，未运行设备探针。现有测试探针有 3 条编译警告，不涉及本批转换实现。
- 源码检查继续将 SpeechController、SystemProxyEngine、Main 的两个整表保存方法列为无外部静态引用候选；清单/反射检索未发现入口。EngineManager → AndroidTtsBridgeAdapter → WavAudio 仍有依赖，Application 持有 ViewModelStore，三个入口各自关闭合成器。本批未据此裁剪或改变释放所有权。

本机报告保存源码、测试 XML、命令及 APK 摘要。验收包为 1.2.2 / code 5，含前序声音配置实现。2026-12-01 在 Xiaomi M2102J2SC / Android 13 保留数据升级，实装摘要与交付包一致。

设备补充使用独立配置目录和带前缀的 SharedPreferences，执行 `ConversionDeviceProbe` 的 seed / verify 两个独立进程：Android JSON 的 schema 1 迁移及原文备份、schema 2 导入、存储/导入缺省 ID 差异、不完整草稿、定向替换与文件回滚、设置白名单/缺键/null/范围、规则/设置/临时 Keystore Key 重启后读取均通过。仅构建并更新测试 APK，产品源码和应用 APK 不变。使用独立夹具是为避免注入故障覆盖用户配置；不能将它等同于全部 UI 路径。

无障碍节点验证实际规则草稿恢复、旋转、音色确认后保存重开，以及系统 SAF 导出、冲突预览、保留失效音色引用和恢复设置；导出 24 项设置，不含在线 Key 和设备相关排除项。既有隔离服务探针的提交中断恢复、正常替换、失败回滚、备份策略与连接中取消也通过。原有 18 个配置文件在恢复及重新打开后逐个摘要一致，真实凭据未展示或复制，临时配置清理，前台回到桌面。

## Consequences

共同字段和备份转换有明确的数据层归属，后续新增字段无需同步仓库与导入两份 codec，UI 操作调用转换并呈现结果。代价是维护一个显式解码政策分支；未来新增政策必须补兼容样例，不能让调用者重新复制字段实现。备份投影与导出白名单仍分别存在，分别表达当前值与可迁移资格，这是保留的职责差异。

JVM 与设备结果分别记录；上述设备结果只覆盖本批转换和明确列出的交互，不能外推为三入口播放、全机型或性能验收。声音配置的核心设备基线见对应筛选、声音入口与 Key 笔记，未测范围仍按事实保留。按[收口决定](../process/2026-12-01-issue-scope-and-user-feedback.md)，I-003 剩余重构迁回路线图 D-05；后续非播放操作、状态、组装和播放拆分已由[页面、操作与播放所有权](2026-12-05-page-operations-and-playback-ownership.md)实施。该篇分别记录源码/JVM 与 beta.4 核心设备结果，不借用本篇历史包证据补齐后续完整生命周期矩阵。
