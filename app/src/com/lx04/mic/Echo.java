package com.lx04.mic;

import java.util.Arrays;

/**
 * Removes the speaker's own playback from the microphone at 16 kHz.
 *
 * Both streams come from the same sound card clock but start at different times, so the offset is
 * found by cross-correlation. A partitioned frequency-domain Kalman filter then learns the path from
 * speaker to microphone; it slows down by itself while somebody talks. A gentle spectral gain removes
 * what the linear filter cannot, such as distortion in the small driver.
 */
final class Echo {
    static final int DELAY = 1600; // 100 ms, so the reference has arrived before it is needed
    private static final int B = 256, N = 2 * B, BINS = B + 1, PARTS = 10, RING = 1 << 16, MASK = RING - 1;
    private static final int SEARCH = 1 << 14, MAX_LAG = 8000, LEAD = 48;
    private static final float KEEP = 0.9995f, LEAK = 0.12f, MIN_GAIN = 0.06f;

    private final float[] mic = new float[RING], ref = new float[RING], out = new float[RING];
    private long micCount, refCount, done, written = DELAY + B, taken, offset, nextSearch = SEARCH, candidate;
    private boolean aligned, pending;

    private final Dsp.Fft fft = new Dsp.Fft(N), wide = new Dsp.Fft(2 * SEARCH);
    private final float[][] xr = new float[PARTS][BINS], xi = new float[PARTS][BINS];
    private final float[][] wr = new float[PARTS][BINS], wi = new float[PARTS][BINS], cov = new float[PARTS][BINS];
    private final float[] noise = new float[BINS], errPower = new float[BINS], echoPower = new float[BINS];
    private final float[] re = new float[N], im = new float[N], er = new float[N], ei = new float[N];
    private final float[] window = new float[N], d = new float[B], echo = new float[N], err = new float[N], tail = new float[B];
    private int head, turn;

    Echo() {
        for (int i = 0; i < N; i++) window[i] = (float) Math.sin(Math.PI * (i + 0.5) / N);
        reset();
    }

    boolean aligned() { return aligned; }

    private void reset() {
        for (int p = 0; p < PARTS; p++) {
            Arrays.fill(wr[p], 0);
            Arrays.fill(wi[p], 0);
            Arrays.fill(cov[p], 1);
        }
    }

    /** Called by the playback thread. */
    synchronized void reference(float[] block) {
        for (float v : block) ref[(int) (refCount++ & MASK)] = v;
    }

    /** Replaces `block` with cleaned audio from DELAY + 32 ms earlier. */
    synchronized void process(float[] block) {
        for (float v : block) mic[(int) (micCount++ & MASK)] = v;
        if (micCount >= nextSearch) {
            nextSearch = micCount + (aligned ? 2 : 1) * 16000;
            align(); // asks for an earlier search when a jump needs confirming
        }
        for (; done + B + DELAY <= micCount; done += B) hop();
        for (int i = 0; i < block.length; i++) block[i] = out[(int) (taken++ & MASK)];
    }

    /** GCC-PHAT between the latest second of both streams. */
    private void align() {
        if (refCount < SEARCH) return;
        float[] a = new float[2 * SEARCH], ai = new float[2 * SEARCH], b = new float[2 * SEARCH], bi = new float[2 * SEARCH];
        float energy = 0;
        for (int i = 0; i < SEARCH; i++) {
            a[i] = mic[(int) (micCount - SEARCH + i & MASK)];
            b[i] = ref[(int) (refCount - SEARCH + i & MASK)];
            energy += b[i] * b[i];
        }
        if (energy / SEARCH < 1e-8f) return; // nothing is playing
        wide.forward(a, ai);
        wide.forward(b, bi);
        int size = 2 * SEARCH, low = size * 200 / 16000, high = size * 5000 / 16000;
        for (int k = 0; k < size; k++) {
            int bin = Math.min(k, size - k);
            float x = a[k] * b[k] + ai[k] * bi[k], y = ai[k] * b[k] - a[k] * bi[k];
            float g = bin < low || bin > high ? 0 : 1 / ((float) Math.sqrt(x * x + y * y) + 1e-12f);
            a[k] = x * g;
            ai[k] = y * g;
        }
        wide.inverse(a, ai);
        float best = 0, sum = 0;
        int lag = 0;
        for (int s = -MAX_LAG; s <= MAX_LAG; s++) {
            float v = Math.abs(a[s < 0 ? s + size : s]);
            sum += v;
            if (v > best) {
                best = v;
                lag = s;
            }
        }
        if (best < 25 * sum / (2 * MAX_LAG + 1)) return; // real echoes measured 50 to 130, false peaks 12
        long found = refCount - micCount - lag;
        if (aligned && Math.abs(found - offset) <= 32) {
            pending = false;
        } else if (!aligned || pending && Math.abs(found - candidate) <= 8) {
            offset = found;
            aligned = true;
            pending = false;
            reset();
        } else { // confirm a jump before throwing away the learned filter
            pending = true;
            candidate = found;
            nextSearch = micCount + 4000;
        }
    }

    private void hop() {
        float micEnergy = 0, refEnergy = 0, errEnergy = 0;
        head = (head + PARTS - 1) % PARTS;
        for (int i = 0; i < N; i++) {
            long at = done - B + i + offset + LEAD;
            re[i] = aligned && at >= 0 && at < refCount && at > refCount - RING ? ref[(int) (at & MASK)] : 0;
            im[i] = 0;
            refEnergy += re[i] * re[i];
        }
        fft.forward(re, im);
        System.arraycopy(re, 0, xr[head], 0, BINS);
        System.arraycopy(im, 0, xi[head], 0, BINS);

        Arrays.fill(re, 0);
        Arrays.fill(im, 0);
        for (int p = 0; p < PARTS; p++) {
            float[] a = xr[(head + p) % PARTS], b = xi[(head + p) % PARTS], c = wr[p], e = wi[p];
            for (int k = 0; k < BINS; k++) {
                re[k] += a[k] * c[k] - b[k] * e[k];
                im[k] += a[k] * e[k] + b[k] * c[k];
            }
        }
        mirror(re, im);
        fft.inverse(re, im);
        System.arraycopy(echo, B, echo, 0, B);
        System.arraycopy(err, B, err, 0, B);
        for (int i = 0; i < B; i++) {
            d[i] = mic[(int) (done + i & MASK)];
            echo[B + i] = re[B + i];
            err[B + i] = d[i] - re[B + i];
            micEnergy += d[i] * d[i];
            errEnergy += err[B + i] * err[B + i];
        }
        if (errEnergy > 4 * micEnergy + 1e-6f) { // diverged: pass the microphone through and relearn
            reset();
            for (int i = 0; i < B; i++) {
                err[B + i] = d[i];
                echo[B + i] = 0;
            }
        } else if (refEnergy / N > 1e-10f) {
            adapt();
        }
        suppress();
    }

    private void adapt() {
        for (int i = 0; i < N; i++) {
            er[i] = i < B ? 0 : err[i];
            ei[i] = 0;
        }
        fft.forward(er, ei);
        for (int k = 0; k < BINS; k++) {
            float e = er[k] * er[k] + ei[k] * ei[k];
            noise[k] = noise[k] == 0 ? e : 0.9f * noise[k] + 0.1f * e;
            float total = 2 * noise[k] + 1e-9f;
            for (int p = 0; p < PARTS; p++) {
                float a = xr[(head + p) % PARTS][k], b = xi[(head + p) % PARTS][k];
                total += cov[p][k] * (a * a + b * b);
            }
            for (int p = 0; p < PARTS; p++) {
                float a = xr[(head + p) % PARTS][k], b = xi[(head + p) % PARTS][k], g = cov[p][k] / total;
                wr[p][k] += g * (a * er[k] + b * ei[k]);
                wi[p][k] += g * (a * ei[k] - b * er[k]);
                float w = wr[p][k] * wr[p][k] + wi[p][k] * wi[p][k];
                cov[p][k] = KEEP * KEEP * (1 - 0.5f * g * (a * a + b * b)) * cov[p][k] + (1 - KEEP * KEEP) * w;
            }
        }
        // Keep each partition causal; one per hop is enough and saves most of the transforms.
        turn = (turn + 1) % PARTS;
        Arrays.fill(re, 0);
        Arrays.fill(im, 0);
        System.arraycopy(wr[turn], 0, re, 0, BINS);
        System.arraycopy(wi[turn], 0, im, 0, BINS);
        mirror(re, im);
        fft.inverse(re, im);
        Arrays.fill(re, B, N, 0);
        Arrays.fill(im, 0);
        fft.forward(re, im);
        System.arraycopy(re, 0, wr[turn], 0, BINS);
        System.arraycopy(im, 0, wi[turn], 0, BINS);
    }

    private void suppress() {
        for (int i = 0; i < N; i++) {
            er[i] = err[i] * window[i];
            re[i] = echo[i] * window[i];
            ei[i] = im[i] = 0;
        }
        fft.forward(er, ei);
        fft.forward(re, im);
        for (int k = 0; k < BINS; k++) {
            errPower[k] = 0.5f * errPower[k] + 0.5f * (er[k] * er[k] + ei[k] * ei[k]);
            echoPower[k] = Math.max(0.7f * echoPower[k], re[k] * re[k] + im[k] * im[k]);
            float gain = Math.max(MIN_GAIN, 1 - LEAK * echoPower[k] / (errPower[k] + 1e-12f));
            er[k] *= gain;
            ei[k] *= gain;
        }
        mirror(er, ei);
        fft.inverse(er, ei);
        for (int i = 0; i < B; i++) {
            out[(int) (written++ & MASK)] = tail[i] + er[i] * window[i];
            tail[i] = er[B + i] * window[B + i];
        }
    }

    private static void mirror(float[] re, float[] im) {
        im[0] = im[B] = 0;
        for (int k = 1; k < B; k++) {
            re[N - k] = re[k];
            im[N - k] = -im[k];
        }
    }
}
