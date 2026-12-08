# Gives the server on this computer a temporary public https address, so phones on mobile data or
# another Wi-Fi can reach it. Start scripts\start_backend.ps1 first, then:
#     .\scripts\start_public.ps1
# Type the printed https://....trycloudflare.com address into each phone:
#     Profile > Connection and sync > Server address > Save and test
# The address is new every time this starts, and anyone who has it can reach the server while it
# runs. For testing only. Press Ctrl+C to close the link.
#
# Needs .tools\cloudflared\cloudflared.exe: cloudflared-windows-amd64.exe, renamed, from
# https://github.com/cloudflare/cloudflared/releases
$ErrorActionPreference = 'Continue'
$root = Split-Path $PSScriptRoot -Parent
$tool = Join-Path $root '.tools\cloudflared\cloudflared.exe'
$port = 8010   # RescueGrid's own port

if (-not (Test-Path $tool)) { Write-Error "cloudflared is not at $tool"; exit 1 }
# Ask the server itself, so that some other program on the port is never published by mistake.
try { $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/v1/health" -TimeoutSec 30 } catch { $health = $null }
if (-not ($health -and $health.configured)) {
    Write-Error "The RescueGrid server is not answering on port $port. Run scripts\start_backend.ps1 first."; exit 1
}
# http2 uses TCP: many college, office and hotel networks block the default (QUIC over UDP).
& $tool tunnel --no-autoupdate --protocol http2 --url "http://127.0.0.1:$port"
