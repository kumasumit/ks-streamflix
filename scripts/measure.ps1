# The Windows counterpart of measure.sh "process" (specs/benchmarks.md). Reads process figures only.
#   .\measure.ps1 -Pattern "KS StreamFlix" -Seconds 3600 -Label sf-idle
param([Parameter(Mandatory)][string]$Pattern, [Parameter(Mandatory)][int]$Seconds, [Parameter(Mandatory)][string]$Label)
$cores = [Environment]::ProcessorCount
$cpu = @(); $mem = @(); $before = $null; $at = $null
$end = (Get-Date).AddSeconds($Seconds)
while ((Get-Date) -lt $end) {
    $found = @(Get-Process | Where-Object { $_.ProcessName -like "*$Pattern*" })
    $used = ($found | Measure-Object -Property CPU -Sum).Sum
    $now = Get-Date
    # CPU as a share of one core, as ps reports it on macOS.
    if ($null -ne $before -and $found.Count -gt 0) {
        $cpu += [Math]::Max(0, ($used - $before) / ($now - $at).TotalSeconds * 100)
        $mem += ($found | Measure-Object -Property WorkingSet64 -Sum).Sum / 1MB
    }
    $before = $used; $at = $now
    Start-Sleep -Seconds 2
}
if ($cpu.Count -eq 0) { Write-Error "No process matched `"$Pattern`"."; exit 1 }
$c = $cpu | Measure-Object -Average -Maximum
$m = $mem | Measure-Object -Average -Maximum
"{0},samples={1},cpu_avg={2:N1},cpu_peak={3:N1},mem_avg_mb={4:N0},mem_peak_mb={5:N0},cores={6}" -f $Label, $cpu.Count, $c.Average, $c.Maximum, $m.Average, $m.Maximum, $cores
