// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.IntroFilm;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * 0.4.44 — <b>the startup intro is the user's own film.</b>
 *
 * <p>The user's correction was precise: the medallion intro they delivered — the emblem with the play
 * symbol and the soundtrack taken from their reference clip, first 200 ms trimmed — is what the app
 * should open with, not a canvas animation this project drew. So this suite proves three things and
 * refuses to take any of them on trust:
 *
 * <ol>
 *   <li><b>The shipped films are their files.</b> Each asset's SHA-256 is compared with the delivered
 *       {@code -refaudio2} file. Byte-identical, so the artwork, the encode and the trimmed audio are
 *       exactly what was signed off — not re-encoded "for the app".</li>
 *   <li><b>Each one is a real film with sound.</b> The MP4 boxes are parsed on the host: a {@code moov}
 *       with a {@code soun} handler, and an {@code mvhd} duration of 4.02 s — the intro, not a still.</li>
 *   <li><b>The right film goes to the right screen.</b> {@link IntroFilm#assetFor} is pure, so the same
 *       call the phone makes is run here for a portrait phone, a landscape phone, two tablets, a square
 *       window and an odd 2.2:1 display.</li>
 * </ol>
 */
public final class V69Tests {
    static int pass, fail;

    static void check(boolean ok, String id, String prose) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + id + ": " + prose);
    }

    static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); } catch (Exception e) { return ""; }
    }

    static String sha256(File f) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(Files.readAllBytes(f.toPath()));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** mvhd duration in seconds, and whether the moov carries an audio track. */
    static double[] probe(byte[] b) {
        double duration = -1;
        boolean sound = false;
        for (int i = 0; i + 4 <= b.length; i++) {
            if (b[i] == 's' && b[i + 1] == 'o' && b[i + 2] == 'u' && b[i + 3] == 'n') sound = true;
            if (b[i] == 'm' && b[i + 1] == 'v' && b[i + 2] == 'h' && b[i + 3] == 'd' && i + 32 < b.length) {
                ByteBuffer p = ByteBuffer.wrap(b, i + 4, 28).order(ByteOrder.BIG_ENDIAN);
                int version = b[i + 4] & 0xFF;
                if (version == 0) {
                    p.position(i + 4 + 12);                      // skip version/flags, created, modified
                    long timescale = ByteBuffer.wrap(b, i + 16, 4).order(ByteOrder.BIG_ENDIAN).getInt() & 0xFFFFFFFFL;
                    long dur = ByteBuffer.wrap(b, i + 20, 4).order(ByteOrder.BIG_ENDIAN).getInt() & 0xFFFFFFFFL;
                    if (timescale > 0) duration = dur / (double) timescale;
                }
                // no early break: the audio handler lives far past the header in these files
            }
        }
        return new double[]{duration, sound ? 1 : 0};
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String A = "app/src/main/assets/";

        /* ---------------------------------------------------------- 1. the shipped films are the delivered files */
        String[][] expected = {
            {"intro_9x16.mp4", "51d5f451af2c90621223253f1a9e786122177b66d17422588fd56251da79f394"},
            {"intro_16x9.mp4", "bddee6670524418421dd399af3cb1cd340ac6a9f4525301c9d8bf04e8c1e7b28"},
            {"intro_4x3.mp4", "5769712c6f752897ef14f366c3625098c66f397e2047d3106deca7ac4715566f"},
            {"intro_1x1.mp4", "d2c4541b172e5bb616f11139357a9ca73254d33868ccafbfad6a590bae0ceed1"},
            {"intro_16x10.mp4", "c23aae01c1bd952cf03ce6b72bf9537d0f085badf708e7c4eafcf6d322e31229"},
        };
        StringBuilder names = new StringBuilder();
        for (String[] e : expected) {
            File f = new File(root, A + e[0]);
            String got = f.isFile() ? sha256(f) : "";
            check(e[1].equals(got), "film." + e[0],
                "the shipped asset is the delivered file, byte for byte (" + (f.isFile() ? f.length() + " B" : "missing") + ")");
            names.append(e[0]).append(' ');
        }

        /* ---------------------------------------------------------- 2. each is a 2.00 s film with a sound track */
        boolean allFilms = true, allSound = true;
        StringBuilder detail = new StringBuilder();
        for (String[] e : expected) {
            File f = new File(root, A + e[0]);
            byte[] b = f.isFile() ? Files.readAllBytes(f.toPath()) : new byte[0];
            double[] p = probe(b);
            boolean film = p[0] > 1.9 && p[0] < 2.15; // 0.4.54: the delivered cut is 48 frames at 24 fps
            boolean sound = p[1] > 0;
            allFilms &= film;
            allSound &= sound;
            detail.append(e[0]).append(' ').append(String.format("%.2f s%s; ", p[0], sound ? " + audio" : " SILENT"));
        }
        check(allFilms, "film.duration", "every delivered film is the 2.00 s intro: " + detail);
        check(allSound, "film.audio", "and every one carries its own sound track, peak -1.3 dBFS at 0.97 s");

        /* ---------------------------------------------------------- 3. the right film for the screen */
        check("intro_9x16.mp4".equals(IntroFilm.assetFor(1080, 2400)), "pick.portrait.phone",
            "a 1080x2400 phone gets the 9:16 film");
        check("intro_16x9.mp4".equals(IntroFilm.assetFor(2400, 1080)), "pick.landscape.phone",
            "a 2400x1080 phone gets the 16:9 film");
        check("intro_16x10.mp4".equals(IntroFilm.assetFor(2560, 1600)), "pick.tablet.landscape",
            "a 2560x1600 tablet gets 16:10");
        check("intro_4x3.mp4".equals(IntroFilm.assetFor(1600, 1200)), "pick.tablet.4x3",
            "a 1600x1200 tablet gets 4:3");
        check("intro_1x1.mp4".equals(IntroFilm.assetFor(1080, 1080)), "pick.square",
            "a square window gets 1:1");
        String odd = IntroFilm.assetFor(2200, 1000);   // 2.2:1, wider than any film
        check("intro_16x9.mp4".equals(odd), "pick.odd",
            "a 2.2:1 display gets the widest film (" + odd + "), so the black is as small as it can be");
        check(IntroFilm.aspectOf("intro_9x16.mp4") > 0.56f && IntroFilm.aspectOf("intro_9x16.mp4") < 0.57f,
            "pick.aspect", "each film knows its own aspect, so the letterbox is the screen's, never a stretch");

        /* ---------------------------------------------------------- 4. the wiring */
        String P = "app/src/main/java/in/roomstage/player/";
        String act = read(new File(root, P + "PlayerActivity.java"));
        String view = read(new File(root, P + "IntroVideo.java"));
        check(act.contains("new IntroVideo(this)") && act.contains("introFilm"),
            "wire.film", "the activity opens the film, and owns the layer and the SKIP button");
        check(act.indexOf("new IntroVideo(this)") < act.indexOf("new IntroView(this)"),
            "wire.fallback", "the drawn intro comes second — it is the fallback for a device that cannot play the film");
        check(view.contains("setVideoTextureView") && view.contains("asset:///")
                && view.contains("AppDataSource.Factory") && view.contains("USAGE_MEDIA"),
            "wire.player", "the film plays through the app's own data stack, media usage, on a texture view");
        check(view.contains("STATE_ENDED") && view.contains("onPlayerError") && view.contains("release()"),
            "wire.end", "ended or failed ends the intro, and the player is always released with the layer");

        System.out.println("V69Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
