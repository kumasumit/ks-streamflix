<#
 KS StreamFlix DEV build checks on the real Windows laptop, run by KS-Suite's scripts/win-test.mjs run-ui-task (status contract AST-008):
   node scripts/win-test.mjs run-ui-task ks-streamflix/scripts/windows/sf-checks.ps1 'C:\ks-windows-test\sf-1110\status.txt' 1500 highest -- `
     -ServerMsi 'C:\ks-windows-test\sf-1110\<server>.msi' -ClientMsi 'C:\ks-windows-test\sf-1110\<client>.msi'
 Elevated (the server .msi installs per machine). Prints PASS, FAIL or SKIP per check; the last status line is {"runId":..,"result":..}.
 The installed production app "KS StreamFlix Server" is never stopped, changed or removed: it is only observed before and after (version,
 product code, process ids, firewall rules), and the DEV server runs on its own ports (default 18742 and 18743), never the production ports.
 Checks: install of the DEV server .msi (one entry, version), firewall rules of the DEV program, bundled FFmpeg runs, the seeded DEV server
 answers (info: dev, version, TLS server ID, no plain HTTP on the network port), owner and viewer sign-in, libraries (the viewer is never sent
 a folder path, SF-088), the DEV client installs, starts from the DEV pair file and shows a window (pairing is judged from its screenshot), both uninstall completely, and the
 production app is unchanged.
#>
param(
    [Parameter(Mandatory)][string]$ServerMsi,
    [string]$ClientMsi,
    [string]$Seed = 'C:\ks-windows-test\dev-seed.windows.json',
    [string]$Work = 'C:\ks-windows-test\sf-1110',
    [int]$Port = 18742,
    [string]$ExpectVersion = '1.11.0',
    [string]$RunId = 'manual',
    [string]$StatusFile = (Join-Path 'C:\ks-windows-test\sf-1110' 'status.txt')
)
$ErrorActionPreference = 'Stop'
$failed = 0
$lines = New-Object System.Collections.Generic.List[string]
function Log($line) { Write-Host $line; $script:lines.Add([string]$line) }
function Write-Status {
    $result = if ($script:failed -gt 0) { 'FAIL' } else { 'PASS' }
    $final = [ordered]@{ runId = $RunId; result = $result } | ConvertTo-Json -Compress
    $all = @($script:lines) + $final
    $tmp = "$StatusFile.tmp"
    New-Item -ItemType Directory -Force (Split-Path -Parent $StatusFile) | Out-Null
    [IO.File]::WriteAllLines($tmp, [string[]]$all, (New-Object Text.UTF8Encoding($true)))
    Move-Item -LiteralPath $tmp -Destination $StatusFile -Force
}
function Check($name, [scriptblock]$body) {
    try { $ok = & $body; if ($ok -eq $true) { Log "PASS  $name" } else { Log "FAIL  $name  ($ok)"; $script:failed++ } }
    catch { Log "FAIL  $name  ($($_.Exception.Message))"; $script:failed++ }
}
function Skip($name, $why) { Log "SKIP  $name  ($why)" }

$prodExe = 'C:\Program Files\KS StreamFlix Server\KS StreamFlix Server.exe'
function Entries($pattern) {
    @(Get-ItemProperty 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*', 'HKLM:\Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*', 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' -ErrorAction SilentlyContinue |
        Where-Object { $_.DisplayName -like $pattern })
}
function ProdState {
    $e = @(Entries 'KS StreamFlix Server') | Where-Object { $_.DisplayName -eq 'KS StreamFlix Server' } | Select-Object -First 1
    $pids = @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $prodExe } | ForEach-Object { $_.Id } | Sort-Object)
    $fw = @(Get-NetFirewallRule -DisplayName 'KS StreamFlix Server (*' -ErrorAction SilentlyContinue).Count
    "{0}|{1}|{2}|fw{3}" -f $e.DisplayVersion, $e.PSChildName, ($pids -join ','), $fw
}
function Msiexec($verb, $file, $label) {
    $log = Join-Path $Work "$label.log"
    $p = Start-Process msiexec.exe -ArgumentList "$verb `"$file`" /qn /norestart /l*v `"$log`"" -Wait -PassThru
    $p.ExitCode
}
function StopPath($path) {
    Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $path } | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 800
}
function Wait-Until($seconds, [scriptblock]$cond) {
    $end = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $end) { try { if (& $cond) { return $true } } catch {}; Start-Sleep -Milliseconds 700 }
    $false
}
function Json($method, $url, $body, $token) {
    $h = @{}
    if ($token) { $h['Authorization'] = "Bearer $token" }
    if ($body -ne $null) { Invoke-RestMethod -Method $method -Uri $url -Headers $h -ContentType 'application/json' -Body ($body | ConvertTo-Json -Compress) -TimeoutSec 20 }
    else { Invoke-RestMethod -Method $method -Uri $url -Headers $h -TimeoutSec 20 }
}

$serverDevExe = $null; $clientDevExe = $null; $serverInstalled = $false; $clientInstalled = $false
try {
New-Item -ItemType Directory -Force $Work | Out-Null
$ServerMsi = (Resolve-Path $ServerMsi).Path
$before = ProdState
Log "NOTE  production before: $before"
if ($before -notmatch '^\d') { throw 'the production KS StreamFlix Server is not installed on this laptop; nothing to protect, stop and ask' }

# Leftovers of an earlier DEV round
Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.Path -like '*KS StreamFlix*DEV*' } | Stop-Process -Force -ErrorAction SilentlyContinue

Check 'DEV server installs (msiexec exit 0)' {
    $c = Msiexec '/i' $ServerMsi 'server-install'
    if ($c -eq 0 -or $c -eq 3010) { $script:serverInstalled = $true; $true } else { $script:serverInstalled = $true; "msiexec exit $c, see $Work\server-install.log" }
}
Check "exactly one 'KS StreamFlix Server DEV' entry, version $ExpectVersion" {
    $e = @(Entries 'KS StreamFlix Server DEV')
    if ($e.Count -ne 1) { "$($e.Count) entries" } elseif ($e[0].DisplayVersion -ne $ExpectVersion) { "version $($e[0].DisplayVersion)" } else { $true }
}
$serverDevExe = Get-ChildItem -Path $env:ProgramFiles, "$env:LOCALAPPDATA\Programs" -Filter 'KS StreamFlix Server DEV.exe' -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $serverDevExe) { throw 'find the installed KS StreamFlix Server DEV.exe' }
Log "NOTE  DEV server program: $($serverDevExe.FullName)"
Check 'firewall: two inbound Allow rules for the DEV program (TCP and UDP, every profile, local subnet only)' {
    $rules = @(Get-NetFirewallRule -DisplayName 'KS StreamFlix Server DEV (*' -ErrorAction SilentlyContinue)
    if ($rules.Count -ne 2) { return "found $($rules.Count)" }
    foreach ($r in $rules) {
        $addr = ($r | Get-NetFirewallAddressFilter).RemoteAddress
        $app = ($r | Get-NetFirewallApplicationFilter).Program
        if ($r.Direction -ne 'Inbound' -or $r.Action -ne 'Allow' -or $r.Profile -ne 'Any' -or "$addr" -ne 'LocalSubnet') { return "$($r.DisplayName): $($r.Direction) $($r.Action) $($r.Profile) $addr" }
        if ($app -ne $serverDevExe.FullName) { return "$($r.DisplayName) is for $app" }
    }
    $protos = @($rules | Get-NetFirewallPortFilter | ForEach-Object { $_.Protocol } | Sort-Object) -join ','
    if ($protos -ne 'TCP,UDP') { "protocols $protos" } else { $true }
}
Check 'the bundled FFmpeg is installed and runs' {
    $ff = Get-ChildItem -Recurse $serverDevExe.DirectoryName -Filter 'ffmpeg.exe' | Select-Object -First 1
    if (-not $ff) { return 'ffmpeg.exe is missing' }
    $out = & $ff.FullName -hide_banner -version 2>&1
    if ($LASTEXITCODE -ne 0) { "ffmpeg exit $LASTEXITCODE" } elseif (("$($out | Select-Object -First 1)") -notmatch 'ffmpeg') { 'no version line' } else { $true }
}

# ---- The seeded DEV server, loopback only, its own ports ----
$data = Join-Path $Work 'data'
Remove-Item $data -Recurse -Force -ErrorAction SilentlyContinue
$http = $Port + 1
# The computer's own LAN address (the DEV client reads the addresses from the pair file; a server on 127.0.0.1 alone is not reachable by it).
$lan = (Get-NetIPConfiguration | Where-Object { $_.IPv4DefaultGateway } | ForEach-Object { $_.IPv4Address.IPAddress } | Select-Object -First 1)
if (-not $lan) { $lan = '127.0.0.1' }
$base = "http://127.0.0.1:$http/api/v1"
Log "NOTE  starting the DEV server: --headless --seed $Seed --data $data --bind $lan --port $Port"
$srv = Start-Process $serverDevExe.FullName -ArgumentList "--headless --seed `"$Seed`" --data `"$data`" --bind $lan --port $Port" -PassThru
$up = Wait-Until 120 { (Invoke-RestMethod "$base/info" -TimeoutSec 3).version }
Check 'the seeded DEV server answers on its own port' { if ($up) { $true } else { "no answer on $base/info in 120 s" } }
$info = $null
if ($up) { $info = Invoke-RestMethod "$base/info" -TimeoutSec 5 }
Check "info: DEV server, version $ExpectVersion, owner set up by the seed" {
    if (-not $info) { return 'no info' }
    if (-not $info.dev) { return 'dev is false' }
    if ($info.version -notlike "$ExpectVersion*") { return "version $($info.version)" }
    if ($info.setupNeeded) { return 'setupNeeded' }
    $true
}
Check 'the network port speaks TLS (64-hex server ID) and answers no plain HTTP' {
    # curl.exe ships with Windows 11 and speaks TLS 1.3; Windows PowerShell 5.1's web client may not.
    $j = & curl.exe -sk --max-time 10 "https://${lan}:$Port/api/v1/info"
    if ($LASTEXITCODE -ne 0) { return "curl exit $LASTEXITCODE" }
    $tls = $j | ConvertFrom-Json
    if ($tls.serverId -notmatch '^[0-9a-f]{64}$') { return "serverId '$($tls.serverId)'" }
    $plain = & curl.exe -s --max-time 5 "http://${lan}:$Port/api/v1/info"
    if ($LASTEXITCODE -eq 0 -and $plain) { 'plain HTTP answered on the network port' } else { $true }
}
$seedJson = Get-Content $Seed -Raw | ConvertFrom-Json
$ownerTok = $null; $viewerTok = $null; $ownerLibs = $null; $viewerLibs = $null
Check 'the owner signs in and sees the movies, songs and photos libraries with their folders' {
    $script:ownerTok = (Json 'POST' "$base/login" @{ name = $seedJson.owner.name; password = $seedJson.owner.password } $null).token
    # The seed adds its folders after the server starts: give it a minute.
    Wait-Until 60 { @((Json 'GET' "$base/libraries?include=photos&include=songs&include=musicVideos&include=documents" $null $script:ownerTok).libraries | Where-Object { @($_.folders).Count -gt 0 }).Count -ge 3 } | Out-Null
    $script:ownerLibs = @((Json 'GET' "$base/libraries?include=photos&include=songs&include=musicVideos&include=documents" $null $script:ownerTok).libraries)
    $summary = ($ownerLibs | ForEach-Object { "$($_.name)/$($_.kind)/folders=$(@($_.folders).Count)/items=$($_.itemCount)" }) -join '; '
    Log "NOTE  libraries as the owner sees them: $summary"
    foreach ($k in 'movies', 'songs', 'photos') {
        $l = @($ownerLibs | Where-Object { "$($_.kind)" -eq $k -and @($_.folders).Count -gt 0 })
        if ($l.Count -eq 0) { return "no $k library with a folder: $summary" }
    }
    $true
}
Check 'the viewer signs in and is never sent a folder path (SF-088)' {
    $script:viewerTok = (Json 'POST' "$base/login" @{ name = $seedJson.viewer.name; password = $seedJson.viewer.password } $null).token
    $raw = Invoke-WebRequest -UseBasicParsing -Uri "$base/libraries?include=photos&include=songs&include=musicVideos&include=documents" -Headers @{ Authorization = "Bearer $($script:viewerTok)" } -TimeoutSec 20
    if ($raw.Content -match '[A-Za-z]:\\\\|ks-windows-test|aiDevTest') { return 'the answer contains a folder path' }
    $true
}
Check 'the libraries scan: every seeded library with a folder holds its test files' {
    $ok = Wait-Until 90 {
        $libs = @((Json 'GET' "$base/libraries?include=photos&include=songs&include=musicVideos&include=documents" $null $ownerTok).libraries | Where-Object { @($_.folders).Count -gt 0 })
        $libs.Count -ge 3 -and @($libs | Where-Object { [int]$_.itemCount -eq 0 }).Count -eq 0
    }
    if ($ok) { $true } else { 'a library with a folder still has no item after 90 s' }
}
Check 'the browser home page answers' {
    $r = Invoke-WebRequest -UseBasicParsing -Uri "http://127.0.0.1:$http/" -TimeoutSec 10
    if ($r.StatusCode -eq 200 -and $r.Content.Length -gt 200) { $true } else { "status $($r.StatusCode)" }
}

# ---- The DEV client ----
if ($ClientMsi) {
    $ClientMsi = (Resolve-Path $ClientMsi).Path
    Check 'DEV client installs (msiexec exit 0)' {
        $c = Msiexec '/i' $ClientMsi 'client-install'
        $script:clientInstalled = $true
        if ($c -eq 0 -or $c -eq 3010) { $true } else { "msiexec exit $c, see $Work\client-install.log" }
    }
    $e = @(Entries 'KS StreamFlix DEV')
    Check "exactly one 'KS StreamFlix DEV' entry, version $ExpectVersion" {
        if ($e.Count -ne 1) { "$($e.Count) entries" } elseif ($e[0].DisplayVersion -ne $ExpectVersion) { "version $($e[0].DisplayVersion)" } else { $true }
    }
    # The client's folder is named like the app; jpackage puts the launcher next to the runtime folder (per user or per machine).
    $clientDevExe = Get-ChildItem -Path $env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA, "$env:LOCALAPPDATA\Programs" -Directory -Filter 'KS StreamFlix*' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike '*Server*' } | ForEach-Object { Get-ChildItem $_.FullName -Filter '*.exe' -ErrorAction SilentlyContinue } |
        Where-Object { $_.Name -notlike 'unins*' } | Select-Object -First 1
    if ($clientDevExe) { Log "NOTE  DEV client program: $($clientDevExe.FullName)" }
    if ($clientDevExe) {
        $pair = Join-Path $data 'dev-test-server.json'
        $shot = Join-Path $Work 'client.png'
        Remove-Item $shot -ErrorAction SilentlyContinue
        $cp = Start-Process $clientDevExe.FullName -ArgumentList "--dev-pair `"$pair`"" -PassThru
        Check 'the DEV client starts, keeps running and shows a window' {
            # The launcher may hand the window to another process: look for any window of the app by its title.
            $ok = Wait-Until 40 { @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like 'KS StreamFlix*DEV*' }).Count -gt 0 }
            if (-not $ok) { return 'no window titled KS StreamFlix DEV in 40 s' }
            Start-Sleep -Seconds 8
            $w = @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like 'KS StreamFlix*DEV*' })
            if ($w.Count -eq 0) { return 'the client window closed' }
            Log "NOTE  client window title: $($w[0].MainWindowTitle)"
            $true
        }
        Skip 'the DEV client paired by the pair file' 'the server has no JSON list of paired devices; judged from the screenshot'
        Start-Sleep -Seconds 6
        try {
            Add-Type -AssemblyName System.Windows.Forms, System.Drawing
            $b = [Windows.Forms.Screen]::PrimaryScreen.Bounds
            $bmp = New-Object Drawing.Bitmap $b.Width, $b.Height
            [Drawing.Graphics]::FromImage($bmp).CopyFromScreen($b.Location, [Drawing.Point]::Empty, $b.Size)
            $bmp.Save($shot, [Drawing.Imaging.ImageFormat]::Png)
            Log "NOTE  screenshot: $shot"
        } catch { Log "NOTE  no screenshot: $($_.Exception.Message)" }
        StopPath $clientDevExe.FullName
    } else { Check 'the DEV client program is installed' { 'KS StreamFlix DEV.exe not found' } }
} else { Skip 'DEV client' 'no -ClientMsi' }

StopPath $serverDevExe.FullName
Check 'the DEV server stopped' { @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $serverDevExe.FullName }).Count -eq 0 }

if ($ClientMsi) {
    Check 'DEV client uninstalls and leaves no entry' {
        $c = Msiexec '/x' $ClientMsi 'client-uninstall'; $script:clientInstalled = $false
        if ($c -ne 0 -and $c -ne 3010) { return "msiexec exit $c, see $Work\client-uninstall.log" }
        $n = @(Entries 'KS StreamFlix DEV').Count
        if ($n -eq 0) { $true } else { "$n entries left" }
    }
}
Check 'DEV server uninstalls, leaves no entry and removes its firewall rules' {
    $c = Msiexec '/x' $ServerMsi 'server-uninstall'; $script:serverInstalled = $false
    if ($c -ne 0 -and $c -ne 3010) { return "msiexec exit $c, see $Work\server-uninstall.log" }
    $n = @(Entries 'KS StreamFlix Server DEV').Count
    $r = @(Get-NetFirewallRule -DisplayName 'KS StreamFlix Server DEV (*' -ErrorAction SilentlyContinue).Count
    if ($n -eq 0 -and $r -eq 0) { $true } else { "$n entries, $r firewall rules left" }
}
Check 'the production KS StreamFlix Server is unchanged (version, product code, processes, firewall rules)' {
    $after = ProdState
    if ($after -eq $before) { $true } else { "before $before, after $after" }
}
} catch {
    Log "FAIL  script error  ($($_.Exception.Message))"; $failed++
} finally {
    # Whatever happened: stop only the DEV programs by their exact path and remove what this run installed.
    foreach ($x in @($serverDevExe, $clientDevExe)) { if ($x) { StopPath $x.FullName } }
    if ($clientInstalled -and $ClientMsi) { Msiexec '/x' $ClientMsi 'client-cleanup' | Out-Null }
    if ($serverInstalled) { Msiexec '/x' $ServerMsi 'server-cleanup' | Out-Null }
    Log "NOTE  production at the end: $(ProdState)"
    Write-Status
}
if ($failed -gt 0) { exit 1 } else { exit 0 }
