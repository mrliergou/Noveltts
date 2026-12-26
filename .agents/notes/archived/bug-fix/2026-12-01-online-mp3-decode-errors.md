# Agent Note: 在线 MP3 解码失败与传输失败分开处理

Status: implemented
Archived: 2026-12-25

## Problem

服务成功返回一段无法解析的 MP3 时，Android 媒体解码器可抛出 IOException。批测将其显示为网络或服务失败，音色测试的结果无法说明失败发生在哪一步。

## Decision

只在音频已下载到临时文件后的平台解码调用处识别格式错误。保留资源上限、取消、截止时间和传输中断原有语义。使用完的 HTTP 响应由调用方关闭，在途取消由合成句柄负责。

[状态职责专项](../../rejected/architecture/2026-12-01-state-ownership-and-duplication.md)将 PCM 共用算法列为条件性候选，继续保留本篇的格式/传输错误与取消边界；[Edge 流式与规则缓存](../architecture/2026-12-09-edge-streaming-and-rules-ipc-cache.md)优化了 `Mp3PcmDecoder` 轮询与快路径并为 Edge 增加流式解码，仍保留本篇对整文件在线 MP3 的格式错误区分。

## Alternatives considered

给所有 IOException 加上“音频格式异常”只需改一处，但会使传输中断也显示为格式错误。记录原始请求、响应和异常详情有助于诊断，代价是暴露正文或凭据；阶段、状态码和测试夹具足以区分本次问题。

## Consequences

Android 真机上的受控坏 MP3 进入格式错误分支，真实音色返回非静音音频。在途取消后没有结果或下一请求。历史服务偶发错误仍缺同次请求的阶段证据。
