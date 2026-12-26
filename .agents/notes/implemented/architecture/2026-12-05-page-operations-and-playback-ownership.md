# Agent Note: 页面操作、播放会话与入口依赖的所有权

Status: implemented

## Problem

用户启动 D-05，要求拆分页面状态、非播放操作和播放职责并统一依赖创建。原 MainViewModel 同时管理规则、书籍、包安装、备份事务、播放输出和续读，ReadingSession 保存整份 MainUiState；三个入口分别拼装同类依赖，关闭范围只能靠调用者自行理解。工作区已有的角色统一和 MiMo 流式实现需要保持。

## Decision

- 保留 Application 的 ViewModelStore。MainViewModel 作为入口外观和配置刷新协调者；RuleOperations、BookOperations、PackOperations、DataOperations、CacheOperations 分别持有对应操作，继续使用应用范围的协程作用域。页面退出不会取消已交给该作用域的保存；既有同步或调用者执行的操作不擅自改变取消语义。
- MainUiState 是唯一不可变聚合快照，各页面和 `*Operations` 直接基于同一 `MutableStateFlow<MainUiState>` 读取与原子更新（原有的 `PageStates` / `PageContracts` 平行拷贝投影与 `ConfigurationFiles` / `ConfigurationTransaction` 薄包装已在 [2026-12-06 仓库精简](../../archived/simplification/2026-12-06-codebase-and-docs-streamlining.md) 中移除）；跨域配置刷新仍在配置锁内一次发布。可用音色、书籍首次分配和恢复回滚不拆成互相订阅的副作用。
- AppPlaybackController 拥有句柄、代际、AudioTrack、焦点、ReadingSession 和 ReadingWriteQueue；BGM 播放器归属已升级为进程级 `BgmCoordinator`（见 [BGM 多曲目与双入口伴播](../feature/2026-12-12-bgm-playlist-and-system-tts-companion.md)），统一协调应用内朗读、系统 TTS 与设置页试听。ReadingRequest 只冻结规划/合成和旧续读格式需要的值，仅保留当前书籍，不保存页面导航、包目录、全书库和操作结果。暂停、试听打断、迟到回调与续读入队顺序沿用既有逻辑。
- EntryDependencies 集中创建设置、仓库、注册表、引擎与合成器，并提供共享的目录查询与合成器参数配置，供应用播放、NovelTtsService 和 HTTP EngineForwardBackend 使用。每次 create 保留独立会话，工厂不持有全局引擎；资源由入口 close，未初始化的引擎不因关闭而创建。构造保持懒加载，规则子进程不会主动初始化工厂。启动恢复继续先于读取。
- DataOperations 直接结合 `PackInput.readUtf8` 与 `RestoreTransaction` 编排 SAF 限额读取与事务恢复，配置锁、文件集合、凭据快照和内存回滚顺序保持；BackupSettings 和底层恢复算法继续复用。

### 页面与刷新

各 Compose 页面直接读取不可变 `MainUiState` 所需的字段，各 `*Operations` 与 `AppPlaybackController` 直接在 `MutableStateFlow<MainUiState>` 上原子更新，页面导航与其他领域的并发结果不被旧快照覆盖。

完整配置刷新继续在配置锁内加载并一次发布。书籍变更只刷新书库与预览；音色刷新按 VoicePackEvents.revision 跳过相同修订，重算可用性和首次人物分配，不重读规则/方案或启动转发。只有首次加载完整成功后才允许音色局部刷新，失败重试仍加载完整配置。voiceOverrides 只读取一次；在线页的服务 generation 单向触发音色刷新，删除 voices → 服务 reload 的反向桥接，进入页面时仍 reload 服务。

### 清理与标识评估

主源码、本机测试、Manifest 及类名/反射字符串复核后，删除无消费者的 SpeechController、SpeechVoice、SystemProxyEngine、旧 SynthesisEngine/VoiceProfile 声明及 Main 的 saveRoleSet/saveReplacementSet 整表入口；后续未接通注册链路的 `AndroidTtsBridgeAdapter` / `WavAudio` 及 PCM 共用抽取已由 [2026-12-06 仓库精简](../../archived/simplification/2026-12-06-codebase-and-docs-streamlining.md) 收口。原版双 YAML 语音包解析保留。

本篇最初选择保留旧音色、偏好、密钥和服务身份，原因是纯品牌更名的收益不足以承担迁移成本，本机替换也不能改写第三方保存的引用。用户随后明确选择独立演进，这一标识决定已被[主身份与旧身份兼容边界](2026-12-05-noveltts-identity-and-legacy-compatibility.md)部分取代；进一步按[取消旧应用自动迁移](../simplification/2026-12-05-remove-legacy-app-migration.md)收窄为原包和凭据兼容。本篇继续持有职责与生命周期决定，下述 675 项结果仍是身份调整前的拆分证据。

## Related decisions

- [设置层级与返回路径](../feature/2026-12-05-settings-navigation-and-back.md)在单份 MainUiState 中加入详情与来源栈，配置和播放投影继续保留这些字段；没有新增可写页面镜像或改变播放所有权。
- [统一配置相关懒加载锁消除冷启动 AB-BA 死锁](../bug-fix/2026-12-24-configuration-lazy-deadlock-fix.md)保留 `EntryDependencies` 懒加载与实例隔离契约，将其中涉配置访问的懒加载属性统一共享 `CONFIGURATION_LOCK`，消除与 `VoiceCatalog` 并发冷启动的反向加锁死锁。
- [职责专项](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)部分重叠，本篇落实第 2～5 节的源码边界和第 6 节定点裁剪；原先的设备验证要求按实际证据记录，不把源码完成等同真机完成。
- [架构收敛候选](../../rejected/architecture/2026-11-30-architecture-convergence.md)部分重叠，本篇处理 A/B 与 C 的评估；C 的后续身份迁移由上述新笔记承接。
- [后台加载与续读](../../implemented/architecture/2026-12-01-background-loading-and-reading-writes.md)、[纯转换](../../implemented/architecture/2026-12-01-rule-codec-and-backup-settings.md)部分重叠，保留队列顺序、旧 schema、锁顺序和恢复事务。
- [统一角色](../../implemented/architecture/2026-12-03-unified-role-workspace.md)、[共享筛选](../../implemented/feature/2026-12-01-shared-voice-filters.md)、[播放验证](../../implemented/testing/2026-12-01-device-pressure-and-playback-boundaries.md)提供必须保持的交互与证据边界，互不取代。
- 检索活跃笔记后，原角色预览提案与本次结构工作无关；没有完全吸收或需归档的记录。

## Alternatives considered

- 每页独立 ViewModel/MutableStateFlow：所有权直观，但恢复事务和音色变化涉及多个页面，逐流发布会出现中间快照。采用单份原子聚合与窄投影，代价是 Main 仍维护跨域发布。
- 全局共享合成器：对象最少，但 shutdown 会结束所属任务，系统服务、HTTP 和应用播放关闭时机不同。统一创建代码并保留实例隔离。
- 仅移动扩展函数：改动小，然而所有方法仍能读写整个 Main，会话继续保留页面状态。使用显式依赖的操作类与专用朗读快照。
- 立即替换为 noveltts 前缀：品牌一致，但旧规则、书籍、音色覆盖、续读、备份、系统与第三方引用需要长期别名和一致提交；仅修改本地引用无法迁移第三方已保存值。本批保留稳定 ID，明确以后迁移所需边界。

## Verification

- 2026-12-05 执行 `:app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`，完整 86 套件 / 675 项 JVM，0 失败、错误、跳过。新增 PageOwnershipTest 的 5 项覆盖跨领域原子更新、导航后结果保留、请求冻结、失效音色回落不改绑定与书库读取错误阻止规划；既有配置/恢复、续读、排队、取消和在线合成回归随全量运行。
- 既有本机 Android 探针改为访问提取后的播放与依赖所有者，编译通过；没有增加生产测试钩子。编译不等于设备执行，JVM 的队列/回调测试也不证明真实入口工厂的 Android 资源隔离已经验收。
- 上述源码阶段未构建或安装 APK。后续 `1.2.3-beta.4 / code 9` 已安装，完整 90 套件 / 701 项 JVM 通过；Android 13 实际核对应用内离线朗读切主题、暂停/继续与跨页停止，微软离线/Edge 四组系统 TTS 与 HTTP PCM 一致，MiMo 完成系统短句。身份/Keystore 的限定设备证据归[身份精简笔记](../../implemented/simplification/2026-12-05-remove-legacy-app-migration.md)。本批未覆盖焦点、旋转、锁屏、跨入口并发取消或 SAF 恢复；短句不能证明全部入口资源隔离，没有性能对照，不宣称提速。
- `1.2.3-beta.6 / code 11` 的来源返回、详情播放器暂停/继续、试听停止后恢复原朗读和全局参数提交验证见[设置层级与返回路径](../feature/2026-12-05-settings-navigation-and-back.md)。这是后续 UI 批次证据，未重跑三入口合成矩阵。

## Consequences

页面、操作与播放之间有明确的状态和资源边界，依赖创建只维护一处，冻结会话不再持有整个页面聚合状态。代价是增加投影字段与薄转发；新增字段必须明确只读输入或所属写入方，跨域事务仍由 Main 协调，不能给每个页面另存一份可写镜像。原保留旧身份的收益与成本仅解释当时取舍，当前主身份和兼容范围由上述身份实施与精简笔记维护。

设备验证缺口按本批源码范围保留，后续实际交付或收到异常时定点验证；不因缺少全场景证明自动扩成防御性重构。原专项的可选 PCM/日志等方向仍为候选，本篇落地不表示整份长期方案或 Android 验收全部完成。
