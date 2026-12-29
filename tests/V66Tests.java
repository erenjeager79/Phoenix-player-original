// SPDX-License-Identifier: Apache-2.0
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.zip.CRC32;

/**
 * 0.4.42 — the launcher artwork is the user's final emblem: a dark bronze medallion, a silver phoenix,
 * a <b>gold</b> play triangle inside a gold annulus on a black field. This test proves <em>which</em>
 * picture ships, by measuring it, because every artwork this project has had is a large PNG:
 *
 * <ul>
 *   <li><b>Gold.</b> The annulus and the triangle are the emblem's signature: measured 12.8% of the
 *       opaque pixels are gold. 0.4.41's flame phoenix measured well under 1%.</li>
 *   <li><b>Dark plate.</b> 23.2% of the disc is near-black — the shadowed bronze plate. The 0.4.41
 *       artwork had no near-black anywhere in its centre.</li>
 *   <li><b>It fits the window.</b> 0.4.42 shipped the disc at 119% of the 72 dp window a launcher really
 *       shows, so the gold ring was cropped on the phone. The disc is now 88% of that window — measured,
 *       not assumed, because that was the whole defect.</li>
 *   <li><b>No purple.</b> The old icon's play button was purple (5.3%); this one is gold, so a purple
 *       count above 1% means the wrong picture shipped.</li>
 * </ul>
 *
 * <p>The adaptive icon, the five legacy densities, the round variant and the version wiring are
 * re-checked here too, because a regression in any of them would be silent.</p>
 */
public class V66Tests {
    static int pass = 0, fail = 0;

    static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); } catch (Exception e) { return ""; }
    }

    static void check(boolean ok, String id, String prose) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + prose); }
        else { fail++; System.out.println("FAIL " + id + ": " + prose); }
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String res = "app/src/main/res/";
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String mf = read(new File(root, "app/src/main/AndroidManifest.xml"));

        /* ------------------------------------------------ version */
        /* the release number is written once per build; the test asserts the two files agree with each
           other, so a version bump can never leave the manifest behind */
        java.util.regex.Matcher vm = java.util.regex.Pattern
                .compile("VERSION = \"([0-9.]+)\"[\\s\\S]{0,80}?CODE = (\\d+)").matcher(bi);
        boolean agree = vm.find()
                && mf.contains("android:versionCode=\"" + vm.group(2) + "\"")
                && mf.contains("android:versionName=\"" + vm.group(1) + "\"");
        check(agree, "wire.version", "BuildInfo and the manifest carry the same version name and code");

        /* ------------------------------------------------ the artwork itself */
        File fg = new File(root, res + "drawable-nodpi/ic_launcher_fg.png");
        byte[] fgBytes = fg.isFile() ? Files.readAllBytes(fg.toPath()) : new byte[0];
        File sq = new File(root, res + "mipmap-xxxhdpi/ic_launcher.png");
        check(fg.isFile() && sq.isFile(), "icon.present", "adaptive foreground and legacy mipmaps both exist");

        long purple = 0, warm = 0, opaque = 0;
        int fgW = 0, fgH = 0;
        if (fgBytes.length > 24) {
            ByteBuffer p = ByteBuffer.wrap(fgBytes).order(ByteOrder.BIG_ENDIAN);
            fgW = p.getInt(16);
            fgH = p.getInt(20);
            // decode by hand: PNG filters keep it small and dependency-free
            PngDecoded d = PngDecoded.of(fgBytes);
            if (d != null) {
                for (int v : d.rgba) {
                    int r = (v >> 24) & 0xFF, g = (v >> 16) & 0xFF, b = (v >> 8) & 0xFF, al = v & 0xFF;
                    if (al < 200) continue;
                    opaque++;
                    if (b > 120 && r > 70 && r > g + 25 && b > g + 40) purple++;
                    if (r > 120 && r > b + 30 && r > g + 30) warm++;
                }
            }
        }
        double purplePct = opaque == 0 ? 0 : purple * 100.0 / opaque;
        double warmPct = opaque == 0 ? 0 : warm * 100.0 / opaque;

        check(fgW == 432 && fgH == 432 && fgBytes.length > 100_000,
                "icon.foreground", "one 432x432 RGBA foreground (" + (fgBytes.length / 1024) + " KB) carries the whole "
                        + "disc — the ring included, which is the point of the fit check below");

        long gold = 0;
        double goldPct = 0, darkPct = 0;
        if (fgBytes.length > 24) {
            PngDecoded d = PngDecoded.of(fgBytes);
            if (d != null) {
                long dark = 0;
                for (int v : d.rgba) {
                    int r = (v >> 24) & 0xFF, g = (v >> 16) & 0xFF, b = (v >> 8) & 0xFF, al = v & 0xFF;
                    if (al < 200) continue;
                    if (r > 110 && g > 70 && r > b + 25 && g > b + 10) gold++;
                    if (r < 40 && g < 40 && b < 40) dark++;
                }
                goldPct = opaque == 0 ? 0 : gold * 100.0 / opaque;
                darkPct = opaque == 0 ? 0 : dark * 100.0 / opaque;
            }
        }

        /* 0.4.43: the defect. A launcher crops the adaptive icon to its inner 72 dp of 108 dp and scales it
           up; anything wider than that window loses its edges on the phone, which is exactly what happened. */
        long opaqueBoxX0 = 0, opaqueBoxX1 = 0, opaqueBoxY0 = 0, opaqueBoxY1 = 0;
        if (fgBytes.length > 24) {
            PngDecoded d = PngDecoded.of(fgBytes);
            if (d != null) {
                int w = fgW, h = fgH;
                int x0 = w, x1 = -1, y0 = h, y1 = -1;
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        if (((d.rgba[y * w + x]) & 0xFF) < 200) continue;
                        if (x < x0) x0 = x;
                        if (x > x1) x1 = x;
                        if (y < y0) y0 = y;
                        if (y > y1) y1 = y;
                    }
                }
                opaqueBoxX0 = x0;
                opaqueBoxX1 = x1;
                opaqueBoxY0 = y0;
                opaqueBoxY1 = y1;
            }
        }
        float disc = Math.max(opaqueBoxX1 - opaqueBoxX0, opaqueBoxY1 - opaqueBoxY0) + 1;
        float window = fgW * 72f / 108f;
        float fill = window <= 0 ? 0 : disc * 100f / window;
        check(fill > 80f && fill <= 100f,
                "icon.fits.window", String.format("the disc is %.0f px = %.0f%% of the 72 dp window a launcher "
                        + "shows (0.4.42 shipped 119%%, so the gold ring was cut off on the phone)", disc, fill));

        check(goldPct > 6.0,
                "icon.emblem.gold", String.format("%.1f%% of the foreground is gold — the annulus and the play "
                        + "triangle of the medallion (0.4.41's flame phoenix was under 1%%)", goldPct));

        check(darkPct > 18.0,
                "icon.emblem.plate", String.format("%.1f%% of the disc is near-black: the shadowed bronze plate, which "
                        + "is what makes the metal read as struck rather than painted", darkPct));

        check(purplePct < 1.0,
                "icon.emblem.no.purple", String.format("%.1f%% purple — the play button is gold now; anything above "
                        + "1%% means the superseded crystal/phoenix icon shipped again", purplePct));

        check(warmPct > 1.0,
                "icon.emblem.warm", String.format("%.1f%% warm pixels: the bronze rim and the lit feathers are warm, "
                        + "so the picture is not a grey coin", warmPct));

        String adaptive = read(new File(root, res + "mipmap-anydpi-v26/ic_launcher.xml"));
        String adaptiveRound = read(new File(root, res + "mipmap-anydpi-v26/ic_launcher_round.xml"));
        check(adaptive.contains("@drawable/ic_launcher_fg") && adaptiveRound.contains("@drawable/ic_launcher_fg")
                        && adaptive.contains("@drawable/ic_bg"),
                "icon.adaptive", "both adaptive icons point at the one foreground over the black background");

        String[] dens = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] px = {48, 72, 96, 144, 192};
        boolean legacyOk = true, roundOk = true;
        StringBuilder sizes = new StringBuilder();
        for (int i = 0; i < dens.length; i++) {
            File f = new File(root, res + "mipmap-" + dens[i] + "/ic_launcher.png");
            File r = new File(root, res + "mipmap-" + dens[i] + "/ic_launcher_round.png");
            legacyOk &= f.isFile() && f.length() > 2_000;
            roundOk &= r.isFile() && r.length() > 2_000;
            if (f.isFile()) {
                byte[] s = Files.readAllBytes(f.toPath());
                int w = s.length > 24 ? ByteBuffer.wrap(s).order(ByteOrder.BIG_ENDIAN).getInt(16) : 0;
                legacyOk &= w == px[i];
            }
            sizes.append(dens[i]).append(' ').append(px[i]).append("px ");
        }
        check(legacyOk, "icon.legacy", "square mipmaps: " + sizes.toString().trim());
        check(roundOk, "icon.round", "and a round variant in every density, so a circular mask never shows a square edge");

        System.out.println();
        System.out.println("V66Tests: " + pass + " PASS / " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    /** Straightforward PNG decode for our own 8-bit RGB/RGBA files. */
    static final class PngDecoded {
        int[] rgba;

        static PngDecoded of(byte[] b) {
            try {
                int at = 8, w = 0, h = 0, depth = 0, color = 0;
                java.io.ByteArrayOutputStream idat = new java.io.ByteArrayOutputStream();
                while (at + 8 <= b.length) {
                    int len = ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF);
                    String type = "" + (char) b[at + 4] + (char) b[at + 5] + (char) b[at + 6] + (char) b[at + 7];
                    int d0 = at + 8;
                    if (type.equals("IHDR")) {
                        w = ByteBuffer.wrap(b, d0, 13).order(ByteOrder.BIG_ENDIAN).getInt();
                        h = ByteBuffer.wrap(b, d0 + 4, 9).order(ByteOrder.BIG_ENDIAN).getInt();
                        depth = b[d0 + 8] & 0xFF;
                        color = b[d0 + 9] & 0xFF;
                    } else if (type.equals("IDAT")) {
                        idat.write(b, d0, len);
                    } else if (type.equals("IEND")) break;
                    at = d0 + len + 4;
                }
                if (depth != 8 || (color != 2 && color != 6)) return null;
                int ch = color == 6 ? 4 : 3, stride = w * ch;
                byte[] raw = idat.toByteArray();
                byte[] flat = new byte[h * (stride + 1)];   // +1 per row: the PNG filter byte
                java.util.zip.Inflater inf = new java.util.zip.Inflater();
                inf.setInput(raw);
                int got = 0;
                while (got < flat.length) {
                    int n = inf.inflate(flat, got, flat.length - got);
                    if (n == 0) break;
                    got += n;
                }
                PngDecoded out = new PngDecoded();
                out.rgba = new int[w * h];
                byte[] cur = new byte[stride], prev = new byte[stride];
                int p = 0;
                for (int y = 0; y < h; y++) {
                    int filter = flat[p++] & 0xFF;
                    System.arraycopy(flat, p, cur, 0, stride);
                    p += stride;
                    for (int x = 0; x < stride; x++) {
                        int a0 = x >= ch ? cur[x - ch] & 0xFF : 0;
                        int b0 = prev[x] & 0xFF;
                        int c0 = x >= ch ? prev[x - ch] & 0xFF : 0;
                        int v = cur[x] & 0xFF;
                        if (filter == 1) v += a0;
                        else if (filter == 2) v += b0;
                        else if (filter == 3) v += (a0 + b0) >>> 1;
                        else if (filter == 4) {
                            int pp = a0 + b0 - c0;
                            int pa = Math.abs(pp - a0), pb = Math.abs(pp - b0), pc = Math.abs(pp - c0);
                            v += (pa <= pb && pa <= pc) ? a0 : (pb <= pc ? b0 : c0);
                        }
                        cur[x] = (byte) v;
                    }
                    for (int x = 0; x < w; x++) {
                        int i = x * ch;
                        int r = cur[i] & 0xFF, g = cur[i + 1] & 0xFF, bl = cur[i + 2] & 0xFF;
                        int al = ch == 4 ? cur[i + 3] & 0xFF : 255;
                        out.rgba[y * w + x] = (r << 24) | (g << 16) | (bl << 8) | al;
                    }
                    System.arraycopy(cur, 0, prev, 0, stride);
                }
                return out;
            } catch (Throwable t) {
                return null;
            }
        }
    }
}
