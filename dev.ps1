$ErrorActionPreference = 'Stop'

$backendDirectory = Join-Path $PSScriptRoot 'backend'
$frontendDirectory = Join-Path $PSScriptRoot 'frontend'
$frontendEntry = Join-Path $frontendDirectory 'node_modules/vite-plus/bin/vp'
$devDirectory = Join-Path $PSScriptRoot 'dist/dev'
$buildDirectory = Join-Path $devDirectory 'backend'
$backendJar = Join-Path $buildDirectory 'zpdf-core.jar'
$services = @(
    @{ Name = 'backend'; Port = 8080; Directory = $backendDirectory; Command = "java -jar `"$backendJar`" --server.port=8080" }
    # Start the Vite Plus entry point directly to avoid cmd.exe asking about batch jobs on Ctrl+C.
    @{ Name = 'frontend'; Port = 5173; Directory = $frontendDirectory; Command = "node `"$frontendEntry`" dev --strictPort --clearScreen false" }
)
$ports = $services.Port
$backendPath = [regex]::Escape($backendDirectory.Replace('\', '/'))
$backendClasses = $backendPath + '/target/classes(?:[;"/\s]|$)'
$backendJarPath = [regex]::Escape($backendJar.Replace('\', '/'))
$frontendModules = [regex]::Escape((Join-Path $frontendDirectory 'node_modules').Replace('\', '/')) + '/'

function Get-DevListeners {
    Get-NetTCPConnection -State Listen | Where-Object LocalPort -In $ports
}

function Test-ProjectListener($listener, $process) {
    $command = $process.CommandLine
    if ($listener.LocalPort -eq 5173) {
        return $process.Name -eq 'node.exe' -and ($command -replace '[\\/]+', '/') -match $frontendModules -and $command -match 'vite'
    }

    if ($process.Name -ne 'java.exe') {
        return $false
    }
    if (($command -replace '[\\/]+', '/') -match ('\s-jar\s+"?' + $backendJarPath + '(?:"|\s|$)')) {
        return $true
    }
    if ($command -notmatch 'io\.github\.aimailabs\.zpdf\.ZpdfCoreApplication') {
        return $false
    }

    # Spring Boot can put the classpath in a temporary Java argument file.
    if ($command -match '"?@"?([^"\r\n]*[\\/]spring-boot-\d+\.argfile)"?') {
        $argFile = $Matches[1]
        if (Test-Path -LiteralPath $argFile -PathType Leaf) {
            $command += ' ' + (Get-Content -LiteralPath $argFile -Raw)
        }
    }
    return ($command -replace '[\\/]+', '/') -match $backendClasses
}

function Get-ProjectListeners($listeners) {
    foreach ($listener in $listeners) {
        $owner = Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)"
        if (!$owner) { continue }
        if (!(Test-ProjectListener $listener $owner)) {
            throw "Port $($listener.LocalPort) is in use by another process (PID $($owner.ProcessId))."
        }
        $listener
    }
}

$mise = (Get-Command mise -CommandType Application | Select-Object -First 1).Source
$null = New-Item -ItemType Directory -Path $devDirectory -Force
$lock = [IO.File]::Open((Join-Path $devDirectory 'launch.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
$started = @()
try {
    $running = Get-ProjectListeners (Get-DevListeners)
    # Reap Maven JVMs left by the previous dev.ps1, including those whose server has exited.
    $legacyLaunchers = Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" | Where-Object {
        ($_.CommandLine -replace '[\\/]+', '/') -match ('-Dmaven\.multiModuleProjectDirectory=' + $backendPath + '(?:"|\s|$)') -and
        $_.CommandLine -match '-Dmvnd\.noDaemon=true\s+spring-boot:run\s+-Dspring-boot\.run\.arguments=--server\.port=8080(?:\s|$)'
    }
    if ($legacyLaunchers) {
        Stop-Process -Id $legacyLaunchers.ProcessId
    }
    if ($running) {
        Write-Host 'Restarting frontend and backend...'
        Get-Process -Id ($running.OwningProcess | Sort-Object -Unique) -ErrorAction SilentlyContinue | Stop-Process
        $deadline = [DateTime]::UtcNow.AddSeconds(10)
        while (Get-DevListeners) {
            if ([DateTime]::UtcNow -ge $deadline) { throw 'The development ports did not close.' }
            Start-Sleep -Milliseconds 250
        }
    } else {
        Write-Host 'Starting frontend and backend...'
    }

    Push-Location $backendDirectory
    try {
        Write-Host 'Building backend...'
        $mvnd = & $mise which mvnd
        if ($LASTEXITCODE -ne 0) { throw 'Could not locate the mvnd installation managed by mise.' }
        $maven = Join-Path (Split-Path (Split-Path $mvnd)) 'mvn/bin/mvn.cmd'
        & $mise exec -- $maven -B '-Dmaven.test.skip=true' "-Dzpdf.build.directory=$buildDirectory" package
        if ($LASTEXITCODE -ne 0) { throw "Backend build failed with exit code $LASTEXITCODE." }
    } finally {
        Pop-Location
    }

    foreach ($service in $services) {
        $service.Process = Start-Process -FilePath $mise -ArgumentList "exec -- $($service.Command)" `
            -WorkingDirectory $service.Directory -NoNewWindow -PassThru
        $started += $service.Process
    }

    $deadline = [DateTime]::UtcNow.AddMinutes(2)
    do {
        foreach ($service in $services) {
            if ($service.Process.HasExited) { throw "$($service.Name) exited with code $($service.Process.ExitCode)." }
        }

        $listeners = @(Get-DevListeners)
        if (@($listeners.LocalPort | Sort-Object -Unique).Count -eq $services.Count) {
            $projectListeners = @(Get-ProjectListeners $listeners)
            if (@($projectListeners.LocalPort | Sort-Object -Unique).Count -eq $services.Count) { break }
        }
        if ([DateTime]::UtcNow -ge $deadline) { throw 'Startup timed out.' }
        Start-Sleep -Milliseconds 500
    } while ($true)

    $lock.Dispose()
    foreach ($service in $services) {
        Write-Host "$($service.Name) http://127.0.0.1:$($service.Port)"
    }
    Write-Host 'Press Ctrl+C to stop both services.'
    while (!($started | Where-Object HasExited)) {
        Start-Sleep -Milliseconds 500
    }
    Write-Host 'A development process exited. Stopping both services.'
} finally {
    try {
        foreach ($process in $started) {
            if (!$process.WaitForExit(1000)) {
                & taskkill.exe /PID $process.Id /T /F 2>$null | Out-Null
            }
        }
    } finally {
        $lock.Dispose()
    }
}
