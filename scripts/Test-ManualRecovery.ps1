[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BackupDirectory,
    [Parameter(Mandatory)][string]$KeyDirectory,
    [ValidateRange(1024,65535)][int]$RecoveryPort = 8089,
    [string]$VerificationCredentialId,
    [ValidatePattern('^doc-harbor-recovery(?:-[a-z0-9-]+)?$')][string]$RecoveryProjectName = 'doc-harbor-recovery'
)
$ErrorActionPreference = 'Stop'
# 僅載入共用函式，不執行備份。
. (Join-Path $PSScriptRoot 'Backup-LocalInstance.ps1') -Library -BackupDirectory $BackupDirectory -KeyDirectory $KeyDirectory
$backup = Get-SafeAbsolutePath $BackupDirectory
$keys = Get-SafeAbsolutePath $KeyDirectory
Assert-PrivateDestination $backup
Assert-PrivateDestination $keys
Assert-SeparateDirectories $backup $keys
$keyFile = Get-SafeAbsolutePath (Join-Path $keys 'credential-key.json')
$manifestFile = Get-SafeAbsolutePath (Join-Path $backup 'manifest.json')
$manifest = Get-Content -LiteralPath $manifestFile -Raw | ConvertFrom-Json -AsHashtable
if ($manifest.format -ne 'docharbor-manual-instance-v1') { throw '不支援此備份格式。' }
foreach ($file in @('database.dump','objects.tar.gz')) {
    $filePath = Get-SafeAbsolutePath (Join-Path $backup $file)
    if ((Get-FileHash -LiteralPath $filePath -Algorithm SHA256).Hash.ToLowerInvariant() -ne $manifest.files[$file]) { throw '備份檔案雜湊不符；停止復原。' }
}
if ((Get-FileHash -LiteralPath $keyFile -Algorithm SHA256).Hash.ToLowerInvariant() -ne $manifest.keySha256) { throw '帳密金鑰與備份不符；停止復原。' }
$oldPort = $env:RECOVERY_PORT
$oldKey = $env:RECOVERY_KEY_FILE
$oldDatabaseVolume = $env:RECOVERY_DB_VOLUME
$oldObjectsVolume = $env:RECOVERY_OBJECTS_VOLUME
$databaseVolume = $RecoveryProjectName + '-postgres'
$objectsVolume = $RecoveryProjectName + '-objects'
$env:RECOVERY_PORT = [string]$RecoveryPort
$env:RECOVERY_KEY_FILE = $keyFile
$env:RECOVERY_DB_VOLUME = $databaseVolume
$env:RECOVERY_OBJECTS_VOLUME = $objectsVolume
$script:ComposeArguments = @('-p',$RecoveryProjectName,'-f',(Join-Path $script:RepositoryRoot 'compose.yaml'),'-f',(Join-Path $script:RepositoryRoot 'deploy/compose.recovery.yaml'))
$started = $false
try {
    $volumes = @(Invoke-Docker @('volume','ls','--format','{{.Name}}'))
    if ($volumes -contains $databaseVolume -or $volumes -contains $objectsVolume) { throw '復原 volume 已存在；腳本拒絕覆蓋或刪除。請使用新的復原專案名稱。' }
    if (@(Invoke-Compose @('ps','-aq')).Count -gt 0) { throw '復原專案已有容器；停止，避免修改既有演練。' }
    # 固定使用現有映像，不建置、不拉取，也不啟動主站服務。
    $started = $true
    Invoke-Compose @('up','-d','--no-build','--pull','never','--wait','--wait-timeout','120','postgres') | Out-Null
    $existing = ((Invoke-Compose @('exec','-T','postgres','psql','-X','-v','ON_ERROR_STOP=1','-U','docharbor','-d','docharbor','-qAt','-c',"SELECT count(*) FROM information_schema.tables WHERE table_schema='public'")) -join '').Trim()
    if ($existing -ne '0') { throw '復原資料庫不是空庫。' }
    Invoke-Compose @('cp',(Join-Path $backup 'database.dump'),'postgres:/tmp/recovery.dump') | Out-Null
    Invoke-Compose @('exec','-T','postgres','pg_restore','-U','docharbor','-d','docharbor','--exit-on-error','--single-transaction','/tmp/recovery.dump') | Out-Null
    Invoke-Compose @('run','--rm','--no-deps','-T','--user','0:0','--volume',($backup + ':/backup:ro'),'--entrypoint','tar','backend','-xzf','/backup/objects.tar.gz','-C','/data/objects') | Out-Null
    $actual = Get-InstanceFingerprint
    foreach ($table in $script:FingerprintTables) {
        if ($actual.tables[$table].sha256 -ne $manifest.fingerprint.tables[$table].sha256 -or $actual.tables[$table].rows -ne $manifest.fingerprint.tables[$table].rows) { throw "復原資料表指紋不符：$table" }
    }
    if (($actual.objects -join "`n") -cne (@($manifest.fingerprint.objects) -join "`n")) { throw '復原物件檔案指紋不符。' }
    Invoke-Compose @('up','-d','--no-build','--pull','never','--wait','--wait-timeout','240','backend') | Out-Null
    $health = $null
    for ($attempt=0; $attempt -lt 15; $attempt++) {
        try { $health = Invoke-RestMethod -Uri "http://localhost:$RecoveryPort/health" -TimeoutSec 5; if ($health.ready -eq $true) { break } } catch { }
        Start-Sleep -Seconds 2
    }
    if ($health.ready -ne $true) { throw '復原站健康檢查未就緒。' }
    $credentialDecryptVerified = '未指定'
    if (-not [string]::IsNullOrWhiteSpace($VerificationCredentialId)) {
        $credentialDecryptVerified = $false
        $reveal = $null
        $secret = $null
        try {
            $origin = "http://localhost:$RecoveryPort"
            $me = Invoke-RestMethod -Uri "$origin/api/me" -TimeoutSec 15 -MaximumRedirection 0 -Verbose:$false -Debug:$false
            if ($me.csrfToken -isnot [string] -or [string]::IsNullOrWhiteSpace($me.csrfToken)) { throw '缺少 CSRF token。' }
            $headers = @{ Origin=$origin; 'X-CSRF-Token'=$me.csrfToken; 'X-Client-Id'=[Guid]::NewGuid().ToString(); 'Idempotency-Key'=[Guid]::NewGuid().ToString() }
            $credentialPath = [Uri]::EscapeDataString($VerificationCredentialId)
            $reveal = Invoke-WebRequest -Uri "$origin/api/credentials/$credentialPath/reveal" -Method Post -Headers $headers -ContentType 'application/json' -Body '{}' -TimeoutSec 15 -MaximumRedirection 0 -SkipHttpErrorCheck -Verbose:$false -Debug:$false
            if ($reveal.StatusCode -ne 200 -or (($reveal.Headers['Cache-Control'] -join ',') -notmatch '(^|,)\s*no-store\s*(,|$)')) { throw '揭露回應不符合驗證條件。' }
            $secret = $reveal.Content | ConvertFrom-Json
            if ($secret.account -isnot [string] -or $secret.password -isnot [string]) { throw '揭露內容格式不符。' }
            $credentialDecryptVerified = $true
        } catch {
            # 不輸出 HTTP 例外內容、回應或明文；只記錄驗證失敗。
            $credentialDecryptVerified = $false
        } finally {
            $secret = $null
            $reveal = $null
            $headers = $null
            $me = $null
        }
    }
    Write-PrivateJson (Join-Path $backup ('recovery-check-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfff') + '.json')) @{ verifiedUtc=[DateTime]::UtcNow.ToString('o'); tables=$actual.tables; objectCount=@($actual.objects).Count; keySha256=$manifest.keySha256; healthReady=$true; credentialDecryptVerified=$credentialDecryptVerified; project=$RecoveryProjectName; port=$RecoveryPort }
    if ($credentialDecryptVerified -is [bool] -and -not $credentialDecryptVerified) { throw '復原站測試帳密解密驗證失敗；已記錄 false，未保存明文。' }
    Write-Output "隔離復原通過：6 張資料表、全部物件檔案、金鑰雜湊及健康檢查一致。測試帳密解密驗證：$credentialDecryptVerified。復原容器將停止，資料卷保留。"
} finally {
    try { if ($started) { Invoke-Compose @('stop') | Out-Null } }
    finally { $env:RECOVERY_PORT=$oldPort; $env:RECOVERY_KEY_FILE=$oldKey; $env:RECOVERY_DB_VOLUME=$oldDatabaseVolume; $env:RECOVERY_OBJECTS_VOLUME=$oldObjectsVolume }
}
