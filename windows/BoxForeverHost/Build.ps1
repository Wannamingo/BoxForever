param([string]$OutputDirectory = "$PSScriptRoot/dist")

$ErrorActionPreference = 'Stop'
$output = (New-Item -ItemType Directory -Force -Path $OutputDirectory).FullName
$work = (New-Item -ItemType Directory -Force -Path (Join-Path $output 'build')).FullName
$icon = (Resolve-Path "$PSScriptRoot/../../android/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png").Path
$asset = Join-Path $work 'boxforever.png'
Copy-Item -LiteralPath $icon -Destination $asset -Force

python -m PyInstaller --noconfirm --onefile --windowed --name 'BoxForever Host' `
  --icon $icon --add-data "$asset;." --distpath $output --workpath $work --specpath $work `
  "$PSScriptRoot/BoxForeverHost.pyw"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
