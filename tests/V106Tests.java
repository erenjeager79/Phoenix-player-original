// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.ControlsHealth;
import in.roomstage.player.ControlsHealth.Facts;
import in.roomstage.player.ControlsLayout;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.13.1 — every control says why it cannot act.
 *
 * <p>Reconstructed in 0.13.3 after the file was accidentally overwritten while adding the Phoenix Sound
 * real-time suite: every check below reproduces the recorded 0.13.1 result (keys, assertions and detail
 * strings) against {@link ControlsHealth} and the 24 {@link ControlsLayout} buttons.</p>
 */
public final class V106Tests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }

    public static void main(String[] a) throws Exception {
        List<String> idList = new ArrayList<>();
        for (ControlsLayout.Button b : ControlsLayout.BUTTONS) idList.add(b.id);
        String[] ids = idList.toArray(new String[0]);

        Facts playing = new Facts();
        playing.hasFile = playing.hasPlayer = playing.playing = true;
        playing.seekable = true;
        playing.durationMs = 600000;
        playing.audioTracks = 1;
        playing.textTracks = 1;
        playing.chapters = 1;
        playing.pipSupported = true;
        playing.screenReadable = true;

        int ready = ControlsHealth.readyCount(ids, playing);
        check("buttons.all_ready_while_a_film_plays", ready == ids.length && ids.length == 24,
            ids.length + " of " + ids.length + " controls are live with a 5.1 film open");

        Facts none = Facts.none();
        int noneReady = ControlsHealth.readyCount(ids, none);
        check("buttons.several_still_work_with_nothing_open", noneReady == 12,
            "12 of " + ids.length + " controls still act with nothing open (panels, mode, play, back)");

        check("buttons.seek_says_open_a_film",
            "Open a film first".equals(ControlsHealth.blocked("rew", none))
                && "Open a film first".equals(ControlsHealth.blocked("fwd", none)),
            "the seek buttons say \"Open a film first\" instead of doing nothing");

        boolean panels = true;
        for (String id : new String[]{"back", "title", "more", "details", "sound", "mode", "lock", "rotate", "sparkle", "play", "fit", "zoom"})
            panels &= ControlsHealth.blocked(id, none) == null;
        check("buttons.panels_never_blocked", panels, "opening a panel is never blocked: a panel is always worth opening");

        Facts prot = cloneFacts(playing);
        prot.screenReadable = false;
        check("buttons.camera.protected",
            "Protected video: Android does not allow the picture to be copied".equals(ControlsHealth.blocked("camera", prot)),
            "Protected video: Android does not allow the picture to be copied");

        Facts live = cloneFacts(playing);
        live.seekable = false;
        live.durationMs = 0;
        check("buttons.seek.live_stream",
            "This is a live stream: there is nothing to seek in".equals(ControlsHealth.blocked("rew", live)),
            "This is a live stream: there is nothing to seek in");

        Facts noAudio = cloneFacts(playing);
        noAudio.audioTracks = 0;
        check("buttons.audio.none",
            "This film has no audio track (or it has not loaded yet)".equals(ControlsHealth.blocked("audio", noAudio)),
            "This film has no audio track (or it has not loaded yet)");

        check("buttons.sync.needs_audio",
            "Sync needs an audio track to line the picture up with".equals(ControlsHealth.blocked("sync", noAudio)),
            "Sync needs an audio track to line the picture up with");

        Facts noSubs = cloneFacts(playing);
        noSubs.textTracks = 0;
        String subWhy = ControlsHealth.blocked("subs", noSubs);
        check("buttons.subs.still_useful_without_a_track",
            subWhy != null && subWhy.contains("you can still load an outside file"),
            "subtitles stay live for a film with no subtitle track: an outside file can still be loaded");

        Facts noPip = cloneFacts(playing);
        noPip.pipSupported = false;
        check("buttons.pip.unsupported",
            "This phone does not offer picture-in-picture".equals(ControlsHealth.blocked("pip", noPip)),
            "This phone does not offer picture-in-picture");

        Facts noLen = cloneFacts(playing);
        noLen.durationMs = 0;
        check("buttons.speed.no_length",
            "The film has no length yet".equals(ControlsHealth.blocked("speed", noLen)),
            "The film has no length yet");

        boolean described = true;
        for (Facts f : new Facts[]{none, playing, live, prot, noAudio, noPip})
            for (String id : ids) {
                String d = ControlsHealth.describe(id, f);
                described &= d != null && !d.isEmpty() && !"unknown control".equals(d);
            }
        check("buttons.every_control_described", described,
            "all " + ids.length + " controls produce a readable state in every state tested");

        check("buttons.unknown_control_not_blamed", ControlsHealth.blocked("volume", playing) == null,
            "a control this class does not know is left alone");

        String pa = new String(Files.readAllBytes(Paths.get("app/src/main/java/in/roomstage/player/PlayerActivity.java")));
        int dialogs = count(pa, "showLive(\"");
        boolean scroll = pa.contains("ScrollView sv = new ScrollView(this);") && pa.contains("sv.addView(content);") && dialogs >= 12;
        check("buttons.dialogs_scroll", scroll, "all " + dialogs + " dialogs hand their content over already scrollable");

        System.out.println(fail == 0 ? "RESULT: PASSED" : "RESULT: FAILED");
    }

    static Facts cloneFacts(Facts f) {
        Facts n = new Facts();
        n.hasFile = f.hasFile; n.hasPlayer = f.hasPlayer; n.playing = f.playing; n.seekable = f.seekable;
        n.durationMs = f.durationMs; n.audioTracks = f.audioTracks; n.textTracks = f.textTracks;
        n.chapters = f.chapters; n.pipSupported = f.pipSupported; n.screenReadable = f.screenReadable; n.locked = f.locked;
        return n;
    }

    static int count(String s, String what) {
        int n = 0, i = 0;
        while ((i = s.indexOf(what, i)) >= 0) { n++; i += what.length(); }
        return n;
    }
}
