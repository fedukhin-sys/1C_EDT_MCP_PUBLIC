<#
  Публикует собранный p2-репозиторий в ветку gh-pages.

  - releases/<Version>/  — снимок этой версии (история сохраняется)
  - latest/              — зеркало последней сборки (стабильный URL «всегда свежее»)
  - compositeArtifacts.xml / compositeContent.xml — composite-корень над releases/*
  - index.html, .nojekyll — служебные

  Запускается из CI (GitHub Actions). Авторизация — через GITHUB_TOKEN.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^(?:[0-9]+(?:[.][0-9A-Za-z-]+)*|dev-[0-9]+)$')][string]$Version,    # напр. 1.15.5
    [Parameter(Mandatory)][string]$RepoSlug,   # owner/repo
    [Parameter(Mandatory)][string]$Token       # GITHUB_TOKEN
)
$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$src      = Join-Path $repoRoot 'repositories/ru.fedukhin.edt.mcp.repository/target/repository'
if (-not (Test-Path $src)) { throw "p2-репозиторий не найден: $src (сначала собери)" }

$owner    = ($RepoSlug -split '/')[0]
$repoName = ($RepoSlug -split '/')[1]
$pagesUrl = "https://$owner.github.io/$repoName"

$workBase = if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { $env:TEMP }
$work     = Join-Path $workBase ('gh-pages-pub-' + [guid]::NewGuid().ToString('N'))

$pushUrl = "https://x-access-token:$Token@github.com/$RepoSlug.git"

$repoUrl = "https://github.com/$RepoSlug.git"
# Временный checkout хранит адрес origin без учётных данных.
$cloneOptions = @('-c', "url.$pushUrl.insteadOf=$repoUrl")

# Клонируем существующую gh-pages; если ветки нет — создаём orphan
function Invoke-PublishGit {
    param([string[]]$Arguments, [int[]]$AllowedExitCodes = @(0), [switch]$Quiet)
    $ErrorActionPreference = 'Continue'
    if ($Quiet) {
        & git -c core.autocrlf=false -c core.safecrlf=false @Arguments 2>$null
    } else {
        & git -c core.autocrlf=false -c core.safecrlf=false @Arguments
    }
    if ($LASTEXITCODE -notin $AllowedExitCodes) {
        throw "git $($Arguments[0]) завершился с кодом $LASTEXITCODE"
    }
}

Invoke-PublishGit -Arguments @('ls-remote','--exit-code','--heads',$pushUrl,'gh-pages') -AllowedExitCodes @(0,2) -Quiet | Out-Null
$exists = $LASTEXITCODE -eq 0
if ($exists) {
    Invoke-PublishGit -Arguments ($cloneOptions + @('clone','--quiet','--branch','gh-pages','--single-branch',$repoUrl,$work)) -Quiet
} else {
    Invoke-PublishGit -Arguments ($cloneOptions + @('clone','--quiet',$repoUrl,$work)) -Quiet
    Push-Location $work
    try {
        Invoke-PublishGit -Arguments @('checkout','--orphan','gh-pages')
        Invoke-PublishGit -Arguments @('rm','-rf','--ignore-unmatch','.')
    } finally { Pop-Location }
}

# releases/<Version>/
$relDir = Join-Path $work "releases/$Version"
if (Test-Path $relDir) { Remove-Item -Recurse -Force $relDir }
New-Item -ItemType Directory -Force -Path $relDir | Out-Null
Copy-Item -Recurse -Force "$src/*" $relDir

# latest/
$latest = Join-Path $work 'latest'
if (Test-Path $latest) { Remove-Item -Recurse -Force $latest }
New-Item -ItemType Directory -Force -Path $latest | Out-Null
Copy-Item -Recurse -Force "$src/*" $latest

# composite-корень
& (Join-Path $PSScriptRoot 'gen-composite-p2.ps1') -SiteRoot $work

# служебные файлы
New-Item -ItemType File -Force -Path (Join-Path $work '.nojekyll') | Out-Null
$enc = New-Object System.Text.UTF8Encoding $false
$index = @"
<!doctype html><html lang="ru"><meta charset="utf-8">
<title>EDT MCP - p2 update site</title>
<body style="font-family:sans-serif;max-width:720px;margin:3rem auto;line-height:1.5">
<h1>EDT MCP - p2 update site</h1>
<p>Это p2-репозиторий для установки и обновления плагина <b>EDT MCP</b> в 1C:EDT.</p>
<h2>Установка</h2>
<ol>
<li>1C:EDT - <b>Help - Install New Software</b></li>
<li><b>Add - </b> в поле <i>Location</i> вставить:<br>
<code>$pagesUrl/</code></li>
<li>Отметить <b>EDT MCP</b> - Next - принять лицензию - Finish - перезапуск.</li>
</ol>
<p>Обновление - тем же диалогом (<b>Check for Updates</b>); EDT подтянет свежую версию из composite-репозитория.</p>
<p>Последняя сборка отдельно: <code>$pagesUrl/latest/</code></p>
</body></html>
"@
[System.IO.File]::WriteAllText((Join-Path $work 'index.html'), $index, $enc)

Push-Location $work
try {
    Invoke-PublishGit -Arguments @('add','-A')
    Invoke-PublishGit -Arguments @('diff','--cached','--quiet') -AllowedExitCodes @(0,1)
    if ($LASTEXITCODE -eq 0) { Write-Host "Нет изменений для коммита"; return }
    Invoke-PublishGit -Arguments @('-c','user.email=github-actions[bot]@users.noreply.github.com','-c','user.name=github-actions[bot]','commit','-m',"p2: publish $Version")
    Invoke-PublishGit -Arguments @('push','--quiet',$pushUrl,'HEAD:gh-pages') -Quiet
}
finally { Pop-Location }

Write-Host ""
Write-Host "Опубликовано. Update site: $pagesUrl/"
