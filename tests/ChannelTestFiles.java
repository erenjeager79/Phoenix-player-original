import in.roomstage.cinema.*;
import in.roomstage.player.dsp.*;
import java.nio.*;
import java.nio.file.*;

/** Renders the bundled channel-test FLACs (decoded on host) and checks each burst's side/centre and LFE. */
public class ChannelTestFiles {
    public static void main(String[] a) throws Exception {
        Binaural.Dataset d = new Binaural.Dataset(new java.io.FileInputStream(a[0]));
        int pass = 0, fail = 0;
        for (int c : new int[]{6, 8}) {
            byte[] b = Files.readAllBytes(Paths.get(a[c == 6 ? 1 : 2]));
            FloatBuffer fb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            float[] x = new float[fb.remaining()]; fb.get(x);
            int frames = x.length / c;
            RoomStageEngine e = new RoomStageEngine(d, RoomStageEngine.Settings.defaults());
            e.configure(c);
            float[] y = new float[frames * 2 + 512];
            e.process(x, frames, y);
            int[] roles = DiscreteRenderer.roles(c);
            StringBuilder sb = new StringBuilder();
            boolean ok = true;
            for (int ch = 0; ch < c; ch++) {
                // frames where only this input channel is active
                double l = 0, r = 0; int n = 0;
                for (int i = 0; i < frames - 256; i++) {
                    boolean only = x[i * c + ch] != 0;
                    for (int k = 0; k < c && only; k++) if (k != ch && x[i * c + k] != 0) only = false;
                    if (!only) continue;
                    int j = i + 128; // inside the output window for this burst (HRIR delay < 256)
                    l += y[2 * j] * y[2 * j]; r += y[2 * j + 1] * y[2 * j + 1]; n++;
                }
                double ild = 10 * Math.log10(l / r);
                int role = roles[ch];
                // Reference: the same input through the raw SADIE HRIR pair at this channel's azimuth (no renderer code).
                double az = role == DiscreteRenderer.LFE ? 0 : DiscreteRenderer.azimuth(role, c);
                float[] hl = new float[256], hr = new float[256];
                d.interpolate(az, 0, hl, hr);
                double rl = 0, rr = 0;
                for (int i = 0; i < frames; i++) {
                    boolean only = x[i * c + ch] != 0;
                    for (int k = 0; k < c && only; k++) if (k != ch && x[i * c + k] != 0) only = false;
                    if (!only) continue;
                    double sl = 0, sr = 0;
                    for (int t = 0; t < 256 && t <= i; t++) { float v = x[(i - t) * c + ch]; sl += hl[t] * v; sr += hr[t] * v; }
                    rl += sl * sl; rr += sr * sr;
                }
                double ref = 10 * Math.log10(rl / rr);
                String expect;
                boolean good;
                if (role == DiscreteRenderer.FC || role == DiscreteRenderer.LFE) { expect = "centre"; good = Math.abs(ild) < 2; }
                else if (az > 0) { expect = "LEFT"; good = ild > 3 && Math.abs(ild - ref) < 1; }
                else { expect = "RIGHT"; good = ild < -3 && Math.abs(ild - ref) < 1; }
                ok &= good && n > 1000;
                sb.append(String.format("%n   ch%d %-7s az %+4.0f  ILD %+6.1f dB (raw-HRIR reference %+6.1f dB), expect %s%s", ch + 1, DiscreteRenderer.ROLE_NAMES[role], az, ild, ref, expect, good ? "" : "  <-- WRONG"));
            }
            System.out.println((ok ? "PASS" : "FAIL") + " CHANNELTEST." + DiscreteRenderer.layoutName(c) + " bundled FLAC (host-decoded) every burst on the expected side; ILD within 1 dB of the raw SADIE HRIR at that azimuth (|ILD|>3 dB), centre/LFE |ILD|<2 dB" + sb);
            if (ok) pass++; else fail++;
        }
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }
}
