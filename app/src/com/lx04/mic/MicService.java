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
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;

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
    /** False when root ADB on port 5555 could not be closed to the network. */
    static volatile boolean guarded = true;
    private static volatile Echo echo;
    private static volatile Tinycap micCapture;
    private static volatile boolean stopping;
    private static volatile BluetoothDevice caller;
    private static final String CALL_AUDIO = "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED";
    private static final String CALL_LINK = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";
    static final Meter mic = new Meter(RATE, 512), play = new Meter(48000, 1024);

    private static final String TAG = "lx04-mic";
    private static final int A2DP_SINK = 11;
    // mivpm is XiaoAi's always-listening wake word engine; it is useless offline and holds the mic.
    private static final String SECURE =
            "stop mivpm; r='INPUT ! -i lo -p tcp --dport 5555 -j DROP'; ok=yes; for t in iptables ip6tables; do "
            + "$t -w -C $r 2>/dev/null || $t -w -I $r 2>/dev/null; $t -w -C $r 2>/dev/null || ok=no; done; echo $ok";
    // The tinycap command line is adapted from LX04-BRIDGE, host/hw_capture.py (Apache-2.0, see NOTICE).
    private static final String CAPTURE = "stop mivpm; sleep 0.3; echo $$; "
            + "exec tinycap /proc/self/fd/1 -D 0 -d 1 -c 1 -r 48000 -b 16 -T 86400 2>/dev/null";
    /** The sound card's own playback loopback: feeds the output meter and the echo canceller. */
    private static final String LOOPBACK =
            "echo $$; exec tinycap /proc/self/fd/1 -D 0 -d 3 -c 2 -r 48000 -b 16 -T 86400 2>/dev/null";

    private final BluetoothAdapter bluetooth = BluetoothAdapter.getDefaultAdapter();
    private volatile BluetoothProfile sink;
    private volatile boolean discoverable = true; // may be left over from an earlier run
    private boolean woken;

    static void setMic(Context c, boolean on) {
        micOn = on;
        c.getSharedPreferences("lx04", MODE_PRIVATE).edit().putBoolean("mic", on).apply();
        stopUnlessListening();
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
        f.addAction(CALL_LINK);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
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
                // Android silently accepts a temporary "just works" pairing, so an encrypted link proves nothing.
                if (pc.getRemoteDevice().getBondState() == BluetoothDevice.BOND_BONDED) stream(pc);
                else Log.w(TAG, "refused unpaired " + pc.getRemoteDevice());
            } catch (Exception e) {
                Log.w(TAG, "server", e);
            }
            micPeer = null;
            sleep(1000);
        }
    }

    /** The PC opens with its UTC time as a big-endian long; everything after that is IMA ADPCM to the PC. */
    private void stream(BluetoothSocket pc) throws IOException {
        Timer limit = new Timer(true); // Bluetooth sockets have no read timeout; a silent peer must not hold the only slot
        limit.schedule(new TimerTask() {
            @Override public void run() {
                try { pc.close(); } catch (IOException ignored) { }
            }
        }, 5000);
        long now;
        try {
            now = new DataInputStream(pc.getInputStream()).readLong();
        } finally {
            limit.cancel();
        }
        if (now > 1700000000L && now < 4000000000L) Adb.run("date -u @" + now);
        micPeer = label(pc.getRemoteDevice());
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
        try (Tinycap mic = new Tinycap(CAPTURE)) {
            stopping = false;
            micCapture = mic;
            readFully(mic.in, new byte[96000]); // the ADC pops for about a second after opening
            pump(mic.in, out);
        } catch (IOException e) {
            if (listening() && !stopping) throw e; // otherwise it was stopped on purpose
        } finally {
            micCapture = null;
        }
    }

    /** Ends the recording at once, even while the stream is stuck in a Bluetooth write. */
    private static void stopUnlessListening() {
        Tinycap mic = micCapture;
        if (mic == null || listening()) return;
        stopping = true;
        new Thread(() -> {
            try { mic.close(); } catch (IOException e) { Log.w(TAG, "stop", e); }
        }, "mic-stop").start();
    }

    /** One tinycap process; closing it ends that process and no other. */
    private static final class Tinycap implements Closeable {
        final Adb in;
        private final int pid;

        Tinycap(String command) throws IOException {
            in = new Adb(command);
            try {
                pid = Integer.parseInt(line());
                if (!line().startsWith("Capturing")) throw new IOException("tinycap did not start");
            } catch (IOException | NumberFormatException e) {
                in.close();
                throw new IOException("tinycap did not start", e);
            }
        }

        private String line() throws IOException {
            StringBuilder text = new StringBuilder();
            for (int c; (c = in.read()) != '\n'; text.append((char) c))
                if (c < 0 || text.length() > 200) throw new IOException("unexpected output: " + text);
            return text.toString().trim();
        }

        @Override public void close() throws IOException {
            in.close();
            Adb.run("grep -q tinycap /proc/" + pid + "/comm 2>/dev/null && kill " + pid + "; true");
        }
    }

    private static boolean wantPlayback() { return player != null && (visible || echo != null); }

    private static void meterPlayback() {
        byte[] raw = new byte[960 * 4];
        float[] x = new float[960], y = new float[320];
        Dsp.Down down = new Dsp.Down(x.length);
        while (true) {
            if (wantPlayback()) {
                try (Tinycap loop = new Tinycap(LOOPBACK)) {
                    while (wantPlayback()) {
                        readFully(loop.in, raw);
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
                if (!listening()) break;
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
        while (true) {
            try { // every pass: Android flushes these rules when its network daemon restarts
                boolean ok = "yes".equals(Adb.run(SECURE));
                if (ok != guarded) Log.w(TAG, "port 5555 blocked: " + ok);
                guarded = ok;
            } catch (IOException e) {
                guarded = false;
                Log.w(TAG, "guard", e);
            }
            try {
                synchronized (this) {
                    if (discoverable && !pairing() && bluetooth.isEnabled()) discoverable = !scan(BluetoothAdapter.SCAN_MODE_CONNECTABLE);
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
        synchronized (s) {
            if (!s.scan(BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE)) return;
            s.discoverable = true;
            pairingUntil = System.nanoTime() + PAIRING_SECONDS * 1_000_000_000L;
        }
    }

    /** Android 8.1 stores the duration but never acts on it, so the keeper has to end discoverability. */
    private boolean scan(int mode) {
        try {
            return (boolean) BluetoothAdapter.class.getMethod("setScanMode", int.class, int.class).invoke(bluetooth, mode, PAIRING_SECONDS);
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "scan mode", e);
            return false;
        }
    }

    static String label(BluetoothDevice d) {
        String name = d.getName();
        return name == null || name.isEmpty() ? d.getAddress() : name;
    }

    /** During a hands-free call the phone needs the microphone, and only one reader can hold it. */
    private static boolean listening() { return micOn && caller == null; }

    static boolean pairing() { return pairingUntil != 0 && System.nanoTime() < pairingUntil; }

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(i.getAction())) {
                if (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) == BluetoothDevice.BOND_BONDED && pairing()) use(d);
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(i.getAction())) {
                caller = player = null; // no disconnect events arrive when Bluetooth goes down
            } else if (CALL_AUDIO.equals(i.getAction()) || CALL_LINK.equals(i.getAction())) {
                int state = i.getIntExtra(BluetoothProfile.EXTRA_STATE, 0);
                if (state == 0 && d.equals(caller)) caller = null;
                else if (state != 0 && CALL_AUDIO.equals(i.getAction())) caller = d;
                stopUnlessListening();
            } else {
                int state = i.getIntExtra(BluetoothProfile.EXTRA_STATE, 0);
                if (state == BluetoothProfile.STATE_CONNECTED) player = d;
                else if (state == BluetoothProfile.STATE_DISCONNECTED && d.equals(player)) player = null;
                if (d.equals(player) && prefs().getString("source", null) == null)
                    prefs().edit().putString("source", d.getAddress()).apply();
                Log.i(TAG, "playback " + state + " " + label(d));
            }
        }
    };

    private void reconnect() throws Exception {
        BluetoothProfile p = sink;
        String source = prefs().getString("source", null);
        if (p == null || !bluetooth.isEnabled()) return;
        List<BluetoothDevice> connected = p.getConnectedDevices();
        BluetoothDevice current = connected.isEmpty() ? null : connected.get(0);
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

    private synchronized void wake() {
        woken = true;
        notifyAll();
    }

    private synchronized void rest() {
        try {
            if (!woken) wait(20000);
        } catch (InterruptedException ignored) { }
        woken = false;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
