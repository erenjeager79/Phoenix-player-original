// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.OrbTheme;
import in.roomstage.player.WaterOrb;
import in.roomstage.player.audio.AudioFx;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * 0.4.8: water-orb theme (OrbTheme encode/decode/presets), video→audio converter pure maths (WAV header, fade/gain/
 * normalise, trim window, resample, rate ladder, copy-merge, names, history), and source wiring for the five goals
 * (orb dialog entries, the Customise-controls drag fix, icon opacity, converter UI, FFmpeg decode fallback).
 */
public final class V48Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        orbTheme();
        audioFx();
        wiring(root);
        System.out.println("V48Tests: " + pass + " PASS, " + fail + " FAIL");
    }

    // ------------------------------------------------------------------ OrbTheme
    static void orbTheme() {
        OrbTheme d = OrbTheme.decode(null);
        check(d != null && Arrays.equals(d.bands, OrbTheme.DEFAULT_BANDS) && d.iconAlpha == 70 && d.turnSeconds == 6f,
            "orb.decode.null", "null / damaged codes give the reference look (icon 70 %, 6 s/turn)");
        check(!OrbTheme.isCode("v1|nope") && OrbTheme.isCode("OB1|x") && OrbTheme.decode("OB1|short").bands != null
            && Arrays.equals(OrbTheme.decode("OB1|short").bands, OrbTheme.DEFAULT_BANDS),
            "orb.isCode", "only OB1| codes count; too-short codes fall back to defaults");

        OrbTheme t = new OrbTheme();
        t.name = "My Orb";
        t.bands[0] = 0xFF112233;
        t.bands[7] = 0xFF445566;
        t.stripe = 0xFFAABBCC;
        t.foam = 0xFFDDEEFF;
        t.glow = 0xFF123456;
        t.turnSeconds = 9.5f;
        t.ripple = 80;
        t.glowStrength = 30;
        t.waterOpacity = 60;
        t.iconAlpha = 45;
        t.caustics = false;
        t.bubbles = false;
        t.tail = false;
        OrbTheme r = OrbTheme.decode(t.encode());
        boolean same = "My Orb".equals(r.name) && r.bands[0] == 0xFF112233 && r.bands[7] == 0xFF445566
            && r.stripe == 0xFFAABBCC && r.foam == 0xFFDDEEFF && r.glow == 0xFF123456
            && Math.abs(r.turnSeconds - 9.5f) < .01f && r.ripple == 80 && r.glowStrength == 30
            && r.waterOpacity == 60 && r.iconAlpha == 45
            && !r.caustics && !r.bubbles && r.wobble && r.tapRipples && r.foamShimmer && !r.tail;
        check(same, "orb.roundtrip", "encode → decode keeps colours, sliders (tenths) and all six toggles");

        String clamped = "OB1||ffffffff|ffffffff|ffffffff|ffffffff|ffffffff|ffffffff|ffffffff|ffffffff"
            + "|ffffff|ffffff|ffffff|f=999,500,-7,10,500|t=43";
        OrbTheme c = OrbTheme.decode(clamped);
        check(c.turnSeconds == 15f && c.ripple == 100 && c.glowStrength == 0 && c.waterOpacity == 40 && c.iconAlpha == 100
            && c.caustics && c.bubbles && !c.wobble && c.tapRipples && !c.foamShimmer && c.tail,
            "orb.clamp", "out-of-range sliders clamp to 3–15 s / 0–100 / 40–100 / 20–100; flags 43 = caustics+bubbles+tap+tail");

        check(OrbTheme.PRESETS.length == 6 && "Aqua (reference)".equals(OrbTheme.PRESETS[0].name)
            && Arrays.equals(OrbTheme.PRESETS[0].bands, WaterOrb.PALETTE)
            && OrbTheme.presetNamed("Emerald") != null && OrbTheme.presetNamed("Nope") == null,
            "orb.presets", "6 presets, Aqua = the 0.4.7 reference palette (WaterOrb.PALETTE)");
        check(OrbTheme.SLOT_NAMES.length == 11 && OrbTheme.SLOT_NAMES[8].contains("stripe")
            && OrbTheme.SLOT_NAMES[10].contains("Glow"), "orb.slots", "11 named slots (8 bands + stripe + foam + glow)");
        OrbTheme s = new OrbTheme();
        s.slot(9, 0xFF010203);
        check(s.slot(9) == 0xFF010203 && s.slot(0) == OrbTheme.DEFAULT_BANDS[0], "orb.slot", "slot(i, c) writes foam, slot(0) reads band 1");
    }

    // ------------------------------------------------------------------ AudioFx
    static void audioFx() throws Exception {
        byte[] h = AudioFx.wavHeader(1000, 48000, 2, 16);
        boolean ok = h.length == 44 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
            && le(h, 4) == 1036 && h[8] == 'W' && h[12] == 'f' && le(h, 16) == 16 && leS(h, 20) == 1
            && leS(h, 22) == 2 && le(h, 24) == 48000 && le(h, 28) == 192000 && leS(h, 32) == 4 && leS(h, 34) == 16
            && h[36] == 'd' && le(h, 40) == 1000;
        check(ok, "fx.wavHeader", "44-byte canonical header: RIFF/1036, PCM 16, 48 kHz stereo, byteRate 192000");
        File w = File.createTempFile("v48", ".wav");
        Files.write(w.toPath(), h);
        AudioFx.patchWavSizes(w, 2048);
        byte[] p = Files.readAllBytes(w.toPath());
        check(le(p, 4) == 2084 && le(p, 40) == 2048, "fx.patchWavSizes", "RIFF size = 36+data, data size patched in place");
        w.delete();

        check(AudioFx.fadeGain(0, 10, 2, 3) == 0 && Math.abs(AudioFx.fadeGain(1, 10, 2, 3) - .5) < 1e-9
            && AudioFx.fadeGain(5, 10, 2, 3) == 1 && AudioFx.fadeGain(9, 10, 2, 3) - 1.0 / 3 < 1e-9
            && AudioFx.fadeGain(10, 10, 2, 3) == 0 && AudioFx.fadeGain(4, 10, 0, 0) == 1,
            "fx.fadeGain", "linear fade in/out, exact 0 at both edges, 1 with fades off");

        short[] g = {1000, -1000, 32767, -32768};
        AudioFx.applyGain(g, 0, 4, 1);
        check(g[0] == 1000 && g[3] == -32768, "fx.applyGain.identity", "gain 1 leaves the buffer untouched");
        short[] g2 = {20000, -20000};
        AudioFx.applyGain(g2, 0, 2, 4);
        check(g2[0] == 32767 && g2[1] == -32768, "fx.applyGain.clip", "×4 clips at the int16 rails instead of wrapping");
        check(Math.abs(AudioFx.normaliseGain(0.8912509) - 1) < 1e-6 && AudioFx.normaliseGain(0) == 1
            && AudioFx.normaliseGain(0.1) == 8 && AudioFx.normaliseGain(0.001) == 8,
            "fx.normaliseGain", "−1 dBFS target (0.8912509), silence → 1, quiet files capped at ×8");

        check(AudioFx.sampleIndex(1_000_000, 48000) == 48000 && AudioFx.sampleIndex(500_000, 44100) == 22050
            && AudioFx.sampleIndex(-5, 48000) == 0, "fx.sampleIndex", "µs → frame at the source rate, never negative");

        long[] w1 = AudioFx.trimWindow(100, 50, 120, 140);   // chunk 100..150, window 120..140
        long[] w2 = AudioFx.trimWindow(100, 50, 145, 999);   // tail overlap
        long[] w3 = AudioFx.trimWindow(100, 50, 0, 100);     // ends exactly at the chunk start
        check(w1[0] == 20 && w1[1] == 20 && w2[0] == 45 && w2[1] == 5 && w3[1] == 0,
            "fx.trimWindow", "skip/take across chunk boundaries; disjoint → take 0");

        short[] st = {100, 200, 300, 400};
        check(AudioFx.remap(st, 2, 2, 2) == st, "fx.remap.identity", "same channel count returns the same array");
        short[] m = AudioFx.remap(new short[]{100, 200, 300, 400}, 2, 2, 1);
        check(m.length == 2 && m[0] == 150 && m[1] == 350, "fx.remap.stereo→mono", "per-frame average");
        short[] d = AudioFx.remap(new short[]{7}, 1, 1, 2);
        check(d.length == 2 && d[0] == 7 && d[1] == 7, "fx.remap.mono→stereo", "duplicated");
        short[] s6 = new short[6];
        Arrays.fill(s6, (short) 1000);
        short[] s2 = AudioFx.remap(s6, 1, 6, 2);
        int expL = 1000 + 707 + 500 + 707; // FL + 0.707·FC + 0.5·LFE + 0.707·BL (chFrom=6 has no 7th channel)
        check(s2.length == 2 && Math.abs(s2[0] - expL) <= 2 && s2[0] == s2[1],
            "fx.remap.5.1→stereo", "ITU downmix L+0.707·C+0.5·LFE+0.707·surrounds, mirrored to R");
        short[] hot = new short[8];
        Arrays.fill(hot, (short) 30000);
        short[] hs = AudioFx.remap(hot, 1, 4, 2);
        check(hs[0] == 32767 && hs[1] == 32767,
            "fx.remap.clip", "overshooting downmix scales both channels together to the rail, no wrap");

        AudioFx.LinearResampler id = new AudioFx.LinearResampler(2, 48000, 48000);
        short[] src = new short[200];
        for (int i = 0; i < src.length; i++) src[i] = (short) i;
        check(id.identity() && Arrays.equals(id.process(src, 100), Arrays.copyOf(src, 200)) && id.flush().length == 0,
            "fx.resample.identity", "same rate passes samples through, flush is empty");
        AudioFx.LinearResampler down = new AudioFx.LinearResampler(1, 48000, 24000);
        int n = down.process(src, 100).length + down.flush().length;
        AudioFx.LinearResampler down2 = new AudioFx.LinearResampler(1, 48000, 24000);
        int n2 = down2.process(src, 60).length + down2.process(Arrays.copyOfRange(src, 60, 100), 40).length + down2.flush().length;
        check(n == 50 && n2 == 50, "fx.resample.down", "48k→24k: 100 in → 50 out, chunked equals one-shot");
        AudioFx.LinearResampler up = new AudioFx.LinearResampler(1, 24000, 48000);
        int u = up.process(src, 50).length + up.flush().length;
        check(u == 100, "fx.resample.up", "24k→48k: 50 in → 100 out (2×; flush holds the tail frame)");

        check(AudioFx.targetRate(AudioFx.FMT_AAC, 44100) == 44100 && AudioFx.targetRate(AudioFx.FMT_AAC, 96000) == 96000
            && AudioFx.targetRate(AudioFx.FMT_AAC, 192000) == 48000 && AudioFx.targetRate(AudioFx.FMT_OPUS, 44100) == 48000
            && AudioFx.targetRate(AudioFx.FMT_OPUS, 24000) == 24000 && AudioFx.targetRate(AudioFx.FMT_MP3, 8000) == 8000
            && AudioFx.targetRate(AudioFx.FMT_WAV, 192000) == 192000,
            "fx.targetRate", "AAC/MP3 keep table rates (192k → 48k), Opus snaps to 8/12/16/24/48k, WAV keeps everything");
        check(AudioFx.rateOk(AudioFx.FMT_OPUS, 48000) && !AudioFx.rateOk(AudioFx.FMT_OPUS, 44100)
            && AudioFx.rateOk(AudioFx.FMT_AAC, 44100) && AudioFx.rateOk(AudioFx.FMT_MP3, 32000),
            "fx.rateOk", "Opus {8,12,16,24,48}k only; AAC 7350–96k; MP3 8k–48k");

        String[] mimes = {"audio/mp4a-latm", "audio/mp4a-latm"};
        int[] rates = {48000, 48000}, chs = {2, 2};
        check(AudioFx.copyMergeable(mimes, rates, chs, new String[]{"aa", "aa"})
            && !AudioFx.copyMergeable(new String[]{"audio/mp4a-latm", "audio/ac3"}, rates, chs, new String[]{"a", "a"})
            && !AudioFx.copyMergeable(mimes, new int[]{48000, 44100}, chs, new String[]{"a", "a"})
            && !AudioFx.copyMergeable(mimes, rates, new int[]{2, 6}, new String[]{"a", "a"})
            && !AudioFx.copyMergeable(mimes, rates, chs, new String[]{"a", "b"}),
            "fx.copyMergeable", "identical mime+rate+channels+csd only (merge gate for the copy path)");

        check(AudioFx.sanitiseName("My/Video: 1080p.mkv").equals("My Video 1080p")
            && AudioFx.sanitiseName(null).equals("audio") && AudioFx.sanitiseName("  ").equals("audio")
            && AudioFx.sanitiseName("a.b").equals("a") && AudioFx.sanitiseName("long.tar.gz").equals("long.tar"),
            "fx.sanitiseName", "illegal → space, short extension stripped once, empty → audio");
        String big = new String(new char[200]).replace('\0', 'x');
        check(AudioFx.sanitiseName(big).length() <= 120, "fx.sanitiseName.cap", "names capped at 120 chars");

        check(AudioFx.progressFrac(0, 100) == 0 && AudioFx.progressFrac(50, 100) == .5
            && AudioFx.progressFrac(150, 100) == 1 && AudioFx.progressFrac(10, 0) == 0 && AudioFx.progressFrac(-5, 100) == 0,
            "fx.progressFrac", "clamped to 0..1, empty total → 0");

        String h1 = AudioFx.histAppend(null, "a|b", "content://x/1", 10);
        String h2 = AudioFx.histAppend(h1, "c", "content://x/2", 10);
        String h3 = AudioFx.histAppend(h2, "dup", "content://x/2", 10); // same uri → replaces
        String[] names = AudioFx.histNames(h3), uris = AudioFx.histUris(h3);
        check(names.length == 2 && "dup".equals(names[0]) && "a/b".equals(names[1])
            && uris.length == 2 && "content://x/2".equals(uris[0]),
            "fx.history", "newest first, '|' sanitised to '/', duplicate uri replaced, round trip holds");
        String[] many = {null, "", "x"};
        check(AudioFx.histNames(many[0]).length == 0 && AudioFx.histNames(many[1]).length == 0,
            "fx.history.empty", "null / empty history → no rows, no exception");

        check(AudioFx.FMT_NAMES.length == 6 && AudioFx.FMT_EXT.length == 6 && AudioFx.FMT_ENCODER.length == 6
            && AudioFx.extFor(AudioFx.FMT_COPY).equals("m4a") && AudioFx.extFor(AudioFx.FMT_OPUS).equals("webm")
            && AudioFx.mimeFor(AudioFx.FMT_WAV).equals("audio/wav"),
            "fx.formats", "six-rung ladder, extensions/MIMEs per format");
    }

    static int le(byte[] b, int o) {
        return (b[o] & 255) | (b[o + 1] & 255) << 8 | (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 24;
    }

    static int leS(byte[] b, int o) { return (b[o] & 255) | (b[o + 1] & 255) << 8; }

    // ------------------------------------------------------------------ wiring (source greps)
    static void wiring(File root) throws Exception {
        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        check(pa.contains("OrbTheme.decode(prefs.str(\"orbTheme\"))") && pa.contains("orbDialog();")
            && pa.contains("\"Water orb (colours & effects)\""),
            "wire.orb.entries", "orb theme loaded at startup; the water-orb style and the Look panel open the dialog "
                + "(0.4.20: animated styles route their long press to the animation settings instead)");
        check(pa.contains("showLive(\"Water orb\", l)") && pa.contains("applyOrbTheme")
            && pa.contains("OrbTheme.PRESETS") && pa.contains("Copy code") && pa.contains("Paste code"),
            "wire.orb.dialog", "live preview, presets, colour slots, sliders, Reset/Copy/Paste like Interface colours");
        check(pa.contains("\"Convert video to audio…\"") && pa.contains("convertDialog()") && pa.contains("REQ_CONVERT")
            && pa.contains("EXTRA_ALLOW_MULTIPLE") && pa.contains("startConversion") && pa.contains("histAppend")
            && pa.contains("AudioConvert.probe") && pa.contains("\"convertHistory\""),
            "wire.convert", "File-section entry, multi-pick, background probe, progress+cancel, history");
        String ce = read(new File(root, "app/src/main/java/in/roomstage/player/ControlsEditor.java"));
        check(ce.contains("requestDisallowInterceptTouchEvent(true)") && ce.contains("getLocationOnScreen(")
            && ce.contains("startDragAndDrop"),
            "wire.dragfix", "DOWN pins the parent intercept chain; DRAG_LOCATION computes on-screen x; startDragAndDrop retained");
        String wv = read(new File(root, "app/src/main/java/in/roomstage/player/WaterOrbView.java"));
        check(wv.contains("themeChanged()") && wv.contains("OrbTheme.current.iconAlpha") && wv.contains("applyIconStyle()"),
            "wire.orbview", "theme rebuild hook + icon opacity from OrbTheme (0.4.8 goal 3)");
        String gl = read(new File(root, "app/src/main/java/in/roomstage/player/GlassUi.java"));
        check(gl.contains("((IconDrawable) d).getAlpha()") && gl.contains("paint.setAlpha(alpha)"),
            "wire.iconalpha", "icon alpha copied by setIcon and re-applied after setColor");
        String ac = read(new File(root, "app/src/main/java/in/roomstage/player/audio/AudioConvert.java"));
        check(ac.contains("\"Music/Phoenix Player\"") && ac.contains("IS_PENDING") && ac.contains("FfmpegExpose.create")
            && ac.contains("MediaMuxer") && ac.contains("LinearResampler"),
            "wire.engine", "MediaStore IS_PENDING output, muxer copy/encode paths, FFmpeg decode fallback, resampler");
        String fe = read(new File(root, "app/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegExpose.java"));
        check(fe.contains("package androidx.media3.decoder.ffmpeg") && fe.contains("FfmpegAudioDecoder"),
            "wire.ffmpeg.expose", "package shim exposes the package-private decoder used when the phone has none");
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60 (manifest + build-apk.sh checked by V26AppTests)");
    }

    static String read(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); }
}
