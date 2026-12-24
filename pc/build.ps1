# Builds pc\dist: a folder to copy to your own PCs. Needs Python 3.9 to 3.12 (audioop was removed in 3.13).
# Publishing the exe is different: it bundles Python, PortAudio and others, whose licence texts must then be added.
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
function Check($what) { if ($LASTEXITCODE) { throw "$what failed" } }
if (!(Test-Path .venv)) {
    python -W ignore -c "import audioop, socket; socket.AF_BLUETOOTH"; Check 'Python 3.9 to 3.12 check'
    python -m venv .venv; Check 'venv'
}
& .venv\Scripts\python.exe -m pip install --quiet -r requirements.txt pyinstaller; Check 'pip'
# sounddevice also ships a PortAudio build with Steinberg's ASIO SDK, which has its own licence and is not used here.
Remove-Item .venv\Lib\site-packages\_sounddevice_data\portaudio-binaries\*asio* -ErrorAction SilentlyContinue
& .venv\Scripts\python.exe -m PyInstaller --noconfirm --clean --onefile --noconsole --exclude-module numpy --name lx04-mic --workpath build --specpath build lx04_bt.py; Check 'PyInstaller'
Copy-Item install.bat, install.ps1, ..\LICENSE dist
Get-ChildItem dist | Select-Object Name, Length
