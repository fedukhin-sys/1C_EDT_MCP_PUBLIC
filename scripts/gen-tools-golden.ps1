<#
.SYNOPSIS
  Пересоздаёт golden-снимок контракта инструментов
  tests/ru.fedukhin.edt.mcp.tests/src/ru/fedukhin/edt/mcp/tests/contract/tools-list.golden.tsv.

.DESCRIPTION
  Запускает ToolContractRatchetTest с MCP_GOLDEN_UPDATE=1: тест goldenMatchesRegistry тогда
  переписывает файл по реестру (plugin.xml всех бандлов + IMcpTool.inputSchema()) вместо сверки.
  Менять golden нужно только вместе с намеренной сменой контракта; diff файла идёт в ревью.

  Тест запускается полным реактором без clean (точечный -pl в свежем worktree не работает,
  см. CONTRIBUTING.md). Пароли и параметры безопасности скрипт не трогает.

.PARAMETER Mvn
  Путь к mvn.cmd (mvn не в PATH).
#>
param(
    [string]$Mvn = 'E:\Tools\maven\apache-maven-3.9.9\bin\mvn.cmd'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$golden = Join-Path $root 'tests\ru.fedukhin.edt.mcp.tests\src\ru\fedukhin\edt\mcp\tests\contract\tools-list.golden.tsv'

Push-Location $root
try {
    $env:MCP_GOLDEN_UPDATE = '1'
    & $Mvn -o -DskipTests=false '-Dtest=ToolContractRatchetTest' -DfailIfNoTests=false verify
    if ($LASTEXITCODE -ne 0) {
        throw "mvn завершился с кодом $LASTEXITCODE"
    }
}
finally {
    Remove-Item Env:\MCP_GOLDEN_UPDATE -ErrorAction SilentlyContinue
    Pop-Location
}

if (-not (Test-Path $golden)) {
    throw "golden не создан: $golden"
}
$rows = (Get-Content $golden | Where-Object { $_ -and -not $_.StartsWith('#') }).Count
Write-Host "golden обновлён: $rows инструментов, $golden"
