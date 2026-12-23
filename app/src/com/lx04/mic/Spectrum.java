package com.lx04.mic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Playback spectrum above the centre line, microphone below, 80 Hz to 8 kHz on a log axis. */
final class Spectrum extends View {
    static final int PLAY = 0xFFF0B35A, MIC = 0xFF58C4B0;
    private static final int BANDS = 48;
    private static final float LOW = 80, HIGH = 8000, RANGE_DB = 60;

    private final Paint paint = new Paint();
    private final float[] bars = new float[4 * BANDS], caps = new float[4 * BANDS];
    private final float[] play = new float[BANDS], mic = new float[BANDS];
    private final Peaks playPeaks = new Peaks(), micPeaks = new Peaks();
    private final float[] re = new float[1024], im = new float[1024];
    private final Dsp.Fft playFft = new Dsp.Fft(MicService.play.window()), micFft = new Dsp.Fft(MicService.mic.window());

    Spectrum(Context c) {
        super(c);
        setContentDescription("播放和麦克风频谱");
    }

    void update() {
        update(MicService.play, play, -92); // measured after the volume control, so it is quiet
        update(MicService.mic, mic, -72);
        playPeaks.follow(play);
        micPeaks.follow(mic);
        invalidate();
    }

    /** Peak caps: jump up with the bar, hang for 0.4 s, then fall with gravity. */
    private static final class Peaks {
        final float[] at = new float[BANDS], speed = new float[BANDS];
        final int[] hold = new int[BANDS];

        void follow(float[] bars) {
            for (int i = 0; i < BANDS; i++) {
                if (bars[i] >= at[i]) {
                    at[i] = bars[i];
                    speed[i] = 0;
                    hold[i] = 8;
                } else if (hold[i]-- <= 0) {
                    speed[i] += 0.003f;
                    at[i] = Math.max(bars[i], at[i] - speed[i]);
                }
            }
        }
    }

    private void update(Meter meter, float[] bars, float floor) {
        if (meter.level() < -90) {
            for (int i = 0; i < BANDS; i++) bars[i] *= 0.8f;
            return;
        }
        int n = meter.window();
        meter.copy(re);
        transform(n);
        double hz = (double) meter.rate / n, step = Math.pow(HIGH / LOW, 1.0 / BANDS);
        for (int i = 0; i < BANDS; i++) {
            double from = LOW * Math.pow(step, i);
            int a = Math.max(1, (int) Math.round(from / hz)), b = Math.max(a, (int) (from * step / hz));
            float max = 0;
            for (int k = a; k <= b && k < n / 2; k++) max = Math.max(max, re[k] * re[k] + im[k] * im[k]);
            // A Hann-windowed full-scale sine peaks at n/4, which reads 0 dB here.
            float level = (float) (10 * Math.log10(Math.max(1e-12, max * 16 / n / n)) - floor) / RANGE_DB;
            bars[i] = Math.max(Math.max(0, Math.min(1, level)), bars[i] * 0.82f);
        }
    }

    private void transform(int n) {
        for (int i = 0; i < n; i++) {
            re[i] *= 0.5f - 0.5f * (float) Math.cos(2 * Math.PI * i / n);
            im[i] = 0;
        }
        (n == playFft.n ? playFft : micFft).forward(re, im);
    }

    @Override protected void onDraw(Canvas canvas) {
        half(canvas, PLAY, play, playPeaks.at, -1);
        half(canvas, MIC, mic, micPeaks.at, 1);
    }

    /** One batched call for the bars and one for the caps; dir is -1 above the centre line, 1 below. */
    private void half(Canvas canvas, int color, float[] level, float[] peak, int dir) {
        float slot = getWidth() / (float) BANDS, mid = getHeight() / 2f, room = mid - 12;
        for (int i = 0, k = 0; i < BANDS; i++, k += 4) {
            float x = (i + 0.5f) * slot, cap = mid + dir * (peak[i] > 0.02f ? 8 + peak[i] * room : 2);
            bars[k] = bars[k + 2] = caps[k] = caps[k + 2] = x;
            bars[k + 1] = mid + dir * 2;
            bars[k + 3] = mid + dir * (2 + Math.max(2, level[i] * room));
            caps[k + 1] = cap;
            caps[k + 3] = cap + dir * 3;
        }
        paint.setColor(color);
        paint.setStrokeWidth(slot * 0.62f);
        canvas.drawLines(bars, paint);
        canvas.drawLines(caps, paint);
    }
}
