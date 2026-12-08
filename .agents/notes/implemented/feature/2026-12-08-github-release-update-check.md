# Agent Note: 手动检查 GitHub 正式版更新

Status: implemented

## Problem

用户希望在应用内直接查看 GitHub 是否有新版本发布，无需每次手动打开网页核对版本号；但应用安装包超过 60 MB（含微软离线原生库），国内网络直连 GitHub 下载容易断流，且应用内下载安装需要额外的未知来源安装权限与完整性校验链路。同时，应用坚持不静默后台联网、不引入新依赖的原则，并需正确处理 `1.aa.bb` 正式版与 `1.aa.bb-beta.N` 测试包的比较关系。

## Decision

### 检查范围、网络与安全边界

- 更新检查由 `AppUpdateChecker`（`app.noveltts.data.update`）承担，**仅在用户手动点击时触发**，不在应用启动或配置刷新时自动发起网络请求。
- 只查询公开仓库 `mrliergou/Noveltts` 的最新正式版接口（`https://api.github.com/repos/mrliergou/Noveltts/releases/latest`），不引入额外依赖，直接复用 `OkHttp` 与 `org.json`。
- 请求强制使用 `https://`、禁用自动重定向（`followRedirects(false)` / `followSslRedirects(false)`），响应体限制在 512 KiB 以内，连接/读取/总超时设为 8 s / 10 s / 12 s；绝不在包内硬编码 GitHub Token。
- 使用 `ETag` / `If-None-Match` 条件请求配合本地缓存（`updateCheckEtag` / `updateCheckBody`，不进入备份白名单）：命中 `304 Not Modified` 时复用缓存并避免消耗 GitHub 匿名 IP 的每小时 60 次限流配额；缓存损坏时在发请求前清空，不发送过期 `If-None-Match`。
- 当 `api.github.com` 返回 `403`（`X-RateLimit-Remaining: 0`）或 `429` 匿名限流时，自动向 `https://github.com/mrliergou/Noveltts/releases/latest` 发送一次禁用自动跳转的 `HEAD` 请求，校验并解析 `Location` 头中的 `.../releases/tag/<tag>` 正式版标签（拒绝预发布标签与非本仓库地址），在共享代理/NAT 出口 IP 下仍可完成准确的版本比对并引导前往发布页。
- 解析阶段严格拒绝 `draft == true`、`prerelease == true` 或带预发布后缀的标签；`html_url` 仅接受 `https://github.com/mrliergou/Noveltts/...`，APK 附件的 `browser_download_url` 仅接受本仓库或 `*.githubusercontent.com` 的 `https://` 地址，并优先挑选含 `arm64-v8a` 的 `.apk`。

### 版本比较与设置界面

- `AppVersion` 按数字段比较 `1.aa.bb`（兼容 `v` 前缀与多位数段，如 `1.2.10 > 1.2.9`），并遵循正式版大于同三段号测试版顺序（`1.2.4 > 1.2.4-beta.2 > 1.2.4-beta.1 > 1.2.3`）。本机测试版高于线上最新正式版时返回 `UpToDate(localAhead = true)`，不误报降级更新。
- 设置页新增 `SettingsDetailPage.ABOUT`（「关于与更新」），位于首页底部「关于」分组，沿用既有统一导航、返回栈与常规界面仅展示 `versionName`（不展示 `versionCode`）的约定。
- 发现新版本后展示版本号、发布日期、APK 名称/体积与更新说明（截断上限 8000 字符），提供「浏览器下载 APK」「打开发布页」「复制链接」；网络超时、离线或限流时显示可读中文提示并提供浏览器打开/复制发布页链接兜底，同时提醒覆盖安装需签名一致并建议提前备份。

## Related decisions

按 检查更新、GitHub、Release、SettingsDetailPage、versionName、关于 检索活跃及 rejected 笔记：

- 遵循[设置层级与返回路径](2026-12-05-settings-navigation-and-back.md)与[日常交互契约](2026-12-05-reading-controls-and-ui-contract.md)，新增的 `SettingsDetailPage.ABOUT` 复用单顶栏与轻量来源返回栈，不改写既有导航规则。
- 遵循[测试包标识与内部编号](../process/2026-12-04-test-build-version-labels.md)的版本命名语义与常规界面隐藏 `versionCode` 约定，本篇不修改构建版本号规则。
- 无被完全取代或过时的活跃笔记。

## Alternatives considered

- **应用内下载 APK 并调起系统安装器（方案 B）**：升级步骤更短，但需新增 `REQUEST_INSTALL_PACKAGES` 权限、`FileProvider`、临时包清理与 SHA-256 校验，且国内直连下载 60+ MB APK 成功率不如外部浏览器或下载器；首版采用跳转浏览器/复制链接，零新增权限。
- **启动时自动静默检查更新**：用户无需手动点击即可获知更新，但会引入非用户触发的外网请求，在离线或 GitHub 不可达环境下增加无效超时；本次明确只做手动触发。
- **同时拉取 `/releases` 列表支持测试版通道**：便于自测包追踪更新，但需要区分渠道开关并可能误导普通用户安装未稳定测试包；本次收敛为仅检查正式版 Release。
- **仅通过 `github.com/.../releases/latest` 302 跳转解析标签而完全不调用 API**：不受 API 限流限制，但无法直接取得更新说明与 APK 附件直链；改用官方 API + `ETag` 缓存为主路径，仅在 API 触发 `403/429` 限流时自动回退到 `HEAD /releases/latest` 读取正式版标签，兼顾完整更新日志与共享 IP 可用性。

## Verification

- `:app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin` 通过；52 套件共 391 项测试中 390 项通过、1 项本机样本评估按配置跳过，0 失败、0 错误，Debug APK 构建成功。
- 新增 `AppUpdateCheckerTest` 5 项与 `UiStateAndNavigationTest` `ABOUT` 返回路径断言，覆盖多位数段与 `-beta.N` 比较、`arm64-v8a` 附件筛选、JSON `null` 字段与草稿/预发布拒绝、HTTPS 与仓库路径白名单、`ETag` 304 缓存与损坏缓存清理、本地测试版领先不误报、403/429 限流回退 `HEAD /releases/latest` 与兜底拒绝预发布/非法跳转、404、重定向拦截、响应超限及超时/断网错误。
- Android 13 真机无障碍实测（零截图）中先在 `1.2.4-beta.1` 复现并修复了 `MainViewModel.loadBaseState()` 漏传 `appVersion` 的问题，再在 `1.2.4-beta.2` 复现了共享出口 IP 首次调用 `api.github.com` 触发 403 限流的现象；补齐 `HEAD /releases/latest` 兜底后，于 `1.2.4-beta.3` 真机实测成功核对线上最新正式版 `v1.2.3` 并展示「当前版本高于线上最新正式版」。浏览器拉起下载、大字号与读屏播报留待用户手动确认。

## Consequences

用户可在设置内手动查看线上最新正式版与更新说明，并通过系统浏览器或复制链接获取安装包，无需额外安装权限，也不产生后台静默外网请求；即使在共享出口 IP 触发 GitHub API 匿名限流时，仍能通过发布页重定向兜底准确核对正式版本号。

代价是仍需借助系统浏览器与系统安装器完成下载安装；限流兜底路径仅能提供版本号与发布页链接，无法内嵌完整 Markdown 日志与 APK 体积；若未来仓库更名，需同步更新硬编码仓库路径。
