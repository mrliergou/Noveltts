# Agent Note: NovelTTS 主身份与旧身份兼容边界

Status: implemented

## Problem

用户明确要求 NovelTTS 成为主体，旧软件的命名仅承担兼容。继续生成 multitts 音色 ID、使用旧偏好和服务类名，会使新功能继续依附历史身份；直接替换则会使旧人物绑定、第三方请求和凭据失效。用户的新决定取代上一批单纯因兼容成本而暂缓迁移的决定。

## Decision

- 默认生成与枚举 `noveltts:<packId>:<engineCode>:<voiceCode>`。单一 VoiceId 边界识别旧前缀，保持后缀不变、幂等；规则、书库、方案、覆盖、续读、备份与外部请求读取时统一为主身份，新写入和导出使用新身份。只转换已知音色字段，不替换正文、正则、提示词、URL 或密文。
- JSON schema、书籍/人物 ID、包 ID 和服务 UUID 保持。两种前缀表示同一音色，列表去重；键值配置中别名碰撞且内容不同则拒绝，不能静默覆盖人工修改。读取失败保留原内容和既有错误呈现。
- 偏好主文件改为 noveltts、noveltts.reading、noveltts.text、noveltts.secrets。首次访问按文件复制旧值到新文件，目标已有值优先，成功提交后记录独立迁移回执；保留旧副本但不双写。回执独立于可清空的设置，避免用户清除后旧数据复活；迁移中断可重复执行。
- 新密文采用带版本标记的 envelope 与 noveltts Keystore 别名；未标记旧密文只通过旧密钥读取，旧密钥不删除。读取不自动重加密，以保留在线账号的密文摘要/请求代际；显式保存自然写入新格式。解密不能创建不存在的旧密钥。
- 主系统服务改为 NovelTtsService，TTS intent 只注册主服务；原组件保留薄兼容类供显式旧绑定使用，不包含第二套实现。系统与 HTTP 接受旧音色 ID，但目录只生成新 ID。
- 既有恢复事务覆盖新的偏好文件；应用包名、签名、原生依赖及原版包解析不变。源码及本机夹具升级，不安装手机、不提交、不推送，Android 升级、Keystore 与系统选择行为单独保留未验范围。

## Related decisions

- [取消旧应用自动迁移](../simplification/2026-12-05-remove-legacy-app-migration.md)部分取代本篇的全面转换决定：旧 ID 映射、普通偏好/续读复制及旧服务组件已退出，应用备份只接收当前版本；NovelTTS 主身份、原包解析、新密文和旧凭据读取继续有效。本篇原决定与 687 项验证保留其实施时范围，不代表当前仍承诺旧应用状态无感升级。
- [页面、操作与播放所有权](../../implemented/architecture/2026-12-05-page-operations-and-playback-ownership.md)部分取代：职责拆分和资源隔离继续有效，仅“保留旧主身份”的决定由用户新要求改变，双方互链，不归档整篇。
- [架构收敛候选](../../proposed/architecture/2026-11-30-architecture-convergence.md)的阶段 C 由本篇细化；[职责专项](../../proposed/architecture/2026-12-01-state-ownership-and-duplication.md)的稳定绑定约束以兼容解析实现，不再要求输出旧前缀。
- [后台续读](../../implemented/architecture/2026-12-01-background-loading-and-reading-writes.md)、[凭据恢复](../../implemented/bug-fix/2026-12-01-online-service-credential-recovery.md)、[规则/备份转换](../../implemented/architecture/2026-12-01-rule-codec-and-backup-settings.md)部分重叠，保留顺序、事务、白名单和错误可见约束。
- 活跃笔记中的角色、筛选和在线协议决定与主身份变更无冲突，保留其功能决定；没有完全取代需归档的笔记。

## Alternatives considered

- 保留旧主身份最省迁移成本，也能直接使用外部旧引用；用户明确选择独立演进，改为兼容入口接受旧值、主路径生成新值。
- 全局文本替换最容易清空旧单词，但会改正文和正则，损坏加密内容并抹去真实来源，不采用。
- 立即删除旧组件、偏好和密钥能减少兼容代码，但本应用无法改写第三方已保存引用；保留集中、单向的读取兼容，不维持两套业务实现。
- 读取旧账号时立即重加密能更快清退旧密钥，但会改变账号 stamp 并使已经冻结的请求失效；新建/显式保存采用新密文，普通读取不产生账号变更。

## Verification

- 2026-12-05 执行 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`，88 套件 / 687 项 JVM，0 失败、错误、跳过。新增 VoiceIdentityMigrationTest 与 IdentityPreferencesTest 共 12 项，覆盖规则/草稿基线、书库/人物、方案/提示、覆盖冲突、备份、续读缺失绑定、正文/正则/凭据不替换，以及偏好类型、目标优先、回执、中断重试。原有迁移测试保留旧输入，普通目录夹具更新为新身份；首段证据兼容两种 ID，但不改变历史报告。
- 首次编译暴露 HTTP 入口的局部 app 变量遮蔽包名，改用导入。首轮 686 项中两处快照夹具未匹配新目录/缺失场景，修正后通过；随后增加直接保存旧书籍/规则 ID 的回归，书籍临时文件比较前统一身份，最终 687 项通过。
- JVM 偏好替身模拟 Android 提交失败仍更新内存的行为：目标失败不记录回执，再试即使无待复制键也提交；回执失败撤销内存标记，允许同进程与重启后继续。它不代替真实 Android 文件系统证据。
- 新 Android `identityMigration` 探针编译通过，提供 seed / verify / cleanup 三阶段隔离偏好、新旧密文跨进程读取、显式保存转新密文、清空不复活，以及唯一枚举服务/旧组件存在检查；未执行。旧密文夹具要求设备已有升级密钥，只读取该密钥，不创建或删除旧生产密钥。
- 服务兼容类沿用平台的 TTS action 绑定协议；定点核对 [AOSP TextToSpeechService.onBind](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/speech/tts/TextToSpeechService.java)，没有第二个 TTS intent-filter。Manifest 合并与 Kotlin 编译通过，不代表第三方缓存选择或设备升级已验证。

## Consequences

新开发、目录与导出以 NovelTTS 为主体，兼容规则集中且可回归；角色、包和服务的稳定后缀保持。代价是仍需保留少量旧字面值、只读偏好副本、旧密钥和薄服务类，不能用全库删除单词代替迁移。新导出不保证能被旧版应用重新导入；保证方向是 NovelTTS 读取旧数据。

JSON 在读取时归一化，常规保存/导出写主身份，不启动全库破坏性改写。偏好按首次访问复制，错误保留旧文件并显式失败。旧副本不能再当当前配置使用；误清回执或旧密钥可能破坏升级数据，因此它们独立于设置清空与恢复事务。应用启动仍先恢复历史 journal，之后才访问新偏好。

第三方重新枚举可能刷新其选择，实际 Android 同签名保留数据升级、Keystore 解密、显式旧组件绑定及真实朗读仍未验证。本批没有构建、安装或发布 APK，没有操作手机；设备旧包证据不覆盖这次迁移，也没有性能改善测量。首次交付本批测试包时围绕这些直接迁移边界验证，不扩展为无具体问题的穷举矩阵。
