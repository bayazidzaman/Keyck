$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
& "$root\build-daemon.ps1"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Push-Location $root
& ".\gradlew.bat" assembleDebug
$rc = $LASTEXITCODE
Pop-Location
if ($rc -ne 0) { exit $rc }
Copy-Item -Force "$root\app\build\outputs\apk\debug\app-debug.apk" "$root\build\keyck-android.apk"
Get-Item "$root\build\keyck-daemon.jar", "$root\build\keyck-android.apk" | Select-Object Name, Length
