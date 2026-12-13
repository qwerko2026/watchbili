$ErrorActionPreference = 'Stop'

$src = $PSScriptRoot
$work = Join-Path $env:TEMP 'watchbili_build'
New-Item -ItemType Directory -Force -Path $work | Out-Null

# aapt2 on Windows cannot handle non-ASCII paths -> build in an ASCII sandbox
$app = Join-Path $work 'app'
if (Test-Path $app) { Remove-Item $app -Recurse -Force }
Copy-Item (Join-Path $src 'app') $app -Recurse -Force
# 刷新时间戳：避免系统临时目录清理误删旧时间戳的源码/资源
Get-ChildItem $app -Recurse -File | ForEach-Object { $_.LastWriteTime = Get-Date }

$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$bt = Join-Path $sdk 'build-tools\36.1.0'
$androidJar = Join-Path $sdk 'platforms\android-35\android.jar'
$zxing = Join-Path $env:TEMP 'watchbuild\zxing-core-3.5.3.jar'
$jdk = 'C:\Program Files\Java\jdk-17'
$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$bt;$env:PATH"

if (!(Test-Path $androidJar)) { throw "android.jar not found: $androidJar" }
if (!(Test-Path $zxing)) { throw "zxing jar not found: $zxing" }

$out = Join-Path $work 'build'
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Path "$out\gen","$out\classes" | Out-Null

# 版本号唯一来源：AndroidManifest.xml（避免脚本与清单不同步导致覆盖安装被判定为降级）
$manifest = Join-Path $app 'AndroidManifest.xml'
$manifestText = Get-Content $manifest -Raw
if ($manifestText -notmatch 'android:versionCode="(\d+)"') { throw 'versionCode 未在 AndroidManifest.xml 中定义' }
$versionCode = $Matches[1]
if ($manifestText -notmatch 'android:versionName="([^"]+)"') { throw 'versionName 未在 AndroidManifest.xml 中定义' }
$versionName = $Matches[1]
$apkName = "WatchBili-$versionName.apk"
Write-Host "版本: $versionName (versionCode $versionCode)"

Write-Host '[1/7] aapt2 compile'
& "$bt\aapt2.exe" compile --dir (Join-Path $app 'res') -o "$out\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/7] aapt2 link'
& "$bt\aapt2.exe" link -o "$out\base.apk" -I $androidJar `
    --manifest $manifest `
    -R "$out\res.zip" --java "$out\gen" --auto-add-overlay `
    --min-sdk-version 26 --target-sdk-version 34 --version-code $versionCode --version-name $versionName
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '[3/7] javac'
$srcs = @()
$srcs += Get-ChildItem (Join-Path $app 'java') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$srcs += Get-ChildItem "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac -encoding UTF-8 --release 8 -classpath "$androidJar;$zxing" -d "$out\classes" $srcs
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Write-Host '[4/7] d8'
& jar cf "$out\classes.jar" -C "$out\classes" .
& "$bt\d8.bat" --release --min-api 26 --lib $androidJar --output "$out\dex.zip" "$out\classes.jar" $zxing
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$dexZip = [System.IO.Compression.ZipFile]::OpenRead("$out\dex.zip")
$dexEntry = $dexZip.Entries | Where-Object { $_.FullName -eq 'classes.dex' } | Select-Object -First 1
if (!$dexEntry) { throw 'classes.dex not found in d8 output' }
[System.IO.Compression.ZipFileExtensions]::ExtractToFile($dexEntry, "$out\classes.dex", $true)
$dexZip.Dispose()

Write-Host '[5/7] merge classes.dex'
$zip = [System.IO.Compression.ZipFile]::Open("$out\base.apk", 'Update')
$old = $zip.GetEntry('classes.dex')
if ($old) { $old.Delete() }
$entry = $zip.CreateEntry('classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
$s = $entry.Open()
$bytes = [System.IO.File]::ReadAllBytes("$out\classes.dex")
$s.Write($bytes, 0, $bytes.Length)
$s.Close()
$zip.Dispose()

Write-Host '[6/7] zipalign + sign'
& "$bt\zipalign.exe" -f -p 4 "$out\base.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

# 签名密码不写入仓库：优先环境变量，其次本地 keystore.properties（已 gitignore）
$ksPass = $env:WATCHBILI_KS_PASS
$ksProps = Join-Path $src 'keystore.properties'
if (!$ksPass -and (Test-Path $ksProps)) {
    Get-Content $ksProps | ForEach-Object {
        if ($_ -match '^\s*storePassword\s*=\s*(.+?)\s*$') { $ksPass = $Matches[1] }
    }
}
if (!$ksPass) {
    throw '缺少签名密码：请设置环境变量 WATCHBILI_KS_PASS，或创建 keystore.properties（storePassword=你的密码）'
}

# 签名密钥固定使用项目内的 watchbili.jks：绝不在临时目录重建或覆盖，
# 否则签名指纹变化会导致覆盖安装被系统判定为 INSTALL_FAILED_UPDATE_INCOMPATIBLE
$ks = Join-Path $src 'watchbili.jks'
if (!(Test-Path $ks)) {
    & keytool -genkeypair -keystore $ks -alias watchbili -keyalg RSA -keysize 2048 `
        -validity 10000 -storepass $ksPass -keypass $ksPass `
        -dname 'CN=WatchBili, OU=Personal, O=Personal, L=Beijing, ST=Beijing, C=CN'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}
$apk = Join-Path $out $apkName
& "$bt\apksigner.bat" sign --ks $ks --ks-key-alias watchbili `
    --ks-pass "pass:$ksPass" --key-pass "pass:$ksPass" `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --out $apk "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

Write-Host '[7/7] verify'
& "$bt\apksigner.bat" verify --print-certs $apk
& "$bt\aapt2.exe" dump badging $apk | Select-Object -First 4

$final = Join-Path $src 'build'
New-Item -ItemType Directory -Force -Path $final | Out-Null
Copy-Item $apk (Join-Path $final $apkName) -Force
Get-Item (Join-Path $final $apkName) | Select-Object FullName, Length | Format-List
