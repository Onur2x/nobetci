# Nöbetçi APK üretimi (Gradle/Android Studio olmadan).
#
# Gereksinim: JDK 17+ ve Android SDK içinde:
#   - build-tools (35.x önerilir; 34'ün d8'i Java 17 sınıflarında NPE verir)
#   - platforms/android-33 veya android-34 (android.jar)
#
# Kullanım:
#   $env:ANDROID_SDK = "C:\Android\Sdk"
#   .\tools\build_apk.ps1                      # varsayılan sürüm kodu 900
#   .\tools\build_apk.ps1 -VersionCode 901
#
# Çıktı: dist/nobetci-<sürüm>.apk  (keystore/nobetci.jks ile imzalı)

param(
    [int]$VersionCode = 0,
    [string]$VersionName = "",
    [string]$AndroidSdk = $env:ANDROID_SDK
)

# Surum kodu 0 (verilmedi) = otomatik epoch dakika (unix saniye / 60).
# Neden: hep artar; aracta 901..907 hatti veya 3658253 gibi eski CI surumleri
# kurulu olsa bile yeni APK uste kurulur (Android dusuk surumu reddeder).
if ($VersionCode -le 0) {
    $VersionCode = [int][math]::Floor([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() / 60)
}

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if ([string]::IsNullOrWhiteSpace($VersionName)) { $VersionName = "1.0.$VersionCode" }

if ([string]::IsNullOrWhiteSpace($AndroidSdk)) {
    throw "ANDROID_SDK tanimli degil. Ornek: `$env:ANDROID_SDK='C:\Android\Sdk'"
}

$bt = Get-ChildItem (Join-Path $AndroidSdk "build-tools") -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | Select-Object -First 1
if ($null -eq $bt) { throw "build-tools bulunamadi: $AndroidSdk\build-tools" }
$aapt2 = Join-Path $bt.FullName "aapt2.exe"
$d8 = Join-Path $bt.FullName "d8.bat"
$zipalign = Join-Path $bt.FullName "zipalign.exe"
$apksigner = Join-Path $bt.FullName "apksigner.bat"

$platform = Get-ChildItem (Join-Path $AndroidSdk "platforms") -Directory -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName "android.jar") } |
    Sort-Object Name -Descending | Select-Object -First 1
if ($null -eq $platform) { throw "platforms/*/android.jar bulunamadi: $AndroidSdk\platforms" }
$androidJar = Join-Path $platform.FullName "android.jar"

# TFLite (AI insan/arac filtresi): libs\tflite\classes.jar + libs\tflite\jni\<abi>\*.so
# AAR'dan cikarilmis sabit kopyalar (Gradle'siz derleme icin).
$tfliteJar = Join-Path $root "libs\tflite\classes.jar"
$tfliteJni = Join-Path $root "libs\tflite\jni"
$useTflite = (Test-Path $tfliteJar) -and (Test-Path $tfliteJni)

$work = Join-Path $env:TEMP "nobetci_build"
Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path (Join-Path $work "gen"), (Join-Path $work "classes"), (Join-Path $work "dex") | Out-Null

# Manifest'te package yok (Gradle namespace kullanıyor); aapt2 için geçici kopya.
$manifest = Join-Path $work "AndroidManifest.xml"
$m = Get-Content (Join-Path $root "app\src\main\AndroidManifest.xml") -Raw
$m = $m.Replace(
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="io.burkay.kesif">')
Set-Content -Path $manifest -Value $m -Encoding UTF8

Write-Host "1/6 kaynaklar derleniyor..."
& $aapt2 compile --dir (Join-Path $root "app\src\main\res") -o (Join-Path $work "res.zip")
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile basarisiz" }

Write-Host "2/6 APK iskeleti baglaniyor..."
$aaptArgs = @('-o', (Join-Path $work "base.apk"), '-I', $androidJar, '--manifest', $manifest,
    '-R', (Join-Path $work "res.zip"), '--java', (Join-Path $work "gen"),
    '--min-sdk-version', '26', '--target-sdk-version', '28',
    '--version-code', "$VersionCode", '--version-name', $VersionName, '--auto-add-overlay')
$assetsDir = Join-Path $root "app\src\main\assets"
if (Test-Path $assetsDir) { $aaptArgs += @('-A', $assetsDir) }
& $aapt2 link @aaptArgs
if ($LASTEXITCODE -ne 0) { throw "aapt2 link basarisiz" }

Write-Host "3/6 Java derleniyor..."
$srcs = Get-ChildItem -Recurse -File (Join-Path $root "app\src\main\java\*.java") | ForEach-Object { $_.FullName }
$rjava = Get-ChildItem -Recurse -File (Join-Path $work "gen\*.java") | ForEach-Object { $_.FullName }
$jcp = $androidJar
if ($useTflite) { $jcp = "$androidJar;$tfliteJar" }
& javac -nowarn -encoding UTF-8 -source 17 -target 17 -cp $jcp `
    -d (Join-Path $work "classes") @($srcs + $rjava)
if ($LASTEXITCODE -ne 0) { throw "javac basarisiz" }

Write-Host "4/6 dex uretiliyor..."
& jar cf (Join-Path $work "classes.jar") -C (Join-Path $work "classes") .
$d8In = @((Join-Path $work "classes.jar"))
if ($useTflite) { $d8In += $tfliteJar }
& $d8 --lib $androidJar --release --min-api 26 --output (Join-Path $work "dex") @d8In
if ($LASTEXITCODE -ne 0) { throw "d8 basarisiz" }

Write-Host "5/6 paketleniyor + hizalaniyor..."
Copy-Item (Join-Path $work "base.apk") (Join-Path $work "unaligned.apk") -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open((Join-Path $work "unaligned.apk"), 'Update')
# TFLite siniflari 64K method sinirini asarsa d8 classes2.dex, classes3.dex... uretir;
# hepsi APK'ya girmeli (minSdk 26 -> native multidex, runtime hepsini kendisi yukler).
Get-ChildItem (Join-Path $work "dex") -Filter "classes*.dex" | Sort-Object Name | ForEach-Object {
    $entry = $zip.CreateEntry($_.Name, [IO.Compression.CompressionLevel]::Optimal)
    $es = $entry.Open()
    $ds = [IO.File]::OpenRead($_.FullName)
    $ds.CopyTo($es); $ds.Close(); $es.Close()
}
# TFLite native kutuphanesi: lib/<abi>/libtensorflowlite_jni.so (yalniz ARM ABI'lari)
if ($useTflite) {
    Get-ChildItem $tfliteJni -Directory | ForEach-Object {
        $so = Join-Path $_.FullName "libtensorflowlite_jni.so"
        if (Test-Path $so) {
            $ze = $zip.CreateEntry("lib/$($_.Name)/libtensorflowlite_jni.so", [IO.Compression.CompressionLevel]::Optimal)
            $zs = $ze.Open()
            $fs = [IO.File]::OpenRead($so)
            $fs.CopyTo($zs); $fs.Close(); $zs.Close()
        }
    }
}
$zip.Dispose()
& $zipalign -p -f 4 (Join-Path $work "unaligned.apk") (Join-Path $work "aligned.apk")
if ($LASTEXITCODE -ne 0) { throw "zipalign basarisiz" }

Write-Host "6/6 imzalaniyor..."
$dist = Join-Path $root "dist"
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$out = Join-Path $dist "nobetci-$VersionName.apk"
& $apksigner sign --ks (Join-Path $root "keystore\nobetci.jks") --ks-pass pass:nobetci123 `
    --key-pass pass:nobetci123 --ks-key-alias nobetci --min-sdk-version 26 `
    --out $out (Join-Path $work "aligned.apk")
if ($LASTEXITCODE -ne 0) { throw "apksigner basarisiz" }

Write-Host ""
Write-Host "HAZIR: $out"
& $apksigner verify --print-certs $out | Select-Object -First 2
exit 0
