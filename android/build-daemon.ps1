$ErrorActionPreference = "Stop"
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$androidJar = "$sdk\platforms\android-35\android.jar"
$bt = "$sdk\build-tools\35.0.0"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$out = "$root\build"
New-Item -ItemType Directory -Force -Path "$out\daemon-classes" | Out-Null

Write-Host "Building keyck-daemon.jar (tiny offline Java DEX)..."
$daemonSrc = Get-ChildItem -Recurse "$root\daemon\src\main\java\*.java" | ForEach-Object { $_.FullName }
javac -encoding UTF-8 -source 11 -target 11 -cp $androidJar -d "$out\daemon-classes" $daemonSrc
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$daemonCls = Get-ChildItem -Recurse "$out\daemon-classes\*.class" | ForEach-Object { $_.FullName }
& "$bt\d8.bat" --min-api 29 --lib $androidJar --output "$out\keyck-daemon.jar" $daemonCls
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Get-Item "$out\keyck-daemon.jar" | Select-Object Name, Length
