# Agent Note: HTTP 转发即时启停与「阅读」导入

Status: implemented

## Problem

原先「启用 HTTP 转发」只改草稿，退出页面前还要保存才能停止监听。用户在「阅读」新建朗读引擎时面对分开的名称、URL 和请求头，整段 JSON 只能交给导入器。把完整配置放进跳转地址还会携带长期访问令牌。

## Decision

转发与[独立播放](2026-12-15-independent-background-music.md)共享前台通知。成功关闭正在监听的转发时才检查音乐联动偏好，独立播放自身不启动监听。

[设置页](../../../../app/src/main/java/app/noveltts/ui/settings/SettingsPlaybackSections.kt)显示实际监听状态。开关只提交已保存参数，开启时为空的令牌自动生成。端口、网卡和令牌草稿留在 ViewModel 内存，允许跨页保留和显式放弃。单独保存时保持当前启停状态，令牌去除首尾空白，与持久化规则一致。应用期间禁止重复操作，失败后仍显示实际运行状态、错误和未保存的草稿。

[ForwardController](../../../../app/src/main/java/app/noveltts/forward/ForwardController.kt) 沿用前台服务串行应用和失败回退，转发页面不持有监听套接字。通知栏停止也同步到设置首页。相关边界见[页面操作与播放归属](../architecture/2026-12-05-page-operations-and-playback-ownership.md)和[状态图标与动态通知](2026-12-14-stateful-icon-cues-and-live-notifications.md)。

「导入到阅读」以 `ACTION_VIEW` 打开 `legado://import/httpTTS?src=…`，只依次尝试 MD3 对应的 `io.legato.kazusa`、调试版和真机验证的 `com.legado.app.release`。用户在阅读器中确认。无兼容应用时保留复制 JSON 与导出文件。

[LegadoImportLinks](../../../../app/src/main/java/app/noveltts/forward/LegadoIntegration.kt) 持有一张内存票据，绑定当前配置，60 秒有效。重发替换旧票据，停止、参数变更或跳转失败使票据失效。[HTTP 处理器](../../../../app/src/main/java/app/noveltts/forward/TtsHttpHandler.kt) 对 `GET /legado/import` 使用套接字对端的回环属性，连同票据一起验证，成功取用一次即失效。导入地址不带长期令牌，含令牌的配置响应禁止缓存。原 `/legado` 导出鉴权、`/tts` 合成协议与[音色与角色边界](../architecture/2026-12-02-voice-and-role-rule-boundaries.md)保持不变。

## Alternatives considered

- 保留「保存并应用」可以一次提交所有字段，但填写一半的端口会妨碍用户立刻停服。
- 分项复制能兼容手动表单，但增加粘贴错误和单独复制令牌的机会。目标阅读器有专用导入页，整包导入即可复用同一份配置。
- 直接分享原 `/legado` URL 可以省去票据状态，但配置鉴权可能要求将长期令牌放入地址。公开无鉴权的配置地址还会把令牌暴露给局域网客户端。

## Consequences

启停不丢草稿，同一客户端可以重导固定 ID 更新参数。代价是未保存草稿随进程退出而丢失，链接过期需重新发起，其他包名要用手动导入。已导出的 JSON 和文件仍含有效令牌。

## Testing

`ForwardServerTest` 覆盖回环限制、票据过期、重发与重放、配置变更、导入 JSON 和模拟模板展开后的 WAV 响应。`UiStateAndNavigationTest` 覆盖无效草稿与开关隔离。实体机「阅读」3.26101819 已验证即时停启和导入确认页显示「NovelTTS · 本机规则」。测试在确认前取消，未验证写入引擎和真实付费朗读。
