<#
.SYNOPSIS
    Starts the Game Asset Browser server (web UI + MCP endpoint).

.DESCRIPTION
    Builds if needed, then serves http://127.0.0.1:<port> with MCP at /mcp.
    An incremental scan of the library runs on startup unless -NoScan is given.
    Press Ctrl+C to stop.

.EXAMPLE
    .\start-server.ps1
    .\start-server.ps1 -Port 8080 -NoScan
#>
param(
    # Port to listen on (default: the port in config.toml, normally 7420).
    [int]$Port,
    # Skip the startup scan (faster start; use when the library hasn't changed).
    [switch]$NoScan,
    # Skip rebuilding the web UI (backend-only changes).
    [switch]$SkipUi
)

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$serveArgs = @('serve')
if ($Port) { $serveArgs += '--port', $Port }
if ($NoScan) { $serveArgs += '--no-scan' }

$gradleArgs = @('run', '--console=plain', "--args=$($serveArgs -join ' ')")
if ($SkipUi) { $gradleArgs += '-PskipUi' }

& "$PSScriptRoot\gradlew.bat" @gradleArgs
exit $LASTEXITCODE
