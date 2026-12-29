// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.audio.AudioFx;
import in.roomstage.player.audio.SourceLadder;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;

/**
 * 0.4.42 — "Convert video to audio…" died with a toast that said
 * <b>{@code ContentDataSource$ContentDataSourceException}</b>: the class name of a Media3 data source,
 * printed because the exception carries no message. The user asked for the feature to work, and this
 * suite is the proof, in three parts.
 *
 * <h3>1 · The sentence</h3>
 * <p>The toast is now written by {@link AudioFx#convertError}, which walks the whole exception chain and
 * answers one of three things a person can act on: not allowed to read the file, file gone, or the
 * reader's own reason. The critical property — the one that produced the screenshot — is that
 * {@code Outer$InnerException} can never be the entire answer again: the package goes, the
 * {@code Outer$} prefix goes, and the case has to reach one of the three sentences.</p>
 *
 * <h3>2 · The path out of a document id</h3>
 * <p>Rung 3 of the reader is "read the real file". A documents URI carries the path in its own id, and
 * {@code pathFromDocId} maps it — {@code primary:Movies/a.mkv} on internal storage, {@code 1B0F-2C3D:x}
 * on a card, and nothing at all for ids that are not a path. This is pure string work, so it is tested
 * here exactly as it runs on the phone.</p>
 *
 * <h3>3 · The wiring</h3>
 * <p>Source greps, because the mistake being fixed was a <em>wiring</em> mistake: the converter opened a
 * {@code content://} video exactly one way. If a later change puts the single data source back, or the
 * converter stops printing the sentence, or the emblem stops being used where the user sees it, these
 * checks fail.</p>
 */
public final class V68Tests {
    static int pass, fail;

    static void check(boolean ok, String id, String prose) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + id + ": " + prose);
    }

    static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); } catch (Exception e) { return ""; }
    }

    /** Stand-in for Media3's inner class: the name the user actually saw. */
    static final class ContentDataSource {
        static final class ContentDataSourceException extends IOException {
            ContentDataSourceException(String m) { super(m); }
        }
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");

        /* ------------------------------------------------------------ 1. the sentence */
        // the screenshot case: the deepest cause is Media3's inner class with no message at all
        String s1 = AudioFx.convertError(
            new IOException("No way to read clip.mp4", new ContentDataSource.ContentDataSourceException((String) null)),
            "clip.mp4");
        check(s1.contains("clip.mp4") && s1.contains("No way to read clip.mp4"),
            "error.keeps.reason", "the deepest real message survives, so the user learns something: \"" + s1 + "\"");
        check(!s1.contains("$") && !s1.contains("ContentDataSourceException") && !s1.contains("androidx."),
            "error.clean.type", "no package, no $, no raw type name anywhere in the sentence");

        // and when the whole chain is silent, the answer is still a sentence, not a class name
        String s1b = AudioFx.convertError(new ContentDataSource.ContentDataSourceException((String) null), "clip.mp4");
        check(s1b.contains("could not be read") && s1b.contains("Open video") && !s1b.contains("$")
                && !s1b.contains("ContentDataSourceException"),
            "error.silent.chain", "a chain with no words at all answers with an instruction: \"" + s1b + "\"");

        IOException denied = new IOException("open failed: EACCES (Permission denied)",
            new SecurityException("Permission Denial: reading content://media/external/video/media/9911"));
        String s2 = AudioFx.convertError(denied, "Trip.mkv");
        check(s2.contains("isn't allowed to read") && s2.contains("Trip.mkv"),
            "error.permission", "\"EACCES\" anywhere in the chain becomes the permission sentence: \"" + s2 + "\"");

        String s3 = AudioFx.convertError(new FileNotFoundException("open failed: ENOENT (No such file or directory)"), null);
        check(s3.contains("moved or been deleted") && s3.contains("this video"),
            "error.gone", "a missing file is answered as moved/deleted, with a noun when the name is unknown: \"" + s3 + "\"");

        String s4 = AudioFx.convertError(new IOException("This file has no audio track"), "sound.webm");
        check(s4.contains("no audio track"),
            "error.own.words", "a reader that already explained itself keeps its words: \"" + s4 + "\"");

        String s5 = AudioFx.convertError(
            new IOException("Unable to open content: content://com.android.externalstorage.documents/document/primary%3AMovies%2FBig%20Film.mkv",
                new ContentDataSource.ContentDataSourceException("Unable to open content: content://x/y.mp4")), "Big Film.mkv");
        check(!s5.contains("content://") && s5.length() < 220,
            "error.no.uri", "a document id is replaced by \"the file\" and the sentence stays toast-sized ("
                + s5.length() + " chars)");

        /* ------------------------------------------------------------ 2. document id → path */
        check("/storage/emulated/0/Movies/a.mkv".equals(SourceLadder.pathFromDocId("primary:Movies/a.mkv")),
            "path.primary", "primary:Movies/a.mkv → /storage/emulated/0/Movies/a.mkv");
        check("/storage/1B0F-2C3D/Films/b.mkv".equals(SourceLadder.pathFromDocId("1B0F-2C3D:Films/b.mkv")),
            "path.card", "a card volume id maps to /storage/<volume>/… ");
        check(SourceLadder.pathFromDocId("primary") == null
                && SourceLadder.pathFromDocId(":x") == null
                && SourceLadder.pathFromDocId("primary:") == null
                && SourceLadder.pathFromDocId(null) == null,
            "path.junk", "ids that are not a path answer null, so the rung simply fails instead of guessing");

        /* ------------------------------------------------------------ 3. the wiring */
        String src = "app/src/main/java/in/roomstage/player/";
        String reader = read(new File(root, src + "audio/TolerantReader.java"));
        String convert = read(new File(root, src + "audio/AudioConvert.java"));
        String activity = read(new File(root, src + "PlayerActivity.java"));
        String ladder = read(new File(root, src + "audio/SourceLadder.java"));
        String view = read(new File(root, src + "IntroView.java"));

        check(ladder.contains("VIA_PLAYBACK") && ladder.contains("VIA_FD") && ladder.contains("VIA_PATH") && ladder.contains("VIA_COPY"),
            "ladder.four.ways", "the reader tries the playback stack, a file descriptor, the path and a cache copy, in that order");
        check(reader.contains("new SourceLadder(ctx, uri)") && !reader.contains("new DefaultDataSource("),
            "ladder.used", "the converter reads through the ladder — and never through one bare DefaultDataSource again");
        check(convert.contains("AudioFx.convertError(e, who)") && convert.contains("AudioFx.convertError(e, displayName(ctx, uri))")
                && !convert.contains("e.getClass().getSimpleName()"),
            "convert.sentence", "both the failed run and the failed probe report through convertError, never a class name");
        check(activity.contains("err = AudioFx.convertError(") && !activity.contains("\"Can't read this file: \""),
            "dialog.sentence", "the Trim note shows the sentence itself, not \"Can't read this file: \" + sentence");

        /* the emblem, where the user sees it */
        File emblem = new File(root, "app/src/main/assets/intro_emblem_round.png");
        File inApp = new File(root, "app/src/main/res/drawable-nodpi/ic_phoenix_fg.png");
        check(emblem.isFile() && inApp.isFile()
                && !new File(root, "app/src/main/assets/intro_phoenix_ember.png").exists()
                && !new File(root, "app/src/main/res/drawable-nodpi/ic_phoenix_fg.webp").exists(),
            "emblem.assets", "the intro and the play-button effects both carry the emblem, and the two superseded "
                + "pictures are gone (one resource name, one picture)");
        check(view.contains("intro_emblem_round.png") && view.contains("roundEmblem ? 0f")
                && view.contains("roundEmblem ? 0.50f"),
            "emblem.flat", "the intro draws it on a flat mesh (a coin must not flap), with its light behind the disc");

        System.out.println("V68Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
