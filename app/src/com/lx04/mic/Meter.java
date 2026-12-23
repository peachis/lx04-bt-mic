package com.lx04.mic;

/** Latest samples and level of one audio direction, written by the audio thread and read by the UI. */
final class Meter {
    final int rate;
    private final float[] recent;
    private float db;
    private long at;
    private final float[] peaks = new float[30]; // loudest level in each of the last 30 seconds
    private final long[] seconds = new long[30];

    Meter(int rate, int window) {
        this.rate = rate;
        recent = new float[window];
    }

    int window() { return recent.length; }

    synchronized void add(float[] y) {
        float sum = 0, squares = 0;
        for (float v : y) {
            sum += v;
            squares += v * v;
        }
        float mean = sum / y.length;
        db = (float) (10 * Math.log10(Math.max(1e-10, squares / y.length - mean * mean)));
        int n = Math.min(y.length, recent.length);
        System.arraycopy(recent, n, recent, 0, recent.length - n);
        System.arraycopy(y, y.length - n, recent, recent.length - n, n);
        at = System.nanoTime();
        long now = at / 1_000_000_000L;
        int slot = (int) (now % peaks.length);
        peaks[slot] = seconds[slot] == now ? Math.max(peaks[slot], db) : db;
        seconds[slot] = now;
    }

    /** dBFS, or negative infinity when no audio has arrived for a while. */
    synchronized float level() {
        return at == 0 || System.nanoTime() - at > 400_000_000L ? Float.NEGATIVE_INFINITY : db;
    }

    /** Loudest level of the last 30 seconds. */
    synchronized float max() {
        float max = Float.NEGATIVE_INFINITY;
        long now = System.nanoTime() / 1_000_000_000L;
        for (int i = 0; i < peaks.length; i++)
            if (seconds[i] > 0 && now - seconds[i] < peaks.length) max = Math.max(max, peaks[i]);
        return max;
    }

    synchronized void copy(float[] to) { System.arraycopy(recent, 0, to, 0, recent.length); }
}
