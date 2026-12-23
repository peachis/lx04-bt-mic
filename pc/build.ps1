# Builds pc\dist: a folder to copy to any Windows PC. Needs Python 3.12 (audioop was removed in 3.13).
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!(Test-Path .venv)) { python -m venv .venv }
& .venv\Scripts\python.exe -W ignore -c "import audioop"
if ($LASTEXITCODE) { throw 'Use Python 3.12 or older.' }
& .venv\Scripts\python.exe -m pip install --quiet -r requirements.txt pyinstaller
& .venv\Scripts\python.exe -m PyInstaller --noconfirm --clean --onefile --noconsole --exclude-module numpy --name lx04-mic --workpath build --specpath build lx04_bt.py
if ($LASTEXITCODE) { throw 'PyInstaller failed' }
Copy-Item install.bat, install.ps1 dist
Get-ChildItem dist | Select-Object Name, Length
