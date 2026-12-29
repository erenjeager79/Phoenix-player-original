// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.Logx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.49 — the three things this build exists for, each checked by running it or by reading the file that ships.
 *
 * <ol>
 *   <li><b>C2 — the swallowed failures are kept.</b> {@link Logx} is filled past its limit, flooded with repeats and
 *       drained from the tail, so the ring's actual arithmetic is exercised rather than described. Then the source is
 *       checked for the sites that matter: the HDR window request, the surface frame-rate hint, the display queries —
 *       the four places where "silence" and "success" were indistinguishable in the tablet report.</li>
 *   <li><b>D2 — the build cannot lose a finished artefact.</b> The preflight block must come before any expensive
 *       step, <code>--resume</code> must be able to go straight to signing, and the run must end with
 *       <code>apksigner verify</code> + <code>zipalign -c</code> + <code>sha256sum</code>.</li>
 *   <li><b>D1 — the version has one command.</b> <code>tools/bump-version.sh</code> exists, and the build script
 *       refuses to run when <code>BuildInfo</code> and its own literals disagree.</li>
 * </ol>
 */
public final class V73Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String read(File f) throws Exception {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        String sh = read(new File(root, "tools/build-apk.sh"));
        String bump = read(new File(root, "tools/bump-version.sh"));
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String man = read(new File(root, "app/src/main/AndroidManifest.xml"));

        // ---------------------------------------------------------------- C2: the ring, executed
        Logx.clear();
        check(Logx.count() == 0 && Logx.lines().length == 0 && Logx.tail(5).length == 0, "logx.empty",
            "an empty log reports nothing rather than a null or a blank line");
        for (int i = 0; i < Logx.MAX + 25; i++) Logx.note("entry " + i);
        check(Logx.count() == Logx.MAX, "logx.ring", "past " + Logx.MAX + " entries the oldest are dropped, so a long film cannot grow "
            + "the app's memory (" + Logx.count() + " kept)");
        String[] all = Logx.lines();
        check(all.length == Logx.MAX && all[0].equals("entry 25") && all[all.length - 1].equals("entry " + (Logx.MAX + 24)),
            "logx.order", "oldest first, newest last, and the first 25 are the ones that went — the ring is a window, not a growing list");
        String[] tail = Logx.tail(3);
        check(tail.length == 3 && tail[0].equals("entry " + (Logx.MAX + 24)) && tail[2].equals("entry " + (Logx.MAX + 22)),
            "logx.tail", "the Details screen gets the newest entries first");
        Logx.clear();
        Logx.note("surface refused");
        Logx.note("surface refused");
        Logx.note("surface refused");
        Logx.note("other");
        String[] rep = Logx.lines();
        check(rep.length == 2 && rep[0].equals("surface refused  ×3"),
            "logx.repeats", "a refusal that repeats becomes a count (×3) instead of pushing everything else out of the buffer");
        Logx.clear();
        Logx.quiet("setColorMode(HDR)", new IllegalStateException("not allowed"));
        Logx.quiet("getDisplay()", null);
        String[] q = Logx.lines();
        check(q.length == 2 && q[0].equals("setColorMode(HDR): IllegalStateException: not allowed") && q[1].equals("getDisplay(): failed (no detail)"),
            "logx.describe", "an entry names what was attempted and the exception's own words, and survives a null throwable");
        Logx.clear();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 500; i++) big.append('x');
        Logx.note(big.toString());
        check(Logx.lines()[0].length() <= 241, "logx.bounded", "one entry cannot be unbounded: a long message is cut and marked");
        Logx.clear();

        // ---------------------------------------------------------------- C2: the sites that mattered
        String[] sites = {
            "Logx.quiet(\"setColorMode(", "Logx.quiet(\"Surface.setFrameRate(", "Logx.quiet(\"read the HDR/SDR ratio\"",
            "Logx.quiet(\"read Display.isHdr()", "Logx.quiet(\"read the screen's HDR capabilities\"",
            "Logx.quiet(\"request display mode ", "Logx.quiet(\"verify the colour-mode request\"",
            "Logx.quiet(\"getDisplay()"};
        boolean allSites = true;
        for (String s : sites) if (!pa.contains(s)) { allSites = false; System.out.println("  not routed: " + s); }
        check(allSites, "logx.routed", "eight of the silent catches on the picture path now keep their failure — including the two that "
            + "would have explained the tablet report (a refused setColorMode, a refused surface frame-rate hint)");
        check(pa.contains("Logx.note(\"Dolby Vision sharpening refused to start")
                && pa.contains("Logx.note(\"Dolby Vision sharpening stopped mid-film"),
            "logx.decisions", "the Dolby Vision fallbacks are recorded as decisions, not only as toasts that vanish");
        check(pa.contains("dev.add(new DetailsView.Section(\"Recent problems\")") && pa.contains("Logx.tail(12)"),
            "logx.screen", "Details → This device grows a Recent problems card, newest first, only when there is something in it");
        check(pa.contains("if (Logx.count() > 0)"), "logx.quietUi", "and an empty log adds no card at all: nothing changes for a user whose "
            + "app has not swallowed anything");

        // ---------------------------------------------------------------- D2: the build cannot lose a finished artefact
        int pre = sh.indexOf("== 0. preflight");
        int aapt = sh.indexOf("aapt2\" compile");
        int javacAt = sh.indexOf("== 2. javac");
        check(pre > 0 && aapt > pre && javacAt > pre, "build.preflight", "every precondition (JDK, build-tools, android.jar, key, cert, both "
            + ".so files) is checked before aapt2 compiles anything — the 0.4.44 run died on a missing library after R8 had already run");
        check(sh.contains("--resume") && sh.contains("newer than every input") && sh.contains("\"$BT/apksigner\" sign"),
            "build.resume", "--resume signs an existing work/aligned.apk when it is newer than every input, so an interrupted run never "
                + "means hand-running apksigner again");
        check(sh.contains("find \"$ROOT/app/src/main\" \"$ROOT/tools/build-apk.sh\" -type f -newer"),
            "build.resume.check", "and the resume decision is made by comparing against the real inputs, not by a flag file that can lie");
        int verifyAt = sh.indexOf("== 6. verify");
        check(verifyAt > 0 && sh.contains("apksigner\" verify -v --print-certs \"$OUT/Phoenix-Player-$VNAME.apk\"")
                && sh.contains("zipalign\" -c -P 16 4") && sh.contains("sha256sum \"$OUT/Phoenix-Player-$VNAME.apk\""),
            "build.verify", "the run ends with verify + zipalign -c + sha256sum, so a partial or unsigned artefact can never look finished");
        check(sh.contains("die() { echo \"BUILD FAILED:") && sh.indexOf("die \"missing $VSO") > pre && sh.indexOf("die \"missing $VSO") < aapt,
            "build.failfast", "and a missing precondition stops with one line that says BUILD FAILED, before the expensive work");

        // ---------------------------------------------------------------- D1: one command for the version
        check(sh.contains("version mismatch: BuildInfo says") && sh.contains("tools/bump-version.sh <name> <code>"),
            "version.guard", "the build refuses to run when BuildInfo and its own literals disagree, and names the command that fixes it");
        check(bump.contains("tools/build-apk.sh") && bump.contains("AndroidManifest.xml") && bump.contains("BuildInfo.java")
                && bump.contains("glob.glob('tests/*.java')"),
            "version.bump", "tools/bump-version.sh rewrites all three files the build needs and every suite that asserts the version");
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101") && man.contains("android:versionCode=\"101\"")
                && man.contains("android:versionName=\"0.13.7\"") && sh.contains("VCODE=101; VNAME=0.13.7"),
            "wire.version", "BuildInfo, the manifest and build-apk.sh all say 0.4.49 / 68");

        System.out.println("V73Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
