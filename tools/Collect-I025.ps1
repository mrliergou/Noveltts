#requires -Version 7.4
<#
.SYNOPSIS
Save a read-only I-025 snapshot, or follow logcat and trigger snapshots on the PC.
.EXAMPLE
.\tools\Collect-I025.ps1 -Mode Watch -Label game -DurationSeconds 3600
.EXAMPLE
.\tools\Collect-I025.ps1 -Mode Snapshot -Label last-042
#>
[CmdletBinding()]
param(
    [ValidateSet('Watch','Snapshot')][string]$Mode = 'Snapshot',
    [ValidatePattern('^[a-zA-Z0-9-]{1,48}\z')][string]$Label = 'manual',
    [string]$Serial,
    [string]$AdbPath,
    [ValidatePattern('^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+\z')]
    [string]$ReaderPackage = 'com.legado.app.release',
    [ValidateRange(1,65535)][int]$Port = 8888,
    [ValidateRange(1,7200)][int]$DurationSeconds = 3600,
    [ValidateRange(1,2048)][int]$MaxLogMiB = 512,
    [ValidateRange(1,30)][int]$MaxSnapshots = 8,
    [ValidateRange(1,300)][int]$CooldownSeconds = 10,
    [switch]$SampleQueues,
    [Parameter(DontShow)][ValidatePattern('^i025-[a-zA-Z0-9-]+([\\/]i025-[a-zA-Z0-9-]+)?\z')][string]$ParentSession
)
$ErrorActionPreference = 'Stop'
$packages = [ordered]@{ noveltts = 'app.noveltts'; reader = $ReaderPackage }
if (-not $AdbPath) {
    $adb = Get-Command adb -CommandType Application -ErrorAction SilentlyContinue
    $AdbPath = if ($adb) { $adb.Source } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' }
}
$AdbPath = (Get-Command $AdbPath -CommandType Application -ErrorAction Stop).Source
$devices = & $AdbPath devices
if ($LASTEXITCODE -ne 0) { throw 'adb devices failed.' }
$connected = @(foreach ($line in $devices) { if ($line -match '^(\S+)\s+device\s*$') { $Matches[1] } })
if (-not $Serial) {
    if ($connected.Count -ne 1) { throw 'Exactly one authorized device required. Use -Serial to select one.' }
    $Serial = $connected[0]
}
if ($Serial -cnotin $connected) { throw 'Specified device is absent or unauthorized.' }

$root = Join-Path (Split-Path $PSScriptRoot -Parent) '.tmp'
if (-not (Test-Path -LiteralPath $root)) { [void][IO.Directory]::CreateDirectory($root) }
foreach ($part in @('') + ($ParentSession -split '[\\/]')) {
    $root = Join-Path $root $part
    if ((Get-Item -LiteralPath $root -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Evidence directories must not be links.'
    }
}
$session = 'i025-{0}-{1}-{2}-{3}' -f (Get-Date -Format 'yyyyMMdd-HHmmssfff'), $Mode, $Label, [guid]::NewGuid().ToString('N').Substring(0,8)
$directory = Join-Path $root $session
New-Item -ItemType Directory -Path $directory | Out-Null
$manifestPath = Join-Path $directory 'verification.json'
$manifest = [ordered]@{
    mode = $Mode; label = $Label; device = $Serial; port = $Port; packages = $packages
    startedAt = (Get-Date).ToString('o'); state = 'running'
    targets = [ordered]@{}; records = [Collections.Generic.List[object]]::new()
    limitation = 'Private raw data. Read failures and empty matches are not proof of absence. USB may affect the result.'
}

function Write-I025Manifest {
    $json = ConvertTo-Json -InputObject $manifest -Depth 10
    [IO.File]::WriteAllText("$manifestPath.new", $json)
    [IO.File]::Move("$manifestPath.new", $manifestPath, $true)
}

function Get-I025FileInfo([string]$Path) {
    return [ordered]@{ path = [IO.Path]::GetFileName($Path); bytes = (Get-Item -LiteralPath $Path).Length
        sha256 = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash }
}

function Save-I025Command([string]$Name, [string[]]$Arguments, [switch]$Live) {
    $process = [Diagnostics.Process]::new()
    $info = $process.StartInfo
    $info.FileName = $AdbPath
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $info.RedirectStandardError = $true
    foreach ($arg in @('-s', $Serial) + $Arguments) { $info.ArgumentList.Add($arg) }
    $outPath = Join-Path $directory "$Name.txt"
    $errPath = Join-Path $directory "$Name.stderr.txt"
    $record = [ordered]@{ name = $Name; arguments = $Arguments; startedAt = (Get-Date).ToString('o'); status = 'failed' }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $started = $false
    $outCopy = $errCopy = $null
    $outputFile = [IO.File]::Open($outPath, 'CreateNew', 'Write', 'Read')
    $errorFile = [IO.File]::Open($errPath, 'CreateNew', 'Write', 'Read')
    try {
        $started = $process.Start()
        if (-not $started) { throw "Failed to start adb for $Name" }
        $errCopy = $process.StandardError.BaseStream.CopyToAsync($errorFile)
        if ($Live) {
            $record.status = Read-I025Stream $process.StandardOutput.BaseStream $outputFile $clock
        } else {
            $outCopy = $process.StandardOutput.BaseStream.CopyToAsync($outputFile)
            if (-not $process.WaitForExit(5000)) { $record.status = 'timeout' }
            elseif ($process.ExitCode -eq 0) { $record.status = 'ok' }
        }
    } finally {
        try {
            if ($started) {
                if (-not $process.HasExited) { $process.Kill($true) }
                $process.WaitForExit()
                $record.exitCode = $process.ExitCode
            }
            foreach ($copy in @($outCopy,$errCopy)) { if ($copy) { $null = $copy.GetAwaiter().GetResult() } }
        } finally {
            $outputFile.Dispose()
            $errorFile.Dispose()
            $process.Dispose()
        }
        $record.elapsedMs = $clock.ElapsedMilliseconds
        $record.finishedAt = (Get-Date).ToString('o')
        $record.stdout = Get-I025FileInfo $outPath
        $record.stderr = Get-I025FileInfo $errPath
        # Some ROM services print denial text with exit code zero.
        if ($record.status -eq 'ok') {
            $head = @(Get-Content -LiteralPath $outPath,$errPath -TotalCount 4) -join [Environment]::NewLine
            if ($head -match "(?im)^(?:.*permission deni(?:ed|al)|.*operation not permitted|can't find service|Exception occurred while dumping:|.*not found$|.*no such file or directory)") {
                $record.status = 'unavailable'
            } elseif ($record.stdout.bytes -eq 0) { $record.status = 'empty' }
        }
        $manifest.records.Add($record)
        Write-I025Manifest
    }
    return $record.status
}

function Save-I025Shell([string]$Name, [string[]]$Command) {
    $status = Save-I025Command $Name (@('shell','-T') + $Command)
    if ($status -eq 'ok') { return [IO.File]::ReadAllText((Join-Path $directory "$Name.txt")) }
}

function Save-I025Sockets {
    $result = [ordered]@{ source = 'unavailable'; rows = @() }
    foreach ($tool in 'ss','netstat') {
        $dump = Save-I025Shell $tool @($tool,'-tan')
        if ($dump -match '(?im)Recv-Q\s+Send-Q') {
            $result.source = $tool
            $result.rows = @($dump -split '\r?\n' -match ":$Port(?=\s|$)")
            break
        }
    }
    if ($result.source -eq 'unavailable') {
        $hex = '{0:X4}' -f $Port
        foreach ($file in 'tcp','tcp6') {
            $dump = Save-I025Shell $file @('cat',"/proc/net/$file")
            if ($dump -match 'local_address') {
                $result.source = 'proc'
                $result.rows += @($dump -split '\r?\n' -match "(?i)^\s*\d+:\s+(?:\w+:\w+\s+)?\w+:$hex\s+")
            }
        }
    }
    $manifest.sockets = $result
}

function Save-I025Targets {
    foreach ($role in $packages.Keys) {
        $package = $packages[$role]
        $target = [ordered]@{ pid = $null; uid = $null; groups = @() }
        $manifest.targets[$role] = $target
        $pidText = Save-I025Shell "$role-pid" @('pidof',$package)
        if ($pidText -match '^\s*(\d+)\s*$') {
            $target.pid = $Matches[1]
            $status = Save-I025Shell "$role-status" @('cat',"/proc/$($target.pid)/status")
            if ($status -match '(?m)^Uid:\s+(\d+)') { $target.uid = $Matches[1] }
        }
        if (-not $target.uid) {
            $listing = Save-I025Shell "$role-package" @('cmd','package','list','packages','-U',$package)
            if ($listing -match "(?m)^package:$([regex]::Escape($package))\s+uid:(\d+)\s*$") { $target.uid = $Matches[1] }
        }
    }
}

function Save-I025Groups([switch]$LeafOnly) {
    $mounts = Save-I025Shell 'mountinfo' @('cat','/proc/self/mountinfo')
    foreach ($role in $packages.Keys) {
        $target = $manifest.targets[$role]
        if (-not $target.pid) { continue }
        $group = Save-I025Shell "$role-cgroup" @('cat',"/proc/$($target.pid)/cgroup")
        if ($group -notmatch '(?m)^0::(/[a-zA-Z0-9_./-]*)\s*$') { continue }
        $path = $Matches[1]
        if ($path -match '(^|/)\.\.(/|$)') { continue }
        foreach ($line in ($mounts -split '\r?\n')) {
            if ($line -notmatch '^\S+ \S+ \S+ (/[a-zA-Z0-9_./-]*) (/[a-zA-Z0-9_./-]*) .* - cgroup2 ') { continue }
            $base = $Matches[1].TrimEnd('/')
            $mount = $Matches[2].TrimEnd('/')
            if (-not $mount -or $mount -match '(^|/)\.\.(/|$)') { continue }
            if ($path -ne $base -and -not $path.StartsWith("$base/")) { continue }
            $current = $mount + $path.Substring($base.Length).TrimEnd('/')
            for ($depth = 0; $depth -lt 8; $depth++) {
                $state = [ordered]@{ path = $current; frozen = $null; requested = $null }
                $events = Save-I025Shell "$role-$depth-events" @('cat',"$current/cgroup.events")
                if ($events -match '(?m)^frozen ([01])\s*$') { $state.frozen = [int]$Matches[1] }
                $flag = Save-I025Shell "$role-$depth-freeze" @('cat',"$current/cgroup.freeze")
                if ($flag -match '^\s*([01])\s*$') { $state.requested = [int]$Matches[1] }
                $target.groups += $state
                if ($LeafOnly -or $current -eq $mount) { break }
                $current = $current.Substring(0,$current.LastIndexOf('/'))
            }
            break
        }
    }
}

function Start-I025QueueSamples([string]$Path, $Stop) {
    # A single read-only shell round trip brackets both process flags and the socket table.
    $commands = @('date +%s.%N')
    foreach ($role in $packages.Keys) {
        $target = $manifest.targets[$role]
        $commands += "echo $role", "pidof $($packages[$role])"
        if ($target.groups.Count) {
            $group = $target.groups[0].path
            if ($group -match "^/[a-zA-Z0-9_./-]+/pid_$($target.pid)$") { $commands += "cat $group/cgroup.events" }
        }
    }
    $command = ($commands + @('echo sockets','netstat -tane','date +%s.%N')) -join '; '
    $manifest.queueCommand = $command
    $pids = @{ noveltts = $manifest.targets.noveltts.pid; reader = $manifest.targets.reader.pid }
    Start-ThreadJob -ArgumentList $Path,$Stop,$AdbPath,$Serial,$command,$pids,$Port,$DurationSeconds -ScriptBlock {
        param($outputPath,$signal,$exe,$device,$query,$initial,$portNumber,$seconds)
        $ErrorActionPreference = 'Stop'
        $clock = [Diagnostics.Stopwatch]::StartNew()
        $count = $gaps = 0
        while (-not $signal.IsSet -and $clock.Elapsed.TotalSeconds -lt $seconds) {
            $sample = [ordered]@{ recordedAt = (Get-Date).ToString('o'); status = 'partial'; rows = @() }
            $process = [Diagnostics.Process]::new()
            $info = $process.StartInfo
            $info.FileName = $exe
            $info.UseShellExecute = $false
            $info.CreateNoWindow = $true
            $info.RedirectStandardOutput = $info.RedirectStandardError = $true
            foreach ($arg in '-s',$device,'shell','-T',$query) { $info.ArgumentList.Add($arg) }
            try {
                $null = $process.Start()
                $stdout = $process.StandardOutput.ReadToEndAsync()
                $stderr = $process.StandardError.ReadToEndAsync()
                if (-not $process.WaitForExit(3000)) {
                    $sample.status = 'timeout'
                    $process.Kill($true)
                    $process.WaitForExit()
                }
                $sample.exitCode = $process.ExitCode
                $sample.stderr = $stderr.GetAwaiter().GetResult().Trim()
                $lines = $stdout.GetAwaiter().GetResult().Trim() -split '\r?\n'
            } finally { $process.Dispose() }
            if ($lines[0] -match '^\d{10}\.\d+$') { $sample.start = $lines[0] }
            if ($lines[-1] -match '^\d{10}\.\d+$') { $sample.end = $lines[-1] }
            # Never reuse a previous process's frozen flag following a restart.
            $section = ''
            foreach ($line in $lines) {
                if ($line -in 'noveltts','reader','sockets') { $section = $line; continue }
                if ($section -in 'noveltts','reader') {
                    if ($line -match '^\d+$') { $sample["$($section)Pid"] = $line }
                    if ($line -match '^frozen ([01])$' -and $initial[$section] -and $sample["$($section)Pid"] -eq $initial[$section]) {
                        $sample["$($section)Frozen"] = [int]$Matches[1]
                    }
                } elseif ($section -eq 'sockets') {
                    if ($line -match 'Recv-Q\s+Send-Q.*\bUser\b') { $sample.header = $line }
                    if ($line -match '^\s*tcp6?\s' -and $line -match ":$portNumber(?=\s|$)") {
                        if ($sample.rows.Count -lt 32) { $sample.rows += $line } else { $sample.truncated = $true }
                    }
                }
            }
            if ($sample.status -ne 'timeout' -and $sample.exitCode -eq 0 -and -not $sample.stderr -and
                $sample.start -and $sample.end -and $sample.header -and -not $sample.truncated -and
                $null -ne $sample.novelttsFrozen -and $null -ne $sample.readerFrozen) { $sample.status = 'ok' }
            if ($sample.status -ne 'ok') { $gaps++ }
            Add-Content -LiteralPath $outputPath -Value (ConvertTo-Json -InputObject $sample -Compress) -Encoding utf8
            $count++
            if ($signal.Wait(2000)) { break }
        }
        return @{ count = $count; partial = $gaps }
    }
}

function Save-I025Policy {
    # Record the last observed update separately from the kernel's current frozen flag.
    $status = Save-I025Command 'oem-log' @('logcat','-b','all','-d','-v','threadtime','-s','OplusHansManager:V','OAppNetControlService:V','OplusGameSpaceManager:V')
    if ($status -eq 'ok') {
        foreach ($line in [IO.File]::ReadLines((Join-Path $directory 'oem-log.txt'))) {
            if ($line -notmatch '^(\d\d-\d\d\s+[\d:.]+).*OAppNetControlService\s*:.*Hans update:\s*\[(\d+)=(true|false)\]') { continue }
            $stamp,$uid,$value = $Matches[1],$Matches[2],$Matches[3]
            foreach ($target in $manifest.targets.Values) {
                if ($uid -ne $target.uid) { continue }
                $listed = $null
                if ($line -match 'blackList:\s*\[([\d,\s]*)\]') { $listed = $uid -in ($Matches[1] -split ',\s*') }
                $target.lastHansUpdate = @{ deviceTime = $stamp; enabled = ($value -eq 'true'); listed = $listed }
            }
        }
    }
    $null = Save-I025Shell 'netpolicy' @('dumpsys','netpolicy')
    $null = Save-I025Shell 'game' @('dumpsys','game')
    $services = Save-I025Shell 'service-list' @('dumpsys','-l')
    $vendor = @($services -split '\r?\n' | ForEach-Object { $_.Trim() } |
        Where-Object { $_ -match '^(?:oplus[._-]?)?(?:o?appnetcontrol|hans|gamespace)(?:manager|service)?$' })
    foreach ($service in $vendor) {
        $null = Save-I025Shell "oem-$service" @('dumpsys',$service)
    }
}

function Save-I025Snapshot {
    # Read the volatile kernel state before the slower service dumps.
    Save-I025Sockets
    Save-I025Targets
    Save-I025Groups
    $null = Save-I025Shell 'threads' @('ps','-A','-T','-o','USER,PID,TID,PPID,STAT,WCHAN,NAME')
    Save-I025Policy
    foreach ($role in $packages.Keys) {
        $null = Save-I025Shell "$role-services" @('dumpsys','activity','services',$packages[$role])
    }
    $null = Save-I025Shell 'activities' @('dumpsys','activity','activities')
    foreach ($service in 'power','audio','media.audio_flinger') {
        $null = Save-I025Shell $service @('dumpsys',$service)
    }
    $null = Save-I025Shell 'processes' @('dumpsys','activity','processes')
    $null = Save-I025Shell 'battery-history' @('dumpsys','batterystats','--history')
    foreach ($role in $packages.Keys) {
        $null = Save-I025Shell "$role-exit" @('dumpsys','activity','exit-info',$packages[$role])
    }
}

function Start-I025Snapshot([string]$Kind, [int]$LineNumber, [string]$Stamp, [long]$ElapsedMs) {
    # Coalesce paired Hans freeze/network events, never cooldown a connection error behind a freeze.
    $event = [ordered]@{ receivedAt = (Get-Date).ToString('o'); deviceTime = $Stamp; line = $LineNumber; kind = $Kind }
    $reserve = $MaxSnapshots -gt 1 -and $Kind -ne 'connection' -and -not $lastCapture.ContainsKey('connection')
    if ($lastCapture.ContainsKey($Kind) -and ($ElapsedMs - $lastCapture[$Kind]) -lt 1000 * $CooldownSeconds) {
        $event.action = 'cooldown'
    } elseif ($jobs.Count -ge $MaxSnapshots) {
        $event.action = 'limit'
    } elseif ($reserve -and $jobs.Count -eq $MaxSnapshots - 1) {
        $event.action = 'reserved'
    } elseif (@($jobs | Where-Object { $_.job.State -in 'Running','NotStarted' }).Count -ge (2 - [int]$reserve)) {
        $event.action = 'busy'
    } else {
        $event.action = 'snapshot'
        $event.label = 'auto-{0:D2}-{1}' -f ($jobs.Count + 1),$Kind
        $parameters = @{
            Mode = 'Snapshot'; Label = $event.label; Serial = $Serial; AdbPath = $AdbPath
            Port = $Port; ReaderPackage = $ReaderPackage
            ParentSession = if ($ParentSession) { Join-Path $ParentSession $session } else { $session }
        }
        $job = Start-ThreadJob -ArgumentList $PSCommandPath,$parameters -ScriptBlock {
            param($scriptPath,$options)
            & $scriptPath @options
        }
        $jobs.Add(@{ job = $job; label = $event.label })
        $lastCapture[$Kind] = $ElapsedMs
        Write-Host "[$Stamp] $Kind -> $($event.label)"
    }
    $manifest.eventCount++
    Add-Content -LiteralPath $eventPath -Value (ConvertTo-Json -InputObject $event -Compress) -Encoding utf8
}

function Read-I025Stream($InputStream, $OutputStream, $Clock) {
    $apps = ($packages.Values | ForEach-Object { [regex]::Escape($_) }) -join '|'
    $appPattern = "(?<![\w.])(?:$apps)(?![\w.])"
    $uids = @($manifest.targets.Values | ForEach-Object { if ($_.uid) { $_.uid } })
    $netPattern = "OAppNetControlService\s*:.*Hans update:\s*\[($($uids -join '|'))=(true|false)\]"
    $loopback = "(?:127\.0\.0\.1|localhost|\[::1\])(?:\D{1,24})$Port(?!\d)"
    $failure = 'SocketTimeoutException|ConnectException|ECONNREFUSED|ETIMEDOUT|failed to connect|connect timed out'
    $buffer = [byte[]]::new(65536)
    $carry = ''
    $number = 0
    $remaining = [long]$MaxLogMiB * 1MB
    $stopFile = Join-Path $directory 'STOP'
    $nextCheck = 0
    while ($Clock.Elapsed.TotalSeconds -lt $DurationSeconds) {
        if ($Clock.ElapsedMilliseconds -ge $nextCheck) {
            if ([IO.File]::Exists($stopFile)) { return 'user-stop' }
            $nextCheck = $Clock.ElapsedMilliseconds + 500
        }
        $read = $InputStream.ReadAsync($buffer,0,[int][Math]::Min([long]$buffer.Length,$remaining))
        while (-not $read.Wait(100)) {
            if ($Clock.Elapsed.TotalSeconds -ge $DurationSeconds) { return 'duration-complete' }
            if ([IO.File]::Exists($stopFile)) { return 'user-stop' }
        }
        $count = $read.GetAwaiter().GetResult()
        if ($count -eq 0) { return 'stream-ended-early' }
        $OutputStream.Write($buffer,0,$count)
        $remaining -= $count
        # Match ASCII identifiers only. Preserve the original bytes and join split lines across reads.
        $lines = ($carry + [Text.Encoding]::ASCII.GetString($buffer,0,$count)) -split '\n'
        $carry = $lines[-1]
        if ($carry.Length -gt 65536) { $carry = $carry.Substring($carry.Length - 65536) }
        for ($i = 0; $i -lt $lines.Length - 1; $i++) {
            $number++
            $line = $lines[$i]
            if ($line -notmatch 'OplusHansManager|OAppNetControlService|am_(?:kill|proc_died|crash|anr)|127\.0\.0\.1|localhost|\[::1\]') { continue }
            if ($line -match 'OplusHansManager\s*:\s*(unfreeze|freeze)\s+uid:\s*\d+\s+' -and $line -match $appPattern) {
                $kind = if ($line -match '\bunfreeze\b') { 'release' } else { 'restrict' }
            } elseif ($uids.Count -and $line -match $netPattern) {
                $kind = if ($Matches[2] -eq 'true') { 'restrict' } else { 'release' }
            } elseif ($line -match $loopback -and $line -match $failure) {
                $kind = 'connection'
            } elseif ($line -match '\bam_(kill|proc_died|crash|anr)\b' -and $line -match $appPattern) {
                $kind = 'process'
            } else { continue }
            $stamp = if ($line -match '^(\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+)') { $Matches[1] } else { $null }
            Start-I025Snapshot $kind $number $stamp $Clock.ElapsedMilliseconds
        }
        if ($remaining -eq 0) { return 'size-limit' }
    }
    return 'duration-complete'
}

function Watch-I025Events([string]$StartTime) {
    if ($StartTime -notmatch '^\d{10}\.\d{1,9}$') { throw 'Device time unavailable. Refusing to trigger on historical logcat entries.' }
    Save-I025Targets
    if ($SampleQueues) { Save-I025Groups -LeafOnly }
    $jobs = [Collections.Generic.List[object]]::new()
    $lastCapture = @{}
    $eventPath = Join-Path $directory 'events.jsonl'
    [IO.File]::WriteAllText($eventPath,'')
    $manifest.eventCount = 0
    $manifest.limits = @{ seconds = $DurationSeconds; logMiB = $MaxLogMiB; snapshots = $MaxSnapshots; cooldownSeconds = $CooldownSeconds }
    $manifest.snapshots = @()
    Write-I025Manifest
    Write-Host "Watching for up to $DurationSeconds seconds. Keep the phone in the original foreground app."
    Write-Host "To finish early from a second PowerShell window: New-Item -ItemType File -Path '$(($directory -replace "'","''"))\STOP'"
    if ($SampleQueues) {
        $queuePath = Join-Path $directory 'queues.jsonl'
        [IO.File]::WriteAllText($queuePath,'')
        $stopSamples = [Threading.ManualResetEventSlim]::new()
        $queueJob = Start-I025QueueSamples $queuePath $stopSamples
        Write-I025Manifest
    }
    try {
        $manifest.stopReason = Save-I025Command 'logcat-live' @('logcat','-b','all','-v','threadtime','-T',$StartTime) -Live
    } finally {
        if ($SampleQueues) {
            $stopSamples.Set()
            try {
                $manifest.queueSamples = Receive-Job -Job $queueJob -Wait -ErrorAction Stop
            } catch {
                $manifest.queueSamples = @{ count = 0; error = $_.Exception.Message }
                Write-Warning "Queue sampling failed. $($_.Exception.Message)"
            } finally {
                Remove-Job -Job $queueJob -Force
                $stopSamples.Dispose()
                $manifest.queues = Get-I025FileInfo $queuePath
            }
        }
        $manifest.events = Get-I025FileInfo $eventPath
        foreach ($item in $jobs) {
            $capture = [ordered]@{ label = $item.label; state = 'failed' }
            try {
                $result = Receive-Job -Job $item.job -Wait -ErrorAction Stop
                $capture.path = [IO.Path]::GetRelativePath($directory,$result)
                $capture.state = (Get-Content -LiteralPath $result -Raw | ConvertFrom-Json).state
                $capture.sha256 = (Get-FileHash -LiteralPath $result).Hash
            } catch {
                $capture.error = $_.Exception.Message
                Write-Warning "Snapshot $($item.label) failed. $($capture.error)"
            } finally {
                Remove-Job -Job $item.job -Force
                $manifest.snapshots += $capture
                Write-I025Manifest
            }
        }
    }
    if ($manifest.stopReason -eq 'stream-ended-early') { throw 'Logcat closed early. Check the saved stderr and USB connection.' }
    if ($manifest.stopReason -eq 'size-limit') { Write-Warning 'Logcat size limit reached.' }
}

Write-Host "Evidence directory: $directory"
Write-I025Manifest
try {
    $phoneTime = Save-I025Shell 'device-start' @('date','+%s.%N')
    if ($Mode -eq 'Watch') {
        Watch-I025Events ([string]$phoneTime).Trim()
    } else {
        Save-I025Snapshot
    }
    $null = Save-I025Shell 'device-end' @('date','+%s.%N')
    $gaps = @($manifest.records | Where-Object status -notin 'ok','duration-complete','user-stop')
    $incomplete = @($manifest.targets.Values | Where-Object { -not $_.uid -or -not $_.pid })
    if ($Mode -eq 'Snapshot') {
        $incomplete += @($manifest.targets.Values | Where-Object { -not $_.groups.Count -or $null -eq $_.groups[0].frozen })
        if ($manifest.sockets.source -eq 'unavailable') { $incomplete += 'sockets' }
    } else {
        $incomplete += @($manifest.snapshots | Where-Object state -ne 'complete')
        if ($SampleQueues -and (-not $manifest.queueSamples.count -or $manifest.queueSamples.partial)) { $incomplete += 'queues' }
    }
    $manifest.state = if ($gaps.Count -or $incomplete.Count) { 'partial' } else { 'complete' }
} finally {
    if ($manifest.state -eq 'running') { $manifest.state = 'interrupted' }
    $manifest.finishedAt = (Get-Date).ToString('o')
    Write-I025Manifest
}
Write-Host "Capture $($manifest.state). Review verification.json for restrictions and missing evidence."
Write-Output $manifestPath
