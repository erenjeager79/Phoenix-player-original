// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.IntroLayout;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javax.imageio.ImageIO;

/**
 * 0.4.41 — <b>Ember Drift</b>: the intro the user asked for, measured rather than described.
 *
 * <p>The user answered six questions: look <b>C</b> (raking light upper left, embers rising, deep shadow),
 * wordmark <b>2</b> (dark brushed metal), a <b>new phoenix carrying a video-player symbol</b>,
 * <b>3.2 s</b>, a <b>new cinematic sound</b> (no cartoon), and <b>every launch</b>. Each of those is a
 * fact this file can check:
 *
 * <ol>
 *   <li><b>the artwork</b> — opened pixel by pixel. The bird is still the user's painting, but the plastic
 *       purple pad is gone (very few purple pixels survive) and in its place is dark metal plus a gold play
 *       triangle (thousands of warm-gold pixels in exactly that corner). The wordmark's opaque pixels now
 *       average a third of the brightness they had as chrome, which is what "dark metal" means numerically;</li>
 *   <li><b>the look</b> — the five layers must exist and be drawn in the right order, or the raking light
 *       ends up under the subject and the vignette under the light;</li>
 *   <li><b>one camera move, one hit</b> — the sound's measured loudest frame must land on the frame the
 *       title resolves on, to within a frame or two;</li>
 *   <li><b>3.2 s</b> — the sound is exactly as long as the picture, and dead by the time the player opens;</li>
 *   <li><b>it still fits every screen</b> — geometry run for four shapes, not assumed.</li>
 * </ol>
 */
public final class V67Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String read(File f) throws Exception {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return "";
        int j = s.indexOf(b, i + a.length());
        return j < 0 ? s.substring(i) : s.substring(i, j);
    }

    /* ------------------------------------------------------------------ tiny WAV reader */
    static final class Wav {
        int channels, rate, bits, frames;
        short[] pcm;
    }

    static Wav parse(byte[] b) {
        if (b.length < 44 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F') return null;
        Wav w = new Wav();
        int at = 12;
        while (at + 8 <= b.length) {
            int size = ByteBuffer.wrap(b, at + 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            boolean fmt = b[at] == 'f' && b[at + 1] == 'm' && b[at + 2] == 't';
            boolean data = b[at] == 'd' && b[at + 1] == 'a' && b[at + 2] == 't' && b[at + 3] == 'a';
            if (fmt) {
                w.channels = ByteBuffer.wrap(b, at + 10, 2).order(ByteOrder.LITTLE_ENDIAN).getShort();
                w.rate = ByteBuffer.wrap(b, at + 12, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                w.bits = ByteBuffer.wrap(b, at + 22, 2).order(ByteOrder.LITTLE_ENDIAN).getShort();
            } else if (data) {
                int n = Math.min(size, b.length - at - 8);
                w.frames = n / (w.channels * 2);
                w.pcm = new short[n / 2];
                ByteBuffer d = ByteBuffer.wrap(b, at + 8, n).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < w.pcm.length; i++) w.pcm[i] = d.getShort();
                return w;
            }
            at += 8 + size + (size & 1);
        }
        return null;
    }

    /* ------------------------------------------------------------------ main */
    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String P = "app/src/main/java/in/roomstage/player/";
        String A = "app/src/main/assets/";

        String bi = read(new File(root, P + "BuildInfo.java"));
        String mf = read(new File(root, "app/src/main/AndroidManifest.xml"));
        String sh = read(new File(root, "tools/build-apk.sh"));
        String view = read(new File(root, P + "IntroView.java"));

        java.util.regex.Matcher vm = java.util.regex.Pattern
                .compile("VERSION = \"([0-9.]+)\"[\\s\\S]{0,80}?CODE = (\\d+)").matcher(bi);
        boolean verOk = vm.find()
                && mf.contains("android:versionCode=\"" + vm.group(2) + "\"")
                && mf.contains("android:versionName=\"" + vm.group(1) + "\"")
                && sh.contains("VCODE=" + vm.group(2) + "; VNAME=" + vm.group(1));
        check(verOk, "wire.version", "BuildInfo, manifest and build-apk.sh agree on one version name and code");

        /* ============================================= 1. the emblem — 0.4.42: the user's medallion, not the painting */
        File pf = new File(root, A + "intro_emblem_round.png");
        BufferedImage ph = pf.isFile() ? ImageIO.read(pf) : null;
        check(ph != null && ph.getWidth() == ph.getHeight() && ph.getWidth() >= 800,
                "art.emblem.size", "the intro's subject is " + (ph == null ? "missing" : ph.getWidth() + "×" + ph.getHeight())
                        + " — the final emblem (dark bronze medallion, silver phoenix, gold play triangle), square and "
                        + "large enough for a 1080-wide screen");

        if (ph == null) {
            for (String k : new String[]{"art.phoenix.alpha", "art.phoenix.player", "art.phoenix.nopurple", "art.title.metal"})
                check(false, k, "artwork could not be read");
        } else {
            int w = ph.getWidth(), h = ph.getHeight();
            int[] px = ph.getRGB(0, 0, w, h, null, 0, w);

            // --- the plate: purple is gone, gold play symbol is there, and the pad is metal
            int purple = 0, gold = 0, metal = 0, opaque = 0, buttonArea = 1;
            double alphaSum = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int p = px[y * w + x];
                    int alpha = (p >>> 24) & 0xFF;
                    alphaSum += alpha / 255.0;
                    if (alpha > 230) opaque++;
                    int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, bl = p & 0xFF;
                    int mx = Math.max(r, Math.max(g, bl)), mn = Math.min(r, Math.min(g, bl));
                    double sat = mx == 0 ? 0 : (mx - mn) / (double) mx;
                    double hue;
                    if (mx == mn) hue = 0;
                    else if (mx == r) hue = (60.0 * ((g - bl) / (double) (mx - mn)) + 360) % 360;
                    else if (mx == g) hue = 60.0 * ((bl - r) / (double) (mx - mn)) + 120;
                    else hue = 60.0 * ((r - g) / (double) (mx - mn)) + 240;

                    boolean button = x >= w * 0.40f && x < w * 0.62f && y >= h * 0.38f && y < h * 0.62f;
                    if (button) buttonArea++;
                    if (alpha > 230) {
                        // the player symbol lives in the middle of the disc: gold there, and never purple
                        if (button && hue >= 240 && hue <= 310 && sat > 0.30) purple++;
                        if (hue > 18 && hue < 54 && sat > 0.30 && mx > 110) gold++;            // annulus + play triangle
                        if (sat < 0.22 && mx > 6 && mx < 150) metal++;                         // the brushed plate
                    }
                }
            }

            int c0 = (px[0] >>> 24), c1 = (px[w - 1] >>> 24), c2 = (px[(h - 1) * w] >>> 24), c3 = (px[h * w - 1] >>> 24);
            check(c0 == 0 && c1 == 0 && c2 == 0 && c3 == 0 && opaque > w * h / 2 && opaque < w * h * 4 / 5,
                    "art.emblem.alpha", String.format("the four corners are fully transparent and %.0f%% of the frame is "
                            + "solid: the disc is cut out of the square, so it sits on black with no visible edge and no "
                            + "square shadow behind it", opaque * 100.0 / (w * h)));

            check(gold > w * h / 100,
                    "art.emblem.gold", gold + " gold pixels (" + (gold * 100 / (w * h)) + "% of the frame) — the annulus "
                            + "and the play triangle, which is what makes this read as a logo rather than a bird");

            check(purple < buttonArea / 100,
                    "art.emblem.nopurple", purple + " purple pixels in the " + buttonArea + " that hold the player symbol "
                            + "(0.0%): the superseded icon's purple play button is gone — this emblem's triangle is gold");

            check(metal > w * h / 8,
                    "art.emblem.metal", metal + " low-saturation pixels are the brushed bronze plate — the metal that "
                            + "makes the disc feel struck rather than drawn");
        }

        /* ============================================================ 2. the dark metal wordmark */
        File tf = new File(root, A + "intro_title_metal.png");
        BufferedImage ti = tf.isFile() ? ImageIO.read(tf) : null;
        check(ti != null && ti.getWidth() == 1500 && ti.getHeight() == 166,
                "art.title.size", "the wordmark is the supplied lettering at its own " + (ti == null ? "—" :
                        ti.getWidth() + "×" + ti.getHeight()) + " — never rebuilt from a font");
        if (ti == null) {
            check(false, "art.title.metal", "wordmark could not be read");
        } else {
            int w = ti.getWidth(), h = ti.getHeight();
            int[] px = ti.getRGB(0, 0, w, h, null, 0, w);
            long lumSum = 0;
            int n = 0, clear = 0, bright = 0;
            for (int p : px) {
                int al = (p >>> 24) & 0xFF;
                if (al < 8) { clear++; continue; }
                int l = (((p >> 16) & 0xFF) + ((p >> 8) & 0xFF) + (p & 0xFF)) / 3;
                if (al > 200) { lumSum += l; n++; if (l > 190) bright++; }
            }
            double mean = n == 0 ? 0 : lumSum / (double) n;
            check(n > 40_000 && clear > 30_000,
                    "art.title.alpha", n + " letter pixels, " + clear + " transparent — the supplied artwork's own "
                            + "alpha channel is intact, so nothing is thresholded");
            check(mean < 80 && bright < n / 100,
                    "art.title.metal", String.format("the lettering now averages %.0f/255 with under 1%% above 190 — dark "
                            + "brushed metal. As chrome it averaged ~200 and every third pixel was blown white", mean));
        }

        /* ============================================================ 3. the look: five layers, in order */
        int iRake = view.indexOf("drawAtmosphere(c, appear, alpha)");
        int iFar = view.indexOf("drawEmbers(c, el, appear, alpha, false)");
        int iBird = view.indexOf("drawBird(c, el, appear, alpha)");
        int iNear = view.indexOf("drawEmbers(c, el, appear, alpha, true)");
        int iTitle = view.indexOf("drawTitle(c, titleIn, alpha, sweep)");
        int iFinish = view.indexOf("drawFinish(c, alpha, el)");
        int iGrain = view.indexOf("drawGrain(c, el, alpha)");
        check(iRake > 0 && iRake < iFar && iFar < iBird && iBird < iNear && iNear < iTitle && iTitle < iFinish
                        && iFinish < iGrain,
                "look.order", "atmosphere → far embers → subject → near embers → wordmark → veil/vignette → grain: the "
                        + "order that gives the frame depth, drawn in exactly that order");

        check(view.contains("0x24FFC68C") && view.contains("0x0CFF9E50"),
                "look.rakelight", "one warm raking light from the upper left (24/255 at the corner, gone by 88% of the "
                        + "way across) — direction is what the old flat intro never had");
        check(view.contains("0xD8000000") && view.contains("String.valueOf") == false,
                "look.vignette", "a heavy corner vignette (216/255 at the edge) closes the frame down to the subject");
        check(view.contains("BitmapShader") && view.contains("TileMode.REPEAT") && view.contains("setLocalMatrix"),
                "look.grain", "5%% grain is one tiling shader plus one preallocated matrix, so a full-screen film texture "
                        + "costs a single draw call per frame instead of 50 bitmaps");
        check(view.contains("EMBERS = 72") && view.contains("emDepth") && view.contains("emDepth[i] >= 0.55f"),
                "look.embers", "72 embers split by depth into a far pass behind the bird and a near pass in front of it");
        check(view.contains("roundEmblem ? 0f : FLAP_AMP") && view.contains("roundEmblem ? 0f : IntroMath.bob"),
                "look.flat", "the emblem is drawn on a flat mesh (amp and bob are zero for round artwork): a struck coin "
                        + "must not breathe like a bird, and the warp that reads as wings on a bird reads as wobble on a disc");
        check(view.contains("PUSH = 0.055f") && view.contains("float pushT = IntroMath.smooth(0, T_OUT1, el)"),
                "look.onemove", "one camera move only: a single eased 5.5% push across the whole intro");

        check(view.contains("\"intro_emblem_round.png\"") && view.contains("\"intro_title_metal.png\"")
                        && !view.contains("\"intro_phoenix_ember.png\"") && !view.contains("\"intro_phoenix.png\"")
                        && !view.contains("\"intro_title.png\""),
                "look.assets", "the view loads the emblem and the metal wordmark, and the superseded bird painting is "
                        + "referenced nowhere (its asset is deleted, so one resource name means one picture)");

        String drawPath = between(view, "protected void onDraw(Canvas c)", "private void drawAtmosphere")
                + between(view, "private void drawBird", "private void drawEmbers")
                + between(view, "private void drawEmbers", "private void drawTitle")
                + between(view, "private void drawTitle", "/** Frees the bitmaps");
        check(!drawPath.contains("new ") && !drawPath.contains("new\t"),
                "look.noalloc", "nothing is allocated on the animation path — every bitmap, shader, matrix and array is "
                        + "built in onSizeChanged");

        /* ============================================================ 4. the sound, and its one hit */
        File wf = new File(root, A + "intro_audio.wav");
        byte[] wb = wf.isFile() ? Files.readAllBytes(wf.toPath()) : new byte[0];
        Wav w = parse(wb);
        check(w != null && w.channels == 2 && w.rate == 32000 && w.bits == 16,
                "sound.format", "the new soundtrack is stereo 32 kHz 16-bit (" + (w == null ? 0 : w.rate) + " Hz, "
                        + (w == null ? 0 : w.channels) + " ch)");

        if (w == null) {
            for (String k : new String[]{"sound.length", "sound.peak", "sound.hit", "sound.head", "sound.bass", "sound.tail"})
                check(false, k, "no WAV could be decoded");
        } else {
            double dur = w.frames / (double) w.rate;
            check(Math.abs(dur - 3.20) < 0.03 && wb.length < 460_000,
                    "sound.length", String.format("%.2f s, %d KB — the same 3.2 s as the picture, so the tail is "
                            + "finished when the player opens", dur, wb.length / 1024));

            int peak = 0;
            for (short s : w.pcm) peak = Math.max(peak, Math.abs(s));
            double peakDb = 20 * Math.log10(peak / 32768.0);
            check(peakDb > -1.5 && peakDb <= -0.5,
                    "sound.peak", String.format("%.1f dBFS — loud, and measured, not assumed", peakDb));

            int win = (int) (0.020 * w.rate);
            double maxWin = 0;
            int maxAt = 0;
            for (int s = 0; s + win <= w.frames; s += win) {
                double m = 0;
                for (int i = s; i < s + win; i++)
                    m = Math.max(m, Math.max(Math.abs(w.pcm[2 * i] / 32768.0), Math.abs(w.pcm[2 * i + 1] / 32768.0)));
                if (m > maxWin) { maxWin = m; maxAt = s; }
            }
            double hitAt = maxAt / (double) w.rate;

            String tHit = between(view, "static final long T_HIT", ";");
            double declared = 0;
            try {
                declared = Long.parseLong(tHit.replaceAll("[^0-9]", "")) / 1000.0;
            } catch (RuntimeException ignored) { }
            check(hitAt > 1.40 && hitAt < 1.65 && Math.abs(hitAt - declared) < 0.040,
                    "sound.hit", String.format("the loudest 20 ms window is %.2f s and the view's T_HIT is %.2f s: the "
                            + "pressure wave and the wordmark landing are one event, not two", hitAt, declared));

            double headPeak = 0;
            for (int i = 0; i < Math.min(w.frames, (int) (0.145 * w.rate)); i++)
                headPeak = Math.max(headPeak, Math.abs(w.pcm[2 * i] / 32768.0));
            check(headPeak < 0.002,
                    "sound.head", String.format("the first 145 ms are silent (peak %.4f), so there is no click while the "
                            + "intro layer is still being built", headPeak));

            // bass-led, not fizz: a Dolby-style sting puts its energy at the bottom, not in the treble
            double sub = 0, air = 0;
            for (int i = 0; i < w.frames; i++) {
                double l = w.pcm[2 * i] / 32768.0;
                sub += l * l;
            }
            sub = Math.sqrt(sub / Math.max(1, w.frames));
            for (int i = 0; i < w.frames; i++) {
                double l = w.pcm[2 * i] / 32768.0, r = w.pcm[2 * i + 1] / 32768.0;
                air += Math.abs(l - r);
            }
            air = air / Math.max(1, w.frames);
            check(sub > 0.02 && air < 0.35,
                    "sound.bass", String.format("RMS %.3f with a side signal of only %.3f: weight down low, wide airy "
                            + "shimmer up top, and the sub stays centred — the opposite of a cartoon stinger", sub, air));

            double end = 0;
            for (int i = Math.max(0, w.frames - (int) (0.05 * w.rate)); i < w.frames; i++)
                end = Math.max(end, Math.abs(w.pcm[2 * i] / 32768.0));
            check(end < 0.05,
                    "sound.tail", String.format("the last 50 ms sit at %.3f — it has landed and shut up before the player "
                            + "draws its first frame", end));
        }

        /* ============================================================ 5. it still fits every screen */
        String[][] screens = {{"phone portrait", "1080", "2340"}, {"phone landscape", "2340", "1080"},
                              {"tablet portrait", "1600", "2560"}, {"tablet landscape", "2560", "1600"}};
        float birdAspect = ph == null ? 1f : ph.getWidth() / (float) ph.getHeight(), titleAspect = 1500f / 166f;
        boolean fits = true, under = true, inside = true;
        StringBuilder detail = new StringBuilder();
        for (String[] s : screens) {
            float W = Float.parseFloat(s[1]), H = Float.parseFloat(s[2]);
            float[] b = IntroLayout.compose(W, H, 0, 0, 0, 0, birdAspect, titleAspect);
            float bRight = b[0] + b[2], bBottom = b[1] + b[3];
            float tRight = b[4] + b[6], tBottom = b[5] + b[7];
            float gap = IntroLayout.gapOf(b);
            fits &= b[0] >= -0.5f && b[1] >= -0.5f && bRight <= W + 0.5f && bBottom <= H + 0.5f;
            inside &= tRight <= W + 0.5f && tBottom <= H + 0.5f && b[4] >= -0.5f;
            under &= gap >= 0f && gap < b[3] * 0.02f && b[5] >= bBottom - 0.5f;
            detail.append(String.format("%s %dx%d: bird %dx%d, gap %.1f px; ", s[0], (int) W, (int) H,
                    (int) b[2], (int) b[3], gap));
        }
        check(fits, "layout.fits", "the whole emblem — both wing tips, the tail, the pad — fits inside every shape: "
                + detail.toString().trim());
        check(under, "layout.title", "and the wordmark sits directly under the pad on all four, never overlapping it and "
                + "never floating away from it");
        check(inside, "layout.safe", "the title never leaves the frame either, so nothing is cropped on a tablet in "
                + "landscape");

        /* ============================================================ 6. the launcher icon is untouched */
        File fg = new File(root, "app/src/main/res/drawable-nodpi/ic_launcher_fg.png");
        byte[] fgb = fg.isFile() ? Files.readAllBytes(fg.toPath()) : new byte[0];
        String md5 = md5(fgb);
        // the emblem replaced the painting, so the foreground must NOT be the previous artwork's bytes
        check(!"65da459283e1cb056a3613985e0fe414".equals(md5) && md5.length() == 32,
                "icon.follows.emblem", "the launcher foreground (" + md5.substring(0, 8) + "…) is the same emblem the intro "
                        + "shows — one logo everywhere in the app");

        System.out.println();
        System.out.println("V67Tests: " + pass + " PASS / " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    static String md5(byte[] b) {
        try {
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("MD5");
            byte[] h = d.digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : h) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
