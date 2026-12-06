<#
 DEV builds install over each other (SF-039). jpackage's .msi detects an older build of the same product by its
 UpgradeCode, but a build of the same ProductVersion (every DEV build of one version, 1.8.0) matches neither the upgrade
 row nor the downgrade row, so Windows Installer stops with error 1638 ("another version of this product is already
 installed"). This sets the "maximum version included" flag (256) on the upgrade-detection rows of a DEV .msi, so the
 newer build replaces the older one of the same version. Because jpackage derives the ProductCode from the name and version, two builds of one version would share it and Windows
 Installer would enter maintenance mode and refuse (1638 again): each DEV build also gets its own fresh ProductCode and a new
 PackageCode (Summary Information), and the UpgradeCode stays. Never run on a production .msi: there a same-version install
 stays refused.
 Usage:  msi-dev-upgrade.ps1 -Msi file.msi           sets the flag (running again changes nothing)
         msi-dev-upgrade.ps1 -Msi file.msi -Check   exits 1 unless every detection row has the flag
#>
param([Parameter(Mandatory)][string]$Msi, [switch]$Check)
$ErrorActionPreference = 'Stop'
$Msi = (Resolve-Path $Msi).Path
$installer = New-Object -ComObject WindowsInstaller.Installer
function Invoke($obj, $name, $kind, $args_) { $obj.GetType().InvokeMember($name, $kind, $null, $obj, $args_) }
$db = Invoke $installer 'OpenDatabase' 'InvokeMethod' @($Msi, $(if ($Check) { 0 } else { 1 }))
# The whole list of rows (each an array of strings), also for one row or none: assign it directly, test .Count.
function Rows($sql, $columns) {
    $view = Invoke $db 'OpenView' 'InvokeMethod' @($sql)
    Invoke $view 'Execute' 'InvokeMethod' $null | Out-Null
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
# Attributes is part of the table's primary key, so a row cannot be updated in place: it is deleted and inserted again.
$select = "SELECT ``UpgradeCode``,``VersionMin``,``VersionMax``,``Attributes``,``ActionProperty``,``Language``,``Remove`` FROM ``Upgrade``"
$rows = Rows $select 7
# The rows that find an older build to replace: not the ones that only detect a newer one (OnlyDetect = 2).
$upgrading = @($rows | Where-Object { (([int]$_[3]) -band 2) -eq 0 })
if ($upgrading.Count -eq 0) { throw "The .msi has no upgrade row to change: $($rows | ForEach-Object { $_ -join '|' })" }
if ($Check) {
    $bad = @($upgrading | Where-Object { (([int]$_[3]) -band 256) -eq 0 })
    if ($bad) { $bad | ForEach-Object { Write-Error "Upgrade row without the same-version flag: $($_ -join '|')" }; exit 1 }
    $code = Rows "SELECT ``Value`` FROM ``Property`` WHERE ``Property``='ProductCode'" 1)
    $marker = Rows "SELECT ``Value`` FROM ``Property`` WHERE ``Property``='KsDevBuild'" 1)
    if ($marker.Count -eq 0 -or $marker[0][0] -ne $code[0][0]) { Write-Error "The ProductCode is not this DEV build's own (KsDevBuild)"; exit 1 }
    Write-Host "DEV upgrade: a build of the same version replaces the older one ($($upgrading.Count) row), own ProductCode $($code[0][0])"
    exit 0
}
function Sql($text) {
    $view = Invoke $db 'OpenView' 'InvokeMethod' @($text)
    Invoke $view 'Execute' 'InvokeMethod' $null | Out-Null
    Invoke $view 'Close' 'InvokeMethod' $null | Out-Null
}
function Text($v) { if ([string]::IsNullOrEmpty($v)) { 'NULL' } else { "'" + $v.Replace("'", "''") + "'" } }
foreach ($row in $upgrading) {
    $attributes = ([int]$row[3]) -bor 256
    $match = "``UpgradeCode``=$(Text $row[0]) AND ``ActionProperty``=$(Text $row[4]) AND ``Attributes``=$([int]$row[3])"
    Sql "DELETE FROM ``Upgrade`` WHERE $match"
    Sql ("INSERT INTO ``Upgrade`` (``UpgradeCode``,``VersionMin``,``VersionMax``,``Language``,``Attributes``,``Remove``,``ActionProperty``) VALUES (" +
        "$(Text $row[0]),$(Text $row[1]),$(Text $row[2]),$(Text $row[5]),$attributes,$(Text $row[6]),$(Text $row[4]))")
}
# A fresh ProductCode for this build (once: running again keeps it) and a new PackageCode.
if ((Rows "SELECT ``Value`` FROM ``Property`` WHERE ``Property``='KsDevBuild'" 1).Count -eq 0) {
    $guid = '{' + [guid]::NewGuid().ToString().ToUpper() + '}'
    Sql "UPDATE ``Property`` SET ``Value``='$guid' WHERE ``Property``='ProductCode'"
    Sql "INSERT INTO ``Property`` (``Property``,``Value``) VALUES ('KsDevBuild','$guid')"
    $summary = Invoke $db 'SummaryInformation' 'GetProperty' @([int]20)
    Invoke $summary 'Property' 'SetProperty' @([int]9, ('{' + [guid]::NewGuid().ToString().ToUpper() + '}'))
    Invoke $summary 'Persist' 'InvokeMethod' $null | Out-Null
}
Invoke $db 'Commit' 'InvokeMethod' $null | Out-Null
Write-Host "Same-version DEV upgrade enabled in $Msi"
