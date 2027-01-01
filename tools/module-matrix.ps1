<#
模块启停矩阵：切换 plugins/Octant/octant.yml 的 economy / tx 开关，逐端启动
并断言启动行 "Octant ready: N module(s)" 与配置里 true 的模块数一致；跑完还原
原配置，日志留在 .runtime-test/matrix/。

用法（在项目根执行）：
  pwsh tools/module-matrix.ps1
  pwsh tools/module-matrix.ps1 -Server spigot-1.21.11
  pwsh tools/module-matrix.ps1 -Combos all,no-tx
#>
[CmdletBinding()]
param(
    [string[]]$Server = @('spigot-1.21.11', 'paper-1.21.11', 'spigot-26.3', 'paper-26.3'),
    [string[]]$Combos = @('all', 'no-tx', 'lean')
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$runner = Join-Path $PSScriptRoot 'run-server-probe.py'
$python = (Get-Command python -ErrorAction Stop).Source
$jdk21 = 'F:\System\java\jdk-21.0.6\bin\java.exe'
$jdk25 = 'F:\System\java\jdk-25.0.2\bin\java.exe'
$logDir = Join-Path $root '.runtime-test\matrix'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$serverMap = @{
    'spigot-1.21.11' = @{ Java = $jdk21; Jar = 'spigot-1.21.11.jar' }
    'paper-1.21.11'  = @{ Java = $jdk21; Jar = 'paper-1.21.11-132.jar' }
    'spigot-26.3'    = @{ Java = $jdk25; Jar = 'spigot-26.3.jar' }
    'paper-26.3'     = @{ Java = $jdk25; Jar = 'paper-26.3-271.jar' }
}

$comboMap = @{
    'all'   = @{ Economy = $true;  Tx = $true  }
    'no-tx' = @{ Economy = $true;  Tx = $false }
    'lean'  = @{ Economy = $false; Tx = $false }
}

# 只改 modules 段里目标模块那一行的 true/false，其余键与注释原样保留。
function Set-ModuleSwitch {
    param([string]$Path, [string]$Module, [bool]$Enabled)
    $text = Get-Content -LiteralPath $Path -Raw -Encoding utf8
    $value = if ($Enabled) { 'true' } else { 'false' }
    $pattern = '(?m)^(\s*' + [regex]::Escape($Module) + ':\s*)(true|false)'
    $text = [regex]::Replace($text, $pattern, [System.Text.RegularExpressions.MatchEvaluator] {
        param($match) $match.Groups[1].Value + $value
    })
    Set-Content -LiteralPath $Path -Value $text -Encoding utf8 -NoNewline
}

# 期望值直接从改后的配置数，避免脚本和 yml 的模块清单各写一份。
function Get-EnabledModuleCount {
    param([string]$Path)
    $text = Get-Content -LiteralPath $Path -Raw -Encoding utf8
    $section = [regex]::Match($text, '(?s)(?m)^modules:\s*\r?\n(.*?)(?=^\S|\z)')
    if (-not $section.Success) { return -1 }
    return ([regex]::Matches($section.Groups[1].Value, '(?m)^\s+\w+:\s*true')).Count
}

$results = @()
foreach ($name in $Server) {
    if (-not $serverMap.ContainsKey($name)) { throw "未知服务端: $name" }
    $dir = Join-Path $root ".runtime-test\$name"
    $yml = Join-Path $dir 'plugins\Octant\octant.yml'
    if (-not (Test-Path -LiteralPath $yml)) { throw "缺少配置: $yml" }
    $java = $serverMap[$name].Java
    $jar = Join-Path $dir $serverMap[$name].Jar

    foreach ($comboName in $Combos) {
        if (-not $comboMap.ContainsKey($comboName)) { throw "未知组合: $comboName" }
        $combo = $comboMap[$comboName]
        $backup = "$yml.matrix-backup"
        Copy-Item -LiteralPath $yml -Destination $backup -Force
        try {
            Set-ModuleSwitch -Path $yml -Module 'economy' -Enabled $combo.Economy
            Set-ModuleSwitch -Path $yml -Module 'tx' -Enabled $combo.Tx
            $expected = Get-EnabledModuleCount -Path $yml
            $log = Join-Path $logDir "$name-$comboName.log"
            if (Test-Path -LiteralPath $log) { Remove-Item -LiteralPath $log -Force }

            $actual = -1
            $content = ''
            # 世界 session.lock 偶尔被上一轮退出进程/杀毒短暂占用，启动失败时重试一次。
            for ($attempt = 1; $attempt -le 2; $attempt++) {
                if (Test-Path -LiteralPath $log) { Remove-Item -LiteralPath $log -Force }
                & $python $runner $dir $java $jar $log 'plain' '' '' | Out-Null
                $content = Get-Content -LiteralPath $log -Raw -Encoding utf8
                $match = [regex]::Match($content, 'Octant ready:\s*(\d+)\s*module')
                if ($match.Success) {
                    $actual = [int]$match.Groups[1].Value
                    break
                }
                if ($attempt -lt 2) { Start-Sleep -Seconds 5 }
            }
            $degraded = ([regex]::Matches($content, '(?im)module.*disabled|disabled.*module')).Count
            $ok = ($actual -eq $expected)
            $results += [pscustomobject]@{
                Server   = $name
                Combo    = $comboName
                Expected = $expected
                Actual   = $actual
                Degraded = $degraded
                Result   = if ($ok) { 'PASS' } else { 'FAIL' }
            }
            Write-Host ("{0,-16} {1,-6} expect={2,-3} actual={3,-3} {4}" -f `
                    $name, $comboName, $expected, $actual, $(if ($ok) { 'PASS' } else { 'FAIL' }))
        } finally {
            Copy-Item -LiteralPath $backup -Destination $yml -Force
            Remove-Item -LiteralPath $backup -Force
        }
    }
}

$results | Format-Table -AutoSize | Out-String | Write-Host
$failed = ($results | Where-Object { $_.Result -eq 'FAIL' }).Count
if ($failed -gt 0) {
    throw "启停矩阵有 $failed 项失败"
}
