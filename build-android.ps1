param(
    [string]$Sdk = $env:ANDROID_HOME,
    [switch]$RingDiagnostic,
    [switch]$ReleaseCandidate
)
$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
if (!(Test-Path "$Sdk\platforms")) {
    $Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk"
}
$platform = Get-ChildItem "$Sdk\platforms" -Directory | Where-Object {
    $_.Name -match '^android-(\d+)$' -and [int]$Matches[1] -ge 33
} | Sort-Object { [int]($_.Name -replace 'android-','') } -Descending | Select-Object -First 1
$tools = Get-ChildItem "$Sdk\build-tools" -Directory | Where-Object {
    $_.Name -match '^\d+\.\d+\.\d+$' -and (Test-Path (Join-Path $_.FullName "d8.bat"))
} | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (!$platform -or !$tools) { throw "需要已安装的 Android SDK platform >=33 和 build-tools" }
$jdk = $env:JAVA_HOME
if (!$jdk -or !(Test-Path "$jdk\bin\javac.exe")) {
    $studio = Join-Path $env:ProgramFiles "Android\Android Studio\jbr"
    if (Test-Path "$studio\bin\javac.exe") { $jdk = $studio }
    else { $jdk = Split-Path (Split-Path (Get-Command javac -ErrorAction Stop).Source) }
}
$env:JAVA_HOME = $jdk
$env:Path = "$jdk\bin;" + $env:Path
function Invoke-BuildTool {
    param([string]$Executable, [string[]]$Arguments)
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "工具失败：$Executable (退出码 $LASTEXITCODE)" }
}
$work = Join-Path $root (".build\" + [guid]::NewGuid().ToString())
$classes = Join-Path $work "classes"
$dex = Join-Path $work "dex"
New-Item -ItemType Directory -Force -Path $classes,$dex | Out-Null
$jar = Join-Path $platform.FullName "android.jar"
$src = @(Get-ChildItem "$root\android\src" -Recurse -Filter "*.java" | ForEach-Object FullName)
if (!$src.Count) { throw "没有 Java 源码" }
Invoke-BuildTool "$jdk\bin\javac.exe" (@("-encoding","UTF-8","-source","8","-target","8","-classpath",$jar,"-d",$classes) + $src)
$classFiles = @(Get-ChildItem $classes -Recurse -Filter "*.class" | ForEach-Object FullName)
Invoke-BuildTool (Join-Path $tools.FullName "d8.bat") (@("--lib",$jar,"--min-api","26","--output",$dex) + $classFiles)
$unsigned = Join-Path $work "unsigned.apk"
$compiled = Join-Path $work "compiled-res.zip"
Invoke-BuildTool (Join-Path $tools.FullName "aapt2.exe") @("compile","--dir","$root\android\res","-o",$compiled)
$linkFlags = @("link","-I",$jar,"--manifest","$root\android\AndroidManifest.xml","--min-sdk-version","26","--target-sdk-version","33","-o",$unsigned)
if ($RingDiagnostic -and $ReleaseCandidate) { throw "ReleaseCandidate and RingDiagnostic are exclusive" }
if ($ReleaseCandidate) { $linkFlags += @("--version-code","4","--version-name","1.2") }
if ($RingDiagnostic) { $linkFlags += "--debug-mode" }
Invoke-BuildTool (Join-Path $tools.FullName "aapt2.exe") ($linkFlags + @($compiled))
Push-Location $dex
try { Invoke-BuildTool "$jdk\bin\jar.exe" @("uf",$unsigned,"classes.dex") } finally { Pop-Location }
$aligned = Join-Path $work "aligned.apk"
Invoke-BuildTool (Join-Path $tools.FullName "zipalign.exe") @("-f","4",$unsigned,$aligned)
$key = Join-Path $root ".build\debug.keystore"
if (!(Test-Path $key)) {
    Invoke-BuildTool "$jdk\bin\keytool.exe" @("-genkeypair","-keystore",$key,"-storepass","android","-keypass","android","-alias","androiddebugkey","-keyalg","RSA","-keysize","2048","-validity","10000","-dname","CN=Android Debug,O=Local,C=CN")
}
if ($RingDiagnostic) {
    $apk = Join-Path $work "course-calendar-ring-diagnostic.apk"
} elseif ($ReleaseCandidate) {
    $outDir = Join-Path $root "artifacts\release-candidate"
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $apk = Join-Path $outDir "course-calendar-1.2.apk"
} else {
    $outDir = Join-Path $root "artifacts"
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $apk = Join-Path $outDir "course-calendar-debug.apk"
}
Invoke-BuildTool (Join-Path $tools.FullName "apksigner.bat") @("sign","--ks",$key,"--ks-key-alias","androiddebugkey","--ks-pass","pass:android","--key-pass","pass:android","--out",$apk,$aligned)
Invoke-BuildTool (Join-Path $tools.FullName "apksigner.bat") @("verify","--verbose",$apk)
Get-FileHash -Algorithm SHA256 $apk | Format-List
