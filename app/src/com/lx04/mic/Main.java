package com.lx04.mic;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextClock;
import android.widget.TextView;

/** Offline home screen for the 800x480 panel: clock, live spectrum, microphone and volume. Sizes are pixels. */
public class Main extends Activity {
    private static final int BACK = 0xFF101315, PANEL = 0xFF1D2225, TEXT = 0xFFE9ECEE, DIM = 0xFF8D969C, OFF = 0xFFE4695E;
    private static final int MUSIC = AudioManager.STREAM_MUSIC;

    private AudioManager audio;
    private Spectrum spectrum;
    private TextView link, playDb, playMax, micDb, micMax, mic, mute, clean, volume;
    private TextClock time, date;
    private SeekBar slider;
    private int ticks;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            spectrum.update();
            if (ticks++ % 5 == 0) refresh();
            spectrum.postDelayed(this, 66);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        startForegroundService(new Intent(this, MicService.class));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(MUSIC);
        audio = getSystemService(AudioManager.class);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BACK);
        page.setPadding(28, 12, 28, 20);
        page.addView(header(), new LinearLayout.LayoutParams(-1, 138));
        page.addView(meters(), new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(controls(), new LinearLayout.LayoutParams(-1, 76));
        setContentView(page);
    }

    private View header() {
        LinearLayout row = row();
        time = clock(116, TEXT);
        time.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        time.setIncludeFontPadding(false);
        row.addView(time);

        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(28, 0, 0, 0);
        date = clock(26, TEXT);
        side.addView(date);
        link = text(20, DIM);
        link.setPadding(0, 6, 0, 0);
        link.setSingleLine(false);
        link.setMaxLines(2);
        link.setEllipsize(TextUtils.TruncateAt.END);
        side.addView(link);
        row.addView(side, new LinearLayout.LayoutParams(0, -2, 1));

        row.addView(icon(R.drawable.pair, "播放设备", v -> devices()));
        row.addView(icon(R.drawable.settings, "设置", v -> startActivity(new Intent(Settings.ACTION_SETTINGS))));
        return row;
    }

    private View meters() {
        FrameLayout box = new FrameLayout(this);
        spectrum = new Spectrum(this);
        FrameLayout.LayoutParams area = new FrameLayout.LayoutParams(-1, -1);
        area.setMargins(0, 6, 132, 16);
        box.addView(spectrum, area);

        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(0, 6, 0, 16);
        playDb = text(24, Spectrum.PLAY);
        micDb = text(24, Spectrum.MIC);
        playMax = text(18, DIM);
        micMax = text(18, DIM);
        for (TextView[] pair : new TextView[][] {{playDb, playMax}, {micDb, micMax}}) {
            LinearLayout half = new LinearLayout(this);
            half.setOrientation(LinearLayout.VERTICAL);
            half.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            for (TextView t : pair) half.addView(t, new LinearLayout.LayoutParams(-2, -2));
            side.addView(half, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        box.addView(side, new FrameLayout.LayoutParams(120, -1, Gravity.END));
        return box;
    }

    private View controls() {
        LinearLayout row = row();
        mic = pill(v -> {
            MicService.setMic(this, !MicService.micOn);
            refresh();
        });
        row.addView(mic, new LinearLayout.LayoutParams(182, -1));
        mute = pill(v -> {
            mute(!muted());
            refresh();
        });
        clean = pill(v -> {
            MicService.setClean(this, !MicService.clean);
            refresh();
        });
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(158, -1);
        gap.setMargins(12, 0, 12, 0);
        row.addView(clean, gap);
        row.addView(mute, new LinearLayout.LayoutParams(150, -1));

        slider = new SeekBar(this);
        slider.setContentDescription("音量");
        slider.setMax(audio.getStreamMaxVolume(MUSIC));
        slider.setMin(1);
        slider.setProgressTintList(ColorStateList.valueOf(Spectrum.PLAY));
        slider.setThumbTintList(ColorStateList.valueOf(Spectrum.PLAY));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (!user) return;
                if (muted()) mute(false);
                audio.setStreamVolume(MUSIC, value, 0);
                refresh();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        row.addView(slider, new LinearLayout.LayoutParams(0, -1, 1));
        volume = text(26, TEXT);
        volume.setGravity(Gravity.CENTER);
        row.addView(volume, new LinearLayout.LayoutParams(48, -1));
        return row;
    }

    private void refresh() {
        // No battery-backed clock: after a power cut the time is years off until a PC connects.
        boolean timed = System.currentTimeMillis() > 1766000000000L;
        format(time, timed ? "H:mm" : "'--:--'");
        format(date, timed ? "M月d日 EEEE" : "'连接电脑后校时'");
        BluetoothDevice player = MicService.player;
        String peer = MicService.micPeer;
        put(link, !MicService.guarded ? "安全警告：ADB 端口未封住\n请不要连接 Wi-Fi"
                : MicService.pairing() ? "等待配对：在手机或电脑上搜索 " + BluetoothAdapter.getDefaultAdapter().getName()
                : player == null && peer == null ? "未连接"
                : (player == null ? "" : "播放 " + MicService.label(player)) + (player == null || peer == null ? "" : "\n")
                + (peer == null ? "" : "麦克风 " + peer));
        boolean on = MicService.micOn, muted = muted();
        show(mic, on ? "麦克风 开" : "麦克风 关", on ? R.drawable.mic : R.drawable.mic_off, on ? Spectrum.MIC : OFF);
        show(mute, muted ? "已静音" : "静音", muted ? R.drawable.sound_off : R.drawable.sound, muted ? OFF : TEXT);
        boolean reduce = MicService.clean;
        show(clean, reduce ? "降噪 开" : "降噪 关", R.drawable.clean, reduce ? Spectrum.MIC : DIM);
        put(playDb, level(MicService.play.level()));
        put(micDb, peer == null ? "未连接" : level(MicService.mic.level()));
        put(playMax, "30s 最高 " + peak(MicService.play.max()));
        put(micMax, "30s 最高 " + peak(MicService.mic.max()));
        int now = audio.getStreamVolume(MUSIC);
        if (!muted && !slider.isPressed()) slider.setProgress(now);
        put(volume, String.valueOf(muted ? 0 : now));
    }

    /** This firmware's music volume cannot go below 1, which disables stream mute; mute the whole output instead. */
    private void mute(boolean on) {
        try {
            AudioManager.class.getMethod("setMasterMute", boolean.class, int.class).invoke(audio, on, 0);
        } catch (ReflectiveOperationException e) {
            Log.w("lx04-mic", "mute", e);
        }
    }

    private boolean muted() {
        try {
            return (boolean) AudioManager.class.getMethod("isMasterMute").invoke(audio);
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    private void devices() {
        BluetoothDevice[] list = BluetoothAdapter.getDefaultAdapter().getBondedDevices().toArray(new BluetoothDevice[0]);
        String[] names = new String[list.length];
        for (int i = 0; i < list.length; i++)
            names[i] = MicService.label(list[i]) + (list[i].equals(MicService.player) ? "  ·  当前" : "");
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("播放设备")
                .setItems(names, (d, i) -> MicService.use(list[i]))
                .setPositiveButton("配对新设备", (d, i) -> MicService.pair())
                .setNegativeButton("关闭", null)
                .show();
    }

    /** Setting unchanged text would still trigger a layout pass. */
    private static void put(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private static String peak(float db) { return db < -90 ? "--" : String.valueOf(Math.round(db)); }

    private static String level(float db) {
        return db < -90 ? "-- dB" : Math.round(db) + " dB";
    }

    @Override protected void onResume() {
        super.onResume();
        MicService.visible = true;
        tick.run();
    }

    @Override protected void onPause() {
        spectrum.removeCallbacks(tick);
        MicService.visible = false;
        super.onPause();
    }

    @Override public void onBackPressed() { }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private TextView text(int size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        t.setTextColor(color);
        t.setFontFeatureSettings("tnum");
        t.setSingleLine();
        return t;
    }

    private static void format(TextClock c, String format) {
        if (format.contentEquals(String.valueOf(c.getFormat24Hour()))) return;
        c.setFormat24Hour(format);
        c.setFormat12Hour(format.replace("H", "h"));
    }

    private TextClock clock(int size, int color) {
        TextClock c = new TextClock(this);
        c.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        c.setTextColor(color);
        return c;
    }

    private Drawable panel(int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(PANEL);
        shape.setCornerRadius(radius);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null);
    }

    private TextView pill(View.OnClickListener action) {
        TextView b = text(24, TEXT);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(18, 0, 10, 0);
        b.setCompoundDrawablePadding(10);
        b.setBackground(panel(16));
        b.setOnClickListener(action);
        return b;
    }

    private static void show(TextView b, String label, int icon, int color) {
        if (label.contentEquals(b.getText())) return;
        b.setText(label);
        b.setTextColor(color);
        b.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
        b.setCompoundDrawableTintList(ColorStateList.valueOf(color));
    }

    private View icon(int image, String label, View.OnClickListener action) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(image);
        b.setImageTintList(ColorStateList.valueOf(DIM));
        b.setBackground(panel(16));
        b.setContentDescription(label);
        b.setOnClickListener(action);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(64, 64);
        p.setMargins(12, 0, 0, 0);
        b.setLayoutParams(p);
        return b;
    }
}
