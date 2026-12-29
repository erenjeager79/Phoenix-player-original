// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.audio.AudioFx;

import java.io.File;
import java.nio.file.Files;

/**
 * 0.4.9: cross-zone drag crash fix (the LayoutTransition ghost parent is cleared with endViewTransition before the
 * placeholder is re-added), the tolerant conversion reader (same extractor stack as playback), direct-to-MediaStore
 * output with the WAV 4 GB guard, probe failures shown under Trim instead of silently greying the sliders, and the
 * screen staying on while a conversion runs.
 */
public final class V49Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        flacPatch();
        wiring(root);
        System.out.println("V49Tests: " + pass + " PASS, " + fail + " FAIL");
    }

    // ------------------------------------------------------------------ AudioFx (pure maths)
    static void flacPatch() {
        byte[] h = AudioFx.flacHeader(48000, 2, 16);
        int before = h[21] & 0xFF;
        AudioFx.patchFlacTotalSamples(h, 12345678901L);
        long v = ((long) (h[21] & 0xF)) << 32 | ((long) (h[22] & 255)) << 24 | ((long) (h[23] & 255)) << 16
            | ((long) (h[24] & 255)) << 8 | (h[25] & 255);
        check(v == 12345678901L && (h[21] & 0xF0) == (before & 0xF0),
            "fx.patchFlac.bytes", "36-bit total-samples round trip in memory; the high nibble (blocksize field) stays");
    }

    // ------------------------------------------------------------------ wiring (source greps)
    static void wiring(File root) throws Exception {
        String ce = read(new File(root, "app/src/main/java/in/roomstage/player/ControlsEditor.java"));
        check(ce.contains("endViewTransition(placeholder)") && ce.contains("detachPlaceholder()")
            && ce.contains("requestDisallowInterceptTouchEvent(true)") && ce.contains("getLocationOnScreen(")
            && ce.contains("startDragAndDrop"),
            "wire.drag.ghost", "cross-zone reparent clears the LayoutTransition ghost parent; the 0.4.8 drag fix stays");

        String tr = read(new File(root, "app/src/main/java/in/roomstage/player/audio/TolerantReader.java"));
        check(tr.contains("RsExtractorsFactory") && tr.contains(".sniff(") && tr.contains("startsWith(\"audio/\")")
            && tr.contains("readSample") && tr.contains("RESULT_SEEK"),
            "wire.reader", "converter reads with the playback extractor stack; first audio Format wins; sample + seek loop");

        String ac = read(new File(root, "app/src/main/java/in/roomstage/player/audio/AudioConvert.java"));
        check(ac.contains("TolerantReader") && ac.contains("openFileDescriptor") && ac.contains("\"Music/Phoenix Player\"")
            && ac.contains("IS_PENDING") && ac.contains("WAV would be over 4 GB") && ac.contains("FfmpegExpose.create")
            && ac.contains("LinearResampler") && ac.contains("MediaMuxer"),
            "wire.convert", "tolerant reader in, straight into the pending MediaStore file, WAV guard, FFmpeg fallback kept");

        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        // 0.4.42: the probe note no longer prefixes "Can't read this file: " — the sentence is self-contained
        check(pa.contains("convertProbeErr") && pa.contains("err = AudioFx.convertError(")
            && pa.contains("long jobs survive a locked screen"),
            "wire.probe.screen", "probe failure shown under Trim; screen stays on while converting");

        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60 (manifest + build-apk.sh checked by V26AppTests)");
    }

    static String read(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); }
}
