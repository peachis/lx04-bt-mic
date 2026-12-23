$ErrorActionPreference = 'Stop'
$app = "$env:LOCALAPPDATA\LX04Mic"
$cable = Get-PnpDevice -Class AudioEndpoint -Status OK -ErrorAction SilentlyContinue | Where-Object FriendlyName -like 'CABLE Output*'
if (!$cable) {
    Write-Host '还没有安装虚拟麦克风 VB-CABLE。'
    Write-Host '请在打开的官网下载，解压后以管理员身份运行 VBCABLE_Setup_x64.exe，重启电脑，再运行本脚本。'
    Start-Process 'https://vb-audio.com/Cable/'
    return
}

Get-Process lx04-mic -ErrorAction SilentlyContinue | ForEach-Object { Stop-Process -Id $_.Id -Force }
Start-Sleep 1
New-Item -ItemType Directory -Force $app | Out-Null
Copy-Item "$PSScriptRoot\lx04-mic.exe" $app -Force
$link = (New-Object -ComObject WScript.Shell).CreateShortcut("$([Environment]::GetFolderPath('Startup'))\LX04 Mic.lnk")
$link.TargetPath = "$app\lx04-mic.exe"
$link.WorkingDirectory = $app
$link.Save()
Start-Process "$app\lx04-mic.exe" -WorkingDirectory $app

Write-Host '安装完成，以后登录 Windows 时会自动启动。'
Write-Host '请在声音设置里选：输出 = 小爱触屏音箱，输入 = CABLE Output'
Start-Process 'ms-settings:sound'
