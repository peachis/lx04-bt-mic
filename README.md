# LX04 蓝牙麦克风

**中文** · [English](README.en.md)

把已 root 的小爱触屏音箱（LX04）变成电脑的**蓝牙音箱 + 高音质麦克风**，同时当一个离线时钟。

![界面](docs/screen.png)

普通蓝牙一开麦克风，播放就会降成通话音质。这里播放照旧走 A2DP，麦克风另走一条 RFCOMM 数据通道，所以播放不会被切到通话模式，也不需要 USB 线或 Wi-Fi。两边共用同一个蓝牙信号，信号差时都会受影响。

## 功能

- 麦克风：16 kHz，IMA ADPCM 压缩到 64 kbps，在电脑上显示为 `CABLE Output`
- 回声消除：从麦克风里减掉音箱正在播放的声音
- 播放和麦克风的实时频谱、分贝、30 秒最高值
- 麦克风开关、整机静音、音量、播放设备切换
- 开机自动运行，自动重连；电脑连上时顺便校时
- 播放和麦克风可以来自不同设备，例如手机放歌、电脑录音

## 需要什么

- LX04，Android 8.1，并且本机 `127.0.0.1:5555` 上有**以 root 运行、免授权的 adbd**。App 靠它调用系统自带的 `tinycap` 和 `iptables`。本项目不提供固件，也不提供刷机方法
- Windows 10/11，以及 [VB-CABLE](https://vb-audio.com/Cable/)（请从官网下载；捐赠软件，办公或商业用途请先看[授权说明](https://vb-audio.com/Services/licensing.htm)）
- 音箱的蓝牙名称要以 `小爱触屏音箱` 开头（默认就是），改过名的话请修改 `pc\lx04_bt.py` 里的 `NAME`

只在一台 LX04 上测试过。

## 编译和安装

音箱端，需要 JDK 11+、Android build-tools 28+、android-27 平台，以及 `adb`（platform-tools），音箱要用 USB 连着电脑：

```powershell
$env:ANDROID_HOME = 'C:\Android\Sdk'
powershell -ExecutionPolicy Bypass -File app\build.ps1
adb install -r app\lx04-mic.apk
adb shell cmd package set-home-activity com.lx04.mic/.Main
adb shell am start -n com.lx04.mic/.Main
```

`JAVA_HOME` 要指向 JDK 目录。首次编译会生成签名密钥 `app\key.jks`，以后更新要用同一个。

电脑端，需要 Python 3.9 到 3.12，推荐 3.12：

```powershell
powershell -ExecutionPolicy Bypass -File pc\build.ps1
```

把生成的 `pc\dist` 拷到自己要用的电脑，先在 Windows 里配对音箱，再运行 `install.bat`。声音设置里，输出选音箱，输入选 `CABLE Output`。

自检：音箱端编译时会自动运行；电脑端先配对音箱、装好 VB-CABLE，并且没有运行 `lx04-mic.exe` 时，运行 `pc\.venv\Scripts\python.exe pc\lx04_bt.py --check`。如果 `lx04-mic.exe` 连不上，原因写在 `%LOCALAPPDATA%\LX04Mic\last-error.txt`。

要公开分发编译好的 exe，得先补上 Python、PortAudio 等组件的许可证；分发 APK 要保留其中的许可证文件。

## 安全

- **免授权的 root adbd 很危险**：同一网络里的任何设备都能完全控制音箱。App 启动后会用 `iptables` 只允许本机访问 5555 端口，并定期检查，封不住时会在屏幕上警告。但开机到 App 启动之间有空档，音箱上的其他 App 也仍能访问，建议不要连 Wi-Fi
- App 会停掉小爱的唤醒服务 `mivpm`，因为它占用麦克风
- 界面上关掉麦克风时，录音进程会被结束
- 麦克风通道拒绝未配对的设备，一次只连一台。但**任何配对过的设备都能连**，包括客人的手机，不再信任的设备请在系统设置里取消配对
- 麦克风默认开启。录音或转发他人谈话前，请遵守当地法律，需要时先征得同意

## 已知限制

- 手机只能用蓝牙免提的麦克风，这条路没有验证过
- 音箱没有断电走时，断电后要等电脑连上才显示时间
- 电脑的蓝牙天线没接好时，播放会断断续续

## 致谢和声明

- `tinycap` 的参数和 `mivpm` 占用麦克风这一点，参考了 [LX04-BRIDGE](https://github.com/ndpyzwy-0w0/LX04-BRIDGE)（Apache-2.0），其中录音命令由它改写而来
- 图标来自 Google [Material Icons](https://github.com/google/material-design-icons)，[Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0)
- 其余代码采用 [MIT](LICENSE) 许可，第三方内容见 [NOTICE](NOTICE)

这是个人项目，与小米公司、VB-Audio 没有任何关联，也未获其认可。“小米”“小爱”“Bluetooth”等名称和标志归各自权利人所有，这里只用来说明兼容的设备。仓库不包含任何固件或第三方程序。改装设备可能失去保修或损坏，风险自负。
