#requires -Version 7.4
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Manifest,
    [Parameter(Mandatory)][string]$OutFile,
    [string]$VoicesCsv,
    [ValidateRange(1,2147483647)][int]$Revision
)
$ErrorActionPreference = 'Stop'
$source = Get-Item -LiteralPath $Manifest
if ($source.Length -gt 4MB) { throw '清单超过 4 MiB' }
$pack = Get-Content -LiteralPath $source.FullName -Raw -Encoding utf8 | ConvertFrom-Json -AsHashtable -Depth 16
if ($Revision) { $pack.revision = $Revision }
if ($VoicesCsv) {
    if ((Get-Item -LiteralPath $VoicesCsv).Length -gt 4MB) { throw 'CSV 超过 4 MiB' }
    $pack.voices = @(foreach ($row in (Import-Csv -LiteralPath $VoicesCsv -Encoding utf8)) {
        $voice = [ordered]@{code=$row.code; providerVoiceId=$row.providerVoiceId; name=$row.name; locale=$row.locale}
        $defaults = [ordered]@{}
        foreach ($field in 'rate','pitch','volume') {
            if (-not [string]::IsNullOrWhiteSpace($row.$field)) {
                $defaults[$field] = [double]::Parse($row.$field, [Globalization.CultureInfo]::InvariantCulture)
            }
        }
        if ($defaults.Count) { $voice.defaults = $defaults }
        $voice
    })
}
$json = ConvertTo-Json -InputObject $pack -Depth 16
if (-not (Test-Json -Json $json -SchemaFile (Join-Path $PSScriptRoot 'online-pack.schema.json'))) { throw '清单不符合在线包规范' }
if ($pack.packId -cmatch '^vp-[0-9a-f]{16}$') { throw '此 ID 范围保留给旧语音包' }
$codes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
foreach ($voice in $pack.voices) {
    if ($voice.Contains('styles') -and $pack.provider -cne 'azure-speech') { throw '只有 Azure 包支持风格列表' }
    if ($voice.defaults -and $voice.defaults.Contains('style') -and $voice.styles -cnotcontains $voice.defaults.style) { throw '默认风格须在该发音人列表内' }
    if (-not $codes.Add($voice.code)) { throw "重复音色 code $($voice.code)" }
}
if ($pack.provider -eq 'http-audio') {
    $origin = [Uri]::new($pack.connection.origin, [UriKind]::Absolute)
    $hostLower = $origin.DnsSafeHost.ToLowerInvariant()
    $isLocalOrLan = $hostLower -eq 'localhost' -or $hostLower -eq '::1' -or
        ($hostLower.EndsWith('.local') -and $hostLower.Length -gt 6 -and -not $hostLower.StartsWith('.') -and -not $hostLower.Contains('..'))
    if (-not $isLocalOrLan -and $hostLower -match '^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$') {
        $a = [int]$Matches[1]; $b = [int]$Matches[2]; $c = [int]$Matches[3]; $d = [int]$Matches[4]
        if ($a -le 255 -and $b -le 255 -and $c -le 255 -and $d -le 255) {
            $isLocalOrLan = $a -eq 127 -or $a -eq 10 -or ($a -eq 172 -and $b -ge 16 -and $b -le 31) -or ($a -eq 192 -and $b -eq 168)
        }
    }
    $allowedOrigin = $origin.Scheme -eq 'https' -or ($origin.Scheme -eq 'http' -and $isLocalOrLan)
    if (-not $allowedOrigin -or $origin.UserInfo -or $origin.AbsolutePath -ne '/' -or $origin.Query -or $origin.Fragment) { throw '需要 HTTPS 来源，或本机/局域网 HTTP 来源' }
    $synth = $pack.connection.synthesis
    $fields = if ($synth.method -ceq 'GET') { $synth.query } elseif ($synth.Contains('form')) { $synth.form } else { $synth.json }
    $hasText = @($fields.Values | Where-Object { $_ -is [string] -and $_.Contains('{text}') }).Count -gt 0
    $hasVoice = @($fields.Values | Where-Object { $_ -is [string] -and $_.Contains('{providerVoiceId}') }).Count -gt 0
    if (-not $hasText -or -not $hasVoice) { throw '请求必须包含正文与发音人占位符' }
    foreach ($name in $fields.Keys) {
        if ($name -match '^(authorization|cookie|password|secret|client_secret|api[-_]?key|access[-_]?token|refresh[-_]?token|subscription[-_]?key)$') { throw '凭据由用户在应用内连接，不能写进包' }
    }
}
$bytes = [Text.UTF8Encoding]::new($false).GetBytes($json + [char]10)
if ($bytes.Length -gt 4MB) { throw '导出清单超过 4 MiB' }
$target = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutFile)
$parent = [IO.Path]::GetDirectoryName($target)
if (-not [IO.Directory]::Exists($parent)) { throw '输出目录不存在' }
if ([IO.File]::Exists($target)) { throw '输出文件已存在，请另选文件名' }
$temp = [IO.Path]::Combine($parent, [Guid]::NewGuid().ToString('N') + '.tmp')
try {
    $stream = [IO.File]::Open($temp, [IO.FileMode]::CreateNew)
    try {
        $zip = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Create, $true)
        try {
            $entry = $zip.CreateEntry('online.yaml')
            $entry.LastWriteTime = [DateTimeOffset]::new(2000, 1, 1, 0, 0, 0, [TimeSpan]::Zero)
            $writer = $entry.Open()
            try { $writer.Write($bytes) } finally { $writer.Dispose() }
        } finally { $zip.Dispose() }
    } finally { $stream.Dispose() }
    [IO.File]::Move($temp, $target)
} finally { if ([IO.File]::Exists($temp)) { [IO.File]::Delete($temp) } }
[pscustomobject]@{Path=$target; Provider=$pack.provider; Revision=$pack.revision; Voices=$pack.voices.Count; SHA256=(Get-FileHash -LiteralPath $target).Hash}
