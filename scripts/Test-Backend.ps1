[CmdletBinding()]
param([switch]$Postgres, [switch]$Legacy, [switch]$Package, [string]$Test='')
$ErrorActionPreference='Stop'
$taskRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$javaHome=$env:JAVA_HOME
$releaseFile=if($javaHome){Join-Path $javaHome 'release'}else{''}
$javaMajor=0
if($releaseFile -and (Test-Path -LiteralPath $releaseFile)) {
    $releaseText=[IO.File]::ReadAllText($releaseFile)
    if($releaseText -match 'JAVA_VERSION="(\d+)'){$javaMajor=[int]$Matches[1]}
}
if($javaMajor -lt 21) {$javaHome='C:\Program Files\JetBrains\IntelliJ IDEA 2025.3.3\jbr'}
$maven=Get-Command mvn -ErrorAction SilentlyContinue
$mavenPath=if($maven){$maven.Source}else{'C:\Program Files\JetBrains\IntelliJ IDEA 2025.3.3\plugins\maven\lib\maven3\bin\mvn.cmd'}
if(-not(Test-Path -LiteralPath $javaHome)){throw '請將 JAVA_HOME 設為 Java 21。'}
if(-not(Test-Path -LiteralPath $mavenPath)){throw '請安裝 Maven 或將 mvn 加入 PATH。'}
$env:JAVA_HOME=$javaHome
$temporaryPath=Join-Path $taskRoot 'work/tmp'
[IO.Directory]::CreateDirectory($temporaryPath)|Out-Null
$localM2 = Join-Path $taskRoot 'work/m2'
$arguments=@('-f',(Join-Path $taskRoot 'pom.xml'),('-DargLine=-Djava.io.tmpdir='+($temporaryPath -replace '\\','/')))
if (Test-Path -LiteralPath $localM2) { $arguments += ('-Dmaven.repo.local='+($localM2 -replace '\\','/')) }
if($Postgres){$arguments+='-DpostgresIt=true';$arguments+='-Dspring.datasource.hikari.maximum-pool-size=4';$arguments+='-Dspring.datasource.hikari.minimum-idle=0'}
if($Legacy){$arguments+='-DlegacyIt=true'}
if($Test){$arguments+=('-Dtest='+$Test)}
$arguments+=if($Package){'package'}else{'test'}
& $mavenPath @arguments
exit $LASTEXITCODE
