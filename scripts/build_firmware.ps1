[CmdletBinding()]
param(
    [string]$BuildDir
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$config = Get-Content -LiteralPath (Join-Path $root 'config/project.json') -Raw | ConvertFrom-Json
$project = Join-Path $root $config.idf_project
$defaults = (Resolve-Path -LiteralPath (Join-Path $root $config.release_defaults)).Path
if (-not $BuildDir) { $BuildDir = Join-Path $project 'build_release' }
$build = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BuildDir)
if (-not $env:IDF_PATH) { throw 'Start an ESP-IDF 5.5.3 PowerShell environment first.' }
$idf = Join-Path $env:IDF_PATH 'tools/idf.py'
if (-not (Test-Path -LiteralPath $idf)) { throw "Cannot locate $idf" }

# Isolate release settings from the developer's menuconfig and default build.
$settings = Join-Path $build 'sdkconfig'
if (Test-Path -LiteralPath $settings) {
    $saved = Get-Content -LiteralPath $settings -Raw
    if ($saved -notmatch '(?m)^CONFIG_IDF_TARGET="esp32s3"\r?$' -or
        $saved -notmatch '(?m)^CONFIG_OBD_BOARD_AMOLED_175=y\r?$') {
        throw 'Incompatible cached sdkconfig. Choose a fresh -BuildDir.'
    }
}
& python (Join-Path $PSScriptRoot 'check_protocol.py')
if ($LASTEXITCODE -ne 0) { throw 'Protocol check failed.' }
$arguments = @('-C', $project, '-B', $build, '-D', 'IDF_TARGET=esp32s3',
    '-D', "SDKCONFIG=$settings", '-D', "SDKCONFIG_DEFAULTS=$defaults")
& python $idf @arguments reconfigure build
if ($LASTEXITCODE -ne 0) { throw 'Firmware build failed.' }
& python (Join-Path $PSScriptRoot 'verify_firmware.py') --build-dir $build
if ($LASTEXITCODE -ne 0) { throw 'Firmware verification failed.' }
