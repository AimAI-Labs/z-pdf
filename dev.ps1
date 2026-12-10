$ErrorActionPreference = 'Stop'

$services = @(
    @{
        Name = 'backend'
        Port = 8080
        Directory = Join-Path $PSScriptRoot 'backend'
        # Keep the backend in the launcher tree so failed startup can stop it.
        Command = 'cmd.exe /d /s /c "set MVND_CLIENT=jvm&& mvnd.cmd -Dmvnd.noDaemon=true spring-boot:run -Dspring-boot.run.arguments=--server.port=8080"'
    }
    @{ Name = 'frontend'; Port = 5173; Directory = $PSScriptRoot; Command = 'pnpm dev:frontend --strictPort' }
)
$ports = $services.Port
$backendClasses = [regex]::Escape((Join-Path $PSScriptRoot 'backend/target/classes').Replace('\', '/')) + '(?:[;"/\s]|$)'
$frontendModules = [regex]::Escape((Join-Path $PSScriptRoot 'frontend/node_modules').Replace('\', '/')) + '/'

function Get-DevListeners {
    Get-NetTCPConnection -State Listen | Where-Object LocalPort -In $ports
}

function Test-ProjectListener($listener, $process) {
    $command = $process.CommandLine
    if ($listener.LocalPort -eq 5173) {
        return $process.Name -eq 'node.exe' -and ($command -replace '[\\/]+', '/') -match $frontendModules -and $command -match 'vite'
    }

    if ($process.Name -ne 'java.exe' -or $command -notmatch 'io\.github\.aimailabs\.zpdf\.ZpdfCoreApplication') {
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
$logDirectory = Join-Path $PSScriptRoot 'dist/dev'
$null = New-Item -ItemType Directory -Path $logDirectory -Force
$lock = [IO.File]::Open((Join-Path $logDirectory 'launch.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
$started = @()
try {
    $running = Get-ProjectListeners (Get-DevListeners)
    if ($running) {
        Write-Host 'Restarting frontend and backend...'
        Stop-Process -Id ($running.OwningProcess | Sort-Object -Unique)
        $deadline = [DateTime]::UtcNow.AddSeconds(10)
        while (Get-DevListeners) {
            if ([DateTime]::UtcNow -ge $deadline) { throw 'The development ports did not close.' }
            Start-Sleep -Milliseconds 250
        }
    } else {
        Write-Host 'Starting frontend and backend...'
    }

    foreach ($service in $services) {
        $service.Process = Start-Process -FilePath $mise -ArgumentList "exec -- $($service.Command)" `
            -WorkingDirectory $service.Directory -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $logDirectory "$($service.Name).log") `
            -RedirectStandardError (Join-Path $logDirectory "$($service.Name).err.log")
        $started += $service.Process
    }

    $deadline = [DateTime]::UtcNow.AddMinutes(2)
    do {
        foreach ($service in $services) {
            if ($service.Process.HasExited) { throw "$($service.Name) exited. See $logDirectory for logs." }
        }

        $listeners = @(Get-DevListeners)
        if (@($listeners.LocalPort | Sort-Object -Unique).Count -eq $services.Count) {
            $projectListeners = @(Get-ProjectListeners $listeners)
            if (@($projectListeners.LocalPort | Sort-Object -Unique).Count -eq $services.Count) { break }
        }
        if ([DateTime]::UtcNow -ge $deadline) { throw "Startup timed out. See $logDirectory for logs." }
        Start-Sleep -Milliseconds 500
    } while ($true)

    foreach ($service in $services) {
        Write-Host "$($service.Name) http://127.0.0.1:$($service.Port)"
    }
    Write-Host "Logs in $logDirectory"
} catch {
    foreach ($process in $started) {
        if (!$process.HasExited) {
            & taskkill.exe /PID $process.Id /T /F | Out-Null
        }
    }
    throw
} finally {
    $lock.Dispose()
}
