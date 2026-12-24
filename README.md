# LX04 蓝牙麦克风

**中文** · [English](README.en.md)

把已 root 的小爱触屏音箱（LX04）变成电脑的**蓝牙音箱 + 高音质麦克风**，同时当一个离线时钟。

![界面](docs/screen.png)

普通蓝牙一开麦克风，播放就会降成通话音质。这里播放照旧走 A2DP，麦克风另走一条 RFCOMM 数据通道，两边互不影响，也不需要 USB 线或 Wi-Fi。

## 功能

- 麦克风：16 kHz，IMA ADPCM 压缩到 64 kbps，在电脑上显示为 `CABLE Output`
- 回声消除：从麦克风里减掉音箱正在播放的声音
- 播放和麦克风的实时频谱、分贝、30 秒最高值
- 麦克风开关、整机静音、音量、播放设备切换
- 开机自动运行，自动重连；电脑连上时顺便校时
- 播放和麦克风可以来自不同设备，例如手机放歌、电脑录音

## 需要什么

- LX04，Android 8.1，并且本机 `127.0.0.1:5555` 上有**以 root 运行、免授权的 adbd**。App 靠它调用系统自带的 `tinycap` 和 `iptables`。本项目不提供固件，也不提供刷机方法
- Windows 10/11，以及 [VB-CABLE](https://vb-audio.com/Cable/)（请从官网下载）

只在一台 LX04 上测试过。

## 编译和安装

音箱端，需要 JDK 11+、Android build-tools 和 android-27 平台：

```powershell
$env:ANDROID_HOME = 'C:\Android\Sdk'
powershell -ExecutionPolicy Bypass -File app\build.ps1
adb install -r app\lx04-mic.apk
adb shell cmd package set-home-activity com.lx04.mic/.Main
```

`JAVA_HOME` 要指向 JDK 目录。

电脑端，需要 Python 3.12：

```powershell
powershell -ExecutionPolicy Bypass -File pc\build.ps1
```

把生成的 `pc\dist` 拷到要用的电脑，先在 Windows 里配对音箱，再运行 `install.bat`。声音设置里，输出选音箱，输入选 `CABLE Output`。

自检：音箱端编译时会自动运行；电脑端连着音箱时运行 `python pc\lx04_bt.py --check`。

## 安全

- **免授权的 root adbd 很危险**：同一网络里的任何设备都能完全控制音箱。App 启动后会用 `iptables` 只允许本机访问 5555 端口，但开机到 App 启动之间有空档，建议音箱不要连 Wi-Fi
- App 会停掉小爱的唤醒服务 `mivpm`，因为它占用麦克风
- 界面上关掉麦克风时，录音进程会真正退出
- 麦克风通道只接受已配对的设备，一次一台

## 已知限制

- 手机只能用蓝牙免提的麦克风，这条路没有验证过
- 音箱没有断电走时，断电后要等电脑连上才显示时间
- 电脑的蓝牙天线没接好时，播放会断断续续

## 致谢和声明

- `tinycap` 的参数和 `mivpm` 占用麦克风这一点，参考了 [LX04-BRIDGE](https://github.com/ndpyzwy-0w0/LX04-BRIDGE)（Apache-2.0），其中录音命令由它改写而来
- 图标来自 Google [Material Icons](https://github.com/google/material-design-icons)，[Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0)
- 其余代码采用 [MIT](LICENSE) 许可，第三方内容见 [NOTICE](NOTICE)

这是个人项目，与小米公司、VB-Audio 没有任何关联，也未获其认可。“小米”“小爱”等名称归各自权利人所有，这里只用来说明兼容的设备。仓库不包含任何固件或第三方程序。改装设备可能失去保修或损坏，风险自负。
