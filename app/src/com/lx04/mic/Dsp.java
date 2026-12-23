package com.lx04.mic;

/** Small float DSP blocks shared by the spectrum display and the echo canceller. */
final class Dsp {
    private Dsp() { }

    /** In-place radix-2 complex FFT; the inverse is scaled by 1/n. */
    static final class Fft {
        final int n;
        private final float[] cos, sin;

        Fft(int n) {
            this.n = n;
            cos = new float[n / 2];
            sin = new float[n / 2];
            for (int i = 0; i < n / 2; i++) {
                cos[i] = (float) Math.cos(2 * Math.PI * i / n);
                sin[i] = (float) Math.sin(2 * Math.PI * i / n);
            }
        }

        void forward(float[] re, float[] im) { run(re, im, -1); }

        void inverse(float[] re, float[] im) {
            run(re, im, 1);
            float scale = 1f / n;
            for (int i = 0; i < n; i++) {
                re[i] *= scale;
                im[i] *= scale;
            }
        }

        private void run(float[] re, float[] im, int sign) {
            for (int i = 1, j = 0; i < n; i++) {
                int bit = n >> 1;
                for (; (j & bit) != 0; bit >>= 1) j ^= bit;
                j ^= bit;
                if (i < j) {
                    float t = re[i]; re[i] = re[j]; re[j] = t;
                    t = im[i]; im[i] = im[j]; im[j] = t;
                }
            }
            for (int half = 1; half < n; half <<= 1) {
                int stride = n / (2 * half);
                for (int base = 0; base < n; base += 2 * half) {
                    for (int k = 0; k < half; k++) {
                        float c = cos[k * stride], s = sign * sin[k * stride];
                        int a = base + k, b = a + half;
                        float x = re[b] * c - im[b] * s, y = re[b] * s + im[b] * c;
                        re[b] = re[a] - x;
                        im[b] = im[a] - y;
                        re[a] += x;
                        im[a] += y;
                    }
                }
            }
        }
    }

    /** 48 kHz to 16 kHz with a windowed-sinc low-pass at 7 kHz. */
    static final class Down {
        private static final int TAPS = 48;
        private static final float[] H = new float[TAPS];
        static {
            float total = 0;
            for (int i = 0; i < TAPS; i++) {
                double x = i - (TAPS - 1) / 2.0;
                H[i] = (float) (Math.sin(2 * Math.PI * 7000 / 48000 * x) / x
                        * (0.54 - 0.46 * Math.cos(2 * Math.PI * i / (TAPS - 1))));
                total += H[i];
            }
            for (int i = 0; i < TAPS; i++) H[i] /= total;
        }
        private final float[] x;

        Down(int block) { x = new float[TAPS + block]; }

        void run(float[] in, float[] out) {
            System.arraycopy(x, in.length, x, 0, TAPS);
            System.arraycopy(in, 0, x, TAPS, in.length);
            for (int k = 0; k < out.length; k++) {
                float s = 0;
                for (int i = 0; i < TAPS; i++) s += H[i] * x[k * 3 + 1 + i];
                out[k] = s;
            }
        }
    }
}
