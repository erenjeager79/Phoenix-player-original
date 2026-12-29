// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * In-place complex radix-2 FFT for N = 512, unscaled in both directions (callers fold 1/N into the output).
 * Same transform as the 0.13 Binaural.FFT (forward e^-j, inverse e^+j) but with the trivial first two stages
 * specialised, per-stage contiguous twiddles and no per-call division. Allocation-free after construction.
 */
public final class FastFft {
    public static final int N = 512;
    private final int[] swapA, swapB;
    private final float[] twc, tws; // concatenated per-stage twiddles for len = 8..N
    private final int[] stageOffset;

    public FastFft() {
        int bits = Integer.numberOfTrailingZeros(N);
        int count = 0;
        for (int i = 0; i < N; i++) { int j = Integer.reverse(i) >>> (32 - bits); if (j > i) count++; }
        swapA = new int[count];
        swapB = new int[count];
        count = 0;
        for (int i = 0; i < N; i++) { int j = Integer.reverse(i) >>> (32 - bits); if (j > i) { swapA[count] = i; swapB[count] = j; count++; } }
        int total = 0, stages = 0;
        for (int len = 8; len <= N; len <<= 1) { total += len / 2; stages++; }
        twc = new float[total];
        tws = new float[total];
        stageOffset = new int[stages];
        int off = 0, s = 0;
        for (int len = 8; len <= N; len <<= 1, s++) {
            stageOffset[s] = off;
            for (int j = 0; j < len / 2; j++) {
                // Same float twiddle values as the 0.13 table (cos/sin of 2*pi*k/N, k = j*N/len), computed in double.
                int k = j * (N / len);
                twc[off + j] = (float) Math.cos(2 * Math.PI * k / N);
                tws[off + j] = (float) Math.sin(2 * Math.PI * k / N);
            }
            off += len / 2;
        }
    }

    public void run(float[] re, float[] im, boolean inverse) {
        for (int i = 0; i < swapA.length; i++) {
            int a = swapA[i], b = swapB[i];
            float t = re[a]; re[a] = re[b]; re[b] = t;
            t = im[a]; im[a] = im[b]; im[b] = t;
        }
        // len = 2 (twiddle 1)
        for (int a = 0; a < N; a += 2) {
            float br = re[a + 1], bi = im[a + 1];
            re[a + 1] = re[a] - br; im[a + 1] = im[a] - bi;
            re[a] += br; im[a] += bi;
        }
        // len = 4 (twiddles 1 and -j forward / +j inverse)
        for (int a = 0; a < N; a += 4) {
            float br = re[a + 2], bi = im[a + 2];
            re[a + 2] = re[a] - br; im[a + 2] = im[a] - bi;
            re[a] += br; im[a] += bi;
            float cr = re[a + 3], ci = im[a + 3], tr, ti;
            if (inverse) { tr = -ci; ti = cr; } else { tr = ci; ti = -cr; }
            re[a + 3] = re[a + 1] - tr; im[a + 3] = im[a + 1] - ti;
            re[a + 1] += tr; im[a + 1] += ti;
        }
        int s = 0;
        for (int len = 8; len <= N; len <<= 1, s++) {
            int half = len >> 1, off = stageOffset[s];
            for (int base = 0; base < N; base += len) {
                for (int j = 0; j < half; j++) {
                    int a = base + j, b = a + half;
                    float c = twc[off + j], sn = inverse ? tws[off + j] : -tws[off + j];
                    float tr = re[b] * c - im[b] * sn, ti = re[b] * sn + im[b] * c;
                    re[b] = re[a] - tr; im[b] = im[a] - ti;
                    re[a] += tr; im[a] += ti;
                }
            }
        }
    }
}
