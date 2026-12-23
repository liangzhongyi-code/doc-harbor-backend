[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$secretDirectory = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../deploy/secrets'))
[IO.Directory]::CreateDirectory($secretDirectory) | Out-Null
$passwordPath = Join-Path $secretDirectory 'db-password.txt'
$keyPath = Join-Path $secretDirectory 'credential-key.json'
if (-not (Test-Path -LiteralPath $passwordPath)) {
    $passwordBytes = [byte[]]::new(32)
    [Security.Cryptography.RandomNumberGenerator]::Fill($passwordBytes)
    [IO.File]::WriteAllText($passwordPath, [Convert]::ToBase64String($passwordBytes))
}
if (-not (Test-Path -LiteralPath $keyPath)) {
    $keyBytes = [byte[]]::new(32)
    [Security.Cryptography.RandomNumberGenerator]::Fill($keyBytes)
    $keyContent = @{activeKey='v1'; keys=@{v1=[Convert]::ToBase64String($keyBytes)}} | ConvertTo-Json -Depth 3
    [IO.File]::WriteAllText($keyPath, $keyContent)
}
Write-Output '本機部署秘密已備妥，既有金鑰不會覆寫。請另行保管金鑰；不得提交 deploy/secrets。'
