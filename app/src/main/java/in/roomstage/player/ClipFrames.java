// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;

/**
 * 0.4.28: on-device storage for the user's own animation ("My animation", style 26).
 *
 * <p>The imported video is <em>baked once</em> into a loop of PNG frames: 3 s at 30 fps at 192 px (90 frames).
 * After that the play button only ever draws bitmaps — no decoder, no GL surface, no per-frame allocation.
 *
 * <p>0.4.26 shipped 45 frames / 1.5 s / 224 px. That was too short to also be smooth, and 224 px was wasting RAM
 * that the extra frames needed. 90 × 192² × 4 ≈ 13 MB, which is the most this can cost without hurting old phones.
 *
 * <p>Frames live in {@code filesDir/clip/f000.png …}, the loop's summary in {@code meta.txt} and the full import
 * report in {@code diag.txt} (see "My animation… → Diagnostics").
 */
public final class ClipFrames {
    /** 90 frames = 3 s at 30 fps. */
    public static final int COUNT = 90;
    /** Longest side of a baked frame. */
    public static final int SIZE = 192;
    public static final float FPS = 30f;
    /** Loop length in seconds (COUNT / FPS). */
    public static final float DURATION_S = COUNT / FPS;

    /**
     * 0.4.30: how many imported clips can live in the play-button list. Each one is its own style —
     * "My animation 1" … "My animation 8" (styles 26…33) — so the user can keep a library of clips instead of
     * replacing a single slot, and pick between them like any other style.
     */
    public static final int SLOTS = 8;
    /** 0.4.32: frames decoded per import — 5 s at 30 fps, enough to find a cycle longer than the 3 s loop. */
    public static final int CAPTURE_MAX = 150;
    /** 0.4.32: default playback rate; a clip with a longer cycle stores its own rate so speed stays 1:1. */
    public static final float DEFAULT_FPS = 30f;

    private ClipFrames() { }

    /** Clip storage for one slot: {@code filesDir/clips/<slot>}. */
    public static File dir(Context c, int slot) {
        int k = slot < 0 ? 0 : (slot >= SLOTS ? SLOTS - 1 : slot);
        File root = new File(c.getFilesDir(), "clips");
        File d = new File(root, String.valueOf(k));
        if (k == 0) migrateLegacy(c, d);
        return d;
    }

    /** 0.4.30: the single clip folder of 0.4.26–0.4.29 becomes slot 1 — nobody has to re-import. */
    private static void migrateLegacy(Context c, File target) {
        File legacy = new File(c.getFilesDir(), "clip");
        if (!legacy.isDirectory() || target.isDirectory()) return;
        if (!target.mkdirs()) return;
        File[] all = legacy.listFiles();
        if (all == null) return;
        for (File f : all) {
            if (f.isFile()) //noinspection ResultOfMethodCallIgnored
                f.renameTo(new File(target, f.getName()));
        }
        //noinspection ResultOfMethodCallIgnored
        legacy.delete();
    }

    /** The style that plays slot {@code i} (26…33). */
    public static int styleOfSlot(int i) { return 26 + (i < 0 ? 0 : Math.min(i, SLOTS - 1)); }

    /** The slot a style plays ({@code -1} when the style is not an imported clip). */
    public static int slotOfStyle(int style) {
        int i = style - 26;
        return i >= 0 && i < SLOTS ? i : -1;
    }

    /** How many slots actually hold a clip. */
    public static int filled(Context c) {
        int n = 0;
        for (int i = 0; i < SLOTS; i++) if (count(c, i) > 0) n++;
        return n;
    }

    public static File dir(Context c) { return dir(c, 0); }

    public static File metaFile(Context c, int slot) { return new File(dir(c, slot), "meta.txt"); }

    public static File diagFile(Context c, int slot) { return new File(dir(c, slot), "diag.txt"); }

    public static File metaFile(Context c) { return metaFile(c, 0); }

    public static File diagFile(Context c) { return diagFile(c, 0); }

    public static boolean has(Context c, int slot) { return count(c, slot) > 0; }

    public static boolean has(Context c) { return has(c, 0); }

    /** How many frames are on disk (0 when nothing has been imported). */
    public static int count(Context c, int slot) {
        File d = dir(c, slot);
        if (!d.isDirectory()) return 0;
        int n = 0;
        while (n < COUNT && new File(d, name(n)).isFile()) n++;
        return n;
    }

    public static int count(Context c) { return count(c, 0); }

    public static String name(int i) { return String.format("f%03d.png", i); }

    /** A short human description for the menu ("90 frames · 192 px · background keyed · moving"). */
    public static String describe(Context c, int slot) {
        int n = count(c, slot);
        if (n == 0) return "empty — no clip imported";
        String meta = readMeta(c, slot);
        return meta.isEmpty() ? n + " frames" : meta;
    }

    public static String describe(Context c) { return describe(c, 0); }

    public static String readMeta(Context c, int slot) { return read(metaFile(c, slot)); }

    public static String readMeta(Context c) { return readMeta(c, 0); }

    /** The full import report behind "Diagnostics" — decode path, source properties, matte type, motion. */
    public static String readDiag(Context c, int slot) {
        String d = read(diagFile(c, slot));
        return d.isEmpty() ? describe(c, slot) : d;
    }

    public static String readDiag(Context c) { return readDiag(c, 0); }

    private static String read(File f) {
        if (!f.isFile()) return "";
        try {
            byte[] b = new byte[(int) Math.min(f.length(), 8192)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int got = in.read(b);
            in.close();
            return got <= 0 ? "" : new String(b, 0, got, "UTF-8").trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** Per-slot flags: loop mode and the video the clip came from (so it can be re-baked). */
    private static File flagsFile(Context c, int slot) { return new File(dir(c, slot), "flags.txt"); }

    public static boolean pingPong(Context c, int slot) {
        return read(flagsFile(c, slot)).contains("ping-pong");
    }

    public static void setPingPong(Context c, int slot, boolean on) {
        String src = readSource(c, slot);
        write(flagsFile(c, slot), (on ? "ping-pong\n" : "forward\n") + (src == null ? "" : "source: " + src + "\n"));
    }

    /** 0.4.32: the user's own name for the slot (falls back to the style name). */
    public static String readName(Context c, int slot) {
        String f = read(flagsFile(c, slot));
        for (String line : f.split("\n")) {
            if (line.startsWith("name: ")) {
                String n = line.substring(6).trim();
                if (!n.isEmpty()) return n;
            }
        }
        return "";
    }

    public static void writeName(Context c, int slot, String name) {
        String src = readSource(c, slot);
        write(flagsFile(c, slot), (pingPong(c, slot) ? "ping-pong\n" : "forward\n")
            + "fps: " + String.format(java.util.Locale.US, "%.3f", fps(c, slot)) + "\n"
            + (name == null || name.trim().isEmpty() ? "" : "name: " + name.trim().replace('\n', ' ') + "\n")
            + (src == null ? "" : "source: " + src + "\n"));
    }

    /** 0.4.32: this slot's playback rate. 30 fps for a 3 s loop; a longer cycle stores a slower rate so the
     *  clip still plays at its real speed (90 slots spread over the cycle's true length). */
    public static float fps(Context c, int slot) {
        String f = read(flagsFile(c, slot));
        for (String line : f.split("\n")) {
            if (line.startsWith("fps: ")) {
                try {
                    float v = Float.parseFloat(line.substring(5).trim());
                    if (v > 1f && v <= 60f) return v;
                } catch (Exception ignored) { }
            }
        }
        return DEFAULT_FPS;
    }

    public static void writeFps(Context c, int slot, float fps) {
        String src = readSource(c, slot);
        String name = readName(c, slot);
        write(flagsFile(c, slot), (pingPong(c, slot) ? "ping-pong\n" : "forward\n")
            + "fps: " + String.format(java.util.Locale.US, "%.3f", fps) + "\n"
            + (name.isEmpty() ? "" : "name: " + name + "\n")
            + (src == null ? "" : "source: " + src + "\n"));
    }

    /** 0.4.32: the hand-painted fix-up mask (192×192 PNG; white = keep, black = erase, grey = let the matte decide). */
    public static File maskFile(Context c, int slot) { return new File(dir(c, slot), "mask.png"); }

    public static boolean hasMask(Context c, int slot) { return maskFile(c, slot).isFile(); }

    public static void clearMask(Context c, int slot) {
        //noinspection ResultOfMethodCallIgnored
        maskFile(c, slot).delete();
    }

    /** Load the painted mask as alpha values (0 erase … 1 keep) plus a "painted" flag, or null when there is none. */
    public static float[] readMask(Context c, int slot) {
        android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeFile(maskFile(c, slot).getAbsolutePath());
        if (b == null) return null;
        int n = SIZE;
        float[] out = new float[n * n];
        for (int i = 0; i < n * n; i++) out[i] = -1f;          // -1 = not painted
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        b.recycle();
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int sx = Math.min(w - 1, x * w / n), sy = Math.min(h - 1, y * h / n);
                int r = (px[sy * w + sx] >> 16) & 0xFF;
                int g = (px[sy * w + sx] >> 8) & 0xFF;
                int bl = px[sy * w + sx] & 0xFF;
                int grey = (r * 77 + g * 151 + bl * 28) >> 8;
                out[y * n + x] = grey >= 200 ? 1f : grey <= 55 ? 0f : -1f;
            }
        }
        return out;
    }

    /** The document URI this slot was imported from (null when unknown). */
    public static String readSource(Context c, int slot) {
        String f = read(flagsFile(c, slot));
        int at = f.indexOf("source: ");
        if (at < 0) return null;
        int end = f.indexOf('\n', at);
        String u = end < 0 ? f.substring(at + 8) : f.substring(at + 8, end);
        u = u.trim();
        return u.isEmpty() ? null : u;
    }

    public static void setSource(Context c, int slot, String uri) {
        if (uri == null) return;
        write(flagsFile(c, slot), (pingPong(c, slot) ? "ping-pong\n" : "forward\n") + "source: " + uri + "\n");
    }

    public static void writeMeta(Context c, int slot, String text) { write(metaFile(c, slot), text); }

    public static void writeMeta(Context c, String text) { writeMeta(c, 0, text); }

    public static void writeDiag(Context c, int slot, String text) { write(diagFile(c, slot), text); }

    public static void writeDiag(Context c, String text) { writeDiag(c, 0, text); }

    private static void write(File f, String text) {
        if (f.getParentFile() != null && !f.getParentFile().isDirectory() && !f.getParentFile().mkdirs()) return;
        try {
            java.io.FileOutputStream o = new java.io.FileOutputStream(f);
            o.write(text.getBytes("UTF-8"));
            o.close();
        } catch (Exception ignored) { }
    }

    /** Delete the frame files but keep the folder (a fresh import overwrites in place). */
    public static void clearFiles(Context c) { clearFiles(c, 0); }

    public static void clearFiles(Context c, int slot) {
        File d = dir(c, slot);
        if (!d.isDirectory()) return;
        File[] all = d.listFiles();
        if (all == null) return;
        for (File f : all) {
            String n = f.getName();
            if (n.startsWith("f") && n.endsWith(".png")) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
    }

    /** Load every frame; returns an empty array if nothing is stored (or the read fails). */
    public static Bitmap[] load(Context c) { return load(c, 0); }

    public static Bitmap[] load(Context c, int slot) {
        int n = count(c, slot);
        if (n == 0) return new Bitmap[0];
        Bitmap[] out = new Bitmap[n];
        File d = dir(c, slot);
        int got = 0;
        for (int i = 0; i < n; i++) {
            Bitmap b = android.graphics.BitmapFactory.decodeFile(new File(d, name(i)).getAbsolutePath());
            if (b == null) break;
            out[got++] = b;
        }
        if (got == n) return out;
        Bitmap[] trim = new Bitmap[got];
        System.arraycopy(out, 0, trim, 0, got);
        return trim;
    }

    /** Remove the baked loop (and its folder) — used by "Remove clip". */
    public static void clear(Context c) { clear(c, 0); }

    public static void clear(Context c, int slot) {
        File d = dir(c, slot);
        File[] all = d.listFiles();
        if (all != null) for (File f : all) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        d.delete();
    }
}
