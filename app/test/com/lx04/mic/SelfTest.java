package com.lx04.mic;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;

/** Desktop self-check on synthetic audio: java -cp out/test com.lx04.mic.SelfTest */
public class SelfTest {
    public static void main(String[] args) throws Exception {
        echo();
        adpcm();
        System.out.println("all passed");
    }

    /** Noise-like playback reaches the microphone late and filtered, with a quiet room behind it. */
    private static void echo() {
        Random random = new Random(1);
        int n = 16000 * 12, late = 900;
        float[] played = new float[n], mic = new float[n], path = new float[400];
        for (int i = 0; i < path.length; i++) path[i] = (float) (random.nextGaussian() * 0.3 * Math.exp(-i / 60.0));
        float low = 0;
        for (int i = 0; i < n; i++) played[i] = low = 0.7f * low + (float) random.nextGaussian() * 0.02f;
        for (int i = late + path.length; i < n; i++) {
            for (int k = 0; k < path.length; k++) mic[i] += path[k] * played[i - late - k];
            mic[i] += (float) random.nextGaussian() * 1e-4f;
        }
        Echo echo = new Echo();
        float[] block = new float[320], cleaned = new float[n];
        for (int i = 0; i + 320 <= n; i += 320) {
            echo.reference(Arrays.copyOfRange(played, i, i + 320));
            System.arraycopy(mic, i, block, 0, 320);
            echo.process(block);
            System.arraycopy(block, 0, cleaned, i, 320);
        }
        double reduction = 10 * Math.log10(energy(mic, n - 48000, n) / energy(cleaned, n - 48000, n));
        System.out.printf("echo: aligned=%b, reduced by %.1f dB%n", echo.aligned(), reduction);
        if (!echo.aligned() || reduction < 20) throw new AssertionError("echo not removed");
    }

    private static void adpcm() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Adpcm coder = new Adpcm(out);
        for (int i = 0; i < 6400; i++) coder.write((int) (8000 * Math.sin(2 * Math.PI * 440 * i / 16000)));
        int size = out.size();
        for (int i = 0; i < 640; i++) coder.write(0);
        byte[] b = out.toByteArray();
        System.out.printf("adpcm: %d samples in %d bytes%n", 6400, size);
        if (size != 3200 || b.length != 3520) throw new AssertionError("packet size");
    }

    private static double energy(float[] x, int from, int to) {
        double s = 0;
        for (int i = from; i < to; i++) s += x[i] * x[i];
        return s;
    }
}
