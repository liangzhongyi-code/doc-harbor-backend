[CmdletBinding()]
param(
    [string]$BackupDirectory,
    [string]$KeyDirectory,
    [string]$ProjectName = 'doc-harbor-backend',
    [string]$CredentialKeyFile,
    [switch]$Library
)
$ErrorActionPreference = 'Stop'
$script:RepositoryRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$script:FingerprintTables = @('harbor_records','credential_secrets','attachment_refs','collaboration_events','legacy_imports','legacy_import_records')

function Get-SafeAbsolutePath([string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value) -or -not [IO.Path]::IsPathFullyQualified($Value)) { throw '必須提供完整絕對路徑。' }
    $path = [IO.Path]::GetFullPath($Value).TrimEnd([IO.Path]::DirectorySeparatorChar, [IO.Path]::AltDirectorySeparatorChar)
    if ($path -eq [IO.Path]::GetPathRoot($Value).TrimEnd('\','/')) { throw '不能使用磁碟根目錄。' }
    $ancestor = $path
    while ($ancestor) {
        if (Test-Path -LiteralPath $ancestor) {
            if ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '路徑不得經過符號連結或 junction。' }
        }
        $ancestor = [IO.Path]::GetDirectoryName($ancestor)
    }
    return $path
}

function Assert-PrivateDestination([string]$Path) {
    $prefix = $script:RepositoryRoot + [IO.Path]::DirectorySeparatorChar
    if ($Path.Equals($script:RepositoryRoot, [StringComparison]::OrdinalIgnoreCase)) { throw '不能使用專案根目錄。' }
    if ($Path.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) {
        & git -C $script:RepositoryRoot check-ignore --quiet -- $Path
        if ($LASTEXITCODE -ne 0) { throw '專案內備份或金鑰目錄必須先由 git ignore 排除。' }
    }
}

function Assert-SeparateDirectories([string]$First, [string]$Second) {
    foreach ($pair in @(@($First,$Second),@($Second,$First))) {
        if ($pair[0].Equals($pair[1], [StringComparison]::OrdinalIgnoreCase) -or $pair[0].StartsWith($pair[1] + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) { throw '備份與金鑰必須分開，且不能互相包含。' }
    }
}

function Invoke-Docker([string[]]$DockerArguments) {
    $result = @(& docker @DockerArguments 2>&1)
    if ($LASTEXITCODE -ne 0) { throw 'Docker 操作失敗；為避免輸出敏感資料，未顯示容器輸出。請檢查容器狀態。' }
    return @($result | ForEach-Object { $_.ToString() })
}

function Invoke-Compose([string[]]$Arguments) {
    return Invoke-Docker (@('compose') + $script:ComposeArguments + $Arguments)
}

function Get-InstanceFingerprint {
    $tables = [ordered]@{}
    foreach ($table in $script:FingerprintTables) {
        # SQL 在容器中產生標準排序資料，僅雜湊值離開容器。
        $sql = "SELECT to_jsonb(t)::text FROM $table t ORDER BY to_jsonb(t)::text"
        $command = 'psql -X -v ON_ERROR_STOP=1 -U docharbor -d docharbor -qAt -c "' + $sql + '" | sha256sum'
        $hash = ((Invoke-Compose @('exec','-T','postgres','bash','-o','pipefail','-c',$command)) -join "`n").Trim().Split(' ')[0]
        if ($hash -notmatch '^[a-f0-9]{64}$') { throw '資料表指紋格式無效。' }
        $count = ((Invoke-Compose @('exec','-T','postgres','psql','-X','-v','ON_ERROR_STOP=1','-U','docharbor','-d','docharbor','-qAt','-c',"SELECT count(*) FROM $table")) -join '').Trim()
        $tables[$table] = @{ sha256=$hash; rows=[long]$count }
    }
    $objectCommand = 'set -eu; set -o pipefail; cd /data/objects; if test -n "$(find . -type l -print -quit)"; then exit 41; fi; find . -type f -exec sha256sum {} \; | LC_ALL=C sort'
    $lines = @(Invoke-Compose @('run','--rm','--no-deps','-T','--user','0:0','--entrypoint','sh','backend','-c',$objectCommand))
    # compose 建立容器訊息不屬於指紋；只接受 sha256sum 的固定格式。
    $objects = @($lines | Where-Object { $_ -match '^[a-f0-9]{64}  \./' } | Sort-Object)
    return @{ tables=$tables; objects=$objects }
}

function Write-PrivateJson([string]$Path, $Value) {
    [IO.File]::WriteAllText($Path, ($Value | ConvertTo-Json -Depth 12), [Text.UTF8Encoding]::new($false))
}

if ($Library) { return }
if ($ProjectName -notmatch '^[a-z0-9][a-z0-9_-]+$' -or $ProjectName -eq 'doc-harbor-recovery') { throw '主站 Compose 專案名稱無效。' }
$backup = Get-SafeAbsolutePath $BackupDirectory
$keys = Get-SafeAbsolutePath $KeyDirectory
Assert-PrivateDestination $backup
Assert-PrivateDestination $keys
Assert-SeparateDirectories $backup $keys
if ((Test-Path -LiteralPath $backup) -or (Test-Path -LiteralPath $keys)) { throw '目的目錄已存在；請選擇新的備份與金鑰目錄。' }
if (-not $CredentialKeyFile) { $CredentialKeyFile = Join-Path $script:RepositoryRoot 'deploy/secrets/credential-key.json' }
$keySource = Get-SafeAbsolutePath $CredentialKeyFile
if (-not (Test-Path -LiteralPath $keySource -PathType Leaf)) { throw '找不到原始帳密金鑰檔。' }
$script:ComposeArguments = @('-p',$ProjectName,'-f',(Join-Path $script:RepositoryRoot 'compose.yaml'))
$running = @(Invoke-Compose @('ps','--services','--status','running'))
if ($running -notcontains 'postgres') { throw '主站 PostgreSQL 必須已運行；腳本不會自行啟動資料庫。' }
$resume = @('backend' | Where-Object { $running -contains $_ })
[IO.Directory]::CreateDirectory($backup) | Out-Null
[IO.Directory]::CreateDirectory($keys) | Out-Null
$success = $false
try {
    # 同時停止後端應用、排程與清理工作；資料庫維持運行。
    Invoke-Compose @('stop','backend') | Out-Null
    $fingerprint = Get-InstanceFingerprint
    $temporaryDump = '/tmp/docharbor-' + [Guid]::NewGuid().ToString('N') + '.dump'
    Invoke-Compose @('exec','-T','postgres','pg_dump','-U','docharbor','-d','docharbor','-Fc','--file',$temporaryDump) | Out-Null
    Invoke-Compose @('cp',('postgres:' + $temporaryDump),(Join-Path $backup 'database.dump')) | Out-Null
    Invoke-Compose @('run','--rm','--no-deps','-T','--user','0:0','--volume',($backup + ':/backup'),'--entrypoint','tar','backend','-czf','/backup/objects.tar.gz','-C','/data/objects','.') | Out-Null
    Copy-Item -LiteralPath $keySource -Destination (Join-Path $keys 'credential-key.json') -ErrorAction Stop
    $checksums = [ordered]@{}
    foreach ($file in @('database.dump','objects.tar.gz')) { $checksums[$file] = (Get-FileHash -LiteralPath (Join-Path $backup $file) -Algorithm SHA256).Hash.ToLowerInvariant() }
    $manifest = [ordered]@{ format='docharbor-manual-instance-v1'; createdUtc=[DateTime]::UtcNow.ToString('o'); project=$ProjectName; files=$checksums; keySha256=(Get-FileHash -LiteralPath (Join-Path $keys 'credential-key.json') -Algorithm SHA256).Hash.ToLowerInvariant(); fingerprint=$fingerprint; temporaryDump=$temporaryDump }
    Write-PrivateJson (Join-Path $backup 'manifest.json') $manifest
    $success = $true
} finally {
    # start 僅恢復原本運行的服務，不重建容器、不啟動原本停止的服務。
    if ($resume.Count -gt 0) { Invoke-Compose (@('start') + $resume) | Out-Null }
}
if ($success) { Write-Output '備份完成並恢復原本運行的應用服務。請另行執行隔離復原演練；原 PostgreSQL 暫存 dump 保留供管理者清理。' }
