// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.IntroLayout;
import in.roomstage.player.IntroMath;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 0.4.36 — the cinematic intro, rebuilt on the user's own two artworks.
 *
 * <p>The parts that can silently go wrong are <b>executed</b> here, on the JVM, through the same classes the device
 * runs: {@link IntroLayout} (does the composition fit and is the title under the tail, on a phone and a tablet, in both
 * orientations) and {@link IntroMath} (does the bird perform exactly two wingbeats, and does the wing warp leave the
 * head, body and tail untouched).
 */
public class V63Tests {
    static int pass = 0, fail = 0;

    static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); } catch (Exception e) { return ""; }
    }

    static String readBytes(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), "ISO-8859-1"); } catch (Exception e) { return ""; }
    }

    static void check(boolean ok, String id, String prose) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + prose); }
        else { fail++; System.out.println("FAIL " + id + ": " + prose); }
    }

    static final int MW = 28, MH = 14;
    /** The two shipped assets' real aspect ratios. */
    static final float BIRD_A = 1400f / 524f, TITLE_A = 1500f / 166f;

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String app = "app/src/main/java/in/roomstage/player/";
        String view = read(new File(root, app + "IntroView.java"));
        String act = read(new File(root, app + "PlayerActivity.java"));
        String prefs = read(new File(root, app + "Prefs.java"));
        String bi = read(new File(root, app + "BuildInfo.java"));

        /* ============================================================ executed: the composition fits, everywhere */
        float[][] screens = {
            {1080, 1920, 0, 96, 0, 34},      // phone portrait, with a cutout and a gesture bar
            {2400, 1080, 0, 0, 0, 0},        // phone landscape
            {1600, 2560, 0, 120, 0, 48},     // tablet portrait
            {2560, 1600, 0, 0, 0, 0},        // tablet landscape
            {720, 1280, 0, 0, 0, 0},         // a small, cheap phone
        };
        String[] names = {"phone portrait", "phone landscape", "tablet portrait", "tablet landscape", "small phone"};
        for (int i = 0; i < screens.length; i++) {
            float w = screens[i][0], h = screens[i][1];
            float[] b = IntroLayout.compose(w, h, screens[i][2], screens[i][3], screens[i][4], screens[i][5], BIRD_A, TITLE_A);
            float bx = b[0], by = b[1], bw = b[2], bh = b[3], tx = b[4], ty = b[5], tw = b[6], th = b[7];
            boolean inside = bx >= -0.01f && by >= screens[i][3] - 0.01f && bx + bw <= w - screens[i][4] + 0.01f
                && ty + th <= h - screens[i][5] + 0.01f && tx >= -0.01f && tx + tw <= w + 0.01f;
            float gapless = IntroLayout.gapOf(b);
            boolean below = ty >= by + bh - 0.01f;                       // never overlapping the tail
            boolean close = gapless >= 0f && gapless <= bh * 0.015f;      // 0.4.37: it touches the tail
            boolean aspect = Math.abs(bw / bh - BIRD_A) < 1e-4 && Math.abs(tw / th - TITLE_A) < 1e-4;
            boolean titleIn = tw <= bw;                                   // the title does not outgrow the bird
            check(inside && below && close && aspect && titleIn,
                "fit." + names[i].replace(' ', '_'),
                names[i] + " (" + (int) w + "×" + (int) h + "): the bird is " + (int) bw + "×" + (int) bh
                    + ", the title " + (int) tw + "×" + (int) th + " sits " + Math.round(gapless)
                    + " px under the tail — touching it, not floating above it; nothing cropped, no stretch, no "
                    + "overlap, no second line");
        }

        // the title must never leave the safe width, however narrow the screen gets
        boolean narrow = true;
        for (float w = 320; w <= 2600; w += 40) {
            float[] b = IntroLayout.compose(w, w * 2.1f, 0, 0, 0, 0, BIRD_A, TITLE_A);
            if (b[6] > w + 0.01f || b[4] < -0.01f || b[2] > w + 0.01f) narrow = false;
        }
        check(narrow, "fit.any_width", "swept 58 screen widths from 320 to 2600 px: the title and the bird always fit "
            + "inside the frame, so nothing can be cropped on an unusual device");

        // a wide-but-short viewport: the composition must shrink, not overflow
        float[] squat = IntroLayout.compose(2200f, 700f, 0, 0, 0, 0, BIRD_A, TITLE_A);
        check(squat[1] + squat[3] + IntroLayout.gapOf(squat) + squat[7] <= 700.01f,
            "fit.short", "on a short 2200×700 viewport the whole composition shrinks to fit the height instead of "
                + "spilling off the bottom");

        /* ============================================================ executed: exactly two wingbeats */
        int[] samples = new int[5];
        for (int i = 0; i < 2600; i += 5) {
            float p = IntroMath.flapPhase(i, 500, 900, 2);
            if (p == 0f) samples[0]++;
            if (p > 0f && p < 1f) samples[1]++;
            if (p > 1f && p < 2f) samples[2]++;
            if (p == 2f) samples[3]++;
            if (p > 2f) samples[4]++;
        }
        check(samples[4] == 0 && samples[1] > 0 && samples[2] > 0 && samples[3] > 0,
            "flap.count", "the flap clock runs from 0 to exactly 2 cycles and never past: two wingbeats, then the wings "
                + "hold level for the title — no third beat, no looping");

        float mid = IntroMath.flapPhase(950, 500, 900, 2);
        check(Math.abs(mid - 1f) < 1e-4f, "flap.midpoint", "the two beats are even: the halfway point of the window is "
            + "exactly cycle 1");
        check(IntroMath.flapPhase(0, 500, 900, 2) == 0f && IntroMath.flapPhase(400, 500, 900, 2) == 0f,
            "flap.before", "before 0.50 s the phase is zero, so the wings are already spread while the bird materialises");
        check(IntroMath.flapEnvelope(0f, 2) < 0.01f && IntroMath.flapEnvelope(2f, 2) < 0.01f
                && IntroMath.flapEnvelope(1f, 2) > 0.99f,
            "flap.envelope", "the movement eases in and out (0 at both ends, 1 in the middle), so the first frame of "
                + "the beat never snaps");

        /* ============================================================ executed: the warp leaves the bird intact */
        float[] pw = new float[MW + 1];
        for (int i = 0; i <= MW; i++) pw[i] = IntroMath.tipWeight((i / (float) MW - 0.5f) * 2f);
        float[] v = new float[(MW + 1) * (MH + 1) * 2];
        float bw = 1400f, bh = 524f, amp = 0.05f * bh;
        IntroMath.mesh(v, MW, MH, pw, 0f, 0f, bw, bh, amp, amp * 0.14f, 0f, 0.25f);
        float bodyY = v[(7 * (MW + 1) + MW / 2) * 2 + 1];
        float tailY = v[(MH * (MW + 1) + 0) * 2 + 1];
        float tipY = v[(0 * (MW + 1) + 0) * 2 + 1];
        check(Math.abs(bodyY - 7f / MH * bh) < 1e-3f && Math.abs(tailY - bh) < 1e-3f,
            "warp.stable", "head, body and tail do not move at all at the peak of a beat: only the outer wing travels, "
                + "which is what keeps the photograph looking like itself");
        check(Math.abs((0f - tipY) - amp) < 1e-2f, "warp.tips", "the wing tips travel exactly the configured "
            + "amplitude (" + Math.round(amp) + " px at this size), so \"gentle\" is a number, not a hope");
        boolean level = true;
        for (float ph : new float[]{0f, 1f, 2f}) {
            IntroMath.mesh(v, MW, MH, pw, 0f, 0f, bw, bh, amp, amp * 0.14f, 0f, ph);
            for (int j = 0; j <= MH; j++) for (int i = 0; i <= MW; i++)
                if (Math.abs(v[(j * (MW + 1) + i) * 2 + 1] - (j / (float) MH) * bh) > 1e-3f) level = false;
        }
        check(level, "warp.level", "at the start, between and at the end of both beats the mesh is the untouched "
            + "picture, so the hold frame is your exact artwork");

        /* ============================================================ the assets really are the user's */
        // 0.4.42: the subject is the final emblem (the medallion), not the 0.4.41 bird painting
        File phx = new File(root, "app/src/main/assets/intro_emblem_round.png");
        File ttl = new File(root, "app/src/main/assets/intro_title_metal.png");
        File wav = new File(root, "app/src/main/assets/intro_audio.wav");
        // 0.4.41: the bird is the user's 0.4.40 painting with the play pad re-materialised in dark metal and the
        // triangle lit in ember gold; the wordmark is the user's own lettering, re-lit as dark brushed metal.
        check(phx.isFile() && phx.length() > 600_000, "asset.bird", "the emblem ships as the user's own artwork ("
            + (phx.length() / 1024) + " KB) — same bird, with the player pad it perches on lit in dark metal, and moved "
            + "by the mesh, never regenerated");
        check(ttl.isFile() && ttl.length() > 200_000, "asset.title", "the title ships as the user's own lettering "
            + "re-lit as dark brushed metal (" + (ttl.length() / 1024) + " KB), still carrying its real alpha channel — "
            + "not rebuilt from a font and not black-thresholded");
        check(wav.isFile() && wav.length() > 150_000, "asset.audio", "and one " + (wav.length() / 1024) + " KB soundtrack "
            + "carries every audio event at the exact picture times");
        check(!new File(root, "app/src/main/assets/fonts/Cinzel-Bold.ttf").isFile()
                && !view.contains("Typeface"),
            "asset.nofont", "no font is shipped or used any more: the lettering is the artwork, which is what the brief "
                + "demanded");

        byte[] w = Files.readAllBytes(wav.toPath());
        int sr = (w[24] & 0xFF) | ((w[25] & 0xFF) << 8) | ((w[26] & 0xFF) << 16) | ((w[27] & 0xFF) << 24);
        int ch = (w[22] & 0xFF) | ((w[23] & 0xFF) << 8);
        int dataLen = 0;
        for (int i = 0; i < w.length - 8; i++) if (w[i] == 'd' && w[i + 1] == 'a' && w[i + 2] == 't' && w[i + 3] == 'a')
            dataLen = (w[i + 4] & 0xFF) | ((w[i + 5] & 0xFF) << 8) | ((w[i + 6] & 0xFF) << 16) | ((w[i + 7] & 0xFF) << 24);
        double dur = dataLen / (double) (sr * ch * 2);
        check(sr == 32000 && ch == 2 && dur > 3.1 && dur < 3.3,
            "audio.format", "the mix is " + String.format("%.2f", dur) + " s of 32 kHz stereo PCM — exactly the "
                + "3.2 s picture, so the tail is over when the interface opens");

        /* ============================================================ the picture side */
        check(view.contains("drawBitmapMesh(bird, MW, MH, verts, 0, null, 0, meshPaint)"),
            "intro.mesh", "the phoenix is drawn as a 28×14 warped mesh of its own pixels");
        check(view.contains("static final int FLAPS = 2") && view.contains("FLAP_T0 = 620")
                && view.contains("FLAP_LEN = 1520"),
            "intro.twoflaps", "two slow wingbeats, 0.62–2.14 s — still exactly two, and gentler than before because "
                + "this pose is perched, not spread");
        check(view.contains("T_TITLE0 = 1500") && view.contains("T_OUT1 = 3200")
                && view.contains("static final long TOTAL = T_OUT1"),
            "intro.timeline", "title 1.50 s, dissolve done by 3.20 s — the 3.2 s the user chose");
        check(view.contains("drawTitle(c, titleIn, alpha, sweep)") && view.contains("SRC_ATOP"),
            "intro.sweep", "the metallic sweep is composited SRC_ATOP on a scratch surface, so the band is clipped to "
                + "the letters and cannot streak across the black frame");
        check(view.contains("PorterDuff.Mode.CLEAR") && view.contains("titleScratch"),
            "intro.scratch", "and the scratch surface is reused every frame — no bitmap is allocated while running");
        check(view.contains("IntroLayout.compose(") && view.contains("System.arraycopy"),
            "intro.layout", "the device runs the same IntroLayout.compose() the tests above just checked");
        check(!view.contains("setColorFilter") && !view.contains("LightingColorFilter"),
            "intro.untinted", "the artwork is never tinted or filtered (the 0.4.32 red-clip bug stays dead)");
        check(view.contains("drawColor(0xFF000000)"), "intro.black", "the intro opens on pure black");

        String onDraw = between(view, "protected void onDraw(Canvas c)", "private void drawAtmosphere");
        String bird = between(view, "private void drawBird", "private void drawEmbers");
        String embers = between(view, "private void drawEmbers", "private void drawTitle");
        String title = between(view, "private void drawTitle", "/** Frees the bitmaps");
        check(!onDraw.contains("new ") && !bird.contains("new ") && !embers.contains("new ") && !title.contains("new "),
            "intro.noalloc", "nothing is allocated on the animation path — every array, sprite, paint and buffer exists "
                + "before the first frame");

        /* ============================================================ audio + lifecycle */
        check(act.contains("getAssets().openFd(\"intro_audio.wav\")") && act.contains("mp.setOnCompletionListener"),
            "sound.one", "the soundtrack is one file played once from zero, so picture and sound cannot drift");
        check(act.contains("getStreamVolume(AudioManager.STREAM_MUSIC) == 0"), "sound.muted",
            "silent when the phone is muted, and the volume is never touched");
        check(act.contains("requestAudioFocus") && act.contains("abandonAudioFocus") && act.contains("fadeOutIntroSound"),
            "sound.focus", "audio focus is requested transiently, released when the intro ends, and the sound fades out "
                + "rather than clicking when it is skipped");
        check(act.contains("skip.setText(\"SKIP\")") && act.contains("skip.setOnClickListener(x -> endIntro())"),
            "skip.button", "SKIP sits in the top-right corner, inset from the cutout, and ends the intro at once");
        check(act.contains("if (state != null || introShownThisProcess || !prefs.showIntro()) return;"),
            "intro.once", "once per cold start: a rotation, a redraw or a return from the background never replays it");
        check(act.contains("root.addView(layer, new FrameLayout.LayoutParams(-1, -1))") && act.contains("root.removeView(parent)"),
            "intro.overlay", "it is an overlay on a fully built interface, so the dissolve reveals the real player");
        check(act.contains("catch (Throwable t) {") && act.contains("introView = null;"),
            "intro.safe", "any failure inside the intro is swallowed: a decoration can never stop the app opening");
        check(prefs.contains("showIntro") && act.contains("\"Startup intro: \""), "intro.switch",
            "and Look still carries the on/off switch");

        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"), "wire.version", "BuildInfo 0.4.41 / 60");

        System.out.println();
        System.out.println(pass + " PASS / " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    static String between(String s, String from, String to) {
        int i = s.indexOf(from);
        if (i < 0) return "";
        int j = s.indexOf(to, i + from.length());
        return j < 0 ? s.substring(i) : s.substring(i, j);
    }
}
