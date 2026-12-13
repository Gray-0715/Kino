# Packages Kino Desktop into output\Kino-Windows-x64.zip and output\Kino-Setup-x64.exe
# Includes Unicode-safe UTF-8 manifest JNI launcher (Kino.exe) and automated clean-env packaging gates.
param(
    [switch]$SkipGate
)

$ErrorActionPreference = "Stop"

$repo = Split-Path -Parent $PSScriptRoot
$buildRoot = Join-Path $env:LOCALAPPDATA "kino-desktop-build"
$appImage = Join-Path $buildRoot "compose\binaries\main\app\Kino"
$stageRoot = Join-Path $buildRoot "stage"
$stageKino = Join-Path $stageRoot "Kino"
$outDir = Join-Path $repo "output"
$libMpv = Join-Path $env:LOCALAPPDATA "kino-desktop-cache\mpv-dev\libmpv-2.dll"
$expectedLibMpvSha256 = "C9DF787DF3DA482524D5156819B5DBD348FC7DAA9B93F2D35F5DAD234B1EB1EA"

if (!(Test-Path $appImage)) { throw "App image missing at $appImage. Run .\gradlew.bat createDistributable first." }
if (!(Test-Path $libMpv)) { throw "libmpv-2.dll missing at $libMpv." }
$actualSha = (Get-FileHash -Algorithm SHA256 $libMpv).Hash.ToUpperInvariant()
if ($actualSha -ne $expectedLibMpvSha256) {
    throw "Pinned libmpv-2.dll SHA-256 mismatch! Expected $expectedLibMpvSha256, got $actualSha"
}

$csc = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if (!(Test-Path $csc)) { throw "Windows .NET Framework csc.exe missing at $csc." }

New-Item -ItemType Directory -Force -Path $outDir | Out-Null
if (Test-Path $stageRoot) { Remove-Item -Recurse -Force $stageRoot }
New-Item -ItemType Directory -Force -Path $stageKino | Out-Null

Write-Output "Staging Kino app image..."
Copy-Item -Recurse -Force "$appImage\*" $stageKino
Copy-Item -Force $libMpv (Join-Path $stageKino "libmpv-2.dll")

# Extract native libtorrent4j.dll from staged libtorrent4j-windows JAR beside Kino.exe
Add-Type -AssemblyName System.IO.Compression.FileSystem
$ltWinJar = Get-ChildItem (Join-Path $stageKino "app") -Filter "libtorrent4j-windows-*.jar" | Select-Object -First 1
if ($ltWinJar) {
    $zip = [System.IO.Compression.ZipFile]::OpenRead($ltWinJar.FullName)
    try {
        $dllEntry = $zip.GetEntry("lib/x86_64/libtorrent4j.dll")
        if ($dllEntry) {
            $dstDll = Join-Path $stageKino "libtorrent4j.dll"
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($dllEntry, $dstDll, $true)
            Write-Output "Extracted libtorrent4j.dll next to Kino.exe"
        }
    } finally {
        $zip.Dispose()
    }
}
Copy-Item -Force (Join-Path $repo "README-FRIENDS.txt") (Join-Path $stageKino "README-FRIENDS.txt")
Copy-Item -Force (Join-Path $repo "THIRD-PARTY-LICENSES.txt") (Join-Path $stageKino "THIRD-PARTY-LICENSES.txt")
Copy-Item -Force (Join-Path $repo "LICENSE") (Join-Path $stageKino "LICENSE")
Copy-Item -Recurse -Force (Join-Path $repo "licenses") (Join-Path $stageKino "licenses")

# Replace jpackage stub with Unicode-safe UTF-8 manifest JNI launcher (fixes Cinéma 猫 / non-ASCII paths)
Write-Output "Building Unicode-safe Kino.exe launcher..."
$launcherCs = Join-Path $repo "packaging\launcher\KinoLauncher.cs"
$launcherManifest = Join-Path $repo "packaging\launcher\Kino.exe.manifest"
$launcherIcon = Join-Path $repo "src\main\resources\icons\kino.ico"
$stageExe = Join-Path $stageKino "Kino.exe"
if (Test-Path $stageExe) { Remove-Item -Force $stageExe }
& $csc /nologo /optimize+ /platform:x64 /target:winexe "/win32icon:$launcherIcon" "/win32manifest:$launcherManifest" "/out:$stageExe" $launcherCs
if ($LASTEXITCODE -ne 0) { throw "Failed to compile KinoLauncher.cs (exit $LASTEXITCODE)" }

# 1. Build the versioned portable ZIP using the installer version.
$installerScript = Join-Path $repo "packaging\kino-installer.iss"
$versionLine = Select-String -LiteralPath $installerScript -Pattern '^#define MyAppVersion "([0-9.]+)"$'
if (!$versionLine) { throw "Missing MyAppVersion in $installerScript" }
$version = $versionLine.Matches[0].Groups[1].Value
$zipOut = Join-Path $outDir "Kino-v$version-Windows-x64.zip"
if (Test-Path $zipOut) { Remove-Item -Force $zipOut }
Write-Output "Creating $zipOut ..."
Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::CreateFromDirectory($stageRoot, $zipOut, [System.IO.Compression.CompressionLevel]::Optimal, $false)

# 2. Build Windows Installer (Kino-Setup-x64.exe) via Inno Setup 6
$iscc = @(
    "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe",
    "C:\Program Files (x86)\Inno Setup 6\ISCC.exe",
    "C:\Program Files\Inno Setup 6\ISCC.exe"
) | Where-Object { Test-Path $_ } | Select-Object -First 1

if ($iscc) {
    Write-Output "Building Windows installer with $iscc ..."
    & $iscc "/DStageDir=$stageKino" "/DOutputDir=$outDir" $installerScript
    if ($LASTEXITCODE -ne 0) { throw "ISCC failed with exit code $LASTEXITCODE" }
} else {
    Write-Warning "Inno Setup ISCC.exe not found; skipped installer build."
}

# 3. Automated Packaging Gate: extract ZIP into mixed-script Unicode path AND path with spaces,
#    strip JAVA_HOME and PATH (System32 only), launch Kino.exe --smoke-test, verify exit 0 + DB + libmpv.
if (-not $SkipGate) {
    Write-Output "Running packaging gates (Unicode path + spaces path, stripped env)..."
    $gateRoot = Join-Path $buildRoot "packaging-gate"
    if (Test-Path $gateRoot) { Remove-Item -Recurse -Force $gateRoot }

    $gateTargets = @(
        @{ Label = "Unicode (Cinéma 猫)"; Dir = Join-Path $gateRoot ("Cin" + [char]0x00E9 + "ma " + [char]0x732B) },
        @{ Label = "Spaces (Kino Path With Spaces)"; Dir = Join-Path $gateRoot "Kino Path With Spaces" }
    )

    foreach ($t in $gateTargets) {
        $dir = $t.Dir
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        [System.IO.Compression.ZipFile]::ExtractToDirectory($zipOut, $dir)
        $kinoDir = Join-Path $dir "Kino"
        New-Item -ItemType File -Path (Join-Path $kinoDir "portable.txt") -Force | Out-Null

        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = Join-Path $kinoDir "Kino.exe"
        $psi.Arguments = "--smoke-test"
        $psi.WorkingDirectory = $kinoDir
        $psi.UseShellExecute = $false
        $psi.EnvironmentVariables.Remove("JAVA_HOME")
        $psi.EnvironmentVariables.Remove("JDK_HOME")
        $psi.EnvironmentVariables.Remove("KINO_LIBMPV_PATH")
        $psi.EnvironmentVariables["PATH"] = "$env:SystemRoot\System32;$env:SystemRoot"

        $proc = [System.Diagnostics.Process]::Start($psi)
        $exited = $proc.WaitForExit(35000)
        if (-not $exited) {
            try { $proc.Kill() } catch {}
            throw "Packaging gate TIMEOUT for $($t.Label)"
        }
        if ($proc.ExitCode -ne 0) {
            throw "Packaging gate FAILED for $($t.Label): exit code $($proc.ExitCode)"
        }
        $dbFile = Join-Path $kinoDir "data\kino.db"
        $smokeFile = Join-Path $kinoDir "data\smoke_ok.txt"
        if (!(Test-Path $dbFile)) { throw "Packaging gate FAILED for $($t.Label): data\kino.db not created" }
        if (!(Test-Path $smokeFile)) { throw "Packaging gate FAILED for $($t.Label): data\smoke_ok.txt not written" }
        $smokeText = Get-Content -Raw -Encoding UTF8 $smokeFile
        if ($smokeText -notmatch "ok=true" -or $smokeText -notmatch "mpvLoaded=true" -or $smokeText -notmatch "dbOk=true") {
            throw "Packaging gate FAILED for $($t.Label): unexpected smoke_ok.txt:`n$smokeText"
        }
        $firstPaint = if ($smokeText -match "firstPaintMs=(\d+)") { "$($Matches[1])ms" } else { "?" }
        Write-Output "  [PASS] $($t.Label): exit=0, firstPaint=$firstPaint, portable DB + libmpv verified"
    }
    Remove-Item -Recurse -Force $gateRoot
}

Get-ChildItem $outDir -File | Select-Object Name, @{N='SizeMB';E={[math]::Round($_.Length/1MB,2)}}, LastWriteTime | Format-Table -AutoSize
