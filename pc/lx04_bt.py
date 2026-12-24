"""Use the LX04 as a Windows microphone over Bluetooth: LX04 app -> RFCOMM -> VB-CABLE.

Pair the speaker in Windows first. Playback uses normal Bluetooth audio; pick "CABLE Output" as the mic.
Run:   pythonw lx04_bt.py         (keeps reconnecting)
Check: python lx04_bt.py --check
"""
import array
import audioop
import collections
import os
import socket
import struct
import sys
import time
import winreg

import sounddevice as sd

NAME = "小爱触屏音箱"
CHANNEL = 22
RATE = 16000
PACKET = 320  # 40 ms of mono 4-bit IMA ADPCM
BLOCK = PACKET * 4  # the same as s16le
START_BLOCKS = 3  # buffer 120 ms before playing to ride out Bluetooth jitter
MAX_BLOCKS = 10  # drop the oldest audio beyond 400 ms so delay cannot build up
LAST_ERROR = os.path.join(os.environ["LOCALAPPDATA"], "LX04Mic", "last-error.txt")  # the exe has no console
PAIRED = r"SYSTEM\CurrentControlSet\Services\BTHPORT\Parameters\Devices"


def speaker():
    with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, PAIRED) as devices:
        for i in range(winreg.QueryInfoKey(devices)[0]):
            mac = winreg.EnumKey(devices, i)
            try:
                with winreg.OpenKey(devices, mac) as key:
                    name = winreg.QueryValueEx(key, "Name")[0].rstrip(b"\0").decode("utf-8", "replace")
            except OSError:
                continue
            if name.startswith(NAME):
                return ":".join(mac[j:j + 2] for j in range(0, 12, 2))
    raise RuntimeError("没有找到已配对的小爱触屏音箱")


def cable():
    for i, d in enumerate(sd.query_devices()):
        if d["name"].startswith("CABLE Input") and "WASAPI" in sd.query_hostapis(d["hostapi"])["name"]:
            return i
    raise RuntimeError("没有找到 CABLE Input，请先安装 VB-CABLE 并重启电脑")


class Player:
    """Jitter buffer: starts after START_BLOCKS and re-buffers after running dry."""

    def __init__(self):
        self.queue = collections.deque(maxlen=MAX_BLOCKS)
        self.playing = False
        self.underruns = 0

    def __call__(self, out, *_):
        if not self.playing and len(self.queue) >= START_BLOCKS:
            self.playing = True
        if self.playing and self.queue:
            out[:] = self.queue.popleft()
            return
        self.underruns += self.playing
        self.playing = False
        out[:] = bytes(len(out))


def session(on_block=None, seconds=None):
    """Stream until the speaker disconnects (or for `seconds`). Returns the underrun count."""
    player, device, address = Player(), cable(), speaker()
    with socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM) as link:
        link.settimeout(15)
        link.connect((address, CHANNEL))
        link.sendall(struct.pack(">q", int(time.time())))
        link.settimeout(5)  # the speaker needs about 2 s to open its microphone
        end = time.monotonic() + seconds if seconds else None
        with sd.RawOutputStream(samplerate=RATE, blocksize=BLOCK // 2, device=device, channels=1, dtype="int16",
                                callback=player, extra_settings=sd.WasapiSettings(auto_convert=True)) as stream:
            pending, state = b"", None
            while end is None or time.monotonic() < end:
                if not stream.active:
                    raise RuntimeError("CABLE Input 已停止")
                chunk = link.recv(4096)
                if not chunk:
                    break
                link.settimeout(3)  # reconnect if the link stalls, e.g. when playback starts
                pending += chunk
                while len(pending) >= PACKET:
                    block, state = audioop.adpcm2lin(pending[:PACKET], 2, state)
                    pending = pending[PACKET:]
                    player.queue.append(block)
                    if on_block:
                        on_block(block)
    return player.underruns


def check():
    p, out = Player(), bytearray(4)
    p(out); assert out == bytes(4) and p.underruns == 0
    p.queue.extend([b"abcd"] * START_BLOCKS)
    for _ in range(START_BLOCKS):
        p(out); assert out == b"abcd"
    p(out); assert out == bytes(4) and p.underruns == 1

    peaks, times = [], []
    started = time.monotonic()
    underruns = session(lambda b: (peaks.append(max(map(abs, array.array("h", b)))), times.append(time.monotonic())), 15)
    assert len(peaks) > 50, f"采集太短：{len(peaks) / 25:.1f} 秒"
    assert max(peaks) > 20, "录到的是静音"
    gaps = [b - a for a, b in zip(times, times[1:])]
    print(f"OK：首包 {times[0] - started:.1f} 秒，音频 {len(peaks) / 25:.1f} 秒 / 实际 {times[-1] - times[0]:.1f} 秒，"
          f"峰值 {max(peaks)}，最大间隔 {max(gaps) * 1000:.0f} ms，断续 {underruns} 次")


def report(error):
    line = time.strftime("%Y-%m-%d %H:%M:%S ") + str(error)
    if sys.stderr:
        print(line, file=sys.stderr, flush=True)
    try:
        os.makedirs(os.path.dirname(LAST_ERROR), exist_ok=True)
        with open(LAST_ERROR, "w", encoding="utf-8") as f:
            f.write(line)
    except OSError:
        pass


def main():
    while True:
        try:
            if not sd._initialized:
                sd._initialize()
            session()
        except (OSError, RuntimeError, sd.PortAudioError) as error:
            report(error)
            if sd._initialized:
                sd._terminate()  # PortAudio lists devices only once; start afresh to see new ones
        time.sleep(3)


if __name__ == "__main__":
    try:
        check() if "--check" in sys.argv else main()
    except KeyboardInterrupt:
        pass
