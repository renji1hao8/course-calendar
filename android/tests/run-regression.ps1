param(
    [string]$Sdk = $env:ANDROID_HOME,
    [switch]$BusinessOnly
)
$ErrorActionPreference = "Stop"
if (!(Test-Path "$Sdk\platforms")) { $Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$api = Get-ChildItem "$Sdk\platforms" -Directory | Where-Object {
    $_.Name -match '^android-(\d+)$' -and [int]$Matches[1] -ge 33
} | Sort-Object { [int]($_.Name -replace 'android-','') } -Descending | Select-Object -First 1
$android = Join-Path $api.FullName "android.jar"
# The platform jar contains stubs. Compile the six real, annotation-free SDK 26 JSON classes for the JVM.
$json = Join-Path $Sdk "sources\android-26\org\json"
$jsonSources = @("JSON", "JSONArray", "JSONException", "JSONObject", "JSONStringer", "JSONTokener") |
    ForEach-Object { Join-Path $json "$_.java" }
if ($jsonSources | Where-Object { !(Test-Path -LiteralPath $_) }) {
    throw "需要本机已有的 Android SDK 26 Sources 中的 org.json 实现。"
}
$jdk = $env:JAVA_HOME
if (!$jdk -or !(Test-Path "$jdk\bin\javac.exe")) {
    $studio = Join-Path $env:ProgramFiles "Android\Android Studio\jbr"
    if (Test-Path "$studio\bin\javac.exe") { $jdk = $studio }
    else { $jdk = Split-Path (Split-Path (Get-Command javac -ErrorAction Stop).Source) }
}
$root = Split-Path (Split-Path $PSScriptRoot)
$work = Join-Path $root (".build\regression-" + [guid]::NewGuid().ToString())
$classes = Join-Path $work "classes"
$transport = Join-Path $work "isolated-sync"
New-Item -ItemType Directory -Path $classes,$transport -Force | Out-Null
$sources = @(Get-ChildItem "$root\android\src" -Recurse -Filter "*.java" | ForEach-Object FullName)
& "$jdk\bin\javac.exe" -encoding UTF-8 -classpath $android -d $classes @jsonSources @sources "$PSScriptRoot\BusinessRegression.java"
if ($LASTEXITCODE -ne 0) { throw "Java regression compile failed ($LASTEXITCODE)" }
& "$jdk\bin\java.exe" -classpath "$classes;$android" org.coursecalendar.BusinessRegression $transport
if ($LASTEXITCODE -ne 0) { throw "Java regression failed ($LASTEXITCODE)" }
if ($BusinessOnly) { return }
$tlsKey = Join-Path $work "loopback-test.p12"
& "$jdk\bin\keytool.exe" -genkeypair -alias loopback -keyalg RSA -keysize 2048 -validity 2 -dname "CN=loopback.invalid" -ext "SAN=ip:127.0.0.1" -storetype PKCS12 -keystore $tlsKey -storepass test-only
if ($LASTEXITCODE -ne 0) { throw "TLS fixture setup failed ($LASTEXITCODE)" }
& "$jdk\bin\javac.exe" -encoding UTF-8 -classpath "$classes;$android" -d $classes "$PSScriptRoot\HttpsRegression.java"
if ($LASTEXITCODE -ne 0) { throw "HTTPS regression compile failed ($LASTEXITCODE)" }
& "$jdk\bin\java.exe" -classpath "$classes;$android" org.coursecalendar.HttpsRegression $tlsKey
if ($LASTEXITCODE -ne 0) { throw "HTTPS regression failed ($LASTEXITCODE)" }
