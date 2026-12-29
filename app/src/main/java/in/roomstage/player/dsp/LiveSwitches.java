package in.roomstage.player.dsp;

/**
 * 0.5.2 (listener report: "the stereo fold and evening mode buttons misbehaving, sometimes don't switch on or off").
 *
 * <p>Before this class, every panel switch was a volatile field on the audio processor, but the DSP objects behind
 * them only read their flag in {@code onFlush()} -- that is, when the stream was reconfigured. Turning evening mode
 * or speaker virtualisation on mid-playback therefore did nothing at all until the player was rebuilt, which is
 * exactly what "not working in real time" feels like: the switch moves, the sound does not.
 *
 * <p>This is the single place that pushes a switch onto the running graph. It is called once per block, on the audio
 * thread, from {@code RoomStageAudioProcessor.queueInput}; the DSP objects it touches read those fields on the same
 * block, so the effect is audible within the block that the tap happened in (<= ~5 ms at 48 kHz for the fold's
 * analysis hop, immediate for the gains).
 *
 * <p>The fold itself is the one switch that cannot be finished here: a stereo source has to become a six-channel
 * bed, which changes the engine's channel count and so needs a reconfiguration. That path keeps its rebuild, but the
 * rebuild is now guaranteed to run (see {@code PlayerActivity.freezeForRebuild}) instead of waiting forever on a
 * frame copy that may never arrive.
 *
 * <p>Kept free of Android types on purpose: the host suite exercises it directly.
 */
public final class LiveSwitches {

    private LiveSwitches() {
    }

    /**
     * Writes the switch state onto the running DSP objects. Called per block; cheap (a few compares and stores).
     *
     * @return the evening-mode state that this block should be rendered with, so the caller does not re-read a field
     *         that another thread may have changed half way through the block
     */
    public static boolean sync(boolean eveningOn, float targetLufs, LoudnessMeter.Gain evening,
                               boolean xtcOn, CrosstalkCancel xtc,
                               float fitWidth, float fitTrimDb, SpatialUnmix fold) {
        return sync(eveningOn, targetLufs, evening, xtcOn, xtc, fitWidth, fitTrimDb,
                fold == null ? 1f : fold.strength(), fold);
    }

    /** The processor's per-block form also carries the live fold-depth control. */
    public static boolean sync(boolean eveningOn, float targetLufs, LoudnessMeter.Gain evening,
                               boolean xtcOn, CrosstalkCancel xtc,
                               float fitWidth, float fitTrimDb, float foldStrength, SpatialUnmix fold) {
        if (evening != null) {
            if (evening.enabled != eveningOn) evening.enabled = eveningOn;
            evening.targetLufs = targetLufs;
        }
        if (xtc != null && xtc.enabled() != xtcOn) {
            xtc.setEnabled(xtcOn);
            xtc.reset();                       // a fresh toggle must not drag stale delay-line content through
        }
        if (fold != null) {
            fold.setFit(fitWidth, fitTrimDb);
            fold.setStrength(foldStrength);
        }
        return eveningOn;
    }
}
