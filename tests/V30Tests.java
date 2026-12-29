import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;
import in.roomstage.player.DvCompat;
import in.roomstage.player.DvConvert;
import in.roomstage.player.DvRpu;
import in.roomstage.player.VideoProbe;
import in.roomstage.player.audio.PlayerRenderersFactory;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 0.3.0 "Phoenix Player" host tests, part 1: Dolby Vision profile 7 -> 8.1.
 * References: dovi_tool's own test vectors (assets/tests of github.com/quietvoid/dovi_tool) and output of the dovi_tool 2.3.4
 * binary ("-m 2 convert --discard", "-m 2 extract-rpu") on a synthetic dual-layer stream (x265 BL + EL, dovi_tool inject-rpu + mux).
 * Usage: V30Tests TESTS_DIR
 */
public class V30Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    static String md5(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("MD5").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0]);
        dirStatic = dir;
        rpuVectors(dir);
        rpuStream(dir);
        transform(dir);
        offsets();
        formats(dir);
        extractors(dir);
        l5(dir);
        uiRules(dir.getAbsoluteFile().getParentFile());
        System.out.println("V30Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ 7. 0.3.1: Dolby Vision L5 letterbox offsets that do not fit the picture
    static void l5(File dir) throws Exception {
        boolean rule = DvRpu.l5Wrong(0, 0, 276, 277, 1920, 804) && DvRpu.l5Wrong(0, 0, 138, 138, 1920, 804) && DvRpu.l5Wrong(0, 0, 276, 277, 3840, 1608)
            && DvRpu.l5Wrong(0, 0, 276, 277, 1920, 1080) && DvRpu.l5Wrong(0, 0, 276, 277, 640, 360) && DvRpu.l5Wrong(0, 0, 70, 70, 3840, 2020)
            && !DvRpu.l5Wrong(0, 0, 276, 277, 3840, 2160) && !DvRpu.l5Wrong(0, 0, 138, 138, 1920, 1080) && !DvRpu.l5Wrong(0, 0, 0, 0, 1920, 804)
            && !DvRpu.l5Wrong(240, 240, 0, 0, 1920, 1080) && !DvRpu.l5Wrong(0, 0, 192, 192, 1920, 1080) && !DvRpu.l5Wrong(0, 0, 276, 277, 0, 0)
            && DvRpu.l5Wrong(960, 0, 0, 0, 1920, 1080);
        check(rule, "L5.rule", "wrong: UHD disc offsets 276/277 on 1920x804, 3840x1608, 1920x1080, 640x360; 1080p offsets on 1920x804; any top/bottom bars on a picture "
            + "cropped wider than 1.86:1; bars >= half the picture. Kept: 276/277 on 3840x2160, 138/138 or 192/192 (2.76:1) on 1920x1080, 4:3 pillarbox, no bars, size unknown");

        // RPU level, against dovi_tool 2.3.4 `editor` {"active_area":{"crop":true}} (= --crop)
        // the 13 RPUs of dovi_tool's test stream: L5 276/277 (x5), 42/42, 280/280, all-zero (x3), no L5 block (x3)
        List<byte[]> in = rpuFile(read(dir, "rpu/ref81.bin")), ref = rpuFile(read(dir, "rpu/ref81_crop.bin"));
        int same = 0, zero = 0, none = 0, kept = 0, uhd276 = 0;
        for (int i = 0; i < Math.min(in.size(), ref.size()); i++) {
            byte[] o = in.get(i);
            DvRpu.Info info = new DvRpu.Info();
            byte[] c = DvRpu.fixL5Payload(unesc(o, 0, o.length), DvRpu.L5_AUTO, 1920, 804, info);
            boolean nonZero = info.l5Present && (info.l5[0] | info.l5[1] | info.l5[2] | info.l5[3]) != 0;
            if (nonZero && c != null && info.l5Fixed && Arrays.equals(DvRpu.escape(c), ref.get(i))) same++;
            if (info.l5Present && !nonZero && c == null && Arrays.equals(o, ref.get(i))) zero++; // already "no bars": dovi_tool also leaves it
            if (!info.l5Present && c == null) none++; // no L5 = no bars; dovi_tool --crop adds an all-zero block, we leave the RPU as it is
            if (info.l5Present && info.l5[2] == 276 && info.l5[3] == 277) uhd276++;
            DvRpu.Info k = new DvRpu.Info();
            if (DvRpu.fixL5Payload(unesc(o, 0, o.length), DvRpu.L5_AUTO, 3840, 2160, k) == null && !k.l5Fixed
                && DvRpu.fixL5Payload(unesc(o, 0, o.length), DvRpu.L5_KEEP, 1920, 804, null) == null) kept++;
        }
        check(in.size() == 13 && ref.size() == 13 && same == 7 && zero == 3 && none == 3 && uhd276 == 5 && kept == 13, "L5.vs-dovi_tool",
            same + "/7 RPUs with bars (5x the UHD disc's top 276 / bottom 277, 42/42, 280/280) on a 1920x804 picture == dovi_tool --crop byte for byte (CRC, escaping); "
            + zero + " all-zero L5 and " + none + " without L5 left as they are; " + kept + "/13 untouched for 3840x2160 and with the option off");

        // access units: 7 -> 8.1 + crop == dovi_tool -m 2 --crop convert --discard (640x360 fixture: 553 bar rows cannot fit)
        byte[] p7 = read(dir, "rpu/p7.hevc");
        DvConvert.Stats st = new DvConvert.Stats();
        byte[] both = DvConvert.transform(p7, 0, p7.length, st, true, DvRpu.L5_AUTO, 640, 360);
        byte[] uhd = DvConvert.transform(p7, 0, p7.length, null, true, DvRpu.L5_AUTO, 3840, 2160);
        check(both != null && sameCrop(nals(both), nals(read(dir, "rpu/p81crop_ref.hevc")), nals(read(dir, "rpu/p81_ref.hevc"))) && st.l5Fixed == 6 && st.converted == 13
                && uhd != null && sameNals(nals(uhd), nals(read(dir, "rpu/p81_ref.hevc"))), "L5.p7-to-81",
            "profile 7 -> 8.1 with the fix == dovi_tool \"-m 2 --crop convert --discard\" (640x360: the 6 RPUs with impossible bars zeroed; 42/42, all-zero and missing L5 as plain -m 2); for a 3840x2160 picture == plain \"-m 2\" (offsets kept)");

        // L5 only (profile 8): just the RPU bits change; nothing changes when the offsets fit
        byte[] p81 = read(dir, "rpu/p81_ref.hevc");
        DvConvert.Stats s8 = new DvConvert.Stats();
        byte[] fixed = DvConvert.transform(p81, 0, p81.length, s8, false, DvRpu.L5_AUTO, 640, 360);
        List<byte[]> fn = fixed == null ? new ArrayList<>() : nals(fixed), rn = nals(p81), cn = nals(read(dir, "rpu/p81crop_ref.hevc"));
        boolean onlyRpu = fn.size() == rn.size();
        for (int i = 0; onlyRpu && i < fn.size(); i++) if (type(rn.get(i)) != 62 && !Arrays.equals(fn.get(i), rn.get(i))) onlyRpu = false;
        check(fixed != null && sameCrop(fn, cn, rn) && onlyRpu && s8.l5Fixed == 6 && s8.l5Top == 276 && s8.l5Bottom == 277
                && DvConvert.transform(p81, 0, p81.length, null, false, DvRpu.L5_AUTO, 3840, 2160) == null
                && DvConvert.transform(p81, 0, p81.length, null, false, DvRpu.L5_KEEP, 640, 360) == null, "L5.p8-only",
            "profile 8.1 stream: == dovi_tool \"--crop convert\", only the 6 RPUs with impossible bars change (picture NAL units byte-identical); offsets that fit or option off -> null (bytes untouched)");

        // which tracks are looked at
        DvCompat.fixL5 = true;
        Format dv804 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.03").setWidth(1920).setHeight(804).build();
        Format dv2160 = dv804.buildUpon().setWidth(3840).setHeight(2160).build(), dv1608 = dv804.buildUpon().setWidth(3840).setHeight(1608).build();
        Format hevc = dv804.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs("hvc1.2.4.L120").build();
        boolean sel = DvConvert.wantsL5(dv804) && DvConvert.wantsL5(dv1608) && DvConvert.wantsL5(dv804.buildUpon().setWidth(1920).setHeight(1080).build())
            && !DvConvert.wantsL5(dv2160) && !DvConvert.wantsL5(hevc) && !DvConvert.wantsL5(dv804.buildUpon().setWidth(-1).setHeight(-1).build());
        DvCompat.fixL5 = false;
        sel &= !DvConvert.wantsL5(dv804);
        DvCompat.fixL5 = true;
        check(sel, "L5.tracks", "checked: Dolby Vision tracks for the DV decoder up to 1200 rows or cropped wider than 1.86:1; not: full-height UHD (3840x2160), "
            + "HEVC / base-layer tracks, unknown size, option off");

        // end to end: real MatroskaExtractor + probe (P8 found in the stream, MKV made by ffmpeg from dovi_tool's 8.1 output)
        int pad6 = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256, 512});
        DvCompat.deviceDvProfiles = pad6; DvCompat.deviceCanP7 = false; DvCompat.enabled = true; DvCompat.fallbackActive = false;
        DvCompat.convert81 = true; DvCompat.rpuDetect = true; DvCompat.deviceDvMaxLevel = new int[11];
        byte[] mkv = read(dir, "rpu/p81.mkv");
        M2tsTests.Track raw = video(run(mkv, false, false));
        VideoProbe.reset();
        M2tsTests.Track w = video(run(mkv, false, true));
        DvConvert.Stats es = DvConvert.stats;
        String note = DvCompat.describe(w.last);
        boolean e2e = MimeTypes.VIDEO_DOLBY_VISION.equals(w.last.sampleMimeType) && w.last.codecs != null && w.last.codecs.startsWith("dvhe.08.")
            && sameCrop(nals(w.data.toByteArray()), cn, rn) && w.times.equals(raw.times) && w.sizes.size() == raw.sizes.size() && es.l5Fixed == 6
            && note != null && note.contains("letterbox data (L5 offsets top 276, bottom 277) does not fit the 640×360 picture → ignored");
        check(e2e, "L5.e2e-mkv", w.last.sampleMimeType + " " + w.last.codecs + ", " + w.sizes.size() + " samples (times identical), NAL units == dovi_tool --crop, info: \"" + note + "\"");
        DvCompat.fixL5 = false;
        VideoProbe.reset();
        M2tsTests.Track off5 = video(run(mkv, false, true));
        boolean untouched = Arrays.equals(off5.data.toByteArray(), raw.data.toByteArray()) && off5.sizes.equals(raw.sizes) && DvConvert.stats.l5Fixed == 0
            && !DvCompat.describe(off5.last).contains("letterbox");
        DvCompat.fixL5 = true;
        check(untouched, "L5.option-off", "option off: samples byte-identical to Media3 alone (0.3.0 behaviour), no note");

        // 0.3.2: the file declares Dolby Vision (MKV BlockAdditionMapping dvcC, as mkvmerge writes it) - the usual case on a phone
        DvCompat.fixL5 = true;
        byte[] dvcc = read(dir, "rpu/p81_dvcc.mkv");
        M2tsTests.Track rawC = video(run(dvcc, false, false));
        VideoProbe.reset();
        M2tsTests.Track wc = video(run(dvcc, false, true));
        DvConvert.Stats cs = DvConvert.stats;
        String noteC = DvCompat.describe(wc.last), dg = DvCompat.diag(wc.last, cs);
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(rawC.last.sampleMimeType) && "dvhe.08.01".equals(rawC.last.codecs) && rawC.last.customData == null
            && MimeTypes.VIDEO_DOLBY_VISION.equals(wc.last.sampleMimeType) && sameCrop(nals(wc.data.toByteArray()), cn, rn) && wc.times.equals(rawC.times)
            && wc.sizes.size() == rawC.sizes.size() && cs.l5Fixed == 6 && noteC.contains("Dolby Vision profile 8 level 1 (HDR10/HLG compatible base layer); letterbox data (L5 offsets top 276, bottom 277)"),
            "L5.dvcc-mkv", "MKV that declares Dolby Vision (dvcC): " + wc.last.sampleMimeType + " " + wc.last.codecs + ", NAL units == dovi_tool --crop, info: \"" + noteC + "\"");
        check(cs.samples == 13 && cs.rpus == 13 && cs.rpuBad == 0 && cs.l5Seen == 10 && cs.seenT == 280 && cs.seenB == 280 && cs.noStart == 0 && cs.l5Check
            && dg != null && dg.equals("Dolby Vision metadata: 13 RPUs read · letterbox data (L5): largest top 280, bottom 280 → fixed in 6 frames"),
            "DIAG.counters", "\"" + dg + "\"");
        DvConvert.Stats fake = new DvConvert.Stats();
        Format dvU = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.06").setWidth(3840).setHeight(2160).build();
        fake.samples = 50; fake.rpus = 50; fake.l5Seen = 50; fake.seenT = 276; fake.seenB = 277; fake.width = 3840; fake.height = 2160; fake.l5Check = true;
        String dFits = DvCompat.diag(dvU, fake);
        DvConvert.Stats noRpu0 = new DvConvert.Stats(); noRpu0.samples = 40; noRpu0.l5Check = true;
        String dNone = DvCompat.diag(dvU, noRpu0);
        DvConvert.Stats bad = new DvConvert.Stats(); bad.samples = 40; bad.rpus = 40; bad.rpuBad = 40; bad.l5Check = true;
        String dBad = DvCompat.diag(dvU, bad);
        Format hevcF = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setWidth(1920).setHeight(1080).build();
        DvCompat.fixL5 = false;
        String dOff = DvCompat.diag(dvU, fake);
        DvCompat.fixL5 = true;
        check("Dolby Vision metadata: 50 RPUs read · letterbox data (L5): largest top 276, bottom 277 → fits the 3840×2160 picture, kept".equals(dFits)
            && "Dolby Vision metadata: no RPU found in 40 frames".equals(dNone) && dBad.startsWith("Dolby Vision metadata: 0 RPUs read, 40 unreadable")
            && DvCompat.diag(hevcF, fake) == null && "Letterbox check: off".equals(dOff),
            "DIAG.texts", "\"" + dFits + "\" / \"" + dNone + "\" / \"" + dBad + "\" / not DV: none / option off");

        // 0.3.2: "play as plain HDR10": RPUs removed, HEVC decoder, every other byte unchanged
        DvCompat.stripDv = true;
        VideoProbe.reset();
        M2tsTests.Track sc = video(run(dvcc, false, true));
        DvConvert.Stats ss = DvConvert.stats;
        List<byte[]> rawN = nals(rawC.data.toByteArray()), noRpu = new ArrayList<>();
        for (byte[] n : rawN) if (type(n) != 62) noRpu.add(n);
        List<byte[]> gotS = nals(sc.data.toByteArray());
        String noteS = DvCompat.describe(sc.last);
        check(MimeTypes.VIDEO_H265.equals(sc.last.sampleMimeType) && sc.last.codecs == null && DvCompat.isStripped(sc.last) && sameNals(gotS, noRpu)
            && rawN.size() - noRpu.size() == 13 && sc.times.equals(rawC.times) && sc.sizes.size() == rawC.sizes.size() && ss.stripped == 13 && ss.l5Fixed == 0
            && noteS.equals("Dolby Vision profile 8 level 1 → HDR10 (Dolby Vision off for this video)")
            && "Dolby Vision data removed: 13 frames in the extractor, 0 at the decoder input \u2192 full HDR10 picture".equals(DvCompat.diag(sc.last, ss)),
            "STRIP.mkv", sc.last.sampleMimeType + ", 13 RPUs removed, all other NAL units identical, times identical; info: \"" + noteS + "\"");
        byte[] ts8 = read(dir, "rpu/rpu8.ts");
        M2tsTests.Track rawT = video(run(ts8, true, false));
        VideoProbe.reset();
        M2tsTests.Track st8 = video(run(ts8, true, true));
        List<byte[]> rawTN = nals(rawT.data.toByteArray()), noRpuT = new ArrayList<>();
        for (byte[] n : rawTN) if (type(n) != 62) noRpuT.add(n);
        List<byte[]> gotT = nals(st8.data.toByteArray());
        int r62 = 0; for (byte[] n : gotT) if (type(n) == 62) r62++;
        check(MimeTypes.VIDEO_H265.equals(st8.last.sampleMimeType) && DvCompat.isStripped(st8.last) && ((DvCompat.Info) st8.last.customData).fromRpu
            && r62 == 0 && rawTN.size() > noRpuT.size() && sameNals(gotT, noRpuT) && st8.times.equals(rawT.times),
            "STRIP.ts", "profile 8 found in a .ts stream: " + (rawTN.size() - noRpuT.size()) + " RPUs removed (also those between samples), all other NAL units identical in order, times identical");
        Format p5 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.05.06").setWidth(3840).setHeight(2160).build();
        Format av1 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dav1.10.06").setWidth(3840).setHeight(2160).build();
        Format p7F = DvCompat.adapt(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06").setWidth(3840).setHeight(2160).build(),
            true, false, true, new int[11]);
        boolean keep = DvCompat.strip(p5) == p5 && DvCompat.strip(av1) == av1 && DvCompat.strip(p7F) == p7F && DvCompat.strip(hevcF) == hevcF
            && MimeTypes.VIDEO_H265.equals(DvCompat.strip(dvU).sampleMimeType);
        DvCompat.stripDv = false;
        keep &= DvCompat.strip(dvU) == dvU;
        VideoProbe.reset();
        M2tsTests.Track offS = video(run(dvcc, false, true));
        keep &= MimeTypes.VIDEO_DOLBY_VISION.equals(offS.last.sampleMimeType) && sameCrop(nals(offS.data.toByteArray()), cn, rn) && DvConvert.stats.stripped == 0;
        check(keep, "STRIP.only-p8", "profile 5, AV1 Dolby Vision, profile 7 (own switches) and plain HEVC unchanged; option off (default) = 0.3.1 output");
    }

    /** Same NAL units as dovi_tool --crop (which zeroes every L5 and adds one where none is), except RPUs whose L5 is missing or fits a w x h
     *  picture: those must equal the uncropped reference. */
    static boolean sameCrop(List<byte[]> got, List<byte[]> crop, List<byte[]> plain) {
        if (got.size() != crop.size() || got.size() != plain.size()) return false;
        for (int i = 0; i < got.size(); i++) {
            if (Arrays.equals(got.get(i), crop.get(i))) continue;
            if (type(got.get(i)) != 62 || !Arrays.equals(got.get(i), plain.get(i))) return false;
            byte[] n = plain.get(i);
            DvRpu.Info info = new DvRpu.Info();
            DvRpu.fixL5Payload(unesc(n, 2, n.length), DvRpu.L5_ZERO, 1, 1, info);
            if (info.l5Present && DvRpu.l5Wrong(info.l5[0], info.l5[1], info.l5[2], info.l5[3], 640, 360)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 0.3.0 Phoenix Player: name, colours, switches, long press, icon, size
    static String text(File root, String rel) throws Exception { return new String(Files.readAllBytes(new File(root, rel).toPath()), java.nio.charset.StandardCharsets.UTF_8); }

    static void uiRules(File root) throws Exception {
        String J = "app/src/main/java/in/roomstage/player/";
        String man = text(root, "app/src/main/AndroidManifest.xml"), str = text(root, "app/src/main/res/values/strings.xml");
        String pa = text(root, J + "PlayerActivity.java"), gu = text(root, J + "GlassUi.java"), cr = text(root, J + "CodecReport.java"),
            ps = text(root, J + "PlaybackService.java"), prefs = text(root, J + "Prefs.java"), sh = text(root, "tools/build-apk.sh");
        boolean visible = !java.util.regex.Pattern.compile("\"[^\"\\n]*RoomStage Player").matcher(pa + cr + ps).find();
        check(str.contains(">Phoenix Player<") && !str.contains("RoomStage Player") && visible && pa.contains("pillBtn(\"Phoenix Player \" + BuildInfo.VERSION")
            && man.contains("package=\"in.roomstage.player\""), "UI.name",
            "app label and every visible title say Phoenix Player; package id in.roomstage.player unchanged (installs over 0.2.8, same key)");
        boolean noBlue = true;
        for (String old : new String[]{"0xC0466496", "0xC0263E6E", "0xE07AA0DC", "0xE04A6FB0", "0xA0A4B8C0", "0xA06E8A94", "0xFF1E3260", "0xE8263E6E", "0xE8182A50", "0xB0E0EAFF"})
            if ((gu + pa).contains(old)) noBlue = false;
        check(noBlue && gu.contains("BRAND_A = 0xFF9D51A9, BRAND_B = 0xFF7851A9") && gu.contains("TOP = 0xC09D51A9, BOTTOM = 0xC07851A9, RIM = 0x66FFFFFF"),
            "UI.gradient", "glass keeps its 0xC0 translucency and white rim; blue replaced by #9D51A9 -> #7851A9 (no old blue constant left)");
        int newSwitch = pa.split("new Switch\\(", -1).length - 1;
        check(newSwitch == 1 && pa.contains("        GlassUi.styleSwitch(s);\n        s.setOnCheckedChangeListener(l);\n        if (settings != null) longPress(s, settings);")
            && (gu.contains("new int[]{BRAND_A, BRAND_B}") || gu.contains("UiTheme.current.accentA, UiTheme.current.accentB")) && gu.contains("android.R.attr.state_checked"), "UI.switches",
            "every switch is made by sw(): gradient track when on (0.4.6: in the interface colours), white glass thumb; optional long-press settings");
        String styles = text(root, "app/src/main/res/values/styles.xml");
        check(man.contains("android:theme=\"@style/Phoenix\"") && styles.contains("parent=\"@android:style/Theme.DeviceDefault.NoActionBar.Fullscreen\"")
            && styles.contains("<item name=\"android:colorAccent\">#9D51A9</item>") && styles.contains("@style/PhoenixDialog"), "UI.accent",
            "same DeviceDefault fullscreen theme, only the accent is Phoenix purple (dialog sliders, radio buttons, buttons)");
        String[] lp = {"longPress(lockIcon, this::gesturesDialog)", "longPress(rotateIcon, this::orientationDialog)", "longPress(repeatIcon, this::repeatDialog)",
            "longPress(modeIcon, this::roomStageDialog)", "longPress(autoNextButton, this::repeatDialog)", "longPress(directFloatButton, this::modeDialog)",
            "longPress(rotateButton, this::orientationDialog)", "longPress(bgButton, this::sleepDialog)", "longPress(modeButton, this::roomStageDialog)"};
        boolean allLp = true; for (String x : lp) if (!pa.contains(x)) { allLp = false; System.out.println("  missing " + x); }
        int dvLp = pa.split("\\}, this::dvInfoDialog\\);", -1).length - 1, codecLp = pa.split("\\}, this::codecDialog\\);", -1).length - 1;
        check(allLp && dvLp == 2 && codecLp >= 4, "UI.long-press", "buttons and switches with settings open them on a long press (" + lp.length
            + " buttons, 2 Dolby Vision switches (7 -> 8.1, HDR10 for unsupported) -> Dolby Vision info, " + codecLp + " decoder switches -> Codecs)");
        String icon = text(root, "app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml");
        File fg = new File(root, "app/src/main/res/drawable-nodpi/ic_launcher_fg.png");
        File legacy = new File(root, "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png");
        // 0.4.37: the launcher is the user's own phoenix photo, not the drawn bird the app boots with
        check(icon.contains("@drawable/ic_launcher_fg") && fg.length() > 40_000 && fg.length() < 400_000
                && legacy.length() > 5_000 && !new File(root, "app/src/main/res/drawable/ic_fg.xml").exists(),
            "UI.icon", "adaptive launcher icon is the user's phoenix (432 px foreground, " + (fg.length() / 1024) + " KB), "
                + "with legacy square mipmaps for launchers that ignore adaptive icons");
        check(man.contains("android:extractNativeLibs=\"true\"") && sh.contains("zip -q -X -9 -r \"$W/unsigned.apk\" lib") && !sh.contains("-0 -r"), "SIZE.libs",
            "native libraries are compressed in the APK and unpacked once at install time");
        check(prefs.contains("p.getBoolean(\"dv81\", true)") && prefs.contains("p.getBoolean(\"av1Dav1d\", true)")
            && pa.contains("DvCompat.convert81 = prefs.dv81()") && pa.contains("FfVideo.av1 = prefs.av1Dav1d()"), "PREFS.defaults",
            "Dolby Vision 7 -> 8.1 and dav1d are on by default and can be switched off (Picture / Codecs)");
    }

    // ------------------------------------------------------------------ helpers
    static byte[] read(File dir, String n) throws Exception { return Files.readAllBytes(new File(dir, n).toPath()); }

    static byte[] unesc(byte[] b, int s, int e) {
        byte[] o = new byte[e - s]; int n = 0, z = 0;
        for (int i = s; i < e; i++) { int v = b[i] & 0xFF; if (z >= 2 && v == 3) { z = 0; continue; } o[n++] = (byte) v; z = v == 0 ? z + 1 : 0; }
        return Arrays.copyOf(o, n);
    }

    /** NAL payloads (no start codes, trailing zero bytes removed) of an Annex B byte stream. */
    static List<byte[]> nals(byte[] b) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i + 2 < b.length; i++) if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) { idx.add(i); i += 2; }
        List<byte[]> out = new ArrayList<>();
        for (int k = 0; k < idx.size(); k++) {
            int s = idx.get(k) + 3, e = k + 1 < idx.size() ? idx.get(k + 1) : b.length;
            while (e > s && b[e - 1] == 0) e--;
            out.add(Arrays.copyOfRange(b, s, e));
        }
        return out;
    }

    static int type(byte[] nal) { return (nal[0] >> 1) & 0x3F; }

    static boolean sameNals(List<byte[]> x, List<byte[]> y) {
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) if (!Arrays.equals(x.get(i), y.get(i))) return false;
        return true;
    }

    /** RPU file of dovi_tool (00 00 00 01 + escaped payload, repeated) -> escaped payloads. */
    static List<byte[]> rpuFile(byte[] b) {
        List<byte[]> out = new ArrayList<>();
        for (byte[] n : nals(b)) out.add(n);
        return out;
    }

    static byte[] to81Escaped(byte[] escPayload, DvRpu.Info info) {
        byte[] c = DvRpu.convertPayload(unesc(escPayload, 0, escPayload.length), true, info);
        return c == null ? null : DvRpu.escape(c);
    }

    // ------------------------------------------------------------------ 1. RPU vectors (dovi_tool's test assets)
    static void rpuVectors(File dir) throws Exception {
        String[] names = {"fel_orig", "mel_orig", "fel_to_mel", "fel_to_81", "mel_to_81", "profile8", "profile5", "profile4"};
        int[] profiles = {7, 7, 7, 8, 8, 8, 5, 4};
        int[] el = {2, 1, 1, 0, 0, 0, 0, 2};
        boolean all = true; StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            byte[] f = read(dir, "rpu/" + names[i] + ".bin");
            byte[] esc = Arrays.copyOfRange(f, 4, f.length);
            DvRpu.Info info = new DvRpu.Info();
            byte[] same = DvRpu.convertPayload(unesc(esc, 0, esc.length), false, info);
            boolean ok = same != null && Arrays.equals(DvRpu.escape(same), esc) && info.profile == profiles[i] && info.elType == el[i];
            all &= ok;
            sb.append(names[i]).append("=P").append(info.profile).append(info.elType == 2 ? "FEL" : info.elType == 1 ? "MEL" : "").append(ok ? "" : "(BAD)").append(' ');
        }
        check(all, "RPU.parse-roundtrip", "every field walked exactly: re-serialised RPU == original bytes (CRC included) for " + sb.toString().trim());

        byte[] mel = read(dir, "rpu/mel_orig.bin"), mel81 = read(dir, "rpu/mel_to_81.bin");
        DvRpu.Info mi = new DvRpu.Info();
        byte[] m = to81Escaped(Arrays.copyOfRange(mel, 4, mel.length), mi);
        check(m != null && Arrays.equals(m, Arrays.copyOfRange(mel81, 4, mel81.length)) && mi.converted, "RPU.mel-to-81",
            "MEL -> 8.1 == dovi_tool's mel_to_81.bin byte for byte (" + (m == null ? 0 : m.length) + " B)");
        byte[] fm = read(dir, "rpu/fel_to_mel.bin"), f81 = read(dir, "rpu/fel_to_81.bin");
        byte[] x = to81Escaped(Arrays.copyOfRange(fm, 4, fm.length), null);
        check(x != null && Arrays.equals(x, Arrays.copyOfRange(f81, 4, f81.length)), "RPU.mel2-to-81",
            "second MEL sample (fel_to_mel) -> 8.1 == dovi_tool's fel_to_81.bin byte for byte");

        DvRpu.Info pi = new DvRpu.Info();
        byte[] p8 = read(dir, "rpu/profile8.bin"), p5 = read(dir, "rpu/profile5.bin");
        boolean keep8 = to81Escaped(Arrays.copyOfRange(p8, 4, p8.length), pi) == null && pi.profile == 8;
        boolean keep5 = to81Escaped(Arrays.copyOfRange(p5, 4, p5.length), null) == null;
        byte[] bad = unesc(mel, 4, mel.length); bad[20] ^= 0x10; // one bit flipped -> CRC mismatch
        byte[] trunc = Arrays.copyOf(unesc(mel, 4, mel.length), 40);
        check(keep8 && keep5 && DvRpu.convertPayload(bad, true, null) == null && DvRpu.convertPayload(trunc, true, null) == null
                && DvRpu.convertPayload(new byte[0], true, null) == null && DvRpu.convertNal(new byte[]{0x40, 1, 2, 3, 4, 5, 6, 7, 8}, 0, 9, null) == null,
            "RPU.guards", "profile 8 / 5 left alone; flipped bit (CRC), truncated, empty and non-RPU NAL -> null (original kept)");
        check(DvRpu.crc32("123456789".getBytes("US-ASCII"), 0, 9) == 0x0376E6E7L, "RPU.crc32", "CRC-32/MPEG-2 check value 0x0376E6E7");
    }

    // ------------------------------------------------------------------ 2. all 13 RPUs of the synthetic P7 stream vs dovi_tool -m 2
    static void rpuStream(File dir) throws Exception {
        List<byte[]> orig = rpuFile(read(dir, "rpu/orig7.bin")), ref = rpuFile(read(dir, "rpu/ref81.bin"));
        int ok = 0, fel = 0, mel = 0;
        for (int i = 0; i < Math.min(orig.size(), ref.size()); i++) {
            DvRpu.Info info = new DvRpu.Info();
            byte[] o = orig.get(i);
            byte[] c = to81Escaped(o, info);
            if (c != null && Arrays.equals(c, ref.get(i))) ok++;
            if (info.elType == 2) fel++; else if (info.elType == 1) mel++;
        }
        check(orig.size() == 13 && ref.size() == 13 && ok == 13 && fel > 0 && mel > 0, "RPU.vs-dovi_tool",
            ok + "/" + orig.size() + " RPUs (" + fel + " FEL with the mapping reset to identity, " + mel + " MEL) == dovi_tool 2.3.4 \"-m 2\" output byte for byte");
    }

    // ------------------------------------------------------------------ 3. access-unit rewrite vs dovi_tool convert --discard
    static void transform(File dir) throws Exception {
        byte[] p7 = read(dir, "rpu/p7.hevc"), ref = read(dir, "rpu/p81_ref.hevc");
        DvConvert.Stats st = new DvConvert.Stats();
        byte[] out = DvConvert.transform(p7, 0, p7.length, st);
        List<byte[]> on = nals(out), rn = nals(ref), in = nals(p7);
        int el = 0; for (byte[] n : in) if (type(n) == 63) el++;
        int el2 = 0; for (byte[] n : on) if (type(n) == 63) el2++;
        check(out != null && sameNals(on, rn), "DV81.stream-vs-dovi_tool",
            in.size() + " NAL units in (" + el + " enhancement layer) -> " + on.size() + " out; identical to dovi_tool 2.3.4 \"-m 2 convert --discard\" ("
                + rn.size() + " NAL units, base layer bytes untouched)");
        check(el2 == 0 && st.elDropped == el && st.rpus == 13 && st.converted == 13 && st.kept == 0 && st.fel > 0 && st.mel > 0, "DV81.stats",
            "EL dropped " + st.elDropped + " (" + st.elBytes + " B), RPUs " + st.rpus + " converted " + st.converted + " (FEL " + st.fel + ", MEL " + st.mel + ")");
        // chunked per access unit, with offsets inside the buffer (s > 0) and 3- vs 4-byte start codes
        byte[] pad = new byte[p7.length + 7];
        System.arraycopy(p7, 0, pad, 5, p7.length);
        byte[] out2 = DvConvert.transform(pad, 5, 5 + p7.length, null);
        byte[] plain = {0, 0, 0, 1, 0x40, 1, 5, 6, 0, 0, 1, 0x42, 1, 7};
        check(out2 != null && Arrays.equals(out2, out) && DvConvert.transform(plain, 0, plain.length, null) == null && DvConvert.transform(new byte[]{1, 2, 3}, 0, 3, null) == null,
            "DV81.transform-guards", "same result from an offset inside a larger buffer; plain HEVC (no type 62/63) and garbage -> null (bytes kept)");
    }

    // ------------------------------------------------------------------ 4. sample bookkeeping (offset > 0 as the TS reader does it)
    static void offsets() throws Exception {
        final List<byte[]> got = new ArrayList<>(); final List<Integer> sizes = new ArrayList<>(), offs = new ArrayList<>();
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        TrackOutput sink = new TrackOutput() {
            public void format(Format f) { }
            public int sampleData(DataReader in, int len, boolean all, int part) { throw new IllegalStateException(); }
            public void sampleData(ParsableByteArray d, int len, int part) { byte[] b = new byte[len]; d.readBytes(b, 0, len); data.write(b, 0, len); }
            public void sampleMetadata(long t, int flags, int size, int off, CryptoData c) { sizes.add(size); offs.add(off); }
        };
        DvConvert dc = new DvConvert(sink);
        DvCompat.Info info = new DvCompat.Info(7, 6, "dvhe.07.06", false); info.to81 = true;
        dc.format(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCustomData(info).build());
        byte[] p7 = Files.readAllBytes(new File(dirStatic, "rpu/p7.hevc").toPath());
        // split at the 2nd AUD/VPS boundary: feed sample 1 + the first 10 bytes of sample 2, then metadata(offset 10), then the rest
        List<Integer> vps = new ArrayList<>();
        for (int i = 0; i + 4 < p7.length; i++) if (p7[i] == 0 && p7[i + 1] == 0 && p7[i + 2] == 1 && ((p7[i + 3] >> 1) & 0x3F) == 32) vps.add(i > 0 && p7[i - 1] == 0 ? i - 1 : i);
        int cut = vps.get(1);
        dc.sampleData(new ParsableByteArray(Arrays.copyOfRange(p7, 0, cut + 10)), cut + 10, TrackOutput.SAMPLE_DATA_PART_MAIN);
        dc.sampleMetadata(0, C.BUFFER_FLAG_KEY_FRAME, cut, 10, null);
        dc.sampleData(new ParsableByteArray(Arrays.copyOfRange(p7, cut + 10, p7.length)), p7.length - cut - 10, TrackOutput.SAMPLE_DATA_PART_MAIN);
        dc.sampleMetadata(41666, C.BUFFER_FLAG_KEY_FRAME, p7.length - cut, 0, null);
        boolean keptBack = sizes.size() == 1; // the second sample waits for the next one / the end of the input
        dc.endOfInput();
        byte[] whole = DvConvert.transform(p7, 0, p7.length, null);
        byte[] a1 = DvConvert.transform(p7, 0, cut, null), a2 = DvConvert.transform(p7, cut, p7.length, null);
        check(keptBack && sizes.size() == 2 && offs.get(0) == 0 && offs.get(1) == 0 && sizes.get(0) == a1.length && sizes.get(1) == a2.length
                && Arrays.equals(data.toByteArray(), concat(a1, a2)) && sameNals(nals(data.toByteArray()), nals(whole)),
            "DV81.offset-samples", "sample + 10 bytes of the next one, metadata with offset 10: converted sizes " + sizes + ", offsets " + offs
                + " (held bytes start the next sample), data == per-sample conversion");
    }

    static File dirStatic;

    static byte[] concat(byte[] x, byte[] y) { byte[] o = Arrays.copyOf(x, x.length + y.length); System.arraycopy(y, 0, o, x.length, y.length); return o; }

    // ------------------------------------------------------------------ 5. format decisions
    static void formats(File dir) throws Exception {
        dirStatic = dir;
        int pad6 = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256, 512}); // Xiaomi Pad 6: 4, 5, 8, 9
        DvCompat.deviceDvProfiles = pad6; DvCompat.deviceCanP7 = false; DvCompat.enabled = true; DvCompat.fallbackActive = false; DvCompat.convert81 = true;
        DvCompat.deviceDvMaxLevel = new int[11];
        Format p7 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06").setWidth(3840).setHeight(2160).build();
        Format c = DvCompat.adapt(p7, true, false, DvCompat.to81Possible(), DvCompat.deviceDvMaxLevel);
        DvCompat.Info ci = (DvCompat.Info) c.customData;
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(c.sampleMimeType) && "dvhe.08.06".equals(c.codecs) && ci.to81 && ci.profile == 7 && "dvhe.07.06".equals(ci.codecs)
                && DvConvert.wants(c) && DvCompat.profileOf(c) == 8 && DvCompat.describe(c).contains("converted to profile 8.1"),
            "DV81.adapt", "P7 (Pad 6: DV decoder for 4/5/8/9) -> " + c.sampleMimeType + " " + c.codecs + ", decoder profile " + DvCompat.profileOf(c) + "; \"" + DvCompat.describe(c) + "\"");
        Format h1 = DvCompat.adapt(p7.buildUpon().setCodecs("dvh1.07.09").build(), true, false, true, null);
        int[] lim = new int[11]; lim[8] = 5;
        Format hi = DvCompat.adapt(p7, true, false, DvCompat.to81Possible(), lim);
        DvCompat.convert81 = false;
        Format off = DvCompat.adapt(p7, true, false, DvCompat.to81Possible(), null);
        DvCompat.convert81 = true; DvCompat.fallbackActive = true;
        Format fb = DvCompat.adapt(p7, true, false, DvCompat.to81Possible(), null);
        DvCompat.fallbackActive = false; DvCompat.deviceDvProfiles = pad6 & ~(1 << 8);
        Format no8 = DvCompat.adapt(p7, true, false, DvCompat.to81Possible(), null);
        DvCompat.deviceDvProfiles = pad6;
        Format dev7 = DvCompat.adapt(p7, true, true, true, null);
        Format p8 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.06").build();
        check("dvh1.08.09".equals(h1.codecs) && MimeTypes.VIDEO_H265.equals(hi.sampleMimeType) && MimeTypes.VIDEO_H265.equals(off.sampleMimeType)
                && MimeTypes.VIDEO_H265.equals(fb.sampleMimeType) && MimeTypes.VIDEO_H265.equals(no8.sampleMimeType) && dev7 == p7
                && DvCompat.adapt(p8, true, false, true, null) == p8 && !DvConvert.wants(hi) && DvCompat.describe(hi).contains("level above")
                && DvCompat.describe(off).contains("conversion to 8.1 is off"),
            "DV81.adapt-guards", "dvh1 kept; level 6 above a level-5 decoder, option off, after a DV decoder failure, no profile-8 decoder -> HDR10 base layer as 0.2.8; "
                + "phone with a P7 decoder and P8 files untouched");
        Format hevc = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setWidth(3840).setHeight(2160).setFrameRate(23.976f).build();
        Format r81 = DvCompat.fromRpu(hevc, 7, true, pad6, null, true), r81no = DvCompat.fromRpu(hevc, 7, true, pad6, null, false), r81off = DvCompat.fromRpu(hevc, 7, false, pad6, null, true);
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(r81.sampleMimeType) && "dvhe.08.06".equals(r81.codecs) && ((DvCompat.Info) r81.customData).to81 && ((DvCompat.Info) r81.customData).fromRpu
                && MimeTypes.VIDEO_H265.equals(r81no.sampleMimeType) && MimeTypes.VIDEO_H265.equals(r81off.sampleMimeType),
            "DV81.from-rpu", "P7 found only in the stream (.ts / MKV without dvcC) -> " + r81.codecs + " converted; not convertible or option off -> HEVC base layer");
        // decoder order: DV decoders first for the converted track (profile 8 is listed)
        MediaCodecInfo hw = MediaCodecInfo.newInstance("c2.qti.hevc.decoder", MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H265, null, true, false, false, false, false);
        MediaCodecInfo dv = MediaCodecInfo.newInstance("c2.qti.dv.decoder", MimeTypes.VIDEO_DOLBY_VISION, MimeTypes.VIDEO_DOLBY_VISION, null, true, false, false, false, false);
        List<MediaCodecInfo> l = PlayerRenderersFactory.dvFirst(Arrays.asList(hw, dv), c.sampleMimeType, DvCompat.profileOf(c), true, pad6);
        check(l.get(0) == dv, "DV81.decoder-order", "converted track: " + l.get(0).name + " first (the phone lists profile 8)");
    }

    // ------------------------------------------------------------------ 6. real Media3 extractors (TS and MKV) end to end
    static M2tsTests.Out run(byte[] file, boolean ts, boolean wrapped) {
        Extractor ex = ts ? new TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, new DefaultSubtitleParserFactory(), new TimestampAdjuster(0),
                new DefaultTsPayloadReaderFactory(0), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
            : new MatroskaExtractor(new DefaultSubtitleParserFactory());
        if (wrapped) ex = VideoProbe.wrap(ex);
        M2tsTests.Out o = new M2tsTests.Out();
        String r = M2tsTests.run(ex, M2tsTests.bytes(file), file.length, o, 20000);
        if (!"ok".equals(r)) throw new RuntimeException(r);
        return o;
    }

    static M2tsTests.Track video(M2tsTests.Out o) {
        for (M2tsTests.Track t : o.tracks.values()) if (t.last != null && MimeTypes.isVideo(t.last.sampleMimeType)) return t;
        return null;
    }

    static void extractors(File dir) throws Exception {
        int pad6 = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256, 512});
        DvCompat.deviceDvProfiles = pad6; DvCompat.deviceCanP7 = false; DvCompat.enabled = true; DvCompat.fallbackActive = false;
        DvCompat.convert81 = true; DvCompat.rpuDetect = true; DvCompat.deviceDvMaxLevel = new int[11];
        DvCompat.fixL5 = false; // 0.3.0 behaviour (dovi_tool -m 2 without --crop); 0.3.1's L5 fix: see l5()
        List<byte[]> ref = nals(read(dir, "rpu/p81_ref.hevc"));
        for (String name : new String[]{"p7.ts", "p7.mkv"}) {
            boolean ts = name.endsWith(".ts");
            byte[] f = read(dir, "rpu/" + name);
            M2tsTests.Track raw = video(run(f, ts, false));
            VideoProbe.reset();
            M2tsTests.Track w = video(run(f, ts, true));
            byte[] got = w.data.toByteArray();
            List<byte[]> gn = nals(got);
            int el = 0, rpuOk = 0, rpus = 0;
            for (byte[] n : gn) {
                if (type(n) == 63) el++;
                if (type(n) == 62) { rpus++; DvRpu.Info i = new DvRpu.Info(); if (DvRpu.convertPayload(unesc(n, 2, n.length), false, i) != null && i.profile == 8) rpuOk++; }
            }
            boolean fmt = MimeTypes.VIDEO_DOLBY_VISION.equals(w.last.sampleMimeType) && w.last.codecs != null && w.last.codecs.startsWith("dvhe.08.") && DvConvert.wants(w.last);
            check(fmt && sameNals(gn, ref) && el == 0 && rpus == 13 && rpuOk == 13 && w.sizes.size() == raw.sizes.size() && w.times.equals(raw.times),
                "DV81.e2e-" + (ts ? "ts" : "mkv"), "real Media3 " + (ts ? "TsExtractor" : "MatroskaExtractor") + " + probe: " + w.last.sampleMimeType + " " + w.last.codecs + ", "
                    + w.sizes.size() + " samples (times identical), NAL units == dovi_tool's 8.1 stream, 13/13 RPUs parse as profile 8, no EL left");
        }
        DvCompat.fallbackActive = true;
        byte[] f = read(dir, "rpu/p7.ts");
        M2tsTests.Track raw = video(run(f, true, false));
        VideoProbe.reset();
        M2tsTests.Track w = video(run(f, true, true));
        DvCompat.fallbackActive = false;
        check(MimeTypes.VIDEO_H265.equals(w.last.sampleMimeType) && !DvConvert.wants(w.last) && md5(raw.data.toByteArray()).equals(md5(w.data.toByteArray())) && raw.sizes.equals(w.sizes),
            "DV81.fallback-untouched", "after a DV decoder failure the same file plays as HEVC base layer with samples byte-identical to Media3 alone");
    }
}
