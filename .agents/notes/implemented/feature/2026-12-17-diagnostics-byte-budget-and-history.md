# Agent Note: 诊断日志按总容量保留与分页浏览

Status: implemented

## Problem

一次跨午夜的系统 TTS 排查涉及 25,179 条记录。实时窗口只能看到最后 2,000 条，重启后恢复的记录更少。按文件数淘汰会把跨天的小文件和写满的分片视作同样大小，用户无法判断还能查到哪些记录。

## Existing decisions

[三档日志分级](2026-12-12-diagnostics-log-verbosity-tiers.md)继续控制采集级别与实时内存。本文取代其中按级别限定历史文件数的决定。保留脱敏规则，[关键事件优先写入](../bug-fix/2026-12-17-playback-diagnostic-timeline.md)与普通日志限流分开，磁盘历史可能缺少高频调试事件。

## Decision

- [DiagnosticsLog.kt](../../../../app/src/main/java/app/noveltts/engine/DiagnosticsLog.kt) 在单写线程累计所有日期的 JSONL 字节数，超额按最旧分片整份淘汰。详细模式提供 2、8、32 MiB 三档，分别用于日常排查、数小时连续听书和整夜复测。默认 2 MiB，切回基础沿用已选容量，关闭保留已有文件。
- [LogHistory.kt](../../../../app/src/main/java/app/noveltts/engine/LogHistory.kt) 按日期和分片序号读取历史。新分片不超过总容量的 1/16，避免小容量下一次丢掉半份历史。以实际详细日志回放，2 MiB 配 128 KiB 分片，在写满后可保留约 1.5 万至 1.6 万条。
- [LogPage.kt](../../../../app/src/main/java/app/noveltts/ui/log/LogPage.kt) 按写入顺序倒序展示。实时窗口供即时排查，历史视图固定文件及字节边界，按筛选结果每页 500 条。历史导出逐片读取，实时导出保留尚未落盘的记录。
- 界面区分首次向系统交付音频和正文首块 PCM，前者可能来自切章音效。导出保留原始阶段名以便按请求关联。缩小容量会触发淘汰时，用户先确认再执行。

## Alternatives considered

直接加大内存窗口会增加每次发布列表的复制成本。只按时间戳翻页会漏掉同一毫秒的多条事件。历史按文件及行位置翻页可保留这些事件，并容许继续写入。

## Consequences

容量是上限，淘汰后会留下不足一个分片的余量。历史快照不追随后续追加，清空或轮转淘汰后需要重新打开历史。保留时长取决于记录频率。

## Verification

[DiagnosticsLogTest.kt](../../../../app/src/test/java/app/noveltts/engine/DiagnosticsLogTest.kt) 覆盖跨日期总量、旧分片、同毫秒记录、翻页期间追加、筛选和清空。[LogMessageTest.kt](../../../../app/src/test/java/app/noveltts/ui/log/LogMessageTest.kt) 核对首交付和取消的显示文字与原始消息。
