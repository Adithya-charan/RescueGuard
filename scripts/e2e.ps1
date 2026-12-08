# End-to-end test: the app's HTTP client -> a real local server -> the real database, in a throwaway
# schema (rg_e2e) that is dropped afterwards. Reads secrets from backend\.env without printing them.
# Native tools write progress to stderr, so failures are detected by exit code, not by stream.
$ErrorActionPreference = 'Continue'
$root = Split-Path $PSScriptRoot -Parent
$backend = Join-Path $root 'backend'
$python = Join-Path $backend '.venv\Scripts\python.exe'
$port = 8011

$values = @{}
Get-Content (Join-Path $backend '.env') | Where-Object { $_ -match '^\s*[A-Z_]+=' } | ForEach-Object {
    $name, $value = $_ -split '=', 2
    $values[$name.Trim()] = $value.Trim()
}
$public = (Get-Content (Join-Path $root 'android\authority.properties') |
    Where-Object { $_ -match '^AUTHORITY_PUBLIC_KEY=' }) -replace '^AUTHORITY_PUBLIC_KEY=', '' -replace '\\=', '='

if (-not $env:JAVA_HOME -or $env:JAVA_HOME -notmatch 'jdk-17') {
    $jdk = Get-ChildItem 'C:\Program Files\Eclipse Adoptium' -Filter 'jdk-17*' -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}

$env:DB_SCHEMA = 'rg_e2e'
$server = $null
$code = 1
Push-Location $backend
try {
    & $python -m alembic upgrade head
    if ($LASTEXITCODE -ne 0) { throw 'migration of the test schema failed' }
    $server = Start-Process $python -ArgumentList "-m uvicorn app.main:app --port $port --log-level warning" `
        -WorkingDirectory $backend -PassThru -WindowStyle Hidden
    $ready = $false
    foreach ($attempt in 1..30) {
        try { Invoke-RestMethod "http://127.0.0.1:$port/v1/health" -TimeoutSec 10 | Out-Null; $ready = $true; break }
        catch { Start-Sleep -Seconds 1 }
    }
    if (-not $ready) { throw 'server did not start' }

    $env:RG_LIVE_URL = "http://127.0.0.1:$port/"
    $env:RG_AUTHORITY_PUBLIC = $public
    $env:RG_RESCUER_CODE = $values['RESCUER_ENROLL_CODE']
    $env:RG_OFFICER_CODE = $values['OFFICER_ENROLL_CODE']
    Set-Location (Join-Path $root 'android')
    # --rerun: a live test must never be reported from Gradle's up-to-date cache.
    .\gradlew.bat :app:testDebugUnitTest --rerun --console=plain -q
    $code = $LASTEXITCODE
}
finally {
    if ($server -and -not $server.HasExited) { Stop-Process -Id $server.Id -Force }
    Set-Location $backend
    # Only the schema this script created.
    & $python (Join-Path $PSScriptRoot 'drop_e2e_schema.py')
    Remove-Item Env:RG_LIVE_URL, Env:RG_AUTHORITY_PUBLIC, Env:RG_RESCUER_CODE, Env:RG_OFFICER_CODE, Env:DB_SCHEMA -ErrorAction SilentlyContinue
    Pop-Location
}
exit $code
