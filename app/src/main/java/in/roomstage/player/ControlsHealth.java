// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.13.1 — every control must be able to say why it did nothing. Pure, so the rule is arguable on a desktop.
 *
 * <p><b>The complaint behind this class.</b> "Sometimes they work and sometimes not; in info they appear sometimes,
 * not in others." Both halves are one fault: a control whose action is conditional — seek needs a length, tracks need
 * tracks, picture-in-picture needs the phone to support it — used to swallow the tap in silence, and Details printed
 * a row for it or did not depending on the same condition. A button that does nothing and says nothing is
 * indistinguishable from a broken button, and a row that appears and disappears looks like a bug even when it is
 * telling the truth.</p>
 *
 * <p>The rule is now: <b>the control is always there, it is always listed, and when it cannot act it says why in one
 * plain line.</b> {@link #blocked} is the single place that decides; the tap path and Details both read it, so the
 * information on screen and the behaviour of the button cannot disagree.</p>
 */
public final class ControlsHealth {

    /** The state the controls are judged against. Filled from the player and the activity; no Android types. */
    public static final class Facts {
        public boolean hasFile;         // a film is open
        public boolean hasPlayer;       // the player object exists
        public boolean playing;
        public boolean seekable;        // this media can be seeking (not a live stream)
        public long durationMs;
        public int audioTracks;         // tracks in the current item's track list
        public int textTracks;
        public int chapters;
        public boolean pipSupported;
        public boolean screenReadable;  // false for protected video: the picture cannot be copied out
        public boolean locked;          // touch lock is on

        public static Facts none() { return new Facts(); }
    }

    private ControlsHealth() { }

    /**
     * Why this control cannot act right now, in plain words, or {@code null} when it can.
     * Never returns a reason for a control that opens a settings panel: a panel is always worth opening.
     */
    public static String blocked(String id, Facts f) {
        if (id == null) return "unknown control";
        if (f == null) f = Facts.none();
        boolean film = f.hasFile && f.hasPlayer;
        switch (id) {
            // always live: navigating, opening a panel, changing a setting
            case "back": case "title": case "more": case "details": case "sound": case "mode":
            case "lock": case "rotate": case "sparkle": case "play": case "fit": case "zoom":
                return null;
            case "chapter":
                if (!film) return "Open a film first";
                return f.chapters > 0 || f.durationMs > 0 ? null : "This film has no chapters and no length yet";
            case "audio":
                if (!film) return "Open a film first";
                return f.audioTracks > 0 ? null : "This film has no audio track (or it has not loaded yet)";
            case "subs":
                if (!film) return "Open a film first";
                return f.textTracks > 0 ? null : "This film has no subtitle track \u2014 you can still load an outside file";
            case "rew": case "fwd":
                if (!film) return "Open a film first";
                if (!f.seekable) return "This is a live stream: there is nothing to seek in";
                return f.durationMs > 0 ? null : "The film has no length yet \u2014 give it a second to load";
            case "speed":
                if (!film) return "Open a film first";
                if (!f.seekable) return "Speed needs a film with a length, not a live stream";
                return f.durationMs > 0 ? null : "The film has no length yet";
            case "repeat":
                return film ? null : "Open a film first";
            case "ab":
                if (!film) return "Open a film first";
                return f.durationMs > 0 ? null : "A-B repeat needs a film with a length";
            case "camera":
                if (!film) return "Open a film first";
                return f.screenReadable ? null : "Protected video: Android does not allow the picture to be copied";
            case "sync":
                if (!film) return "Open a film first";
                return f.audioTracks > 0 ? null : "Sync needs an audio track to line the picture up with";
            case "pip":
                if (!f.pipSupported) return "This phone does not offer picture-in-picture";
                return film ? null : "Open a film first";
            case "hz":
                if (!film) return "Open a film first";
                return f.durationMs > 0 ? null : "No frame rate to match yet";
            default:
                return null;   // a control this class does not know is not silently declared broken
        }
    }

    /** One word for the Details list: the control works, or the reason it does not. */
    public static String describe(String id, Facts f) {
        String why = blocked(id, f);
        return why == null ? "ready" : why;
    }

    /** How many of the given controls can act right now (Details summary line). */
    public static int readyCount(String[] ids, Facts f) {
        int n = 0;
        for (String id : ids) if (blocked(id, f) == null) n++;
        return n;
    }
}
