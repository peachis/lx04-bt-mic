package com.lx04.mic;

import java.io.IOException;
import java.io.OutputStream;

/** IMA ADPCM stream, 4 bits per sample, 40 ms per packet; matches Python's audioop.adpcm2lin. */
final class Adpcm {
    private static final int[] STEP = {7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
            73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658,
            724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428,
            4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623,
            27086, 29794, 32767};
    private static final int[] MOVE = {-1, -1, -1, -1, 2, 4, 6, 8};
    private final OutputStream out;
    private final byte[] packet = new byte[320];
    private int value, index, samples;

    Adpcm(OutputStream out) { this.out = out; }

    void write(int sample) throws IOException {
        int code = encode(sample), at = samples / 2;
        packet[at] = (byte) (samples % 2 == 0 ? code << 4 : packet[at] | code);
        if (++samples == packet.length * 2) {
            out.write(packet);
            samples = 0;
        }
    }

    private int encode(int sample) {
        int step = STEP[index], diff = Math.abs(sample - value), sign = sample < value ? 8 : 0, code = 0, change = step >> 3;
        for (int bit = 4; bit > 0; bit >>= 1, step >>= 1) {
            if (diff >= step) {
                code |= bit;
                diff -= step;
                change += step;
            }
        }
        value = Math.max(-32768, Math.min(32767, sign == 0 ? value + change : value - change));
        index = Math.max(0, Math.min(88, index + MOVE[code]));
        return code | sign;
    }
}
