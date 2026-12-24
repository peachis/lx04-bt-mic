# Builds app\lx04-mic.apk with Google's command-line tools; no Gradle needed.
# Needs JDK 11+, Android build-tools 28+ and the android-27 platform.
param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$BuildTools = (Get-ChildItem "$env:ANDROID_HOME\build-tools" -Directory -ErrorAction SilentlyContinue | Where-Object Name -match '^[\d.]+$' | Sort-Object { [version]$_.Name } | Select-Object -Last 1).FullName,
    [string]$AndroidJar = "$env:ANDROID_HOME\platforms\android-27\android.jar"
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
foreach ($path in "$JavaHome\bin\javac.exe", "$BuildTools\aapt2.exe", "$BuildTools\d8.bat", $AndroidJar) {
    if (!(Test-Path $path)) { throw "Not found: $path. Set JAVA_HOME and ANDROID_HOME, or pass -JavaHome, -BuildTools and -AndroidJar." }
}
$env:JAVA_HOME = $JavaHome
Remove-Item out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory out\classes, out\gen, out\test | Out-Null
function Check { if ($LASTEXITCODE) { throw "build step failed ($LASTEXITCODE)" } }

$dsp = 'Dsp', 'Echo', 'Adpcm' | ForEach-Object { "src\com\lx04\mic\$_.java" }
& "$JavaHome\bin\javac.exe" -encoding UTF-8 -d out\test $dsp test\com\lx04\mic\SelfTest.java; Check
& "$JavaHome\bin\java.exe" -cp out\test com.lx04.mic.SelfTest; Check

& "$BuildTools\aapt2.exe" compile --dir res -o out\res.zip; Check
& "$BuildTools\aapt2.exe" link -o out\base.apk -I $AndroidJar --manifest AndroidManifest.xml --java out\gen out\res.zip; Check
$sources = (Get-ChildItem src, out\gen -Recurse -Filter *.java).FullName
& "$JavaHome\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -bootclasspath $AndroidJar -classpath "$BuildTools\core-lambda-stubs.jar" -Xlint:-options -d out\classes $sources; Check
& "$BuildTools\d8.bat" --min-api 27 --lib $AndroidJar --output out (Get-ChildItem out\classes -Recurse -Filter *.class).FullName; Check
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open("$PSScriptRoot\out\base.apk", 'Update')
[IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$PSScriptRoot\out\classes.dex", 'classes.dex') | Out-Null
foreach ($file in 'LICENSE', 'NOTICE', 'LICENSES\Apache-2.0.txt') {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$PSScriptRoot\..\$file", "assets/$(Split-Path $file -Leaf)") | Out-Null
}
$zip.Dispose()
& "$BuildTools\zipalign.exe" -f 4 out\base.apk out\aligned.apk; Check
if (!(Test-Path key.jks)) {
    # A throwaway sideloading key; it stays on this machine and is ignored by git.
    & "$JavaHome\bin\keytool.exe" -genkeypair -keystore key.jks -storepass android -keypass android -alias lx04 -keyalg RSA -keysize 2048 -validity 10000 -dname CN=LX04; Check
}
& "$BuildTools\apksigner.bat" sign --ks key.jks --ks-pass pass:android --out lx04-mic.apk out\aligned.apk; Check
Get-Item lx04-mic.apk | Select-Object Name, Length
