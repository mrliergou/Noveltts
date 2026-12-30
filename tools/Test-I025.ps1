#requires -Version 7.4
# Windows-only integration tests. All commands, including "devices", go to the local fake.
$ErrorActionPreference = 'Stop'
$collector = (Get-Command (Join-Path $PSScriptRoot 'Collect-I025.ps1')).Source
$testRoot = Join-Path (Split-Path $PSScriptRoot -Parent) ('.tmp\i025-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testRoot | Out-Null
$source = Join-Path $testRoot 'FakeAdb.cs'
$fake = Join-Path $testRoot 'FakeAdb.exe'
@'
using System;
using System.IO;
using System.Threading;
class FakeAdb {
    static void Log(string text) {
        Console.WriteLine("12-29 09:10:11.123  102 103 I " + text);
        Console.Out.Flush();
    }
    static int Main(string[] args) {
        var command = string.Join(" ",args);
        var mode = Environment.GetEnvironmentVariable("I025_MOCK");
        var root = AppDomain.CurrentDomain.BaseDirectory;
        File.WriteAllText(Path.Combine(root, Guid.NewGuid().ToString("N") + ".cmd.txt"),command);
        if (command == "devices") {
            Console.WriteLine("List of devices attached\nBLOCKED\tunauthorized");
            if (mode != "empty") Console.WriteLine("SIM_A\tdevice");
            if (mode == "multi") Console.WriteLine("SIM_B\tdevice");
            return 0;
        }
        if (!command.StartsWith("-s SIM_A ")) return 1;
        var cmd = command.Substring(9);
        if (cmd.StartsWith("logcat ") && cmd.Contains(" -T ")) {
            if (!cmd.EndsWith("-T 1798506611.123456789")) return 2;
            if (mode == "drop") { Console.Error.WriteLine("offline"); return 1; }
            if (mode == "finish") {
                var folder = Directory.GetDirectories(root, "*-Watch-finish-*")[0];
                File.WriteAllText(Path.Combine(folder, "STOP"),"");
            }
            if (mode == "volume") {
                for (int i=0; i<300; i++) Console.WriteLine(new string('x',4096));
            } else if (mode == "events") {
                Log("OplusHansManager : freeze uid: 55555 app.noveltts.other pids: [34]");
                Log("OAppNetControlService: Hans update:[55555=true][0|0] blackList:[12345]");
                Log("Reader: failed to connect to /127.0.0.1:8888");
                Log("OplusHansManager : freeze uid: 12345 app.noveltts pids: [410] scene: |gameMinSystem|");
                Log("OAppNetControlService: Hans update:[12345=true][0|0] blackList:[12345]");
                Log("OplusHansManager : unfreeze uid: 12345 app.noveltts pids: [410]");
                Console.Write("12-29 09:10:12.100  54 55 E Reader: java.net.SocketTimeoutException: failed to connect to /127.0.");
                Console.Out.Flush(); Thread.Sleep(120);
                Console.WriteLine("0.1 (port 9876) after 15000ms");
                Log("Reader: failed to connect to /127.0.0.1:9876");
                Log("OAppNetControlService: Hans update:[22456=false][0|0] blackList:[]");
                Log("am_proc_died: [0,548,org.test.reader,0]");
            }
            while(true) { Thread.Sleep(100); }
        }
        if (cmd.StartsWith("logcat ")) {
            Log("OAppNetControlService: Hans update:[12345=false][0|0] blackList:[]");
            Log("OAppNetControlService: Hans update:[12345=true][0|0] blackList:[55555, 12345]");
            Log("OAppNetControlService: Hans update:[22456=false][0|0] blackList:[122456, 12345]");
            return 0;
        }
        if (!cmd.StartsWith("shell -T ")) return 3;
        cmd = cmd.Substring(9);
        if (cmd == "date +%s.%N") Console.WriteLine(mode == "badclock" ? "bad" : "1798506611.123456789");
        else if (cmd == "pidof app.noveltts") Console.WriteLine("410");
        else if (cmd == "pidof org.test.reader") {
            if (mode == "missing") return 1;
            Console.WriteLine("548");
        }
        else if (cmd.StartsWith("cmd package list")) Console.WriteLine("package:org.test.reader uid:22456");
        else if (cmd == "cat /proc/410/status") Console.WriteLine("Uid:\t12345 12345 12345 12345");
        else if (cmd == "cat /proc/548/status") Console.WriteLine("Uid:\t22456 22456 22456 22456");
        else if (cmd == "cat /proc/self/mountinfo") Console.WriteLine("1 0 0:1 / /sys/fs/cgroup rw - cgroup2 cgroup rw");
        else if (cmd == "cat /proc/410/cgroup") Console.WriteLine("0::/uid_12345/pid_410");
        else if (cmd == "cat /proc/548/cgroup") Console.WriteLine("0::/uid_22456/pid_548");
        else if (cmd.EndsWith("cgroup.events")) Console.WriteLine("populated 1\nfrozen " + (cmd.Contains("pid_410") ? "1" : "0"));
        else if (cmd.EndsWith("cgroup.freeze")) Console.WriteLine(cmd.Contains("pid_410") ? "1" : "0");
        else if (cmd == "ss -tan") {
            if (mode == "fallback" || mode == "missing") { Console.Error.WriteLine("Permission denied"); return 1; }
            Console.WriteLine("State Recv-Q Send-Q Local Peer\nLISTEN 2 50 [::]:9876 *:*\nSYN-SENT 0 1 127.0.0.1:41366 127.0.0.1:9876\nESTAB 0 0 127.0.0.1:98760 *:*");
        } else if (cmd == "netstat -tan") {
            if (mode == "missing") { Console.WriteLine("Permission denied"); return 0; }
            Console.WriteLine("Proto Recv-Q Send-Q Local Foreign State\ntcp 0 0 127.0.0.1:9876 0.0.0.0:* LISTEN");
        } else if (cmd == "cat /proc/net/tcp") Console.WriteLine("sl local_address rem_address st\n  1: 0100007F:2694 00000000:0000 0A");
        else if (cmd == "cat /proc/net/tcp6") { Console.WriteLine("Permission denied"); return 0; }
        else if (cmd == "dumpsys -l") Console.WriteLine("Currently running services:\n  OAppNetControlService\n  unrelated\n  malformed; echo bad");
        else if (cmd == "dumpsys game" && mode == "fallback") Console.WriteLine("Can't find service: game");
        else if (cmd == "dumpsys power" && mode == "missing") Thread.Sleep(10000);
        else Console.WriteLine("ok");
        return 0;
    }
}
'@ | Set-Content -LiteralPath $source -Encoding utf8
$compiler = (Get-Command (Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe')).Source
& $compiler /nologo /target:exe "/out:$fake" $source
if ($LASTEXITCODE -ne 0) { throw 'Fake ADB compilation failed.' }

$checks = [Collections.Generic.List[string]]::new()
function Confirm-I025([bool]$Success,[string]$Description) {
    if (-not $Success) { throw "Assertion failed: $Description" }
    $checks.Add($Description)
}
function Read-I025Result([string]$Path) {
    $data = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
    $folder = Split-Path $Path -Parent
    $files = @(foreach ($entry in $data.records) { $entry.stdout; $entry.stderr })
    if ($data.events) { $files += $data.events }
    foreach ($file in $files) {
        $item = Get-Item -LiteralPath (Join-Path $folder $file.path)
        if ($item.Length -ne $file.bytes -or (Get-FileHash -LiteralPath $item.FullName).Hash -ne $file.sha256) {
            throw "Evidence verification failed: $($item.FullName)"
        }
    }
    $checks.Add("$($data.label) $($files.Count) hashes and sizes")
    return $data
}
$options = @{ AdbPath = $fake; Port = 9876; ReaderPackage = 'org.test.reader'; ParentSession = (Split-Path $testRoot -Leaf) }
$previous = $env:I025_MOCK
try {
    foreach ($scenario in 'empty','multi','unauthorized') {
        $env:I025_MOCK = $scenario
        $serial = if ($scenario -eq 'unauthorized') { 'BLOCKED' } else { '' }
        $reason = ''
        try { & $collector @options -Serial $serial }
        catch { $reason = $_.Exception.Message }
        Confirm-I025 ($reason -match 'Exactly one authorized|absent or unauthorized') "reject $scenario"
    }
    Confirm-I025 (@(Get-ChildItem -LiteralPath $testRoot -Directory).Count -eq 0) 'no misleading session'
    $env:I025_MOCK = 'multi'
    $manual = Read-I025Result (& $collector @options -Serial SIM_A -Label manual)
    Confirm-I025 ($manual.state -eq 'complete' -and $manual.device -eq 'SIM_A') 'explicit serial'
    Confirm-I025 ($manual.targets.noveltts.uid -eq '12345' -and $manual.targets.reader.uid -eq '22456') 'both UIDs'
    Confirm-I025 ($manual.targets.noveltts.groups.Count -eq 3 -and $manual.targets.reader.groups.Count -eq 3) 'both hierarchies'
    Confirm-I025 ($manual.targets.noveltts.groups[0].frozen -eq 1 -and $manual.targets.reader.groups[0].frozen -eq 0) 'different frozen flags'
    Confirm-I025 ($manual.sockets.rows.Count -eq 2 -and $manual.sockets.rows[1] -match 'SYN-SENT') 'exact local and remote port'
    Confirm-I025 ($manual.targets.noveltts.lastHansUpdate.listed -eq $true -and $manual.targets.reader.lastHansUpdate.listed -eq $false) 'latest Hans list by exact UID'
    foreach ($name in 'threads','reader-services','noveltts-services','game','netpolicy','oem-log','oem-OAppNetControlService','activities','reader-exit','noveltts-exit') {
        Confirm-I025 ($name -in $manual.records.name) "snapshot includes $name"
    }
    $env:I025_MOCK = 'events'
    $watchPath = & $collector @options -Mode Watch -Label events -DurationSeconds 2 -MaxSnapshots 2
    $watch = Read-I025Result $watchPath
    $folder = Split-Path $watchPath -Parent
    $events = @(Get-Content -LiteralPath (Join-Path $folder 'events.jsonl') | ConvertFrom-Json)
    Confirm-I025 ($watch.stopReason -eq 'duration-complete' -and $watch.state -eq 'complete') 'bounded recording'
    Confirm-I025 ($watch.eventCount -eq 7 -and ($events.kind -join ',') -eq 'restrict,restrict,release,connection,connection,release,process') 'target filtering, split lines, UID-only change'
    Confirm-I025 (($events.action -join ',') -eq 'snapshot,cooldown,reserved,snapshot,cooldown,limit,limit') 'reserve one error slot, separate cooldown and cap'
    Confirm-I025 ($watch.snapshots.Count -eq 2) 'two automatic snapshots'
    foreach ($capture in $watch.snapshots) {
        $path = Join-Path $folder $capture.path
        $child = Read-I025Result $path
        Confirm-I025 ((Get-FileHash -LiteralPath $path).Hash -eq $capture.sha256 -and $child.port -eq 9876 -and $child.targets.reader.pid -eq '548') 'linked automatic snapshot'
    }
    $env:I025_MOCK = 'fallback'
    $fallback = Read-I025Result (& $collector @options -Label fallback)
    Confirm-I025 ($fallback.state -eq 'partial' -and $fallback.sockets.source -eq 'netstat') 'ss failure falls back'
    Confirm-I025 (($fallback.records | Where-Object name -eq 'game').status -eq 'unavailable') 'zero exit service failure'
    $env:I025_MOCK = 'missing'
    $partial = Read-I025Result (& $collector @options -Label missing)
    Confirm-I025 ($partial.targets.reader.uid -eq '22456' -and -not $partial.targets.reader.pid -and -not $partial.targets.reader.groups.Count) 'missing process remains unknown'
    Confirm-I025 ($partial.sockets.source -eq 'proc' -and $partial.sockets.rows.Count -eq 1) 'proc fallback and hex port'
    Confirm-I025 (($partial.records | Where-Object name -eq 'tcp6').status -eq 'unavailable') 'zero exit permission denial'
    Confirm-I025 (($partial.records | Where-Object name -eq 'power').status -eq 'timeout') 'command timeout preserved'
    $env:I025_MOCK = 'volume'
    $volume = Read-I025Result (& $collector @options -Mode Watch -Label volume -DurationSeconds 5 -MaxLogMiB 1)
    Confirm-I025 ($volume.stopReason -eq 'size-limit' -and ($volume.records | Where-Object name -eq 'logcat-live').stdout.bytes -eq 1MB) 'log bytes bounded'
    $env:I025_MOCK = 'silent'
    $silent = Read-I025Result (& $collector @options -Mode Watch -Label silent -DurationSeconds 1 -MaxLogMiB 2048)
    Confirm-I025 ($silent.stopReason -eq 'duration-complete' -and $silent.eventCount -eq 0 -and -not $silent.snapshots.Count) 'silent pipe bounded at 2 GiB setting'
    $env:I025_MOCK = 'finish'
    $finish = Read-I025Result (& $collector @options -Mode Watch -Label finish -DurationSeconds 5)
    Confirm-I025 ($finish.stopReason -eq 'user-stop' -and $finish.state -eq 'complete') 'stop on PC without touching phone'
    foreach ($scenario in 'drop','badclock') {
        $env:I025_MOCK = $scenario
        $reason = ''
        try { & $collector @options -Mode Watch -Label $scenario -DurationSeconds 2 }
        catch { $reason = $_.Exception.Message }
        Confirm-I025 ($reason -match 'Logcat closed early|Device time unavailable') "reject $scenario"
        $failed = Get-ChildItem -LiteralPath $testRoot -Directory -Filter "*-$scenario-*"
        $interrupted = Read-I025Result (Join-Path $failed.FullName 'verification.json')
        Confirm-I025 ($interrupted.state -eq 'interrupted') "preserve $scenario evidence"
    }
    $commands = @(Get-ChildItem -LiteralPath $testRoot -Filter '*.cmd.txt' | ForEach-Object { Get-Content -LiteralPath $_.FullName })
    $unexpected = @($commands -notmatch '^(devices$|-s SIM_A (logcat -b all (-d |\-v )|shell -T (cat /|date \+|pidof |cmd package list packages -U |ss -tan$|netstat -tan$|ps -A |dumpsys )))')
    Confirm-I025 ($unexpected.Count -eq 0 -and -not ($commands -match 'run-as|am start|force-stop|settings put|logcat -c|install|kill-server|curl|wget|/tts|/health|unrelated|malformed')) 'only read-only calls'
    $summary = [ordered]@{ checksPassed = $checks.Count; checks = $checks; commands = $commands.Count; device = 'simulated only' }
    $summary | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $testRoot 'verification.json') -Encoding utf8
    Write-Output "PASS $($checks.Count) checks, $($commands.Count) fake adb calls. $testRoot"
} finally {
    $env:I025_MOCK = $previous
}
