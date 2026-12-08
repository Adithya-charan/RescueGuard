# Starts the API where real phones on the same network can reach it, and points the next app build
# at it. Usage:
#     .\scripts\start_backend.ps1                  # this PC's Wi-Fi/Ethernet address, port 8010
#     .\scripts\start_backend.ps1 -Address 100.x.y.z -Port 8020
# Windows may ask whether Python may accept connections: allow it on PRIVATE networks only.
param(
    [string]$Address,
    [int]$Port = 8010
)
$ErrorActionPreference = 'Continue'
$root = Split-Path $PSScriptRoot -Parent
$backend = Join-Path $root 'backend'
$python = Join-Path $backend '.venv\Scripts\python.exe'

if (-not $Address) {
    $Address = Get-NetIPAddress -AddressFamily IPv4 |
        Where-Object { $_.InterfaceAlias -match '^(Wi-Fi|Ethernet)' -and $_.IPAddress -notmatch '^(127|169\.254)\.' } |
        Select-Object -First 1 -ExpandProperty IPAddress
}
if (-not $Address) { Write-Error 'No Wi-Fi or Ethernet address found. Pass -Address.'; exit 1 }
# (Get-NetTCPConnection has been seen to miss a listening server, so ask .NET instead.)
$listening = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
if ($listening | Where-Object { $_.Port -eq $Port }) {
    Write-Error "Port $Port is already in use. If the RescueGrid server is already running, leave it. Otherwise close the program using it."
    exit 1
}

# Only the address line changes; the authority public key written by `python -m app.keys` stays.
$props = Join-Path $root 'android\authority.properties'
if (Test-Path $props) {
    $lines = @(Get-Content $props | Where-Object { $_ -notmatch '^API_BASE_URL=' })
    $lines += "API_BASE_URL=http://${Address}:$Port/"
    [IO.File]::WriteAllLines($props, $lines)
}

Push-Location $backend
try {
    & $python -m alembic upgrade head
    if ($LASTEXITCODE -ne 0) { Write-Error 'Database migration failed; the server was not started.'; exit 1 }
    Write-Host ''
    Write-Host "Server address for phones:  http://${Address}:$Port/"
    Write-Host '  - New debug builds already use it.'
    Write-Host '  - On an installed app: Profile > Connectivity > Server address.'
    Write-Host "  - Check from the phone's browser: http://${Address}:$Port/v1/health"
    Write-Host 'Plain http is for testing on your own network. Use HTTPS hosting for real use.'
    Write-Host ''
    & $python -m uvicorn app.main:app --host 0.0.0.0 --port $Port
}
finally { Pop-Location }
