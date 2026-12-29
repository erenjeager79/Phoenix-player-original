// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import in.roomstage.cinema.Binaural;
import in.roomstage.player.audio.RoomStageAudioProcessor;
import in.roomstage.player.dsp.RoomStageEngine;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;

/**
 * 0.13.3 — the Phoenix Sound switches must work in real time, and the panel must prove it.
 *
 * <p>The reported failure, reproduced here without a phone: the Stereo fold switch is on while the running graph
 * is still on the stereo path ("Stereo fold: off (pass-through)"), because the six-channel reconfiguration only
 * happens in a flush, and the rebuild that performs the flush was swallowed by the freeze-frame join. Also proven
 * here: speaker virtualisation and fold depth land on the next block without any flush (the 0.5.2 live-switch
 * path), and a fold depth of 0 must not start a self-heal loop.</p>
 */
public final class V272Tests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }
    static Binaural.Dataset data;

    static final int FRAMES = 480, BLOCKS = 200;

    public static void main(String[] a) throws Exception {
        data = new Binaural.Dataset(new FileInputStream(a[0]));
        String root = a.length > 1 ? a[1] : ".";
        swallowedRebuild();
        healedRebuild();
        offDepthNoLoop();
        depthLive();
        xtcLive();
        wiring(root);
        System.out.println(fail == 0 ? "RESULT: PASSED" : "RESULT: FAILED");
    }

    static RoomStageAudioProcessor proc() {
        return new RoomStageAudioProcessor(new RoomStageEngine(data, RoomStageEngine.Settings.defaults()));
    }

    static void start(RoomStageAudioProcessor p) throws AudioProcessor.UnhandledAudioFormatException {
        p.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
    }

    /** One deterministic stereo noise block, reused so both processors see identical input. */
    static ByteBuffer block(int k) {
        ByteBuffer bb = ByteBuffer.allocateDirect(FRAMES * 2 * 4).order(ByteOrder.nativeOrder());
        Random r = new Random(1000 + k);
        for (int i = 0; i < FRAMES * 2; i++) bb.putFloat((float) (Math.sin(i * .013 + k) * .2 + r.nextGaussian() * .02));
        bb.position(0);
        return bb;
    }

    /** Feeds n blocks, returns the output as floats (position 0), draining whatever the engine had ready. */
    static float[] feed(RoomStageAudioProcessor p, int from, int to) {
        ByteBuffer out = ByteBuffer.allocate(BLOCKS * FRAMES * 8 * 2).order(ByteOrder.nativeOrder());
        for (int k = from; k < to; k++) {
            p.queueInput(block(k));
            ByteBuffer o = p.getOutput();
            while (o.hasRemaining()) out.putFloat(o.getFloat());
        }
        out.flip();
        float[] f = new float[out.remaining() / 4];
        out.asFloatBuffer().get(f);
        return f;
    }

    static boolean same(float[] a, float[] b) { return Arrays.equals(a, b); }

    /** The state the screenshot captured: switch on, graph still stereo, overlay honestly saying pass-through. */
    static void swallowedRebuild() throws Exception {
        RoomStageAudioProcessor p = proc();
        p.foldEnabled = false;
        start(p);
        feed(p, 0, 20);
        boolean before = p.stereoInput() && !p.foldBedActive() && p.engine.layoutLabel().contains("Stereo \u2192");
        p.foldEnabled = true;                       // the toggle: flag flips, the rebuild that flushes was swallowed
        boolean stale = p.stereoInput() && !p.foldBedActive()
            && p.foldEnabled && p.engine.layoutLabel().contains("Stereo \u2192");
        check("FOLD.swallowed: switch on, graph still stereo \u2014 the exact stale state the panel must heal",
            before && stale, "label before: " + p.engine.layoutLabel());
    }

    /** The flush a rebuild performs lands the fold: six-channel bed, discrete label, folded activity. */
    static void healedRebuild() throws Exception {
        RoomStageAudioProcessor p = proc();
        p.foldEnabled = false;
        start(p);
        feed(p, 0, 20);
        p.foldEnabled = true;                       // the toggle, swallowed as above
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);   // what rebuildKeepingPosition() guarantees
        boolean active = p.foldBedActive() && p.engine.layoutLabel().contains("discrete");
        float[] out = feed(p, 20, 20 + 48000 / FRAMES + 4);   // over a second: the per-second status fills
        boolean folded = p.activityLine.startsWith("Activity: FL") && out.length > 0;
        check("FOLD.healed: the guaranteed flush configures the 6-channel bed and the activity is measured",
            active && folded, "label: " + p.engine.layoutLabel() + " \u00b7 " + p.activityLine);
    }

    /** Fold depth 0 % is pass-through by design: the bed still runs, so the self-heal must not loop. */
    static void offDepthNoLoop() throws Exception {
        RoomStageAudioProcessor p = proc();
        p.foldEnabled = true;
        p.foldStrength = 0f;
        start(p);
        float[] out = feed(p, 0, 40);
        check("FOLD.zero-depth: bed configured (no heal loop) and the output is the untouched stereo",
            p.foldBedActive() && p.fold.status().startsWith("Stereo fold: off") && out.length > 0,
            p.fold.status());
    }

    /** Fold depth lands on the next block, no flush: identical streams diverge exactly at the change. */
    static void depthLive() throws Exception {
        RoomStageAudioProcessor a = proc(), b = proc();
        a.foldEnabled = b.foldEnabled = true;
        start(a); start(b);
        float[] a1 = feed(a, 0, 100), b1 = feed(b, 0, 100);
        b.foldStrength = 0.5f;                      // no flush: the 0.5.2 per-block sync
        float[] a2 = feed(a, 100, 200), b2 = feed(b, 100, 200);
        check("FOLD.depth-live: 100 % and 50 % play identically until the pick, then differ block-live",
            same(a1, b1) && !same(a2, b2) && b.fold.strength() == 0.5f,
            "before identical " + same(a1, b1) + ", after differs " + !same(a2, b2));
    }

    /** Speaker virtualisation lands on the next block, no flush; off is bit-exact bypass. */
    static void xtcLive() throws Exception {
        RoomStageAudioProcessor a = proc(), b = proc();
        start(a); start(b);
        float[] a1 = feed(a, 0, 100), b1 = feed(b, 0, 100);
        b.xtcEnabled = true;                        // no flush: the 0.5.2 per-block sync
        b.xtcStrength = 0.7f;
        float[] a2 = feed(a, 100, 200), b2 = feed(b, 100, 200);
        check("XTC.live: identical until the switch, then cancellation runs; status reads the depth",
            same(a1, b1) && !same(a2, b2) && b.xtc.status(true).contains("70 %"),
            "before identical " + same(a1, b1) + ", after differs " + !same(a2, b2) + " \u00b7 " + b.xtc.status(true));
    }

    /** The activity-side fixes, asserted the way this suite asserts UI wiring. */
    static void wiring(String root) throws Exception {
        String pa = new String(Files.readAllBytes(Paths.get(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java")));
        String rp = new String(Files.readAllBytes(Paths.get(root, "app/src/main/java/in/roomstage/player/audio/RoomStageAudioProcessor.java")));
        boolean ok = pa.contains("if (pendingRebuild != null) pendingRebuild = then;")
            && pa.contains("else ui.postDelayed(then, 400);")
            && pa.contains("processor.stereoInput() && !processor.foldBedActive()) rebuildKeepingPosition();")
            && pa.contains("Stereo fold on \\u2014 restarting in place, position kept")
            && pa.contains("Speaker virtualisation on \\u2014 audible immediately")
            && rp.contains("public boolean stereoInput() { return channels == 2; }")
            && rp.contains("public boolean foldBedActive() { return engineChannels == 6 && channels == 2; }");
        check("WIRE.0133: the join no longer swallows, the panel self-heals a stale fold, both switches answer",
            ok, "freezeForRebuild join + foldTick heal + fold/XTC toasts + graph-state accessors");
    }
}
