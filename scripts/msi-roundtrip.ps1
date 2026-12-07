<#
.SYNOPSIS
  Installs an .msi silently and uninstalls it again, with the installer's own log, and fails loudly (SF-061).
.DESCRIPTION
  The server .msi of 1.8.0 and 1.8.1 could not be uninstalled (error 2762 on a custom action, msiexec 1603) and CI said
  only "exit 1". This prints the lines of the installer log that explain a failure. Used by CI for the production and
  the DEV .msi. Run on Windows, elevated.
#>
param([Parameter(Mandatory)][string]$Msi, [string]$Name = 'KS StreamFlix*', [switch]$UninstallOnly)
$ErrorActionPreference = 'Stop'
$logs = Join-Path $env:RUNNER_TEMP 'msi-roundtrip'
if (-not $env:RUNNER_TEMP) { $logs = Join-Path $env:TEMP 'msi-roundtrip' }
New-Item -ItemType Directory -Force $logs | Out-Null
$base = [IO.Path]::GetFileNameWithoutExtension($Msi)

function Run-Msiexec($verb, $log) {
    $p = Start-Process msiexec -ArgumentList $verb, "`"$Msi`"", '/qn', '/norestart', '/l*v', "`"$log`"" -Wait -PassThru
    if ($p.ExitCode -ne 0 -and $p.ExitCode -ne 3010) {
        Write-Host "msiexec $verb $base ended with $($p.ExitCode). The lines that explain it:"
        Select-String -Path $log -Pattern 'Return value 3', 'Error 27', 'Error 1', 'returned actual error', 'unexpected error' | Select-Object -First 20 | ForEach-Object { Write-Host "  $($_.Line.Trim())" }
        Write-Host "Full log: $log (uploaded by the job)"
        exit 1
    }
}

if (-not $UninstallOnly) { Run-Msiexec '/i' (Join-Path $logs "$base-install.log") }
Run-Msiexec '/x' (Join-Path $logs "$base-uninstall.log")

$left = @(Get-NetFirewallRule -DisplayName $Name -ErrorAction SilentlyContinue)
if ($left.Count -ne 0) { Write-Error "${base}: uninstalling left $($left.Count) firewall rule(s)"; exit 1 }
$entry = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*' -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like $Name }
if ($entry) { Write-Error "${base}: Windows still lists $($entry.DisplayName) after the uninstall"; exit 1 }
Write-Host "${base}: installed and uninstalled, firewall rules gone, nothing left in the program list"
exit 0
