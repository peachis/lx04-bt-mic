# LX04 Bluetooth Microphone

[中文](README.md) · **English**

Turns a rooted Xiaomi XiaoAI Touchscreen Speaker (LX04) into a **Bluetooth speaker plus a high-quality microphone** for your PC, and an offline clock.

![Screen](docs/screen.png)

With ordinary Bluetooth, turning on the microphone drops playback to phone-call quality. Here playback stays on A2DP while the microphone uses a separate RFCOMM data channel, so playback never drops to call mode. No USB cable or Wi-Fi needed. Both share one Bluetooth radio, so a weak signal affects both.

The on-screen text is in Chinese only.

## Features

- Microphone: 16 kHz, compressed to 64 kbps with IMA ADPCM, shown on the PC as `CABLE Output`
- Echo cancellation: subtracts whatever the speaker is playing from the microphone
- Live spectrum, level and 30-second peak for both playback and microphone
- Microphone switch, full mute, volume, and playback device picker
- Starts on boot and reconnects by itself; the PC sets the clock when it connects
- Playback and microphone can use different devices, e.g. music from a phone while a PC records

## Requirements

- An LX04 on Android 8.1 with **adbd running as root, without authentication,** on its own `127.0.0.1:5555`. The app uses it to run the system's `tinycap` and `iptables`. This project provides neither firmware nor flashing instructions
- Windows 10/11 and [VB-CABLE](https://vb-audio.com/Cable/) (download it from the official site; donationware, see its [licensing terms](https://vb-audio.com/Services/licensing.htm) for work or commercial use)
- The speaker's Bluetooth name must start with `小爱触屏音箱` (the default). If you renamed it, change `NAME` in `pc\lx04_bt.py`

Tested on a single LX04 only.

## Build and install

Speaker app. Needs JDK 11+, Android build-tools 28+, the android-27 platform and `adb` (platform-tools), with the speaker connected over USB:

```powershell
$env:ANDROID_HOME = 'C:\Android\Sdk'
powershell -ExecutionPolicy Bypass -File app\build.ps1
adb install -r app\lx04-mic.apk
adb shell cmd package set-home-activity com.lx04.mic/.Main
adb shell am start -n com.lx04.mic/.Main
```

`JAVA_HOME` must point to the JDK. The first build creates a signing key, `app\key.jks`; updates must use the same one.

PC program. Needs Python 3.9 to 3.12, preferably 3.12:

```powershell
powershell -ExecutionPolicy Bypass -File pc\build.ps1
```

Copy the resulting `pc\dist` folder to your own PC, pair the speaker in Windows, then run `install.bat`. In sound settings, choose the speaker as output and `CABLE Output` as input.

Self-checks: the speaker build runs its own; for the PC side, pair the speaker, install VB-CABLE, make sure `lx04-mic.exe` is not running, then run `pc\.venv\Scripts\python.exe pc\lx04_bt.py --check`. If `lx04-mic.exe` cannot connect, the reason is in `%LOCALAPPDATA%\LX04Mic\last-error.txt`.

Before publishing a built exe, add the licences of Python, PortAudio and the other bundled components. When sharing the APK, keep the licence files inside it.

## Security

- **Root adbd without authentication is dangerous**: any device on the same network can take full control of the speaker. Once running, the app uses `iptables` to restrict port 5555 to the speaker itself, rechecks it regularly and warns on screen if that fails. There is still a gap between boot and app start, and other apps on the speaker can still reach the port, so keep it off Wi-Fi
- The app stops `mivpm`, the XiaoAI wake-word service, because it holds the microphone
- Switching the microphone off on screen ends the recording process
- The microphone channel refuses unpaired devices and serves one at a time. **Any paired device can use it**, including a guest's phone, so unpair devices you no longer trust in system settings
- The microphone is on by default. Follow local law on recording or relaying other people's conversations, and get consent where required

## Known limitations

- Phones can only use the hands-free microphone, which is untested
- The speaker does not keep time without power; after a power cut the clock appears once a PC connects
- Playback stutters if the PC's Bluetooth antenna is missing or loose

## Credits and disclaimer

- The `tinycap` parameters and the fact that `mivpm` holds the microphone were learned from [LX04-BRIDGE](https://github.com/ndpyzwy-0w0/LX04-BRIDGE) (Apache-2.0); the capture command is adapted from it
- Icons are from Google's [Material Icons](https://github.com/google/material-design-icons), [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0)
- Everything else is under the [MIT](LICENSE) license; third-party material is listed in [NOTICE](NOTICE)

This is a personal project, not affiliated with or endorsed by Xiaomi or VB-Audio. Names and marks such as "Xiaomi", "XiaoAI" and "Bluetooth" belong to their respective owners and are used only to describe compatible hardware. The repository contains no firmware or third-party programs. Modifying a device may void its warranty or damage it; proceed at your own risk.
