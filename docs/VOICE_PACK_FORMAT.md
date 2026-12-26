# 语音包格式

语音包是 NovelTTS 的一种音色来源，不含应用账号；语音包只**声明**音色，真正合成的是应用内的后端。MiMo 使用独立的「在线服务」配置与内置预设，不需要导入 ZIP，见[在线服务说明](ONLINE_SERVICES.md)。本格式的双 YAML 与 `online.yaml` 导入器尚不接入 MiMo，不能只修改 engineCode 生成可用 MiMo 包。

## 支持的后端

| `engineCode` | 后端 | 能否合成 |
| --- | --- | --- |
| `edgetts` | Edge Read Aloud（在线） | 可以，需要联网 |
| `mstrans`、`clipchamp` | 路由至 Edge Read Aloud（在线） | 可直接导入原版双 YAML 包，按微软短名交由 Edge 后端合成；不执行包内 `extendUI` 风格脚本，个别 Edge 端点不支持的旧短名可在包内批测或隐藏 |
| `http_aispeech` | 思必驰内置接口（在线） | 支持原版双 YAML 与 `online.yaml`，始终绑定内置安全连接、不执行包内 URL 模板；原包 56 个发音人中有 55 个在 Android 上返回非静音 PCM，佚佚 `anonyg` 在该次测试中返回 400 |
| `azure-speech` | Azure Speech REST（在线） | 已接入区域密钥、目录和合成（原版双 YAML 默认 `eastasia`，`online.yaml` 可配区域），需用目标资源验收 |
| `http-audio` | 用户指定声明式 HTTP(S) 服务（在线） | 公网强制 HTTPS，本机与私有局域网允许 HTTP；支持 `GET query`、`POST json`、`POST form` 与内联占位符模板 |
| `microsoft` | 微软 Embedded Speech（离线） | 可以，需要包内带 `microsoft/<voiceCode>` 模型目录，并提供包内 `license.txt` 或全局许可证 |
| `bdotts` | 百度短文本在线合成 | 支持原版双 YAML 与 `online.yaml`，原版包按映射表或 `param`/`code` 首位数字自动提取 `per`；需连接自己的百度语音合成资源与对应音库权限 |
| `huoshan` | 火山翻译在线 TTS（MultiTTS 原版 `huoshan` 在线包） | 支持原版双 YAML 与 `online.yaml`，绑定内置 `https://translate.volcengine.com/crx/tts/v1/` 匿名接口、不执行包内模板；返回 Base64 WAV 或 MP3 由应用统一解码重采样到 24 kHz 单声道 PCM16；语速本地变速不变调，音量本地处理，音调由服务固定 |
| `xfpeiyin`、`bdetts` 等 | — | 不支持合成；可在包详情看到声明，但音色不会注册给系统 |

## 原版双 YAML 语音包（推荐）

NovelTTS 直接支持原版 MultiTTS 的双 YAML 语音包。ZIP 根目录结构：

```
pack.zip
├── config.yaml                 # 引擎代码 → 音色列表
├── engines.yaml                # 引擎元数据
├── license.txt                 # （可选）包级离线许可证兜底
└── microsoft/                  # （可选）微软离线模型目录
    ├── license.txt             # （可选）引擎级离线许可证
    └── <voiceCode>/
        └── license.txt         # （可选）单音色离线许可证（最高优先级）
```

### config.yaml

按引擎代码分组，每个引擎下是音色数组：

```yaml
edgetts:
  - code: zh-CN-XiaoxiaoNeural
    name: 晓晓
    locale: zh-CN
    gender: 2
    type: 1
    speed: 1.0
    pitch: 1.0
    volume: 1.0
    desc: 普通话女声
microsoft:
  - code: zh-CN-YunxiNeural
    name: 云希
    locale: zh-CN
    type: 0
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `code` | 否 | 引擎内的音色标识；缺省取 `param`，再缺省为 `voice-<序号>` |
| `param` | 否 | 传给引擎的参数；Edge 下就是音色短名 |
| `name` | 否 | 显示名，缺省用 `code` |
| `locale` | 否 | 缺省按 `code` 推断，再缺省 `zh-CN` |
| `gender` | 否 | `1` 男，`2` 女，其他不标注 |
| `type` | 否 | `1` 视为在线；已接入的在线引擎（`edgetts`、`mstrans`、`clipchamp`、`http_aispeech`、`bdotts`、`azure-speech`、`huoshan`）下的音色一律视为在线 |
| `speed` / `pitch` / `volume` | 否 | 该音色的默认倍率，缺省 `1.0` |
| `desc` / `note` / `avatar` | 否 | 描述、备注、头像，仅用于展示 |

### engines.yaml

```yaml
engines:
  - code: edgetts
    name: Edge 在线语音
    type: inner
    note: 非官方接口
  - code: microsoft
    name: 微软离线语音
    type: inner
    note: 需要许可证
```

`type` 仅用于展示；原版 `url/header/param/extendUI` 等脚本或扩展字段不执行。解析前会先剥离 `!!org.nobody.multitts...` 等 Java 类型标签，再用 SnakeYAML `SafeConstructor` 解析为普通集合，不加载任何外部类。

同一个原版双 YAML 语音包允许声明多个引擎；应用按引擎独立判定是否支持并分别解析内置连接与账号状态，未支持引擎的音色会被跳过而不影响同包内已支持引擎的正常注册与朗读。

### 离线许可证自动读取顺序

对于 `microsoft` 离线音色，应用按就近优先级查找非空 UTF-8 许可证文件（上限 64 KB，拒绝越界路径）：

1. `microsoft/<voiceCode>/license.txt`（单音色独立许可证）
2. `microsoft/license.txt`（包内微软引擎共用许可证）
3. `license.txt`（语音包根目录许可证）
4. 应用「设置 → 合成与网络 → 微软离线语音许可证」（Android Keystore 加密保存的全局兜底许可证，兼容不含 `license.txt` 的原版离线包）

任一层提供有效许可证且模型目录完整时，音色即标为可用；包内 `license.txt` 按需实时读取，不写入日志，也不随应用备份导出。

### 包 ID 与音色名

```
packId   = "vp-" + sha256(config.yaml + 0x00 + engines.yaml) 的前 16 位
音色系统名 = "noveltts:" + packId + ":" + engineCode + ":" + voiceCode
```

`packId` 只由两个 YAML 的内容决定：同一个包重复导入得到相同的 ID，确认后覆盖升级；其他应用里保存的音色选择不会因为重装而失效。

安装时还会计算整个 ZIP 的 SHA-256 作为内容版本，参与音频缓存键。YAML 不变而模型更新时，音色名不变，旧缓存会失效。直接改动已安装的模型目录不会触发新的内容版本，更新请走重新导入。

NovelTTS 统一生成并精确匹配 `noveltts:` 音色名，不把旧 `multitts:` 前缀视为别名；旧应用引用保留为缺失提示供用户重选。

## 在线目录

「语音包」页可以填写目录地址并刷新。目录是 JSON，两种写法都支持：

```json
{ "packs": [ { "id": "demo", "name": "示例", "url": "https://example.com/demo.zip" } ] }
```

或者直接是数组 `[ { ... } ]`。

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 包标识；不合法的条目会被忽略 |
| `url` | 是 | ZIP 直链，仅支持 HTTP(S) |
| `name` / `version` / `author` / `description` | 否 | 展示用 |
| `sha256` | 否 | 提供时校验下载内容，不匹配则拒绝安装 |
| `sizeBytes` | 否 | 服务器不返回 `Content-Length` 时用于显示进度 |
| `voiceCount` | 否 | 列表展示用 |

目录每次刷新都全量拉取。目录作者可为每个修订填写 ZIP 的完整 SHA-256（64 位十六进制）。与本地已安装 ZIP 摘要相同的条目显示「已安装」，包括从本地文件导入或换用镜像地址的包。仅条目 ID 与实装 ID 相同，或 URL 与安装来源相同时，界面显示「核对更新」。同名不用于判断。

## 安装流程与限制

安装器先写临时目录，校验空间和哈希，解压并读取清单。遇到已安装的同 ID 包，会显示新旧版本以及引用它的全局角色数、各书人物总数、书籍声音池数、已存阅读方案数与当前默认音色设置数。同一对象有多个音色命中只计一个对象，旁白、对白、系统三个默认设置分别计数。库读取失败时，对应数量显示「未知」。确认后才备份旧目录并替换，取消或超时保留旧包，替换失败时尝试下文的恢复流程。

| 项目 | 上限 |
| --- | --- |
| ZIP 大小（导入或下载） | 1 GB |
| 解压后总大小 | 1.5 GB |
| 解压条目数 | 5000 |
| 单份 YAML / JSON 清单、在线目录 | 4 MB |
| 包内 `license.txt` | 64 KB |
| JSON 嵌套深度 | 16 层 |
| 可用空间 | 不少于包体的 3 倍 |

其他约束：

- 拒绝含 `..`、绝对路径或解压后越界的条目。`__MACOSX` 和 `.DS_Store` 不落盘，但仍计入解压上限。
- 微软音色的模型目录必须位于包自身的 `microsoft` 目录内，越界的路径视为不可用。
- JSON 清单不接受单引号、注释等非标准写法。
- JSON 文件可带一个起始 BOM，不能在内容中夹入或重复 BOM。YAML 根节点必须是映射，同一引擎内不能出现重复音色 code。
- 下载的大小在读取过程中逐步检查，不依赖服务器给出的 `Content-Length`。

安装提交、删除与扫描共用锁。启动时只清理工具生成的临时目录；目标包缺失且只有一份可解析备份时恢复，有正常目标时清理旧备份，损坏或多份备份保留并提示检查。回滚失败会明确报错，不能保证在文件系统损坏时自动恢复。

## 通过外部链接安装

其他应用或 adb 可以请求安装语音包或设置在线目录：

```powershell
# 请求安装 ZIP 直链
adb shell am start -n app.noveltts/.MainActivity --es packUrl "https://example.com/pack.zip"

# 请求设置在线目录并刷新
adb shell am start -n app.noveltts/.MainActivity --es catalog "https://example.com/catalog.json"

# 直接打开语音包页
adb shell am start -n app.noveltts/.MainActivity --es open voicepacks
```

安装和目录请求都会先在应用内弹出确认框，用户确认后才下载或修改设置；取消则什么都不做。

## 已知限制

- 没有发布者签名校验。`sha256` 只能发现传输损坏和简单篡改，不能证明来源，请只安装可信来源的语音包。
- 应用允许明文 HTTP，以便使用局域网或自建服务；公网分发请使用 HTTPS 并提供 `sha256`。
- 微软离线包需随包提供 `microsoft/<voiceCode>` 模型目录，并在包内放置 `license.txt` 或在设置中配置全局许可证；缺少模型或许可证的音色不会暴露给系统 TTS。
- 删除语音包后，引用它的角色和阅读方案不会被自动删除；应用会提示音色不可用并回落，重新安装同 ID 的包即可恢复。

## 在线语音包制作

ZIP 根目录只放 `online.yaml`。可以使用 YAML 或 JSON 语法。包声明发音人，每个片段由所选音色的提供商合成，一章内可以混用。以下流程适用于含在线包功能的开发版本。

### 从示例做第一个包

1. 复制最接近的清单。思必驰示例含零八和芳芳，Edge 示例含普通话及地区音色，Azure 示例预设 `eastasia`。自建服务示例中的域名、路径和发音人 ID 需要替换。[示例目录](../examples/online)
2. 给自己的包选择固定的 `packId`。每行发音人的 `code` 也固定，`providerVoiceId` 填服务识别的真实 ID。中文大陆、香港和台湾可以分别写 `zh-CN`、`zh-HK`、`zh-TW`。只知道是中文时写 `zh`，语言未知时写 `und`。名称可以随时修订。
3. 在项目根目录用 PowerShell 7.4 或以上执行下列命令。第一条生成可导入的包，第二条演示用 UTF-8 CSV 批量替换音色及默认倍率。输出目录须已存在。工具校验清单并输出 ZIP 的 SHA-256，同名文件会提示另选文件名。[制包工具](../tools/New-OnlineVoicePack.ps1) · [清单校验规范](../tools/online-pack.schema.json) · [CSV 示例](../examples/online/voices.csv)

```powershell
.\tools\New-OnlineVoicePack.ps1 -Manifest .\examples\online\aispeech-zh.json -OutFile (Join-Path $env:TEMP '我的思必驰-r1.zip')
.\tools\New-OnlineVoicePack.ps1 -Manifest .\examples\online\azure-zh.json -VoicesCsv .\examples\online\voices.csv -Revision 2 -OutFile (Join-Path $env:TEMP '我的Azure-r2.zip')
```

4. 在手机「语音包 → 导入本地 zip」选择输出。包卡显示声明数、后端已接入数和当前可尝试数。打开「浏览音色 → 配置别名、启停和默认倍率」，用「试听当前参数」比较同一句话。需要账号的包从「在线服务与制包」连接自己的密钥、令牌或设备码账号。
5. 服务提供发音人目录时，进入「在线服务与制包 → 获取发音人目录」，按名称、语言或 ID 搜索并勾选新增项。已存在的 code 和包默认倍率保留，本次目录缺席的条目保留供核对。思必驰示例使用静态清单，新增发音人时将服务 ID、名称和语言写入 CSV，再递增 revision。
6. 可勾选「把已保存的音色倍率和风格写入新版包」再导出。应用递增 revision，通过系统文件选择器保存 ZIP。重新导入并确认更新，已有角色引用同一音色 ID；凭据、个人别名、收藏、停用以及试听正文均留在本机。需要正式移除失效音色时，在作者清单中删除该行并递增 revision，原角色绑定保留供恢复。

### 字段与身份

| 字段 | 填写规则 |
| --- | --- |
| `schemaVersion`、`revision` | 格式版本为 1，包修订为正整数。新内容使用更高修订，可重复安装完全相同的 ZIP。 |
| `packId`、`provider`、`voices[].code` | 构成 `noveltts:<packId>:<provider>:<code>`。packId 和 code 最长 64 个 ASCII 字符，首位为字母或数字，后续还可用 `._-`。同包 code 唯一。旧原版包的 `vp-<16位小写十六进制>` 范围保留。 |
| `providerVoiceId`、`name`、`locale` | 服务 ID、显示名、BCP 47 语言。稳定 code 可与服务 ID 不同。 |
| `defaults` | `rate` 为 0.25–4，`pitch` 为 0.25–2，`volume` 为 0–1，缺省均为 1。沿用全局、音色与角色倍率。思必驰映射到已实现的语速区间 0.5–2，音调由服务固定。 |
| `styles`、`defaults.style` | Azure 音色可以列出服务返回的风格，默认值须在本音色列表内。应用支持试听、逐音色覆盖和导出。 |
| `provider` 与 `connection` | `edgetts`、`http_aispeech`、`bdotts`、`huoshan` 使用内置连接；`huoshan` 的 `providerVoiceId` 填原版音色代码（如 `tts.other.BV050_streaming`）。`azure-speech` 可填写 `connection.region`，应与 Speech 资源区域一致。`http-audio` 使用下面的声明式连接。 |

更新包的提供商、服务来源、授权方式或设备码客户端配置变化时使用新的 packId，分别绑定凭据。ZIP 直链目录仍返回可安装的包； `connection.catalog` 返回同一语音服务的发音人列表。

### 迁移旧在线包的发音人

1. 从原清单导出引擎、code、名称、语言、合成参数和默认倍率。保留原始行，另列目标服务 ID、目录来源及核对结果。旧包的显示名可能是别名，多条记录也可能使用同一服务 ID。缺少语言时填 `und`。
2. 对照目标服务公布的音色表或账号目录。只有编号吻合、名称冲突的行留待试听；同一个品牌下的不同服务也分别核对账号权益、语言和风格。确认目标基础音色后，可按服务 ID 去重，导出本页制包工具使用的 CSV。
3. 核对服务如何接收正文和凭据、如何返回音频。符合下节声明式 HTTP(S) 契约的服务（含 `GET query`、`POST json`、`POST form`、内联占位符模板及本机/局域网 HTTP）可以直接用 `http-audio`。签名、WebSocket、任务轮询或 JSON 中的 Base64 音频仍需要专用后端，或由作者有权使用的网关完成协议转换。
4. 从旧双清单迁移到新在线格式时，用独立的 `packId` 试制，保留原包及既有角色绑定。将目标服务 ID 写入 `providerVoiceId`；对倍率和风格逐项核实，目标服务未核实时使用新包默认值并在制作记录注明。先核对清单读回，再用同一句话比较实际发音人、调参和停止重播，最后按下文顺序核对三个入口。

### 接一个新的声明式 HTTP(S) 服务

```yaml
connection:
  origin: https://speech.example.org
  auth: none
  catalog:
    path: /voices
    items: voices
    fields: { id: id, name: name, locale: locale }
  synthesis:
    method: POST
    path: /synthesize
    json: { text: "{text}", speaker: "{providerVoiceId}", rate: "{rate}", pitch: "{pitch}" }
    response: { format: wav }
```

- 先用服务方公布的接口、账号和短句取得真实音频及代表性发音人 ID。`GET` 使用 `query`，`POST` 可二选一使用 `json` 或 `form`（`application/x-www-form-urlencoded`），三者互斥。字段值支持独占占位符（JSON 下 `{rate}`/`{pitch}`/`{volume}` 保留原生数字类型）或带固定前后缀的内联模板（如 `"zh-{providerVoiceId}"`、`"say:{text}"`），所有字段合计须包含 `{text}` 与 `{providerVoiceId}`，未知或未闭合花括号会被拒绝。未映射的音量在本地处理，未映射的语速或音调由服务固定。
- 公网主机强制使用 `https://`；仅回环与私有局域网主机（`localhost`、`::1`、`127.0.0.0/8`、`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`、`*.local`）允许明文 `http://`，运行时复验来源且禁止协议降级。
- 返回体直接给 PCM16 RIFF/WAV（单或双声道，8–192 kHz）或 MP3。应用将音频归一化为 24 kHz 单声道 PCM16。需要 WebSocket、签名、SDK、排队轮询或二次下载的服务应实现专用适配器，再登记 provider。
- 目录可省略，作者可维护静态清单或 CSV。若响应直接为数组，`items` 留空；对象中嵌套的数组和字段可用点分路径。刷新通过服务签发的同一账号读取。重名通过服务 ID 区分，重复服务 ID、缺字段和非法语言会拒绝本次刷新。
- 原版思必驰清单按 `http_aispeech` 引擎代码直接识别并始终绑定内置连接（不求值包内 URL 模板），保留原音色 ID。Android 实测原包 56 项分别发送同一句中文，55 项得到可解码、非静音且指纹互异的音频，佚佚 `anonyg` 当次返回 400，零八遇 429 后补测恢复。制作可用清单时记录日期、服务 ID、结果与参数，遇限流暂停并单列复验。其他旧引擎分别核对服务接口与权限。

### 账号与登录

| 授权方式 | 作者与使用者操作 |
| --- | --- |
| `none` | 服务明确接受匿名合成时使用。 |
| Azure Speech 资源密钥 | 填写资源所在区域，在包的「在线服务与制包」页绑定资源密钥。目录和 SSML 请求发往该区域的 Speech 服务。站点会员、微软翻译、Clipchamp 音色与 Azure 资源权益需各自核实。[Speech REST 文档](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/rest-text-to-speech) |
| `bearer` | 用户为指定包和来源填写个人访问令牌，过期后在应用内更换。 |
| `device-code` | 服务必须开放同来源的设备授权、令牌端点和验证页，作者使用已登记的公开客户端 ID、scope 和路径。用户从包卡启动登录、打开服务方验证页、核对设备码并完成验证。应用轮询授权状态；服务提供刷新令牌时合并同一账号的刷新，合成收到 401 最多刷新并重试一次。[设备授权协议](https://www.rfc-editor.org/rfc/rfc8628) |

```yaml
# 放在 http-audio 的 connection 内，替换为服务实际配置
auth: device-code
device:
  devicePath: /oauth/device
  tokenPath: /oauth/token
  clientId: your-registered-public-client
  scope: speech
```

凭据经 Android Keystore 加密，按包、服务来源和认证方式保存，与离线许可证及导出备份分开。登录合成不读写持久音频缓存。401、403 和 429 分别提示认证、访问权限和限流。认证或音色被拒后可更换凭据或明确重新检查权限；系统 TTS 和 HTTP 在后台报告错误，交互式连接由前台发起。设备码以外的交互登录须由具体提供商另行接入。

### 阅读前测试音色

从包卡进入「浏览音色」列表，按需要筛选，再点「阅读前测试音色」。每个已启用且已接入的在线音色会实际合成同一句短文一次。默认等前一次请求完成后再等 3 秒，可选 1 秒、3 秒、10 秒，也可输入 1–120 秒。这个间隔只用于测试。按「停止测试」或关闭对话框可以中断当前请求和后续队列。在线服务可能按测试请求计费。

- 返回可解码的非静音 PCM，记为可用。固定请求遭拒或只得到静音，标记该音色本次不可用，阅读时跳过。可以点「复测失败音色」恢复。手动停用的音色不参与测试。
- 遇到限流、账号失效、网络超时或服务响应格式异常，暂停队列并显示原因，尚未请求的音色保留原状态。结果按本次应用运行、包修订和账号区分，原角色绑定及用户的启停设置继续保留。

### 百度短文本合成

使用 `provider: bdotts`，按字符串填入官方发音人编号，例如度小美的 `"0"`、阿龙的 `"4114"`。示例含这两个候选，可以用同一制包命令传入自己的 CSV。原版双 YAML 的 `bdotts` 包按引擎直接识别并保留原 ID：先匹配既有发音人映射表，再依次从 `param` 首个逗号前或 `code` 首个下划线前提取数字 `per`（常见原版包 72 条声明全部可解析），仅无法提取合法数字的条目显示「发音人映射待核对」。[百度示例](../examples/online/baidu-zh.json) · [官方音色目录](https://cloud.baidu.com/doc/SPEECH/s/Rluv3uq3d)

新格式包在「在线服务与制包」连接凭据，原版包使用「连接百度语音账号」。可填写自己的 Access Token，也可用已开通语音合成的应用 API Key 和 Secret Key 向百度换取令牌。应用只保存经 Keystore 加密的令牌。到期时在包卡重新连接。不同音库可能需要分别开通。502 可能来自令牌或音库额度，批测会暂停并提示核对。[百度短文本接口](https://cloud.baidu.com/doc/SPEECH/s/mlbxh7xie) · [服务错误码](https://cloud.baidu.com/doc/SPEECH/s/Zlbxew2qk)

### 每次交付的验证顺序

先用制包工具校验并重新读回 ZIP，再用同一句短文核对服务实际发音人、格式、时长及可听差异。验证高低倍率、取消重播、超时、限流、账号切换和无权限音色。保留地域、音色、日期、版本及脱敏结果。最后在同一 APK 上核对包导入更新、应用试听与朗读、系统 TTS、HTTP 以及角色混用。应用显示的「本次运行已成功合成」绑定当前包修订和账号。
