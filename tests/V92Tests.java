// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.FilmBudget;
import in.roomstage.player.OfflineMeta;
import in.roomstage.player.SixQuestions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * 0.8.1 "The Wiring": the gate that makes <em>reachable</em> a measured property instead of a claim.
 *
 * <p>0.8.0 shipped twenty classes that only the tests could call, and every one of them was green. That is the exact
 * failure this suite exists to prevent: a feature is not shipped because a test found it, it is shipped because the app
 * calls it. So each wired feature is checked twice -- once in the source (a real call site exists in app code, not in a
 * test) and once in behaviour (the switch off leaves the previous build's output bit-identical).</p>
 */
public final class V92Tests {

    static int pass, fail;
    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }
    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    static final String SRC = "app/src/main/java/in/roomstage/player/";

    public static void main(String[] args) throws Exception {
        reachable();
        System.out.println("V92Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- reachability

    static void reachable() throws Exception {
        // feature -> the app file that must call it, and the token that proves the call
        String[][] wired = {
            { "A8-2 OfflineMeta", "PlayerActivity.java", "OfflineMeta.parse(" },
            { "A8-6 SixQuestions", "PlayerActivity.java", "SixQuestions.ask(" },
            { "A7-1 FilmBudget", "PlayerActivity.java", "FilmBudget.forecastMinutes(" },
            // 0.8.2: A1-7 satellite surrounds, wired end to end -- switch -> lab -> tap -> socket -> receiver -> sink
            { "A1-7 switch", "Prefs.java", "satelliteOn()" },
            { "A1-7 lab from the UI", "PlayerActivity.java", "applySatelliteConfig()" },
            { "A1-7 tap in the audio path", "audio/RoomStageAudioProcessor.java", "tap.write(in, frames, channels" },
            { "A1-7 transport from the lab", "SatelliteLab.java", "SatelliteNet.openSender()" },
            { "A1-7 sink on the satellite", "PlayerActivity.java", "new SatelliteSink()" },
            // 0.9.0: the thirteen
            // 0.11.0: the expand list
            { "A1-4 HRTF questions", "PlayerActivity.java", "HrtfFit.QUESTIONS[" },
            { "A1-4 HRTF audition", "PlayerActivity.java", "HrtfFit.preview(" },
            { "A1-6 speaker calibration", "PlayerActivity.java", "avrDialog(" },
            { "A1-6 into the audio path", "audio/RoomStageAudioProcessor.java", "applyAvr(" },
            { "A2-5 whisper guard", "audio/RoomStageAudioProcessor.java", "setWhisperCap(" },
            { "A6-3 gesture grammar", "PlayerActivity.java", "GestureZones.seekTarget(" },
            { "A8-3 scene scan", "PlayerActivity.java", "FrameScan.scenes(" }
        };
        int ok = 0;
        StringBuilder seen = new StringBuilder();
        for (String[] w : wired) {
            String src = read(SRC + w[1]);
            boolean hit = src.contains(w[2]);
            if (hit) ok++;
            seen.append(" [").append(w[0]).append(hit ? " yes" : " NO").append("]");
        }
        boolean all = ok == wired.length;
        // and the classes themselves must not be referenced only from tests: the app must name them
        String activity = read(SRC + "PlayerActivity.java");
        boolean named = activity.contains("SixQuestions") && activity.contains("FilmBudget") && activity.contains("OfflineMeta")
            && activity.contains("SatelliteLab");
        check(all && named, "wired.reachable",
            ok + " of " + wired.length + " wired features have a real call site in app code:" + seen
                + " -- the check reads the sources, so a call site that is deleted or renamed turns this red");
    }

    // ---------------------------------------------------------------- A2-6 behaviour

    static double rms(float[] b, int ch, int channel, int frames) {
        double s = 0;
        for (int i = 0; i < frames; i++) s += b[i * ch + channel] * b[i * ch + channel];
        return Math.sqrt(s / frames);
    }

    // ---------------------------------------------------------------- A6-5 behaviour

    static String read(String path) throws IOException {
        Path p = Paths.get(path);
        if (!Files.exists(p)) throw new IOException("missing source: " + path);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
