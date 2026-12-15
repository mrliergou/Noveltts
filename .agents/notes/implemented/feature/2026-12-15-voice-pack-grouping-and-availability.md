# Agent Note: 语音包分组层级与音色可用性反馈

Status: implemented

## Problem

同一个包可能包含可用、已隐藏、条件不足和未接入的音色。导入提示只显示声明总数时，用户无法判断能否朗读。原因集中在页顶也容易和另一个包混淆。选声和声音池里，同名音色在滚动后难以区分来源。

## Decision

[语音包列表](../../../../app/src/main/java/app/noveltts/ui/packs/PacksPage.kt)沿用[声音页的独立分组](2026-12-12-apple-style-ui-ia-and-interaction-redesign.md)与「在线服务」名称。每包使用 16 dp 圆角，组间留 18 dp。小屏和大字时收窄外边距与图标。包名、联网方式、可用数和费用常驻，更多菜单独立保留账号、复查与删除。技术详情原位展开，按引擎统计声明，包内[统一管理页](../architecture/2026-12-13-unified-voice-curation-across-sources.md)复用同一份详情。

### 导入定位

[PackOperations](../../../../app/src/main/java/app/noveltts/ui/PackOperations.kt) 对本地 ZIP、目录和直链安装保存同一种临时结果。包 ID、内容版本和安装时间都匹配后，才按刷新后的注册表显示可用数，并定位一次。筛选挡住目标时切到「全部」，减少动态效果时直接滚动。摘要里的「查看」可再次定位。读取失败时保留待确认反馈，解析失败不添加占位包。

[MainViewModel](../../../../app/src/main/java/app/noveltts/ui/MainViewModel.kt) 保持当前会话中已有包的相对位置，覆盖导入只更新对应内容，新包放在前面。冷启动仍按安装时间排序，不另存排序偏好。

### 原位原因与操作

声明总数来自包。注册统计只取同一包且没有独立服务 ID 的音色，可用数只计整理后 `usable` 成立的项。[联网方式](2026-12-01-shared-voice-filters.md)与[费用条件](2026-12-01-sound-entry-and-cost-guidance.md)分开。隐藏和账号异常都保留已注册音色的联网属性。

| 情形 | 界面处理 |
| --- | --- |
| 未接入或未映射 | 引擎不支持和百度发音人映射待核对分开说明。无注册音色时包内默认展示全部声明。存在其他可用包时可浏览第一个有可用音色的包，否则可重新选文件。 |
| 离线模型或许可缺失 | [VoiceRegistry](../../../../app/src/main/java/app/noveltts/data/voicepack/VoiceRegistry.kt) 按实际目录检查生成临时字段 `modelMissing`，区分导入完整包与打开许可证设置。沿用[包内许可证](2026-12-06-pack-embedded-license.md)优先级。 |
| 登录失效、账号权限不足或测试失败 | 提供账号与参数或进入复测页面。只在用户确认后发起可能收费的合成。 |
| 全部隐藏 | 直达「已隐藏」，专用入口重置上次包内筛选，保留[绑定与恢复规则](2026-12-12-pack-voice-hide-and-batch-curation.md)。 |

### 选声与声音池

[选声](../../../../app/src/main/java/app/noveltts/ui/common/VoicePickerSheet.kt)和[声音池](../../../../app/src/main/java/app/noveltts/ui/books/VoicePoolPage.kt)共用按 `sourceKey` 分组的吸顶来源标题。标题带读屏标题语义，联网属性和数量只统计命中项。同名来源沿用类型和短 ID 区分。继续采用[紧凑音色行](2026-12-13-ui-ergonomics-and-open-model-selection.md)和组尾费用，保留试听、单选、池内草稿和显式保存行为。

## Alternatives considered

- **把有问题的包集中到列表顶部**。批量排查时路径短，但设置修复后包会换位置，部分可用的包也难以归类。保留原顺序，导入结果提供一次定位。
- **保留整块列表，加粗包间分隔线**。首屏能放更多包，但长说明和展开项仍然难以归属，夜间横线也会抢眼。每包独立成组，紧凑行留给同包音色。
- **默认展开所有引擎标签和未支持声明**。制包者能直接检查引擎代码，普通听书用户却要越过大量重复文字才能找到下一包。先按原因合并，明细按需展开。

## Consequences

原因和操作留在包内，避免设置修复后用户找不到原包。独立分组增加滚动距离，吸顶标题也占用部分小屏高度。普通浏览保留筛选，从已隐藏或未注册的包进入时优先展示目标。

## Verification

[UiStateAndNavigationTest](../../../../app/src/test/java/app/noveltts/ui/UiStateAndNavigationTest.kt) 覆盖导入结果匹配、覆盖顺序、隐藏、模型、许可、账号与复测分流。JVM 测试、Android 测试代码编译和调试构建通过。离线样稿曾覆盖三种主题、320 像素宽度和 130% 字号。Android 上的小屏长包名、吸顶遮挡、减少动态效果、返回焦点和 TalkBack 朗读顺序仍待真机验收。
