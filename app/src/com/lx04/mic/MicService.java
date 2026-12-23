package com.lx04.mic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.util.Log;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Sends 16 kHz mono audio to a paired PC over RFCOMM and keeps Bluetooth playback connected. */
public class MicService extends Service {
    static final int CHANNEL = 22, RATE = 16000;
    /** Speech measured -37 dBFS RMS on this unit, too quiet for dictation: +18 dB. */
    private static final int GAIN = 8;

    static volatile boolean micOn = true, clean = true;
    static volatile String micPeer;
    static volatile BluetoothDevice player;
    private static volatile MicService self;
    private static volatile long pairingUntil;
    private static final int PAIRING_SECONDS = 120;
    static volatile boolean visible;
    private static volatile Echo echo;
    private static volatile boolean inCall;
    private static final String CALL_AUDIO = "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED";
    static final Meter mic = new Meter(RATE, 512), play = new Meter(48000, 1024);

    private static final String TAG = "lx04-mic";
    private static final int A2DP_SINK = 11;
    // mivpm is XiaoAi's always-listening wake word engine; it is useless offline and holds the mic.
    private static final String SECURE =
            "stop mivpm; for t in iptables ip6tables; do r='INPUT ! -i lo -p tcp --dport 5555 -j DROP'; "
            + "$t -C $r 2>/dev/null || $t -I $r; done; iptables -S INPUT | grep -c 5555";
    private static final String CAPTURE = "stop mivpm; killall tinycap 2>/dev/null; sleep 0.3; "
            + "exec tinycap /proc/self/fd/1 -D 0 -d 1 -c 1 -r 48000 -b 16 -T 86400 2>/dev/null";
    /** The sound card's own playback loopback: feeds the output meter and the echo canceller. */
    private static final String LOOPBACK =
            "exec tinycap /proc/self/fd/1 -D 0 -d 3 -c 2 -r 48000 -b 16 -T 86400 2>/dev/null";

    private final BluetoothAdapter bluetooth = BluetoothAdapter.getDefaultAdapter();
    private volatile BluetoothProfile sink;

    static void setMic(Context c, boolean on) {
        micOn = on;
        c.getSharedPreferences("lx04", MODE_PRIVATE).edit().putBoolean("mic", on).apply();
    }

    static void setClean(Context c, boolean on) {
        clean = on;
        c.getSharedPreferences("lx04", MODE_PRIVATE).edit().putBoolean("clean", on).apply();
    }

    @Override public void onCreate() {
        self = this;
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction("android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED");
        f.addAction(CALL_AUDIO);
        registerReceiver(events, f);
        clean = getSharedPreferences("lx04", MODE_PRIVATE).getBoolean("clean", true);
        micOn = getSharedPreferences("lx04", MODE_PRIVATE).getBoolean("mic", true);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("mic", "麦克风", NotificationManager.IMPORTANCE_MIN));
        startForeground(1, new Notification.Builder(this, "mic")
                .setSmallIcon(R.drawable.mic).setContentTitle("LX04 麦克风").build());
        bluetooth.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) { sink = proxy; }
            @Override public void onServiceDisconnected(int profile) { sink = null; }
        }, A2DP_SINK);
        new Thread(this::serve, "mic-server").start();
        new Thread(this::keep, "keeper").start();
        new Thread(MicService::meterPlayback, "play-meter").start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) { return START_STICKY; }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void serve() {
        while (true) {
            try (BluetoothServerSocket server = (BluetoothServerSocket) BluetoothAdapter.class
                    .getMethod("listenUsingRfcommOn", int.class).invoke(bluetooth, CHANNEL);
                 BluetoothSocket pc = server.accept()) {
                server.close();
                stream(pc);
            } catch (Exception e) {
                Log.w(TAG, "server", e);
            }
            micPeer = null;
            sleep(1000);
        }
    }

    /** The PC opens with its UTC time as a big-endian long; everything after that is IMA ADPCM to the PC. */
    private void stream(BluetoothSocket pc) throws IOException {
        long now = new DataInputStream(pc.getInputStream()).readLong();
        if (now > 1700000000L && now < 4000000000L) Adb.run("date -u @" + now);
        micPeer = pc.getRemoteDevice().getName();
        Log.i(TAG, "connected " + micPeer);
        Adpcm out = new Adpcm(pc.getOutputStream());
        while (true) {
            if (listening()) capture(out);
            else silence(out);
        }
    }

    /** Keeps the link alive with silence; tinycap is not running, so nothing is recorded. */
    private static void silence(Adpcm out) throws IOException {
        for (long next = System.nanoTime(); !listening(); next += 20_000_000) {
            for (int i = 0; i < RATE / 50; i++) out.write(0);
            sleep(Math.max(0, (next - System.nanoTime()) / 1_000_000));
        }
    }

    private static void capture(Adpcm out) throws IOException {
        try (Adb in = open(CAPTURE)) {
            readFully(in, new byte[96000]); // the ADC pops for about a second after opening
            pump(in, out);
        } finally {
            Adb.run("killall tinycap 2>/dev/null; true");
        }
    }

    private static Adb open(String capture) throws IOException {
        Adb in = new Adb(capture);
        for (int c; (c = in.read()) != '\n'; )
            if (c < 0) {
                in.close();
                throw new IOException("tinycap did not start");
            }
        return in;
    }

    private static boolean wantPlayback() { return player != null && (visible || echo != null); }

    private static void meterPlayback() {
        byte[] raw = new byte[960 * 4];
        float[] x = new float[960], y = new float[320];
        Dsp.Down down = new Dsp.Down(x.length);
        while (true) {
            if (wantPlayback()) {
                try (Adb in = open(LOOPBACK)) {
                    while (wantPlayback()) {
                        readFully(in, raw);
                        for (int i = 0; i < x.length; i++)
                            x[i] = ((short) (raw[4 * i] & 255 | raw[4 * i + 1] << 8)
                                    + (short) (raw[4 * i + 2] & 255 | raw[4 * i + 3] << 8)) / 65536f;
                        play.add(x);
                        Echo e = echo;
                        if (e != null) {
                            down.run(x, y);
                            e.reference(y);
                        }
                    }
                } catch (IOException e) {
                    Log.w(TAG, "play meter", e);
                }
            }
            sleep(1000);
        }
    }

    private static void readFully(InputStream in, byte[] b) throws IOException {
        for (int n, got = 0; got < b.length; got += n)
            if ((n = in.read(b, got, b.length - got)) < 0) throw new IOException("tinycap stopped");
    }

    private static void pump(InputStream in, Adpcm out) throws IOException {
        byte[] raw = new byte[960 * 2];
        float[] x = new float[960], y = new float[320];
        Dsp.Down down = new Dsp.Down(x.length);
        try {
            while (listening()) {
                readFully(in, raw);
                for (int i = 0; i < x.length; i++) x[i] = (short) (raw[2 * i] & 255 | raw[2 * i + 1] << 8) / 32768f;
                down.run(x, y);
                if (clean != (echo != null)) echo = clean ? new Echo() : null;
                if (echo != null) echo.process(y);
                for (int k = 0; k < y.length; k++) {
                    int v = Math.max(-32768, Math.min(32767, Math.round(y[k] * GAIN * 32768)));
                    out.write(v);
                    y[k] = v / 32768f;
                }
                mic.add(y);
            }
        } finally {
            echo = null;
        }
    }

    private void keep() {
        boolean secured = false;
        while (true) {
            try {
                if (!secured) {
                    secured = !"0".equals(Adb.run(SECURE));
                    Log.i(TAG, "port 5555 blocked: " + secured);
                }
                reconnect();
            } catch (Exception e) {
                Log.w(TAG, "keeper", e);
            }
            rest();
        }
    }

    /** Plays from this device from now on, and reconnects to it alone. The speaker accepts one at a time. */
    static void use(BluetoothDevice d) {
        MicService s = self;
        if (s == null) return;
        s.prefs().edit().putString("source", d.getAddress()).apply();
        pairingUntil = 0;
        s.wake();
    }

    /** Makes the speaker discoverable; whatever pairs next becomes the playback source. */
    static void pair() {
        MicService s = self;
        if (s == null) return;
        try {
            BluetoothAdapter.class.getMethod("setScanMode", int.class, int.class)
                    .invoke(s.bluetooth, BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE, PAIRING_SECONDS);
            pairingUntil = System.nanoTime() + PAIRING_SECONDS * 1_000_000_000L;
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "pair", e);
        }
    }

    /** During a hands-free call the phone needs the microphone, and only one reader can hold it. */
    private static boolean listening() { return micOn && !inCall; }

    static boolean pairing() { return pairingUntil != 0 && System.nanoTime() < pairingUntil; }

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(i.getAction())) {
                if (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) == BluetoothDevice.BOND_BONDED) use(d);
            } else if (CALL_AUDIO.equals(i.getAction())) {
                inCall = i.getIntExtra(BluetoothProfile.EXTRA_STATE, 0) != 0;
                Log.i(TAG, "call audio " + inCall);
            } else {
                int state = i.getIntExtra(BluetoothProfile.EXTRA_STATE, 0);
                player = state == BluetoothProfile.STATE_CONNECTED ? d : null;
                if (player != null && prefs().getString("source", null) == null)
                    prefs().edit().putString("source", d.getAddress()).apply();
                Log.i(TAG, "playback " + state + " " + d.getName());
            }
        }
    };

    private void reconnect() throws Exception {
        BluetoothProfile p = sink;
        String source = prefs().getString("source", null);
        if (p == null || !bluetooth.isEnabled()) return;
        BluetoothDevice current = p.getConnectedDevices().isEmpty() ? null : p.getConnectedDevices().get(0);
        player = current;
        if (source == null || pairing() || current != null && current.getAddress().equals(source)) return;
        BluetoothDevice wanted = bluetooth.getRemoteDevice(source);
        if (wanted.getBondState() != BluetoothDevice.BOND_BONDED) return;
        if (current != null) {
            p.getClass().getMethod("disconnect", BluetoothDevice.class).invoke(p, current);
            sleep(2000);
        }
        p.getClass().getMethod("connect", BluetoothDevice.class).invoke(p, wanted);
    }

    private SharedPreferences prefs() { return getSharedPreferences("lx04", MODE_PRIVATE); }

    private synchronized void wake() { notifyAll(); }

    private synchronized void rest() {
        try { wait(20000); } catch (InterruptedException ignored) { }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
