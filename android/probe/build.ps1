$ErrorActionPreference = 'Stop'
$sdk = 'C:\Users\Carlos\AppData\Local\Android\Sdk'
$bt = Join-Path $sdk 'build-tools\36.1.0'
$androidJar = Join-Path $sdk 'platforms\android-36\android.jar'
$probeDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$bin = Join-Path $probeDir 'build'
$outApk = Join-Path $probeDir 'hryprobe.apk'
$ks = Join-Path $probeDir 'probe.keystore'

Remove-Item $bin -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path (Join-Path $bin 'classes'), (Join-Path $bin 'dex') | Out-Null

Write-Host '== javac =='
& javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath $androidJar -d (Join-Path $bin 'classes') (Join-Path $probeDir 'src\com\hryfire\probe\MainActivity.java') (Join-Path $probeDir 'src\com\hryfire\probe\UploadActivity.java') (Join-Path $probeDir 'src\com\hryfire\probe\HealthActivity.java')
if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }

Write-Host '== d8 =='
$classFiles = Get-ChildItem (Join-Path $bin 'classes') -Recurse -Filter '*.class' | ForEach-Object { $_.FullName }
& (Join-Path $bt 'd8.bat') --lib $androidJar --min-api 24 --output (Join-Path $bin 'dex') @classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed ($LASTEXITCODE)" }

Write-Host '== aapt2 link =='
& (Join-Path $bt 'aapt2.exe') link -o (Join-Path $bin 'base-unsigned.apk') --manifest (Join-Path $probeDir 'AndroidManifest.xml') -A (Join-Path $probeDir 'assets') -I $androidJar --min-sdk-version 24 --target-sdk-version 36
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed ($LASTEXITCODE)" }

Write-Host '== add classes.dex =='
$py = 'C:\Users\Carlos\AppData\Local\Python\bin\python.exe'
$addDex = @"
import zipfile, sys
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
"@
& $py -c $addDex (Join-Path $bin 'base-unsigned.apk') (Join-Path $bin 'dex\classes.dex')
if ($LASTEXITCODE -ne 0) { throw "add classes.dex failed ($LASTEXITCODE)" }

Write-Host '== zipalign =='
& (Join-Path $bt 'zipalign.exe') -f 4 (Join-Path $bin 'base-unsigned.apk') (Join-Path $bin 'app-aligned.apk')
if ($LASTEXITCODE -ne 0) { throw "zipalign failed ($LASTEXITCODE)" }

Write-Host '== keystore =='
if (-not (Test-Path $ks)) {
    $keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
    & $keytool -genkeypair -keystore $ks -storepass android -keypass android -alias probe -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=HryProbe,O=HryFire,C=CO'
    if ($LASTEXITCODE -ne 0) { throw "keytool failed ($LASTEXITCODE)" }
}

Write-Host '== apksigner =='
& (Join-Path $bt 'apksigner.bat') sign --ks $ks --ks-key-alias probe --ks-pass pass:android --key-pass pass:android --out $outApk (Join-Path $bin 'app-aligned.apk')
if ($LASTEXITCODE -ne 0) { throw "apksigner failed ($LASTEXITCODE)" }

& (Join-Path $bt 'apksigner.bat') verify --verbose $outApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed ($LASTEXITCODE)" }

Get-Item $outApk | Select-Object FullName, Length, LastWriteTime
