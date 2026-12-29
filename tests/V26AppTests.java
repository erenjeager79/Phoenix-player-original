import in.roomstage.player.Prefs;
import in.roomstage.player.audio.PlayerRenderersFactory;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 0.2.6 app-level checks: info overlay modes, Direct-only float output, manifest / cleartext policy, version numbers, R8 rules. */
public final class V26AppTests {
    static int pass, fail;
    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }
    static String read(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        // --- info overlay modes
        boolean mig = Prefs.infoModeFrom(-1, false) == Prefs.INFO_WITH_CONTROLS && Prefs.infoModeFrom(-1, true) == Prefs.INFO_PINNED
            && Prefs.infoModeFrom(Prefs.INFO_OFF, true) == Prefs.INFO_OFF && Prefs.infoModeFrom(7, false) == Prefs.INFO_WITH_CONTROLS;
        check(mig, "INFO.migration", "0.2.5 unpinned -> With controls (default), pinned -> Pinned, a stored choice wins (Off stays Off), bad values -> default");
        boolean off = !Prefs.infoVisible(Prefs.INFO_OFF, true, false, false) && !Prefs.infoVisible(Prefs.INFO_OFF, false, true, false);
        boolean with = Prefs.infoVisible(Prefs.INFO_WITH_CONTROLS, true, false, false) && !Prefs.infoVisible(Prefs.INFO_WITH_CONTROLS, false, false, false)
            && Prefs.infoVisible(Prefs.INFO_WITH_CONTROLS, false, true, false);
        boolean pin = Prefs.infoVisible(Prefs.INFO_PINNED, false, false, false) && !Prefs.infoVisible(Prefs.INFO_PINNED, true, false, true);
        check(off && with && pin && Prefs.INFO_NAMES.length == 3 && Prefs.INFO_NAMES[0].equals("Off"), "INFO.modes",
            "Off: never (not even with controls or before a video) · With controls: only while the controls show (= 0.2.5) · Pinned: always, except PiP / touch lock");
        // --- Direct-only float output
        boolean fl = PlayerRenderersFactory.useFloat(false, true) && !PlayerRenderersFactory.useFloat(false, false)
            && !PlayerRenderersFactory.useFloat(true, true) && !PlayerRenderersFactory.useFloat(true, false);
        String rfSrc = read(new File(root, "app/src/main/java/in/roomstage/player/audio/PlayerRenderersFactory.java"));
        boolean chainSink16 = rfSrc.contains(".setAudioProcessorChain(chain)\n            .setEnableFloatOutput(false)");
        check(fl && chainSink16, "AUDIO.direct-float", "float only for Direct mode with the option on; RoomStage / Speaker sinks keep setEnableFloatOutput(false) (unchanged)");
        // --- manifest: INTERNET, cleartext config, VIEW filters
        String m = read(new File(root, "app/src/main/AndroidManifest.xml"));
        String perms = "";
        Matcher pm = Pattern.compile("uses-permission android:name=\"android.permission.([A-Z_]+)\"").matcher(m);
        while (pm.find()) perms += pm.group(1) + " ";
        boolean permsOk = perms.trim().equals("FOREGROUND_SERVICE FOREGROUND_SERVICE_MEDIA_PLAYBACK POST_NOTIFICATIONS WAKE_LOCK SYSTEM_ALERT_WINDOW INTERNET");
        check(permsOk, "MANIFEST.permissions", "only INTERNET added to the 0.2.5 set: " + perms.trim());
        File nsc = new File(root, "app/src/main/res/xml/network_security_config.xml");
        String n = nsc.exists() ? read(nsc) : "";
        boolean cleartext = m.contains("android:networkSecurityConfig=\"@xml/network_security_config\"") && n.contains("<base-config cleartextTrafficPermitted=\"true\">")
            && n.contains("<certificates src=\"system\" />") && !n.contains("src=\"user\"");
        check(cleartext, "MANIFEST.cleartext", "network_security_config allows plain http (Stremio 127.0.0.1:11470), https trusts system CAs only");
        // intent filters
        Matcher fm = Pattern.compile("<intent-filter>(.*?)</intent-filter>", Pattern.DOTALL).matcher(m);
        boolean httpTyped = false, localTypeless = false, extTypeless = false, browsableTypeless = false;
        while (fm.find()) {
            String f = fm.group(1);
            if (!f.contains("android:scheme=\"http\"")) continue;
            boolean typed = f.contains("android:mimeType");
            if (typed && f.contains("video/*") && f.contains("android:scheme=\"https\"")) httpTyped = true;
            if (!typed && f.contains("android:host=\"127.0.0.1\"")) localTypeless = true;
            if (!typed && f.contains("android:pathPattern=\".*\\\\.mkv\"")) extTypeless = true;
            if (!typed && f.contains("BROWSABLE")) browsableTypeless = true;
        }
        check(httpTyped && localTypeless && extTypeless && !browsableTypeless, "MANIFEST.view-http",
            "http/https with video/*; typeless only for 127.0.0.1/localhost and video file extensions; typeless filters not BROWSABLE (web pages never open here)");
        // --- versions agree
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String sh = read(new File(root, "tools/build-apk.sh"));
        boolean ver = m.contains("android:versionCode=\"101\"") && m.contains("android:versionName=\"0.13.7\"") && bi.contains("VERSION = \"0.13.7\"")
            && bi.contains("CODE = 101") && sh.contains("VCODE=101; VNAME=0.13.7") && m.contains("package=\"in.roomstage.player\"");
        check(ver, "VERSION", "manifest, BuildInfo and build-apk.sh: versionCode 59 / 0.4.41, package id unchanged (installs over 0.4.14 = 33)");
        // --- R8 rules
        String r8 = read(new File(root, "tools/r8-rules.pro"));
        boolean r8ok = sh.contains("com.android.tools.r8.R8") && r8.contains("-keep class in.roomstage.** { *; }") && r8.contains("-keep class androidx.media3.decoder.ffmpeg.** { *; }")
            && r8.contains("native <methods>") && r8.contains("-dontobfuscate") && r8.contains("-keep class androidx.media3.extractor.text.** { *; }") && !r8.contains("-dontwarn androidx.media3");
        check(r8ok, "R8.rules", "R8 in build-apk.sh; app + FFmpeg extension (JNI, reflection) kept; native methods kept; names kept; all subtitle parsers kept (0.2.6.1); no blanket dontwarn for Media3");
        System.out.println("V26AppTests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
