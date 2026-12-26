param(
    [switch]$Clean,
    [string]$ToolBin = $env:BRZ_W64DEVKIT_BIN
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
if (-not $ToolBin) { $ToolBin = Join-Path $projectRoot 'tools\.cache\w64devkit\bin' }
$make = Join-Path $ToolBin 'make.exe'
$toolArg = "TOOLBIN=$($ToolBin.Replace('\','/'))"
$previousPath = $env:Path

if (-not (Test-Path -LiteralPath $make)) {
    throw 'Portable GCC is missing. Download/extract w64devkit into tools\.cache\w64devkit first.'
}

Push-Location $projectRoot
try {
    $env:Path = "$ToolBin;$env:Path"
    if ($Clean) {
        & $make -f simulator/Makefile $toolArg clean
        if ($LASTEXITCODE -ne 0) { throw 'Native simulator clean failed.' }
    }
    $projectConfig = Get-Content -LiteralPath 'firmware/CMakeLists.txt' -Raw
    $version = [regex]::Match($projectConfig, 'set\(PROJECT_VER\s+"([^"]+)"\)').Groups[1].Value
    if (!$version) { throw 'Firmware version missing in firmware/CMakeLists.txt.' }
    & $make -f simulator/Makefile $toolArg -j ([Environment]::ProcessorCount) "PREVIEW_FW_VERSION=$version"
    if ($LASTEXITCODE -ne 0) { throw 'Native simulator build failed.' }
}
finally {
    $env:Path = $previousPath
    Pop-Location
}
