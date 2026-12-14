<#
 The Windows server's installer opens its ports to the local network (SF-033, owner 2026-12-06:
 "Should be able to see it even it is public. There's no need to make it private.").

 jpackage builds the .msi and offers no firewall step, so this adds, to the finished .msi's tables:
   CustomAction + InstallExecuteSequence rows that run netsh (deferred, no impersonation, elevated by the installer):
   - on install or upgrade: two inbound Allow rules for the server program, TCP and UDP (the server port and the
     discovery port), profile Any (Domain, Private and Public), remote address LocalSubnet only;
   - on uninstall (not during an upgrade): both rules removed.
 Usage:  msi-firewall.ps1 -Msi file.msi            adds the rows (once; running again changes nothing)
         msi-firewall.ps1 -Msi file.msi -Check     verifies the rows and exits 1 when anything is missing
#>
param([Parameter(Mandatory)][string]$Msi, [switch]$Check)
$ErrorActionPreference = 'Stop'
$Msi = (Resolve-Path $Msi).Path
$installer = New-Object -ComObject WindowsInstaller.Installer

function Invoke($obj, $name, $kind, $args_) { $obj.GetType().InvokeMember($name, $kind, $null, $obj, $args_) }
function Open-Db($mode) { Invoke $installer 'OpenDatabase' 'InvokeMethod' @($Msi, $mode) }
function Run($db, $sql, $record) {
    $view = Invoke $db 'OpenView' 'InvokeMethod' @($sql)
    if ($record) { Invoke $view 'Execute' 'InvokeMethod' @($record) | Out-Null } else { Invoke $view 'Execute' 'InvokeMethod' $null | Out-Null }
    $view
}
# Always returns the whole list of rows (each an array of strings), also for one row or none: callers assign it directly and
# test .Count. (`, @(...)` in a loop made a single row come back flattened, so $row[0][1] was one character.)
function Rows($db, $sql, $columns) {
    $view = Run $db $sql $null
    $out = New-Object System.Collections.ArrayList
    while ($true) {
        $rec = Invoke $view 'Fetch' 'InvokeMethod' $null
        if (-not $rec) { break }
        $row = New-Object 'string[]' $columns
        for ($c = 1; $c -le $columns; $c++) { $row[$c - 1] = [string](Invoke $rec 'StringData' 'GetProperty' @([int]$c)) }
        [void]$out.Add($row)
    }
    Invoke $view 'Close' 'InvokeMethod' $null | Out-Null
    return ,$out
}
function Lit($v) { if ("$v".Contains("'")) { throw "A single quote cannot be written into an .msi SQL value: $v" }; "'$v'" }
function New-Record($values) {
    $rec = Invoke $installer 'CreateRecord' 'InvokeMethod' @($values.Count)
    for ($i = 0; $i -lt $values.Count; $i++) {
        if ($values[$i] -is [int]) { Invoke $rec 'IntegerData' 'SetProperty' @(($i + 1), $values[$i]) }
        else { Invoke $rec 'StringData' 'SetProperty' @(($i + 1), [string]$values[$i]) }
    }
    $rec
}

$db = Open-Db 1   # transact
$product = (Rows $db "SELECT ``Value`` FROM ``Property`` WHERE ``Property``='ProductName'" 1)[0][0]
if (-not $product) { throw "The .msi has no ProductName" }
$dir = Rows $db "SELECT ``Directory`` FROM ``Directory`` WHERE ``Directory``='INSTALLDIR'" 1
if ($dir.Count -eq 0) { throw "The .msi has no INSTALLDIR directory: the firewall rules cannot name the program" }

$program = "[INSTALLDIR]$product.exe"
$netsh = '"[SystemFolder]netsh.exe" advfirewall firewall'
$suffix = if ($product -like '* DEV') { ' DEV' } else { '' }
$legacy = @("KS StreamFlix Server$suffix", "KS StreamFlix$suffix") | Where-Object { $_ -ne $product }
$actions = @(
    # name, command, condition, sequence
    # On install or upgrade: delete any prior rule with this product name (or the pre-rename legacy name) before adding so upgrades never duplicate rules.
    # On DEV vs PROD: DEV only cleans legacy DEV rules; PROD only cleans legacy PROD rules.
    # SF-061: every deferred action must sit between InstallInitialize (1500) and InstallFinalize (6600), or the installer stops with
    # error 2762 and the .msi cannot be uninstalled (1603). The delete rows go before RemoveFiles (3500).
    @("KsFirewallTcpPreDel", "$netsh delete rule name=""$product (TCP)""", 'NOT (REMOVE="ALL")', 6580),
    @("KsFirewallUdpPreDel", "$netsh delete rule name=""$product (UDP)""", 'NOT (REMOVE="ALL")', 6581)
)
$seqPre = 6582
$legacyIndex = 1
foreach ($oldName in $legacy) {
    $actions += ,@("KsFirewallLegacy$($legacyIndex)TcpDel", "$netsh delete rule name=""$oldName (TCP)""", 'NOT (REMOVE="ALL")', $seqPre)
    $seqPre++
    $actions += ,@("KsFirewallLegacy$($legacyIndex)UdpDel", "$netsh delete rule name=""$oldName (UDP)""", 'NOT (REMOVE="ALL")', $seqPre)
    $seqPre++
    $legacyIndex++
}
# SF-080: older installs left more rules for this same program: the ones Windows made itself when its prompt was answered
# ("KS StreamFlix, a home media server", one per profile and protocol) and extra copies under other names. Every rule of THIS
# program path goes before the one pair is added; the path keeps DEV and PROD apart, and no other program's rule is named.
$promptName = 'KS StreamFlix, a home media server'
$actions += ,@("KsFirewallPromptNameDel", "$netsh delete rule name=""$promptName"" program=""$program""", 'NOT (REMOVE="ALL")', $seqPre)
$seqPre++
$actions += ,@("KsFirewallProgramRulesDel", "$netsh delete rule name=all program=""$program""", 'NOT (REMOVE="ALL")', $seqPre)
$seqPre++
$actions += @(
    @("KsFirewallTcpAdd", "$netsh add rule name=""$product (TCP)"" dir=in action=allow program=""$program"" enable=yes profile=any remoteip=LocalSubnet protocol=TCP", 'NOT (REMOVE="ALL")', 6590),
    @("KsFirewallUdpAdd", "$netsh add rule name=""$product (UDP)"" dir=in action=allow program=""$program"" enable=yes profile=any remoteip=LocalSubnet protocol=UDP", 'NOT (REMOVE="ALL")', 6591),
    @("KsFirewallTcpDel", "$netsh delete rule name=""$product (TCP)""", 'REMOVE="ALL" AND NOT UPGRADINGPRODUCTCODE', 3400),
    @("KsFirewallUdpDel", "$netsh delete rule name=""$product (UDP)""", 'REMOVE="ALL" AND NOT UPGRADINGPRODUCTCODE', 3401)
)

if ($Check) {
    $missing = @()
    foreach ($a in $actions) {
        $row = Rows $db "SELECT ``Type``,``Target`` FROM ``CustomAction`` WHERE ``Action``='$($a[0])'" 2
        if ($row.Count -eq 0) { $missing += "CustomAction $($a[0])"; continue }
        $wantType = if ($a[0] -like '*Del') { 3170 } else { 3106 }
        if ([int]$row[0][0] -ne $wantType) { $missing += "CustomAction $($a[0]) has type $($row[0][0]), expected $wantType" }
        if ($row[0][1] -ne $a[1]) { $missing += "CustomAction $($a[0]) has another command: $($row[0][1])" }
        $seq = Rows $db "SELECT ``Sequence`` FROM ``InstallExecuteSequence`` WHERE ``Action``='$($a[0])'" 1
        if ($seq.Count -eq 0) { $missing += "InstallExecuteSequence $($a[0])" }
        elseif ($seq[0][0] -ne $a[3]) { $missing += "InstallExecuteSequence $($a[0]) is at $($seq[0][0]), expected $($a[3])" }
    }
    # SF-061: every firewall action sits strictly between InstallInitialize and InstallFinalize (error 2762 otherwise).
    $first = [int](Rows $db "SELECT ``Sequence`` FROM ``InstallExecuteSequence`` WHERE ``Action``='InstallInitialize'" 1)[0][0]
    $last = [int](Rows $db "SELECT ``Sequence`` FROM ``InstallExecuteSequence`` WHERE ``Action``='InstallFinalize'" 1)[0][0]
    foreach ($a in $actions) {
        $n = [int]$a[3]
        if ($n -le $first -or $n -ge $last) { $missing += "$($a[0]) is at $n, outside InstallInitialize ($first) and InstallFinalize ($last): error 2762 on uninstall" }
    }
    foreach ($t in @(@('KsFirewallTcpAdd', 'protocol=TCP'), @('KsFirewallUdpAdd', 'protocol=UDP'))) {
        $cmd = ($actions | Where-Object { $_[0] -eq $t[0] } | Select-Object -First 1)[1]
        foreach ($need in @($t[1], 'profile=any', 'remoteip=LocalSubnet', 'dir=in', 'action=allow')) { if ($cmd -notlike "*$need*") { $missing += "$($t[0]) lacks $need" } }
    }
    if ($missing) { $missing | ForEach-Object { Write-Error $_ }; exit 1 }
    Write-Host "Firewall rows present: TCP and UDP, all profiles, LocalSubnet, deduplicated on upgrade (also the legacy and Windows-prompt rules of this program), removed on uninstall ($product)"
    exit 0
}

foreach ($a in $actions) {
    if ((Rows $db "SELECT ``Action`` FROM ``CustomAction`` WHERE ``Action``='$($a[0])'" 1).Count -gt 0) { continue }
    # 3106 = run an .exe by command line (34) + deferred (1024) + no impersonation, so elevated (2048); a failed delete (+64) never blocks removing the app.
    $type = if ($a[0] -like '*Del') { 3106 + 64 } else { 3106 }
    # Literal values, not a parameter record: a record from New-Record cannot be passed through InvokeMember ("Execute,Params").
    Run $db "INSERT INTO ``CustomAction`` (``Action``,``Type``,``Source``,``Target``) VALUES ($(Lit $a[0]),$type,'TARGETDIR',$(Lit $a[1]))" $null | Out-Null
    Run $db "INSERT INTO ``InstallExecuteSequence`` (``Action``,``Condition``,``Sequence``) VALUES ($(Lit $a[0]),$(Lit $a[2]),$($a[3]))" $null | Out-Null
}
Invoke $db 'Commit' 'InvokeMethod' $null | Out-Null
Write-Host "Firewall rules added to $Msi ($product)"
