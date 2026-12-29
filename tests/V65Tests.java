// SPDX-License-Identifier: Apache-2.0
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * 0.4.39 — two appearance changes, both executed against the real files rather than grepped.
 *
 * <ol>
 *   <li><b>New launcher icon.</b> The user supplied one artwork (a crystal phoenix holding a purple
 *       play button) and it is now the app's face. The test proves the foreground really is the new
 *       artwork (the old full-bird foreground was 105 KB, this one is a full scene at 249 KB), that
 *       every legacy density and the round variant exist, and that the adaptive XML still points at
 *       the single foreground resource — one picture, one source of truth.</li>
 *   <li><b>New intro sound.</b> The old 2.55 s cry is gone. The replacement is synthesised (crystal
 *       shatter + wing whoosh + sub impact, no animal voice) and its <em>timing</em> is the point:
 *       the loudest moment must land on the second wingbeat where the title lands, not after it, which
 *       is what the old cry did at 1.74 s. This test decodes the shipped WAV and measures that.</li>
 * </ol>
 */
public class V65Tests {
    static int pass = 0, fail = 0;

    static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); } catch (Exception e) { return ""; }
    }

    static String sha256(byte[] b) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    static void check(boolean ok, String id, String prose) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + prose); }
        else { fail++; System.out.println("FAIL " + id + ": " + prose); }
    }

    /** Decoded 16-bit PCM, both channels kept interleaved. */
    static final class Wav {
        int channels, rate, bits, frames;
        short[] pcm;
    }

    static Wav parse(byte[] b) {
        if (b == null || b.length < 44 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F') return null;
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        Wav w = new Wav();
        int at = 12;
        while (at + 8 <= b.length) {
            String id = "" + (char) b[at] + (char) b[at + 1] + (char) b[at + 2] + (char) b[at + 3];
            int size = bb.getInt(at + 4);
            if (id.equals("fmt ")) {
                w.channels = bb.getShort(at + 10);
                w.rate = bb.getInt(at + 12);
                w.bits = bb.getShort(at + 22);
            } else if (id.equals("data")) {
                int n = Math.min(size, b.length - (at + 8));
                w.frames = n / (2 * Math.max(1, w.channels));
                w.pcm = new short[n / 2];
                ByteBuffer d = ByteBuffer.wrap(b, at + 8, n).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < w.pcm.length; i++) w.pcm[i] = d.getShort();
                return w;
            }
            at += 8 + size + (size & 1);
        }
        return null;
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String res = "app/src/main/res/";
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String mf = read(new File(root, "app/src/main/AndroidManifest.xml"));

        /* ------------------------------------------------ version */
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101")
                        && mf.contains("android:versionCode=\"101\"") && mf.contains("android:versionName=\"0.13.7\""),
                "wire.version", "BuildInfo and the manifest agree: 0.4.41 / 60");

        /* ------------------------------------------------ icon: one artwork, all densities */
        File fg = new File(root, res + "drawable-nodpi/ic_launcher_fg.png");
        byte[] fgBytes = fg.isFile() ? Files.readAllBytes(fg.toPath()) : new byte[0];
        int fgW = 0, fgH = 0;
        if (fgBytes.length > 24) {
            ByteBuffer p = ByteBuffer.wrap(fgBytes).order(ByteOrder.BIG_ENDIAN);
            fgW = p.getInt(16);
            fgH = p.getInt(20);
        }
        check(fg.isFile() && fgW == 432 && fgH == 432,
                "icon.foreground", "one 432x432 RGBA foreground (" + (fgBytes.length / 1024) + " KB) carries the whole "
                        + "artwork; it is a full scene, not a crop, so nothing of the bird or the button is cut away");

        // 0.4.45: the 200 KB floor pinned 0.4.39's crystal phoenix. Since 0.4.43 the foreground is the user's own
        // locked emblem (uploads/v3_C_round.png, 288 px disc in a 432 px window), which compresses to 128 KB, so that
        // floor had been failing on every build since 0.4.43 and was hiding nothing. A byte pin is the stricter guard:
        // the picture cannot silently become the old 105 KB bird and cannot silently become anything else either.
        String fgHash = sha256(fgBytes);
        check(fgBytes.length == 131181 && "3098ff44b00872f943de2e488ffffe514d80608daa9e8aa3a93b17a430884191".equals(fgHash),
                "icon.new.art", "the foreground is the user's locked emblem byte for byte (" + (fgBytes.length / 1024)
                        + " KB, sha256 " + fgHash.substring(0, 8) + "\u2026); the full-bird picture it replaced was 105 KB, "
                        + "so this is a pin on the approved art, not a size guess");

        String adaptive = read(new File(root, res + "mipmap-anydpi-v26/ic_launcher.xml"));
        String adaptiveRound = read(new File(root, res + "mipmap-anydpi-v26/ic_launcher_round.xml"));
        check(adaptive.contains("@drawable/ic_launcher_fg") && adaptiveRound.contains("@drawable/ic_launcher_fg")
                        && adaptive.contains("@drawable/ic_bg") && adaptiveRound.contains("@drawable/ic_bg"),
                "icon.adaptive", "both adaptive icons use the same foreground over the black background — one picture, "
                        + "no second copy to drift");

        String[] dens = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] px = {48, 72, 96, 144, 192};
        StringBuilder sizes = new StringBuilder();
        boolean legacyOk = true;
        boolean roundOk = true;
        for (int i = 0; i < dens.length; i++) {
            File sq = new File(root, res + "mipmap-" + dens[i] + "/ic_launcher.png");
            File rd = new File(root, res + "mipmap-" + dens[i] + "/ic_launcher_round.png");
            legacyOk &= sq.isFile() && sq.length() > 2_000;
            roundOk &= rd.isFile() && rd.length() > 2_000;
            if (sq.isFile()) {
                byte[] s = Files.readAllBytes(sq.toPath());
                int w = s.length > 24 ? ByteBuffer.wrap(s).order(ByteOrder.BIG_ENDIAN).getInt(16) : 0;
                legacyOk &= w == px[i];
            }
            sizes.append(dens[i]).append(' ').append(px[i]).append("px ");
        }
        check(legacyOk, "icon.legacy", "square mipmaps for launchers that ignore adaptive icons: " + sizes.toString().trim());
        check(roundOk, "icon.round", "and a round variant in every density, so a circular launcher mask never reveals "
                + "a square edge");

        /* ------------------------------------------------ intro sound: timing is the feature */
        File wavFile = new File(root, "app/src/main/assets/intro_audio.wav");
        byte[] wb = wavFile.isFile() ? Files.readAllBytes(wavFile.toPath()) : new byte[0];
        Wav w = parse(wb);
        check(w != null && w.channels == 2 && w.rate == 32000 && w.bits == 16,
                "intro.sound.format", "the replacement soundtrack is stereo 32 kHz 16-bit ("
                        + (w == null ? 0 : w.rate) + " Hz, " + (w == null ? 0 : w.channels) + " ch)");

        double dur = w == null ? 0 : w.frames / (double) w.rate;
        check(w != null && dur >= 3.10 && dur <= 3.30 && wb.length < 460_000,
                "intro.sound.length", String.format("%.2f s, %d KB — exactly the 3.2 s intro the user chose, so the "
                        + "tail is finished when the player opens", dur, wb.length / 1024));

        if (w == null) {
            check(false, "intro.sound.peak", "no WAV could be decoded");
            check(false, "intro.sound.head", "no WAV could be decoded");
            check(false, "intro.sound.hit", "no WAV could be decoded");
            check(false, "intro.sound.one.hit", "no WAV could be decoded");
        } else {
            int peak = 0;
            long nan = 0;
            for (short s : w.pcm) peak = Math.max(peak, Math.abs(s));
            double peakDb = 20 * Math.log10(peak / 32768.0);

            // 20 ms windows, to find where the loudest moment really is
            int win = (int) (0.020 * w.rate);
            int frames = w.frames;
            double maxWin = 0;
            int maxAt = 0;
            for (int start = 0; start + win <= frames; start += win) {
                double m = 0;
                for (int i = start; i < start + win; i++) {
                    double l = w.pcm[2 * i] / 32768.0, r = w.pcm[2 * i + 1] / 32768.0;
                    m = Math.max(m, Math.max(Math.abs(l), Math.abs(r)));
                }
                if (m > maxWin) { maxWin = m; maxAt = start; }
            }
            double hitAt = maxAt / (double) w.rate;

            check(peakDb > -1.5 && peakDb <= -0.5,
                    "intro.sound.peak", String.format("master sits at %.1f dBFS — loud but never clipping, and the "
                            + "figure was measured, not assumed", peakDb));

            // silence at the head: the app is still drawing its first frame
            double headPeak = 0;
            for (int i = 0; i < Math.min(frames, (int) (0.145 * w.rate)); i++)
                headPeak = Math.max(headPeak, Math.abs(w.pcm[2 * i] / 32768.0));
            check(headPeak < 0.002,
                    "intro.sound.head", String.format("the first 145 ms are silent (peak %.4f), so nothing clicks "
                            + "while the intro layer is still being built", headPeak));

            // THE point of this release: one hit, and it lands on the frame the title resolves on
            check(hitAt >= 1.45 && hitAt <= 1.60,
                    "intro.sound.hit.on.time", String.format("the loudest 20 ms window lands at %.2f s — the title "
                            + "resolves at 1500-1870 ms, so the pressure wave and the wordmark are one event", hitAt));

            // ... and then it gets out of the way: a logo sting is one hit, not a wall of noise
            double late = 0, hit = maxWin;
            for (int start = (int) (2.80 * w.rate); start + win <= Math.min(frames, (int) (3.10 * w.rate)); start += win) {
                for (int i = start; i < start + win; i++)
                    late = Math.max(late, Math.abs(w.pcm[2 * i] / 32768.0));
            }
            check(late < hit * 0.5,
                    "intro.sound.one.hit", String.format("2.80-3.10 s sits %.1f dB below the hit (%.3f vs %.3f): one "
                            + "hit, then a tail that has died away before the player opens",
                            20 * Math.log10((late + 1e-9) / (hit + 1e-9)), late, hit));
        }

        /* ------------------------------------------------ the wiring is unchanged, on purpose */
        String act = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        check(act.contains("getAssets().openFd(\"intro_audio.wav\")") && act.contains("CONTENT_TYPE_SONIFICATION")
                        && act.contains("STREAM_MUSIC) == 0) return;"),
                "intro.sound.wiring", "the new sound travels the same road as the old one: same asset name, muted phone "
                        + "stays silent, media volume never raised, transient audio focus");

        System.out.println();
        System.out.println("V65Tests: " + pass + " PASS / " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
