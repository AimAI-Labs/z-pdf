[CmdletBinding()]
param(
    [ValidateSet("AppImage", "Installer")]
    [string]$PackageType = "AppImage",
    [string]$OutputDir = "dist/win",
    [string]$AppName = "z-pdf",
    [string]$AppVersion = "",
    [int]$DefaultPort = 8080,
    [switch]$NoOpenBrowser,
    [switch]$SkipFrontend,
    [switch]$SkipBackend,
    [switch]$NoZip,
    [switch]$RunTests
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Write-Step {
    param([string]$Message)
    Write-Host ""
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Resolve-Tool {
    param(
        [string]$Name,
        [string]$PreferredDir = ""
    )
    if ($PreferredDir) {
        $candidate = Join-Path $PreferredDir "$Name.exe"
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return $candidate
        }
    }
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $cmd) {
        return $null
    }
    return $cmd.Source
}

function Invoke-Checked {
    param(
        [string]$Executable,
        [string[]]$Arguments,
        [string]$WorkingDirectory
    )
    Write-Host "    $Executable $($Arguments -join ' ')" -ForegroundColor DarkGray
    Push-Location $WorkingDirectory
    try {
        & $Executable @Arguments
        if ($LASTEXITCODE -ne 0) {
            throw "Command failed with exit code ${LASTEXITCODE}: $Executable"
        }
    }
    finally {
        Pop-Location
    }
}

function Resolve-Versions {
    param(
        [string]$PomPath,
        [string]$RequestedVersion,
        [string]$TargetPackageType
    )
    $rawVersion = $RequestedVersion.Trim()
    if (-not $rawVersion) {
        [xml]$pom = Get-Content -LiteralPath $PomPath -Raw -Encoding UTF8
        $rawVersion = ([string]$pom.project.version).Trim()
    }

    if ($rawVersion -match '^(\d+)(?:\.(\d+))?(?:\.(\d+))?') {
        $major = [int]$Matches[1]
        $minor = if ($Matches[2]) { [int]$Matches[2] } else { 0 }
        $patch = if ($Matches[3]) { [int]$Matches[3] } else { 0 }
        $displayVersion = "$major.$minor.$patch"
    }
    else {
        $major = 1
        $displayVersion = "1.0.0"
    }

    $jpackageVersion = if ($TargetPackageType -eq "Installer" -and $major -lt 1) {
        "1.0.0"
    }
    else {
        $displayVersion
    }

    return @{
        Display  = $displayVersion
        Jpackage = $jpackageVersion
    }
}

function Assert-JarContents {
    param([string]$JarPath)
    if (-not (Test-Path -LiteralPath $JarPath -PathType Leaf)) {
        throw "Backend fat JAR not found: $JarPath"
    }

    $requiredEntries = @(
        "BOOT-INF/classes/static/index.html",
        "BOOT-INF/classes/static/vendor/pdfjs/6.5.438/build/pdf.mjs",
        "BOOT-INF/lib/kernel-9.8.1.jar",
        "BOOT-INF/lib/forms-9.8.1.jar"
    )
    $forbiddenNames = @(
        "application-local.yml",
        "application-local.yaml",
        "application-local.properties",
        "app.env"
    )

    $zip = [System.IO.Compression.ZipFile]::OpenRead($JarPath)
    try {
        $entrySet = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::Ordinal)
        foreach ($entry in $zip.Entries) {
            [void]$entrySet.Add($entry.FullName)
            $leafName = [System.IO.Path]::GetFileName($entry.FullName)
            if ($forbiddenNames -contains $leafName) {
                throw "Forbidden local configuration or secret file found in JAR: $($entry.FullName)"
            }
        }
        foreach ($required in $requiredEntries) {
            if (-not $entrySet.Contains($required)) {
                throw "Missing required JAR entry: $required"
            }
        }
    }
    finally {
        $zip.Dispose()
    }
}

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$BackendDir = Join-Path $RepoRoot "backend"
$PomPath = Join-Path $BackendDir "pom.xml"
$JarPath = Join-Path $BackendDir "target\zpdf-core.jar"
$PdfJsMarker = Join-Path $RepoRoot "frontend\public\vendor\pdfjs\6.5.438\build\pdf.mjs"

if ($DefaultPort -lt 1 -or $DefaultPort -gt 65535) {
    throw "DefaultPort must be between 1 and 65535, got: $DefaultPort"
}

Write-Step "Checking required toolchain"
$JavaBinDir = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin" } else { "" }
$JlinkExe = Resolve-Tool -Name "jlink" -PreferredDir $JavaBinDir
$JpackageExe = Resolve-Tool -Name "jpackage" -PreferredDir $JavaBinDir
if (-not $JlinkExe -or -not $JpackageExe) {
    throw "Temurin JDK 25 (jlink and jpackage) is required. Ensure JAVA_HOME or mise JDK is active."
}

$PnpmExe = $null
if (-not $SkipFrontend) {
    $PnpmExe = Resolve-Tool -Name "pnpm"
    if (-not $PnpmExe) {
        throw "pnpm not found in PATH. Run inside mise environment or pass -SkipFrontend."
    }
}

$MavenExe = $null
if (-not $SkipBackend) {
    $MavenExe = Resolve-Tool -Name "mvnd"
    if (-not $MavenExe) {
        $MavenExe = Resolve-Tool -Name "mvn"
    }
    if (-not $MavenExe) {
        throw "mvnd or mvn not found in PATH. Run inside mise environment or pass -SkipBackend."
    }
}

if ($PackageType -eq "Installer") {
    $hasWix4 = $null -ne (Resolve-Tool -Name "wix")
    $hasWix3 = ($null -ne (Resolve-Tool -Name "candle")) -and ($null -ne (Resolve-Tool -Name "light"))
    if (-not $hasWix4 -and -not $hasWix3) {
        throw "WiX Toolset (wix.exe or candle.exe/light.exe) is required for -PackageType Installer. Install WiX or use default -PackageType AppImage."
    }
}

$Versions = Resolve-Versions -PomPath $PomPath -RequestedVersion $AppVersion -TargetPackageType $PackageType
$DisplayVersion = $Versions.Display
$JpackageVersion = $Versions.Jpackage

if (-not $SkipFrontend) {
    Write-Step "Building frontend bundle"
    if (-not (Test-Path -LiteralPath $PdfJsMarker -PathType Leaf)) {
        Invoke-Checked -Executable $PnpmExe -Arguments @("prepare:pdfjs") -WorkingDirectory $RepoRoot
    }
    Invoke-Checked -Executable $PnpmExe -Arguments @("build:frontend") -WorkingDirectory $RepoRoot
}

if (-not $SkipBackend) {
    Write-Step "Building backend fat JAR (-Pdist)"
    $gitRevision = "unrecorded"
    $gitExe = Resolve-Tool -Name "git"
    if ($gitExe) {
        try {
            $rev = (& $gitExe -C $RepoRoot rev-parse HEAD 2>$null)
            if ($LASTEXITCODE -eq 0 -and $rev) {
                $gitRevision = ($rev | Select-Object -First 1).Trim()
            }
        }
        catch {
            $gitRevision = "unrecorded"
        }
    }

    $mvnArgs = @("-Pdist", "-Dzpdf.build.revision=$gitRevision", "clean")
    if ($RunTests) {
        $mvnArgs += "verify"
    }
    else {
        $mvnArgs += @("package", "-DskipTests")
    }
    Invoke-Checked -Executable $MavenExe -Arguments $mvnArgs -WorkingDirectory $BackendDir
}

Write-Step "Verifying fat JAR integrity"
Assert-JarContents -JarPath $JarPath

$ResolvedOutputDir = if ([System.IO.Path]::IsPathRooted($OutputDir)) {
    $OutputDir
}
else {
    Join-Path $RepoRoot $OutputDir
}
if (-not (Test-Path -LiteralPath $ResolvedOutputDir)) {
    [void](New-Item -ItemType Directory -Path $ResolvedOutputDir -Force)
}
$ResolvedOutputDir = (Resolve-Path -LiteralPath $ResolvedOutputDir).Path

$WorkDir = Join-Path ([System.IO.Path]::GetTempPath()) ("zpdf-win-pkg-" + [System.Guid]::NewGuid().ToString("N"))
$InputDir = Join-Path $WorkDir "input"
$RuntimeDir = Join-Path $WorkDir "runtime"
$JpackageTempDir = Join-Path $WorkDir "jpackage-temp"

try {
    [void](New-Item -ItemType Directory -Path $InputDir -Force)
    Copy-Item -LiteralPath $JarPath -Destination (Join-Path $InputDir "zpdf-core.jar") -Force

    Write-Step "Building trimmed JDK 25 runtime with jlink"
    $jlinkModules = @(
        "java.se",
        "jdk.charsets",
        "jdk.crypto.ec",
        "jdk.crypto.mscapi",
        "jdk.crypto.cryptoki",
        "jdk.localedata",
        "jdk.management",
        "jdk.naming.dns",
        "jdk.unsupported",
        "jdk.zipfs"
    ) -join ","

    Invoke-Checked -Executable $JlinkExe -Arguments @(
        "--add-modules", $jlinkModules,
        "--strip-debug",
        "--no-man-pages",
        "--no-header-files",
        "--compress=zip-6",
        "--output", $RuntimeDir
    ) -WorkingDirectory $RepoRoot

    $openBrowserFlag = if ($NoOpenBrowser) { "false" } else { "true" }
    $jpackageType = if ($PackageType -eq "Installer") { "exe" } else { "app-image" }

    if ($PackageType -eq "AppImage") {
        $existingAppDir = Join-Path $ResolvedOutputDir $AppName
        if (Test-Path -LiteralPath $existingAppDir) {
            Remove-Item -LiteralPath $existingAppDir -Recurse -Force
        }
    }
    else {
        $existingInstaller = Join-Path $ResolvedOutputDir "$AppName-$JpackageVersion.exe"
        if (Test-Path -LiteralPath $existingInstaller) {
            Remove-Item -LiteralPath $existingInstaller -Force
        }
    }

    Write-Step "Packaging Windows $PackageType with jpackage"
    $jpackageArgs = @(
        "--type", $jpackageType,
        "--name", $AppName,
        "--app-version", $JpackageVersion,
        "--vendor", "ZPDF",
        "--description", "ZPDF Stateless PDF Workbench",
        "--input", $InputDir,
        "--main-jar", "zpdf-core.jar",
        "--main-class", "org.springframework.boot.loader.launch.JarLauncher",
        "--runtime-image", $RuntimeDir,
        "--dest", $ResolvedOutputDir,
        "--temp", $JpackageTempDir,
        "--win-console",
        "--java-options", "-Dspring.profiles.active=prod",
        "--java-options", "-Dserver.address=127.0.0.1",
        "--java-options", "-Dserver.port=$DefaultPort",
        "--java-options", "-Dapp.desktop.open-browser=$openBrowserFlag",
        "--java-options", "-Dfile.encoding=UTF-8",
        "--java-options", "-Dstdout.encoding=UTF-8",
        "--java-options", "-Dstderr.encoding=UTF-8",
        "--java-options", "-Djava.awt.headless=true"
    )

    if ($PackageType -eq "Installer") {
        $jpackageArgs += @(
            "--win-dir-chooser",
            "--win-menu",
            "--win-shortcut"
        )
    }

    Invoke-Checked -Executable $JpackageExe -Arguments $jpackageArgs -WorkingDirectory $RepoRoot

    Write-Step "Packaging complete"
    if ($PackageType -eq "AppImage") {
        $appDir = Join-Path $ResolvedOutputDir $AppName
        $exePath = Join-Path $appDir "$AppName.exe"
        if (-not (Test-Path -LiteralPath $exePath -PathType Leaf)) {
            throw "Expected executable not found after jpackage: $exePath"
        }

        Write-Host "    Executable : $exePath" -ForegroundColor Green

        if (-not $NoZip) {
            $zipName = "$AppName-$DisplayVersion-win-x64.zip"
            $zipPath = Join-Path $ResolvedOutputDir $zipName
            $shaPath = "$zipPath.sha256"
            if (Test-Path -LiteralPath $zipPath) {
                Remove-Item -LiteralPath $zipPath -Force
            }
            if (Test-Path -LiteralPath $shaPath) {
                Remove-Item -LiteralPath $shaPath -Force
            }

            [System.IO.Compression.ZipFile]::CreateFromDirectory(
                $appDir,
                $zipPath,
                [System.IO.Compression.CompressionLevel]::Optimal,
                $true
            )

            $hash = (Get-FileHash -LiteralPath $zipPath -Algorithm SHA256).Hash.ToLowerInvariant()
            Set-Content -LiteralPath $shaPath -Value "$hash  $zipName`n" -Encoding Ascii -NoNewline

            $zipSizeMb = [math]::Round((Get-Item -LiteralPath $zipPath).Length / 1MB, 2)
            Write-Host "    Portable ZIP: $zipPath ($zipSizeMb MB)" -ForegroundColor Green
            Write-Host "    SHA-256     : $shaPath" -ForegroundColor Green
        }

        Write-Host ""
        Write-Host "Usage:"
        Write-Host "  1. Double-click $exePath to start on http://127.0.0.1:$DefaultPort/"
        Write-Host "  2. Override port or disable auto-open via CLI args:"
        Write-Host "     `"$exePath`" --server.port=9090 --app.desktop.open-browser=false"
    }
    else {
        $installerExe = Join-Path $ResolvedOutputDir "$AppName-$JpackageVersion.exe"
        if (-not (Test-Path -LiteralPath $installerExe -PathType Leaf)) {
            throw "Expected installer not found after jpackage: $installerExe"
        }
        $shaPath = "$installerExe.sha256"
        $hash = (Get-FileHash -LiteralPath $installerExe -Algorithm SHA256).Hash.ToLowerInvariant()
        Set-Content -LiteralPath $shaPath -Value "$hash  $([System.IO.Path]::GetFileName($installerExe))" -Encoding Ascii
        Write-Host "    Installer: $installerExe" -ForegroundColor Green
        Write-Host "    SHA-256  : $shaPath" -ForegroundColor Green
    }
}
finally {
    if (Test-Path -LiteralPath $WorkDir) {
        Remove-Item -LiteralPath $WorkDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
