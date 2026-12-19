# 训练日 · Android 打包脚本（不依赖 Gradle）
# 用法：pwsh -File build.ps1
# 依赖：JDK 17、Android SDK 的 build-tools 34.0.0 与 platforms/android-34
param([string]$AiKey = "")
$ErrorActionPreference = "Stop"

$Sdk   = if ($env:ANDROID_SDK) { $env:ANDROID_SDK } else { "C:\Android\sdk" }
$Jdk   = if ($env:JAVA_HOME)   { $env:JAVA_HOME }   else { "C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot" }
$Bt    = Join-Path $Sdk "build-tools\34.0.0"
$Jar   = Join-Path $Sdk "platforms\android-34\android.jar"
$Root  = $PSScriptRoot
$Out   = Join-Path $Root "build"
$Dist  = Join-Path $Root "..\dist"
$Ks    = Join-Path $Root "trainingday.jks"
$KsPass = "trainingday"
$ApkName = "training-day-1.4.3.apk"

foreach ($p in @($Bt, $Jar, (Join-Path $Jdk "bin\javac.exe"))) {
    if (-not (Test-Path -LiteralPath $p)) { throw "缺少依赖：$p" }
}
$env:JAVA_HOME = $Jdk
$env:PATH = (Join-Path $Jdk "bin") + ";" + $env:PATH

if (Test-Path -LiteralPath $Out) { Remove-Item -LiteralPath $Out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $Out, (Join-Path $Out "gen"), (Join-Path $Out "classes"), (Join-Path $Out "dex"), $Dist | Out-Null

# 1. 同步单文件 App 进 assets（唯一数据源是仓库根目录的 index.html）
Copy-Item -LiteralPath (Join-Path $Root "..\index.html") -Destination (Join-Path $Root "assets\index.html") -Force
# 可选：把 AI 的 Key 塞进这次编译的副本里。仓库里的 index.html 永远保持空 Key。
if ($AiKey) {
    $idxPath = Join-Path $Root "assets\index.html"
    $txt = [System.IO.File]::ReadAllText($idxPath, [System.Text.Encoding]::UTF8)
    $needle = "var AI_KEY_DEFAULT = '';"
    if (-not $txt.Contains($needle)) { throw "index.html 里找不到 Key 注入点" }
    $txt = $txt.Replace($needle, "var AI_KEY_DEFAULT = '" + $AiKey.Replace("'", "") + "';")
    [System.IO.File]::WriteAllText($idxPath, $txt, (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "      + 已注入 AI Key（仅本次构建）"
}
Write-Host "[1/7] assets 同步完成"

# 2. 编译资源
$res = Join-Path $Out "res.zip"
& (Join-Path $Bt "aapt2.exe") compile --dir (Join-Path $Root "res") -o $res
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }
Write-Host "[2/7] 资源编译完成"

# 3. 链接资源 + 生成 R.java 与未签名 APK
$unsigned = Join-Path $Out "unsigned.apk"
& (Join-Path $Bt "aapt2.exe") link -o $unsigned `
    -I $Jar `
    --manifest (Join-Path $Root "AndroidManifest.xml") `
    -A (Join-Path $Root "assets") `
    --java (Join-Path $Out "gen") `
    --auto-add-overlay `
    $res
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }
Write-Host "[3/7] 资源链接完成"

# 4. 编译 Java
$sources = @()
$sources += (Get-ChildItem -LiteralPath (Join-Path $Root "src") -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$sources += (Get-ChildItem -LiteralPath (Join-Path $Out "gen") -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$cp = $Jar
& (Join-Path $Jdk "bin\javac.exe") -encoding UTF-8 -nowarn -source 8 -target 8 -bootclasspath $Jar -classpath $cp -d (Join-Path $Out "classes") $sources
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }
Write-Host "[4/7] Java 编译完成"

# 5. dex
$classJar = Join-Path $Out "classes.jar"
& (Join-Path $Jdk "bin\jar.exe") cf $classJar -C (Join-Path $Out "classes") .
$dexInputs = @($classJar)
& (Join-Path $Bt "d8.bat") --lib $Jar --min-api 24 --output (Join-Path $Out "dex") @dexInputs
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($unsigned, "Update")
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, (Join-Path $Out "dex\classes.dex"), "classes.dex",
    [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
# 原生库必须不压缩进包
$libDir = Join-Path $Root "lib"
if (Test-Path -LiteralPath $libDir) {
    Get-ChildItem -LiteralPath $libDir -Recurse -File | ForEach-Object {
        $rel = "lib/" + $_.Directory.Name + "/" + $_.Name
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $_.FullName, $rel, [System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null
        Write-Host ("      + " + $rel)
    }
}
$zip.Dispose()
Write-Host "[5/7] dex 打包完成"

# 6. 对齐
$aligned = Join-Path $Out "aligned.apk"
& (Join-Path $Bt "zipalign.exe") -f -p 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }
Write-Host "[6/7] 对齐完成"

# 7. 签名（首次自动生成 keystore；请自行备份，换 key 后无法覆盖安装）
if (-not (Test-Path -LiteralPath $Ks)) {
    & (Join-Path $Jdk "bin\keytool.exe") -genkeypair -v `
        -keystore $Ks -alias trainingday -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass $KsPass -keypass $KsPass `
        -dname "CN=Training Day, OU=Personal, O=hh, L=Yangjiang, ST=Guangdong, C=CN" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool 失败" }
}
$final = Join-Path $Dist $ApkName
& (Join-Path $Bt "apksigner.bat") sign --ks $Ks --ks-key-alias trainingday `
    --ks-pass "pass:$KsPass" --key-pass "pass:$KsPass" --out $final $aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner 失败" }

& (Join-Path $Bt "apksigner.bat") verify --print-certs $final | Select-Object -First 4
Write-Host ("[7/7] 已生成：" + $final + "  " + [math]::Round((Get-Item $final).Length / 1KB) + " KB")
