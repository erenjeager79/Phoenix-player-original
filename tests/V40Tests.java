import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import in.roomstage.player.DvCompat;
import in.roomstage.player.Prefs;
import in.roomstage.player.VideoGeometry;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.4.0 polish release host tests: aspect presets and their migration, the "Unsupported Dolby Vision -> HDR10" option (off by
 * default, per-video HDR10, message when off), the Phoenix name everywhere, battery rules, removed controls.
 * Usage: V40Tests PROJECT_ROOT
 */
public class V40Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    static String text(File root, String rel) throws Exception {
        return new String(Files.readAllBytes(new File(root, rel).toPath()), java.nio.charset.StandardCharsets.UTF_8);
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a[0]).getAbsoluteFile();
        aspect();
        dolbyVision();
        source(root);
        frameTimes();
        System.out.println("V40Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ aspect & zoom
    static void aspect() {
        check(Arrays.equals(Prefs.ASPECT_ORDER, new int[]{Prefs.ASPECT_FIT, Prefs.ASPECT_ORIGINAL, Prefs.ASPECT_STRETCH, Prefs.ASPECT_CUSTOM})
            && "Original size".equals(Prefs.ASPECT_NAMES[Prefs.ASPECT_ORIGINAL]) && "Custom ratio".equals(Prefs.ASPECT_NAMES[Prefs.ASPECT_CUSTOM]),
            "ASPECT.order", "the dialog offers Fit, Original size, Stretch, Custom ratio (+ ratio, width/height, link, move, Reset)");
        int[] removed = {Prefs.ASPECT_16_9, Prefs.ASPECT_4_3, Prefs.ASPECT_185, Prefs.ASPECT_235, Prefs.ASPECT_239, Prefs.ASPECT_240, Prefs.ASPECT_21_9};
        int[][] screens = {{2400, 1080}, {1080, 2400}, {2880, 1800}, {1280, 800}};
        float[] ars = {16f / 9, 2.39f, 4f / 3, 1920f / 804};
        int same = 0, total = 0; boolean allCustom = true;
        for (int p : removed) for (int[] sc : screens) for (float ar : ars) {
            VideoGeometry.Spec s = new VideoGeometry.Spec();
            s.aspect = p; s.sx = 1.2f; s.sy = 1.1f; s.px = .05f; s.py = -.1f;
            int[] before = VideoGeometry.rect(sc[0], sc[1], ar, s, 1920, 1080);
            VideoGeometry.Spec m = VideoGeometry.migrate(s.copy());
            int[] after = VideoGeometry.rect(sc[0], sc[1], ar, m, 1920, 1080);
            total++;
            if (Arrays.equals(before, after) && m.sx == 1.2f && m.sy == 1.1f && m.px == .05f && m.py == -.1f) same++;
            allCustom &= m.aspect == Prefs.ASPECT_CUSTOM && Prefs.aspectOffered(m.aspect);
        }
        check(same == total && allCustom, "ASPECT.migrate-ratio", "a stored 16:9 / 4:3 / 1.85 / 2.35 / 2.39 / 2.40 / 21:9 setting becomes the same "
            + "Custom ratio: picture rectangle identical in " + same + "/" + total + " screen x video cases, zoom and position kept");
        VideoGeometry.Spec fill = new VideoGeometry.Spec();
        fill.aspect = Prefs.ASPECT_FILL; fill.sx = 1.5f;
        VideoGeometry.Spec dec = VideoGeometry.Spec.decode(fill.encode());
        VideoGeometry.Spec fm = VideoGeometry.migrate(dec);
        boolean keep = true;
        for (int o : Prefs.ASPECT_ORDER) {
            VideoGeometry.Spec k = new VideoGeometry.Spec(); k.aspect = o; k.customW = 21; k.customH = 9;
            String e = k.encode();
            keep &= VideoGeometry.migrate(k) == k && e.equals(k.encode());
        }
        check(fm != null && fm.aspect == Prefs.ASPECT_FIT && fm.sx == 1.5f && keep && VideoGeometry.migrate(null) == null,
            "ASPECT.migrate-fill", "a stored Fill (crop) setting (also per video, after decode) becomes Fit with its zoom; offered modes are untouched");
    }

    // ------------------------------------------------------------------ Dolby Vision -> HDR10 option
    static Format dv(String codecs) {
        return new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs(codecs).setWidth(3840).setHeight(2160).build();
    }

    static void dolbyVision() {
        Format p7 = dv("dvhe.07.06"), p8 = dv("dvhe.08.06"), p5 = dv("dvhe.05.06");
        DvCompat.deviceDvProfiles = 0; DvCompat.convert81 = true; DvCompat.deviceCanP7 = false;
        // switch off (default), no per-video choice: profile 7 stays Dolby Vision (unsupported -> message that names the switch)
        DvCompat.enabled = false; DvCompat.fallbackActive = false; DvCompat.stripDv = false;
        Format off = DvCompat.adapt(p7, DvCompat.enabled, false, DvCompat.to81Possible(), new int[11]);
        String msg = DvCompat.unsupportedMessage(p7), msg5 = DvCompat.unsupportedMessage(p5);
        check(off == p7 && msg.contains("Turn on Picture \u203a \"Unsupported Dolby Vision \u2192 HDR10\"") && !msg5.contains("Turn on")
            && DvCompat.strip(p8) == p8, "DV.switch-off", "profile 7 is not turned into HDR10; the message points to the switch: \"" + msg + "\"");
        // switch on: profile 7 -> HDR10 base layer
        DvCompat.enabled = true;
        Format on = DvCompat.adapt(p7, DvCompat.enabled, false, DvCompat.to81Possible(), new int[11]);
        check(MimeTypes.VIDEO_H265.equals(on.sampleMimeType) && on.codecs == null, "DV.switch-on", "profile 7 without 8.1 plays its HDR10 base layer");
        // this video in HDR10 (failure with the switch on, or chosen in the Dolby Vision info): base layer, profile 8 metadata removed, no 8.1
        DvCompat.deviceDvProfiles = 1 << 8; DvCompat.deviceDvMaxLevel = new int[11];
        boolean to81Normal = DvCompat.to81Possible();
        DvCompat.enabled = false; DvCompat.fallbackActive = true; DvCompat.stripDv = true;
        Format pv7 = DvCompat.adapt(p7, DvCompat.enabled, false, DvCompat.to81Possible(), new int[11]);
        Format pv8 = DvCompat.strip(p8);
        String d8 = DvCompat.describe(pv8);
        check(to81Normal && !DvCompat.to81Possible() && MimeTypes.VIDEO_H265.equals(pv7.sampleMimeType) && MimeTypes.VIDEO_H265.equals(pv8.sampleMimeType)
            && DvCompat.isStripped(pv8) && d8.contains("HDR10 (Dolby Vision off for this video)") && DvCompat.strip(p5) == p5,
            "DV.this-video", "profile 7 -> base layer, profile 8 -> HDR10 without metadata, profile 5 untouched; info: \"" + d8 + "\"");
        DvCompat.enabled = true; DvCompat.fallbackActive = false; DvCompat.stripDv = false; DvCompat.deviceDvProfiles = 0;
    }

    // ------------------------------------------------------------------ source rules
    static String grabMethod(String src, String sig) {
        int i = src.indexOf(sig);
        if (i < 0) return "";
        int b = src.indexOf('{', i), depth = 0;
        for (int k = b; k < src.length(); k++) {
            char c = src.charAt(k);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return src.substring(i, k + 1);
        }
        return "";
    }

    static void source(File root) throws Exception {
        String J = "app/src/main/java/in/roomstage/player/";
        String pa = text(root, J + "PlayerActivity.java"), prefs = text(root, J + "Prefs.java"), gu = text(root, J + "GlassUi.java");
        // 1. no "RoomStage" in any string literal of the app (visible texts, thread / session / renderer names, user agent)
        StringBuilder hits = new StringBuilder(); int files = 0;
        Pattern lit = Pattern.compile("\"(?:[^\"\\\\\\n]|\\\\.)*\"");
        for (File f : listJava(new File(root, "app/src/main/java"))) {
            files++;
            for (String line : text(root, root.toPath().relativize(f.toPath()).toString()).split("\n")) {
                String t = line.trim();
                if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) continue;
                // 0.13.0: BuildInfo.java IS the version; the release number living there is not a stale brand string.
                if (f.getName().equals("BuildInfo.java")) continue;
                Matcher m = lit.matcher(line);
                while (m.find()) if (m.group().contains("RoomStage") || m.group().matches(".*\\b0\\.13\\b.*")) hits.append(f.getName()).append(": ").append(m.group()).append(' ');
            }
        }
        String res = text(root, "app/src/main/res/values/strings.xml") + text(root, "app/src/main/AndroidManifest.xml");
        check(hits.length() == 0 && !res.contains("RoomStage") && "Phoenix Surround (headphones)".equals(Prefs.MODE_NAMES[0])
            && pa.contains("\"Pictures/Phoenix Player\"") && pa.contains("panelButton(l, \"Phoenix Sound (Whisper Lift, surround, leveler)\"")
            && text(root, J + "AppDataSource.java").contains("\"PhoenixPlayer/\""), "NAME.everywhere",
            "no RoomStage / 0.13 in any string of " + files + " app sources or resources; headphone mode = Phoenix Surround (headphones); "
            + "screenshots in Pictures/Phoenix Player" + (hits.length() > 0 ? "  FOUND " + hits : ""));
        // 2. Dolby Vision switches: 7 -> 8.1 and the new HDR10 switch only; letterbox fix always on; 0.3.2 strip setting migrates
        String pic = grabMethod(pa, "private void pictureDialog()");
        int dvSw = pic.split("\\}, this::dvInfoDialog\\);", -1).length - 1; // 0.4.52: counted inside pictureDialog only
        // 0.4.52 (prompt part 2): the per-video base-layer switch and the Dolby Vision sharpening block are gone from the
        // Picture panel for good; the two switches that remain are the two that can still change something.
        check(dvSw == 2 && pic.contains("sw(l, \"Unsupported Dolby Vision \\u2192 HDR10\", prefs.dvHdr10()")
            && !pic.contains("This video: its HDR10 base layer") && !pic.contains("Sharpen Dolby Vision")
            && pa.contains("clearDvHdr10Overrides()") && !pa.contains("dvFixL5") && !pa.contains("dvBaseLayer")
            && !pa.contains("prefs.dvStrip") && !prefs.contains("dvFixL5()") && !prefs.contains("dvBaseLayer()")
            && prefs.contains("p.contains(\"dvHdr10\") ? p.getBoolean(\"dvHdr10\", false) : p.getBoolean(\"dvStrip\", false)")
            && pa.contains("DvCompat.fixL5 = true;") && text(root, J + "DvCompat.java").contains("public static volatile boolean fixL5 = true;"),
            "DV.switches", "Picture shows exactly 2 Dolby Vision switches (7 -> 8.1 and Unsupported Dolby Vision -> HDR10); the 0.4.45 "
            + "per-video base-layer switch, its paragraph and the Dolby Vision sharpening block are gone, and the letterbox fix is always on");
        String failed = grabMethod(pa, "private void dvFailed(String why)"), watch = grabMethod(pa, "private void dvWatchdog()"),
            err = grabMethod(pa, "private boolean dvDecoderFailed(PlaybackException e)"), apply = grabMethod(pa, "private void applyDvPrefs()");
        check(failed.contains("if (prefs.dvHdr10()) {") && failed.indexOf("rebuildKeepingPosition()") < failed.indexOf("dvFailTold = current;")
            && failed.contains("\"Picture settings\", (d, w) -> pictureDialog()") && failed.contains("if (current.equals(dvFailTold)) return;")
            && watch.contains("dvFailed(\"The Dolby Vision decoder shows no picture.\")") && !watch.contains("rebuildKeepingPosition")
            && err.contains("if (!DvCompat.hevcCompatible(p)) return false;") && pa.contains("if (dvDecoderFailed(e)) return; // 0.4.0")
            && apply.contains("DvCompat.enabled = prefs.dvHdr10();") && apply.contains("DvCompat.stripDv = DvCompat.fallbackActive;")
            && apply.contains("prefs.dvHdr10For(current.toString())"),
            "DV.failure", "Dolby Vision decoder error or no picture: switch on -> this video in HDR10; off -> one message per video with a Picture settings button");
        String chk = grabMethod(pa, "private void checkVideoSupported(Tracks t)");
        check(chk.contains("b.setPositiveButton(\"Picture settings\", (d, w) -> pictureDialog())") && chk.contains("DvCompat.deviceSupports(DvCompat.profileOf(uf))"),
            "DV.unsupported", "unsupported Dolby Vision: message + Picture settings button; profiles the phone lists still try the Dolby Vision decoder");
        String info = grabMethod(pa, "private void dvInfoDialog()");
        // 0.4.52 (prompt part 3): the RPU/letterbox report is no longer printed on screen; it goes to the log ring instead,
        // so the dialog keeps the two ways back (this video in HDR10 / in Dolby Vision) and loses the engineering detail.
        check(info.contains("\"Play this video in HDR10\"") && info.contains("\"Play in Dolby Vision\"")
                && info.contains("Logx.note(\"Dolby Vision: \" + dg)") && !info.contains("s.append(\"\\n\").append(dg)"),
            "DV.info", "Dolby Vision info (long press): short status, metadata check, and Play this video in HDR10 / back to Dolby Vision");
        // 3. removed top-bar aspect pill, quick cycle without Fill
        String cyc = grabMethod(pa, "private void cycleAspectQuick()");
        check(!pa.contains("aspectPill") && cyc.contains("{Prefs.ASPECT_FIT, Prefs.ASPECT_STRETCH, Prefs.ASPECT_ORIGINAL}")
            && pa.contains("geo.aspect = Prefs.ASPECT_FIT;\n            geo.sx = geo.sy = 1f;"), "UI.aspect",
            "top-bar Fill pill removed; the Fit button cycles Fit -> Stretch -> Original size; Reset = Fit, 100 %, centred");
        // 4. battery
        String oc = grabMethod(pa, "protected void onCreate(Bundle state)"), tick = pa.substring(pa.indexOf("private final Runnable ticker"), pa.indexOf("private String idleText()"));
        check(!oc.contains("addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)") && pa.contains("else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);")
            && pa.split("updateKeepScreenOn\\(\\);", -1).length - 1 == 2
            && tick.contains("tickMs = playing ? (shown || infoOn || live ? 500 : 1000) : shown || live ? 500 : 2000;")
            && tick.contains("if (!seeking && shown) updateTimeUi(") && tick.contains("if (playing) dvWatchdog(); else dvWatchMs = 0;")
            && tick.contains("if (shown && (pillTick++ & 3) == 0) updateStatusPills();")
            && gu.contains("if (a == abA && b == abB) return;") && prefs.contains("p.getBoolean(\"cpuHint\", false)"),
            "BATTERY.rules", "screen kept on only while playing/buffering; UI tick 2 Hz only with something on screen, 1 Hz playing, 0.5 Hz idle; "
            + "no seek-bar redraws while hidden; CPU hint off by default");
        // 4b. subtitle height up to 100 %: the text block stays on screen (top edge / below the top row), PGS never above the screen
        float viewH = 1080, refH = 804, vb = (1080 + 804) / 2f, blockH = 120;
        float wanted = vb - refH * 1.0f - blockH;
        float t0 = in.roomstage.player.SubtitleOverlay.textTop(wanted, blockH, viewH, 0, false);
        float t1 = in.roomstage.player.SubtitleOverlay.textTop(wanted, blockH, viewH, 150, false);
        float full = in.roomstage.player.SubtitleOverlay.textTop(0 - blockH, blockH, viewH, 0, false); // screen reference, 100 %
        check(pa.contains("slider(l, \"Height above bottom\", \"%.0f %%\", 0, 100, 1, prefs.subtitleMargin() * 100,")
            && t0 >= 0 && t0 == wanted && t1 == 150 && full == 0 && t0 + blockH <= viewH
            && text(root, J + "SubtitleOverlay.java").contains("float topY = Math.max(0, v.top + by - ch); // never lifted off the top of the screen"),
            "SUBS.height-100", "subtitle height 0-100 % (was 0-90 %); at 100 % the text sits at the picture's top edge (y " + t0
            + "), below the top row when the controls show (y " + t1 + "), at y 0 with the whole-screen reference; PGS clamped at the screen top");
        // 5. idle text no longer under the top row
        String place = grabMethod(pa, "private void placeInfo()");
        check(place.contains("int top = controls.getPaddingTop() + dp(46 + 4);") && place.contains("lp.gravity = Gravity.CENTER;")
            && pa.contains("infoPlace = -1; // 0.4.0"),
            "UI.info-place", "start screen text centred under the folder button; info panel below the top row including the camera cutout");
        // 6. Spline36 opt-in: off by default, only when the picture is enlarged, falls back to the normal drawing
        String vg = text(root, J + "VideoGl.java"), sh = text(root, J + "GlShaders.java");
        String draw = grabMethod(vg, "private void drawToWindow(");
        boolean up = in.roomstage.player.VideoGl.upscales(1920, 804, 2880, 1206), down = in.roomstage.player.VideoGl.upscales(3840, 2160, 2880, 1620),
            same = in.roomstage.player.VideoGl.upscales(1920, 1080, 1920, 1080), wideOnly = in.roomstage.player.VideoGl.upscales(1920, 1080, 2880, 1080),
            mixed = in.roomstage.player.VideoGl.upscales(1920, 1080, 2880, 900);
        check(prefs.contains("p.getBoolean(\"spline36\", false)") && pa.contains("sw(l, \"Sharp scaling (Spline36)\", prefs.spline36(),")
            && pa.contains("n.splineOn = prefs.spline36();") && sh.contains("b.append(\"@@@ SPLINE\\n\").append(spline());")
            && draw.contains("boolean sp = splineOn && splineP != null && !splineFailed && upscales(srcW, srcH, winW, winH) && ensureScaleTargets(srcW, srcH);")
            && draw.contains("if (sp) splinePasses(srcW, srcH);")
            && vg.contains("try { splineP = build(vs, GlShaders.spline()); } catch (RuntimeException e) { splineP = null; }")
            && up && !down && !same && wideOnly && !mixed,
            "SCALE.spline36", "\"Sharp scaling (Spline36)\" off by default, live switch; used only when enlarging (1920x804 -> 2880x1206 yes, "
            + "4K -> 2880 no, same size no); shader or target failure -> normal bilinear drawing, never a pipeline failure");
        // 7. 0.4.1 AV1 routing: a good phone decoder (hardware / system dav1d) always plays AV1; the app's dav1d only without one
        androidx.media3.common.Format av1 = new androidx.media3.common.Format.Builder().setSampleMimeType(MimeTypes.VIDEO_AV1).build();
        androidx.media3.common.Format av1pq = av1.buildUpon().setColorInfo(new androidx.media3.common.ColorInfo.Builder()
            .setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084).build()).build();
        androidx.media3.common.Format vc1 = new androidx.media3.common.Format.Builder().setSampleMimeType("video/wvc1").build();
        int RA = in.roomstage.player.video.FfVideoRenderer.ROLE_AV1, RF = in.roomstage.player.video.FfVideoRenderer.ROLE_FALLBACK,
            RALL = in.roomstage.player.video.FfVideoRenderer.ROLE_ALL;
        boolean wasAv1 = in.roomstage.player.video.FfVideo.av1, wasPhone = in.roomstage.player.video.FfVideo.phoneAv1;
        in.roomstage.player.video.FfVideo.av1 = true;
        in.roomstage.player.video.FfVideo.phoneAv1 = true;  // e.g. iQOO Z9: c2.android.av1-dav1d
        boolean withPhone = !in.roomstage.player.video.FfVideoRenderer.accepts(av1, RA, true, false)
            && !in.roomstage.player.video.FfVideoRenderer.accepts(av1pq, RF, true, false)   // the 0.4.0 bug: won 4K HDR by support level
            && !in.roomstage.player.video.FfVideoRenderer.accepts(av1, RF, true, false)
            && in.roomstage.player.video.FfVideoRenderer.accepts(vc1, RF, true, false)       // VC-1 / MPEG-2 unchanged
            && in.roomstage.player.video.FfVideoRenderer.accepts(av1pq, RALL, false, true);  // "This video: software decoder" still forces it
        in.roomstage.player.video.FfVideo.phoneAv1 = false; // phone without hardware AV1 and without system dav1d
        boolean without = in.roomstage.player.video.FfVideoRenderer.accepts(av1, RA, true, false)
            && !in.roomstage.player.video.FfVideoRenderer.accepts(av1pq, RA, true, false)
            && in.roomstage.player.video.FfVideoRenderer.accepts(av1pq, RF, false, false);
        // 0.13.2 viewer choice: picking a thread count (or switching the AV1 switch on) takes the current SDR AV1 film
        // even on a phone that has its own decoder — HDR still never moves — and the thread number reaches the decoder.
        boolean wasUser = in.roomstage.player.video.FfVideo.userAv1;
        int wasTh = in.roomstage.player.video.FfVideo.av1Threads;
        in.roomstage.player.video.FfVideo.phoneAv1 = true;
        in.roomstage.player.video.FfVideo.userAv1 = true;
        boolean viewerChoice = in.roomstage.player.video.FfVideoRenderer.accepts(av1, RA, true, false)
            && !in.roomstage.player.video.FfVideoRenderer.accepts(av1pq, RA, true, false)
            && in.roomstage.player.video.FfVideoRenderer.autoThreads(8, true, 6) == 6
            && in.roomstage.player.video.FfVideoRenderer.autoThreads(8, true, 0) == 8
            && in.roomstage.player.video.FfVideoRenderer.autoThreads(4, true, 0) == 4
            && in.roomstage.player.video.FfVideoRenderer.autoThreads(8, false, 0) == 4
            && in.roomstage.player.video.FfVideoRenderer.autoThreads(1, false, 0) == 1;
        in.roomstage.player.video.FfVideo.userAv1 = wasUser;
        in.roomstage.player.video.FfVideo.av1Threads = wasTh;
        in.roomstage.player.video.FfVideo.phoneAv1 = false;
        check(viewerChoice, "AV1.viewer-choice",
            "a picked thread count or the AV1 switch plays the current SDR AV1 film on the app's dav1d even with a phone decoder;"
            + " HDR still never moves; the thread pick reaches the decoder (6 picked = 6 used, Auto = cores capped at 8)");
        in.roomstage.player.video.FfVideo.av1 = wasAv1;
        in.roomstage.player.video.FfVideo.phoneAv1 = wasPhone;
        String rf = text(root, J + "audio/PlayerRenderersFactory.java");
        check(withPhone && without && rf.contains("if ((i.hardwareAccelerated && !i.softwareOnly) || i.name.contains(\"dav1d\")) r = true;")
            && rf.contains("FfVideo.phoneAv1 = phoneHasGoodAv1(); // 0.4.1")
            && pa.contains("sw(l, \"AV1: app's dav1d decoder\" + (phoneAv1 ? \" (phone has its own)\" : \"\"), prefs.av1Dav1d(),"),
            "AV1.phone-first", "phone with hardware AV1 or system dav1d: AV1 (SDR and 4K HDR) always on the phone's decoder, neither app "
            + "renderer takes it; without one: app's dav1d first for SDR, last resort for HDR; VC-1 and the per-video force unchanged");
        // 8. 0.4.2 HDR window mode: Android 14+, HDR video shown as HDR on an HDR screen, not when tone-mapped; on by default, live switch
        String hw = grabMethod(pa, "private void updateHdrWindow()");
        check(prefs.contains("p.getBoolean(\"hdrMode\", true)")
            && hw.contains("Build.VERSION.SDK_INT >= 34 && player != null && videoFormat != null") // 0.4.52: always asked
            && hw.contains("VideoInfoText.isHdr(videoFormat) && (screenPq || screenHlg) && !toneMapped")
            && hw.contains("Boolean.TRUE.equals(decoderToneMapped) || (vgl != null && vgl.plan.toneMap)")
            && hw.contains("getWindow().setColorMode(want ? ActivityInfo.COLOR_MODE_HDR : ActivityInfo.COLOR_MODE_DEFAULT)")
            && hw.contains("boolean changed = want != hdrModeOn;")
            && hw.contains("hdrModeAsserted") // 0.4.54: the SDR half of the request, asserted too
            && pa.contains("ui.post(PlayerActivity.this::updateHdrWindow); // 0.4.2")
            && pa.contains("updateHdrWindow(); // 0.4.2: after the plan (tone mapping on/off)")
            && pa.contains("updateHdrWindow(); // 0.4.2: back to normal until the new video's format is known")
            && !pa.contains("Ask the screen for HDR mode") // 0.4.52 (prompt part 2): the switch is gone, the request is always made
            // 0.4.46 (register A3): the same sentence, now built by hdrAskedLine() so it can also carry the panel's answer
            && pa.contains("private String hdrAskedLine()") && pa.contains("\" \\u00b7 app asked for HDR mode\"")
            && pa.contains("hdrShowingNow() + hdrAskedLine()"),
            "HDR.window-mode", "Android 14+: HDR10/HLG/DV video on an HDR screen asks the window for HDR mode (COLOR_MODE_HDR), back to normal for "
            + "SDR, tone-mapped or no video; always asked since 0.4.52 (no switch), and since 0.4.54 both directions are "
            + "asserted so a panel that took an HDR request is asked to leave it; info overlay says when it is asked");
        // 9. 0.4.3 software decoder: higher thread priority, drop diagnostics with the same decisions as Media3
        String fd = text(root, J + "video/FfVideoDecoder.java"), fr = text(root, J + "video/FfVideoRenderer.java");
        String cr = text(root, J + "CodecReport.java");
        check(fd.contains("android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { }")
            && fr.contains("boolean drop = super.shouldDropOutputBuffer(earlyUs, elapsedSinceLastRenderUs);") && fr.contains("return drop;")
            && fr.contains("boolean skip = super.shouldDropBuffersToKeyframe(earlyUs, elapsedRealtimeUs);") && fr.contains("return skip;")
            && fd.contains("if (waiting) dropsWaiting++; else dropsDecoderBehind++;")
            && pa.contains("ds.isEmpty() ? \"\" : \"\\n  Timing: \" + ds")
            && cr.contains("AV1 (dav1d): only when the list above has neither a hardware AV1 decoder nor the system dav1d (0.4.1).")
            && !cr.contains("used first when the list above has no hardware AV1 decoder"),
            "SWDEC.timing", "decode thread above normal priority (below audio); late pictures counted with Media3's own decisions and split "
            + "into decoder behind / pictures waiting, drawing time avg/max; codec report AV1 note matches 0.4.1");
    }

    static java.util.List<File> listJava(File d) {
        java.util.List<File> out = new java.util.ArrayList<>();
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) { if (f.isDirectory()) out.addAll(listJava(f)); else if (f.getName().endsWith(".java")) out.add(f); }
        return out;
    }

    // ------------------------------------------------------------------ 0.4.4 decode-order frame times (VC-1 on the iQOO Z9)
    static final long DUR = 41708; // 23.976 fps
    static boolean roundMs;

    /**
     * Decoder model like FFmpeg's vc1 / mpeg2 (one reference picture held back), open GOPs as on Blu-ray: display order
     * B0 B1 I2 B3 B4 P5 ..., packets in decode order I2 B0 B1 P5 B3 B4 P8 B6 B7 ... A reference picture leaves when the next
     * reference arrives, a B-picture at once. dtsTimes: the file gives packet k the time k*DUR (decode order), else the real
     * presentation time d*DUR. dropLeadingB: the first B-pictures are discarded (no references after a seek).
     * Returns pairs {display index, time handed to the renderer}, in output order.
     */
    static java.util.List<long[]> decode(int gops, boolean dtsTimes, int dropLeadingB, long baseUs, in.roomstage.player.video.FrameTimes ft, boolean useFt) {
        return decode(gops, 2, dtsTimes, dropLeadingB, baseUs, 0, ft, useFt);
    }

    /** bRun B-pictures between references (2 = I B B P, 3 = I B B B P); filterDelay: pictures held back after the decoder (bwdif). */
    static java.util.List<long[]> decode(int gops, int bRun, boolean dtsTimes, int dropLeadingB, long baseUs, int filterDelay,
            in.roomstage.player.video.FrameTimes ft, boolean useFt) {
        int m = bRun + 1;
        java.util.List<int[]> dec = new java.util.ArrayList<>(); // {displayIndex, isB}
        dec.add(new int[]{bRun, 0});
        for (int b = 0; b < bRun; b++) dec.add(new int[]{b, 1});
        for (int p = bRun + m; p <= gops * m + bRun; p += m) {
            dec.add(new int[]{p, 0});
            for (int b = p - bRun; b < p; b++) dec.add(new int[]{b, 1});
        }
        java.util.ArrayDeque<long[]> filter = new java.util.ArrayDeque<>(); // {displayIndex, own time}
        java.util.List<long[]> out = new java.util.ArrayList<>();
        int[] held = null;
        long heldTime = 0;
        int dropped = 0;
        for (int k = 0; k < dec.size(); k++) {
            int[] f = dec.get(k);
            long t = baseUs + (dtsTimes ? k * DUR : f[0] * DUR);
            if (roundMs) t = Math.round(t / 1000.0) * 1000;   // MKV: times in whole milliseconds
            ft.input(t);
            java.util.List<long[]> fromDecoder = new java.util.ArrayList<>();
            if (f[1] == 1) {
                if (dropped < dropLeadingB) { dropped++; continue; }   // never comes out
                fromDecoder.add(new long[]{f[0], t});
            } else {
                if (held != null) fromDecoder.add(new long[]{held[0], heldTime});
                held = f;
                heldTime = t;
            }
            for (long[] p : fromDecoder) {
                filter.add(p);
                if (filter.size() > filterDelay) { long[] q = filter.poll(); out.add(new long[]{q[0], useFt ? ft.output(q[1]) : q[1]}); }
            }
        }
        if (held != null) filter.add(new long[]{held[0], heldTime});                     // end of stream: no new packet
        while (!filter.isEmpty()) { long[] q = filter.poll(); out.add(new long[]{q[0], useFt ? ft.output(q[1]) : q[1]}); }
        return out;
    }

    /** Pictures the renderer would drop: time below the latest shown one by more than 30 ms. */
    static int lateDrops(java.util.List<long[]> ts) {
        int n = 0;
        long prev = Long.MIN_VALUE;
        for (long[] t : ts) { if (prev != Long.MIN_VALUE && t[1] < prev - 30000) n++; prev = Math.max(prev, t[1]); }
        return n;
    }

    /** Output pictures (from index `from`) whose time is not exactly baseUs + displayIndex * DUR. */
    static int wrongTimes(java.util.List<long[]> ts, int from, long baseUs) {
        int n = 0;
        for (int i = from; i < ts.size(); i++) if (ts.get(i)[1] != baseUs + ts.get(i)[0] * DUR) n++;
        return n;
    }

    static void frameTimes() {
        // a0) the iQOO Z9 case: I B B B P (VC-1 MKV), progressive pictures through bwdif (1 more frame of delay)
        for (int fd : new int[]{0, 1}) {
            java.util.List<long[]> r0 = decode(20, 3, true, 0, 0, fd, new in.roomstage.player.video.FrameTimes(), false);
            in.roomstage.player.video.FrameTimes f0 = new in.roomstage.player.video.FrameTimes();
            java.util.List<long[]> x0 = decode(20, 3, true, 0, 0, fd, f0, true);
            long worst = 0;
            long prev = Long.MIN_VALUE;
            for (long[] t : r0) { if (prev != Long.MIN_VALUE) worst = Math.max(worst, prev - t[1]); prev = Math.max(prev, t[1]); }
            int w0 = wrongTimes(x0, 3, 0), d0 = lateDrops(r0);
            check(d0 * 4 >= r0.size() - 8 && worst == 3 * DUR && lateDrops(x0) == 0 && w0 == 0 && f0.reordering(),
                "TIMES.vc1-mkv" + (fd == 1 ? "-bwdif" : ""), "I B B B P with decode-order times" + (fd == 1 ? " + bwdif delay" : "")
                + ": before 1 in 4 dropped (" + d0 + "/" + r0.size() + "), each 125 ms early (the Z9 report: 332/1331, worst 120 ms) -> "
                + "0 dropped, every picture from the 4th on exactly on time (" + w0 + " wrong)");
        }
        // a1) MKV rounds times to milliseconds (steps of 41 / 42 ms): within 1 ms of the exact time, rising, no drops
        roundMs = true;
        in.roomstage.player.video.FrameTimes fr = new in.roomstage.player.video.FrameTimes();
        java.util.List<long[]> xr = decode(40, 3, true, 0, 0, 1, fr, true);
        roundMs = false;
        long maxErr = 0;
        boolean rising = true;
        for (int i = 3; i < xr.size(); i++) {
            maxErr = Math.max(maxErr, Math.abs(xr.get(i)[1] - xr.get(i)[0] * DUR));
            if (i > 3 && xr.get(i)[1] <= xr.get(i - 1)[1]) rising = false;
        }
        // bound: two ms-rounded file times (+-0.5 ms each) plus the averaged frame step; far below the renderer's 30 ms
        check(fr.reordering() && maxErr <= 1500 && rising && lateDrops(xr) == 0, "TIMES.mkv-ms",
            "MKV millisecond times (41/42 ms steps), bwdif delay: every picture within " + maxErr + " us of its exact time, always rising, 0 dropped");
        // a) decode-order times: every reference picture comes out early (dropped as late); re-sorted: exact display times
        java.util.List<long[]> raw = decode(20, true, 0, 0, new in.roomstage.player.video.FrameTimes(), false);
        in.roomstage.player.video.FrameTimes ft = new in.roomstage.player.video.FrameTimes();
        java.util.List<long[]> fixed = decode(20, true, 0, 0, ft, true);
        int rawDrops = lateDrops(raw), fixedDrops = lateDrops(fixed), wrong = wrongTimes(fixed, 2, 0);
        check(rawDrops >= 18 && fixedDrops == 0 && ft.reordering() && wrong == 0 && fixed.size() == raw.size(),
            "TIMES.decode-order", "decode-order times, open GOPs, " + raw.size() + " pictures: late drops " + rawDrops + " before -> "
            + fixedDrops + "; from the 3rd picture on every picture has exactly its display time (" + wrong + " wrong); end of stream included");
        // b) real presentation times with B-pictures: packet times go back and forth -> never switches on, nothing changed
        in.roomstage.player.video.FrameTimes ft2 = new in.roomstage.player.video.FrameTimes();
        java.util.List<long[]> normal = decode(20, false, 0, 0, ft2, true);
        check(!ft2.reordering() && ft2.resorted() == 0 && wrongTimes(normal, 0, 0) == 0 && lateDrops(normal) == 0,
            "TIMES.normal-file", "real presentation times: re-sorting never switches on, all " + normal.size() + " pictures keep their own time");
        // c) a normal file with a glitch (one picture out of order) must not switch on either
        in.roomstage.player.video.FrameTimes ft2b = new in.roomstage.player.video.FrameTimes();
        for (int k = 0; k < 10; k++) { ft2b.input(k * DUR); ft2b.output(k * DUR); }
        ft2b.input(10 * DUR); ft2b.input(9 * DUR - 5000);   // packet times go back once
        long g = ft2b.output(9 * DUR - 5000);
        check(!ft2b.reordering() && g == 9 * DUR - 5000, "TIMES.no-false-switch",
            "packet times that ever go back (real presentation times) keep the mode off; the picture keeps its own time");
        // d) resume / seek into a decode-order file: the 2 leading B-pictures are discarded -> still exact, no shift
        in.roomstage.player.video.FrameTimes ft3 = new in.roomstage.player.video.FrameTimes();
        decode(5, true, 0, 0, ft3, true);
        ft3.flush();
        long base = 600_000_000L;
        java.util.List<long[]> afterSeek = decode(20, true, 2, base, ft3, true);
        int wrongSeek = wrongTimes(afterSeek, 0, base);
        in.roomstage.player.video.FrameTimes ft4 = new in.roomstage.player.video.FrameTimes(); // resume: seek before anything played
        java.util.List<long[]> resume = decode(20, true, 2, base, ft4, true);
        int wrongResume = wrongTimes(resume, 1, base);
        int wrongResumeLater = wrongTimes(resume, 4, base);
        check(ft3.reordering() && wrongSeek == 0 && lateDrops(afterSeek) == 0 && ft4.reordering() && wrongResume <= 2 && wrongResumeLater == 0
            && lateDrops(resume) == 0,
            "TIMES.after-seek", "seek with 2 discarded B-pictures: every picture exactly on time (" + wrongSeek + " wrong); fresh start "
            + "(resume): " + wrongResume + " B-pictures one frame late before the file type is known (not dropped), exact from the 5th picture on");
        // e) wiring: inputs recorded, outputs re-timed except deinterlaced output, flush on seek, overlay line
        try {
            File root = new File(".").getAbsoluteFile();
            String fd = text(root, "app/src/main/java/in/roomstage/player/video/FfVideoDecoder.java");
            String pa = text(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java");
            check(fd.contains("if (size > 0) times.input(in.timeUs); // 0.4.4")
                && fd.contains("long showUs = deinterlace && interlacedSeen ? meta[0] : times.output(meta[0]);")
                && fd.contains("if (doFlush) { FfVideo.nFlush(ctx); times.flush(); }")
                && pa.contains("Frame times: the file stores them in decode order \\u2192 re-sorted for display"),
                "TIMES.wiring", "decoder records every packet time, re-times each picture (not bwdif output), forgets pending times on seek; "
                + "info overlay says when it is active");
        } catch (Exception e) { check(false, "TIMES.wiring", String.valueOf(e)); }
    }
}
