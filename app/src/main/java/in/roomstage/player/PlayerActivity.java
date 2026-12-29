// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;


import in.roomstage.player.video.breath.ActiveRectDetector;
import in.roomstage.player.video.breath.BreathAnimator;
import in.roomstage.player.video.breath.BreathRect;
import in.roomstage.player.video.breath.FlapGuard;
import in.roomstage.player.video.breath.RectTracker;
import in.roomstage.player.video.chrono.ChronoBlend;
import in.roomstage.player.video.chrono.ChronoTiming;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.Dialog;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.drawable.Icon;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.util.Rational;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.GestureDetector;
import android.view.ScaleGestureDetector;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.common.MimeTypes;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.text.InputType;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioSink;
import in.roomstage.cinema.Binaural;
import in.roomstage.player.audio.AudioConvert;
import in.roomstage.player.audio.AudioFx;
import in.roomstage.player.audio.OffsetRenderer;
import in.roomstage.player.audio.PlayerRenderersFactory;
import in.roomstage.player.audio.RoomStageAudioProcessor;
import in.roomstage.player.audio.RoomStageChain;
import in.roomstage.player.dsp.DiscreteRenderer;
import in.roomstage.player.dsp.RoomStageEngine;
import in.roomstage.player.dsp.HeadTracking;
import in.roomstage.player.dsp.HrtfFit;
import in.roomstage.player.dsp.AvrCalibration;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * RoomStage Player: real-channel RoomStage rendering, decoder/format diagnostics, basic controls.
 * 0.2.0: custom aspect (ratio, independent width/height scale, pan), wide subtitle position range, background playback
 * (opt-in), orientation toggle, discrete speaker-layout controls, optional CPU performance hint.
 */
public final class PlayerActivity extends Activity {
    private static final int REQ_OPEN = 1, REQ_SUB = 2, REQ_SUBDIR = 3, REQ_CLIP = 6; // 0.4.26: import a clip
    /** External subtitle file attached to the current video (0.2.1). */
    private static final class ExtSub { Uri src; String name, enc = ExternalSubtitles.AUTO, charset = "", sample = ""; long delayMs; boolean guessed, auto, shown = true; Uri cacheFile; }
    private ExtSub ext;
    // 0.2.2: own "Enhanced contours" GL pass (opt-in), foreground MediaSession, floating subtitles in the background
    private VideoGl vgl;
    // 0.2.7 picture pipeline (tone mapping, 10-bit contours, deinterlacing) and the app's own FFmpeg video decoder
    private Boolean decoderToneMapped;   // the decoder's answer to the HDR -> SDR request (per player), null = none
    private Uri glFailedUri;             // the GL path failed for this video -> direct path
    private Uri dvGlRefusedUri;          // 0.4.48-0.4.52: the GPU detail pass was refused for this video (now always the case)
    private final java.util.HashSet<String> swForced = new java.util.HashSet<>(); // videos put on the software decoder (this session)
    private boolean screenPq, screenHlg;
    private Uri contourBlockedUri;
    private String contourBlockedWhy = "";
    private MediaSession fgSession;
    private TextView floatSubs;
    private static Binaural.Dataset dataset;

    private Prefs prefs;
    private ExoPlayer player;
    private RoomStageAudioProcessor processor;
    private RoomStageEngine engine;
    private Uri current;
    private int mode = Prefs.MODE_ROOMSTAGE;
    private TextView boostStatus;

    private FrameLayout root, videoBox;
    private SurfaceView surface;
    private SubtitleOverlay subs;
    private TextView info, title;
    private View bottomBar;
    private FrameLayout controls; // 0.2.5: the glass overlay (top row, centre buttons, bottom row + seek bar, side panel)
    private Button modeButton, rotateButton, bgButton, boostButton;
    private ImageView soundBtn, detailsBtn; // 0.4.6
    private boolean seeking = false, inBackground = false;
    private CpuHint cpuHint;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideControls = () -> { if (player != null && player.isPlaying() && !panelOpen() && !(this.gseek != null && this.gseek.dragging())) setControlsVisible(false); };

    // diagnostics
    private String videoDecoder = "—", audioDecoder = "—", audioTrackInfo = "—", lastError = "";
    private Format videoFormat, audioFormat;
    private long droppedFrames = 0, underruns = 0;
    private float speed = 1f;

    // 0.2.4 Phase 2/3
    private VideoGeometry.Spec geo = new VideoGeometry.Spec();
    /** 0.13.0 step A: the aspect-breathing window in frame fractions, or null for the unchanged picture. */
    private volatile float[] breathWin;

    // 0.13.0 step B: sensing. The picture is measured off the playback path — one small frame a second read straight from
    // the file — so nothing here can touch a decoded frame or the renderer. Detector, tracker and guard live on the
    // sampling thread and are thrown away with it; only the ease and the published window live on the UI thread.
    private static final int BREATH_EASE_MS = 400;
    private volatile String breathState = "not started";
    private final BreathAnimator breathAnim = new BreathAnimator(0L);
    // 0.13.0: the sensor runs on the UI thread, on frames copied from the surface the user is already looking at.
    private final ActiveRectDetector breathDetect = new ActiveRectDetector();
    private final RectTracker breathTracker = new RectTracker();
    private final FlapGuard breathFlap = new FlapGuard();
    private final int[] breathRect = new int[4];
    private final byte[] breathProbe = new byte[ActiveRectDetector.N * ActiveRectDetector.N * 4];
    private long breathLastPos = -1;
    private Uri breathToldFile;

    // 0.13.0 #14 Chronophotograph Pause: eight quarter-size frames of the film, taken from the file while paused, and
    // painted oldest-first into one picture. Frame space throughout: the layout is applied once, at the end.
    private ImageView chronoView;
    private final int[][] chronoFrames = new int[ChronoTiming.COUNT][];
    private int chronoW, chronoH, chronoStep;
    private long chronoAt;
    private long[] chronoTimes;
    private Bitmap chronoBmp;
    private String chronoLine = "not used yet";            // say once per film what breathing found, so "nothing happened" is answered
    private boolean geoPerFile;
    private PlayerRenderersFactory rf;
    private long subDelayMs;
    private TextView osd;
    private final Runnable hideOsd = () -> { if (osd != null) osd.setVisibility(View.GONE); };
    private boolean locked, inPip, started;
    private Button unlockButton, sleepButton;
    private final Runnable hideUnlock = () -> { if (unlockButton != null) unlockButton.setVisibility(View.GONE); };
    private long sleepAtMs = 0; // SystemClock.elapsedRealtime() deadline, 0 = off
    private final Runnable sleepFire = this::sleepNow;
    private final BatteryLog battery = new BatteryLog();
    private final SatelliteLab satellite = new SatelliteLab();
    private SatelliteSink satelliteSink;
    private String satelliteApplied = "off";

    // ---- 0.9.0: the thirteen. Every one of these is used below, on a real path.
    private volatile int[] sceneCuts;
    private volatile String sceneLine = "";
    private volatile boolean scanning;
    private int lastHapticPercent = -1;
    private String refreshStatus = "";
    private GestureDetector gestures;
    private ScaleGestureDetector pinch;
    private int scrollMode; // 0 undecided, 1 brightness, 2 volume, 3 seek, -1 ignored
    private float startBrightness, startY0;
    private int startVolume;
    private long seekTarget = -1, seekStart;
    private float lastFocusX, lastFocusY;
    private boolean pinched;
    // 0.2.5 glass UI, chapters, A-B repeat, repeat, screenshot, crop bars
    private View playBig; // 0.4.21: always a WaterOrbView (the Rive plasma view was removed)
    private ImageView rotateIcon, repeatIcon, abButton, modeIcon, speedIcon, lockIcon;
    private TextView chapterPill, hzPill, elapsedText, totalText;
    private GlassUi.SeekBar gseek;
    private final GlassUi.AbDrawable abIcon = new GlassUi.AbDrawable();
    private FrameLayout panel;
    private View scrim, chevron;
    private LinearLayout topRow;
    private List<Chapters.Chapter> chapters = new ArrayList<>();
    private long chapterSegDuration = -1;
    private final AbLoop ab = new AbLoop();
    private boolean showRemaining;
    private VideoGeometry.Spec geoBeforeCrop;
    private Uri unsupportedToldFor;
    // 0.2.6: streams (Stremio torrents via 127.0.0.1:11470, debrid / direct https links), folder browser + auto-next, Blu-ray playlists
    private static final int REQ_TREE = 4, REQ_CONVERT = 5; // 0.4.8: multi-pick for video→audio
    private static final class Stream {
        Uri uri; String title; boolean returnResult;
        java.util.Map<String, String> headers = java.util.Collections.emptyMap();
        final List<MediaItem.SubtitleConfiguration> subs = new ArrayList<>();
    }
    private Stream stream;
    private long forcedStartMs = -1;
    private String currentKey; // resume key of the video now playing (see posKey)
    private int netRetries;
    private String endBy = "user";
    private android.widget.ProgressBar spinner;
    private DefaultMediaSourceFactory msf;
    private androidx.media3.datasource.DataSource.Factory dsf; // 0.2.8: also loads side-loaded ASS for libass
    private in.roomstage.player.subs.AssView assView; // 0.2.8: full ASS/SSA (libass)
    private List<Uri> folderItems;
    private List<String> folderNames;
    private int folderIndex = -1;
    private Uri browseTree;
    private List<String[]> browseStack = new ArrayList<>(); // {docId, name}, root first
    private Uri clipBdTree; private String clipBdDoc; // .m2ts opened from BDMV/STREAM: chapters from the disc's playlists
    private BdFolder bd;
    private Bluray.Playlist bdTitle;
    private List<long[]> bdClipping;
    private Uri bdUri;
    private LinearLayout upNext;
    private TextView upNextText;
    private int upNextLeft;
    private final Runnable upNextTick = new Runnable() {
        @Override public void run() {
            if (upNext == null || upNext.getVisibility() != View.VISIBLE) return;
            if (--upNextLeft <= 0) { hideUpNext(); playFolderOffset(1); return; }
            updateUpNextText();
            ui.postDelayed(this, 1000);
        }
    };
    private Uri dvWarnedFor, dvFallbackUri, dvFailTold;
    private long dvWatchMs; private int dvWatchRendered = -1;

    /**
     * 0.2.6.2 safety net: when the Dolby Vision decoder is in use and no new frame is rendered for 3 s of playback, the file is
     * re-opened as HDR10 at the same position. 0.4.0: only with "Dolby Vision \u2192 HDR10" on, otherwise a message (once per file).
     */
    private void dvWatchdog() {
        if (player == null || current == null || !player.isPlaying() || videoFormat == null || DvCompat.fallbackActive
            || !MimeTypes.VIDEO_DOLBY_VISION.equals(videoFormat.sampleMimeType)) { dvWatchMs = 0; return; }
        androidx.media3.exoplayer.DecoderCounters c = player.getVideoDecoderCounters();
        if (c == null) return;
        c.ensureUpdated();
        int r = c.renderedOutputBufferCount;
        if (r != dvWatchRendered) { dvWatchRendered = r; dvWatchMs = 0; return; }
        dvWatchMs += tickMs;
        if (dvWatchMs < 3000) return;
        dvWatchMs = 0;
        dvFailed("The Dolby Vision decoder shows no picture.");
    }

    /**
     * 0.4.51 (register A3, P1): until now the HDR readout was cached for five seconds and nothing watched the panel, so a
     * mode change made by the system, a game, or the panel itself could leave every HDR row describing a display state
     * that no longer existed. A DisplayListener clears the cache the moment the display changes and says so in Recent
     * problems. It does NOT re-request the mode: asking again from inside a change callback is how a request/response
     * loop starts.
     */
    private void watchDisplayChanges() {
        DisplayManager dm = getSystemService(DisplayManager.class);
        if (dm == null) return;
        displayListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) { }
            @Override public void onDisplayRemoved(int id) { }
            @Override public void onDisplayChanged(int id) {
                Display d = getDisplay();
                if (d == null || d.getDisplayId() != id) return;
                hdrDisplayAt = 0;            // the 5 s cache is no longer trusted
                hdrDisplayCache = null;
                Logx.note("display " + id + " changed \u2192 HDR now: " + hdrShowingNow());
                ui.post(PlayerActivity.this::replan); // re-read the format-dependent rows with fresh display state
            }
        };
        dm.registerDisplayListener(displayListener, new Handler(Looper.getMainLooper()));
    }

    /**
     * 0.4.52 (prompt part 4): one sample a second of what the pipeline is doing — frames handed to the decoder, frames
     * the renderer delivered, frames dropped — so the question "is 711 against 90 a fault or a full queue?" can be
     * answered by a rate instead of by two large numbers that mean different stages.
     *
     * <p>The stall test is the one this app can defend: the decoder is being fed and the renderer is delivering nothing
     * for three seconds running while playback is meant to be running. One line goes to Recent problems, once.</p>
     */
    private void sampleFrames() {
        long now = SystemClock.elapsedRealtime();
        int rendered = renderedFrames(), dropped = (int) Math.min(Integer.MAX_VALUE, droppedFrames);
        long in = VideoPath.c.decIn;
        if (frameRingFill > 0) {
            long[] prev = frameRing[(frameRingAt + 9) % 10];
            if (in < prev[1] || rendered < prev[2] || dropped < prev[3]) {
                // 0.13.7 (GOAL I, DG-2): the counters restarted (player rebuilt) — never splice the old epoch into the new.
                frameRingAt = 0; frameRingFill = 0; stallSeconds = 0;
            } else {
                boolean fed = in > prev[1];
                boolean drawn = rendered > prev[2];
                if (fed && !drawn) {
                    if (++stallSeconds == 3) Logx.note("frames: decoder fed " + in + " · renderer delivered " + rendered
                        + " · dropped " + dropped + " \u2014 " + frameVerdict());
                } else stallSeconds = 0;
            }
        }
        frameRing[frameRingAt] = new long[]{now, in, Math.max(0, rendered), dropped};
        frameRingAt = (frameRingAt + 1) % 10;
        if (frameRingFill < 10) frameRingFill++;
    }

    /**
     * 0.13.1: which decoder will take this film, and the two numbers that decided it. Written out because the reviewer
     * was reading "995 frames thrown away after decoding" with no way to see why — the answer was that the phone's AV1
     * decoders declare 2048×2048 and the film is 3840×2160, and nothing on that screen said so.
     */
    private String av1RoutingLine(androidx.media3.common.Format f) {
        if (f == null) return null;
        boolean av1Mime = in.roomstage.player.video.VideoDecodePolicy.AV1.equals(f.sampleMimeType);
        // 0.13.7 (GOAL I, DV10-1/DG-1): Dolby Vision profile 10 (AV1) on a phone declaring no DV10 decoder
        // plays its HDR10 base layer on the app's dav1d; declared DV10 keeps the MediaCodec DV path (no row here).
        boolean dvAv1 = in.roomstage.player.video.VideoDecodePolicy.appDav1dForDvAv1(f.sampleMimeType,
            DvCompat.profileOf(f), DvCompat.deviceSupports(DvCompat.profileOf(f)));
        if (!av1Mime && !dvAv1) return null;
        boolean hdr = in.roomstage.player.video.FfVideo.isHdr(f);
        // Reality first (DG-1): the 0.13.6 dumps showed the policy sentence over films the app's dav1d was
        // already decoding, the HDR-to-8-bit downgrade unspoken.
        if (appDecoderActive()) {
            in.roomstage.player.video.FfVideoDecoder d = in.roomstage.player.video.FfVideo.active;
            String why = "the app's own dav1d is decoding this film" + (d != null ? " (" + d.threadsUsed + " threads)" : "");
            if (dvAv1) why += " \u2014 Dolby Vision profile 10's AV1 base layer as HDR10 (this phone declares no DV10 decoder; the Dolby Vision data is not shown)";
            else if (hdr) why += " \u2014 8-bit SDR output: this decoder cannot show the HDR10 picture's 10-bit depth";
            return why;
        }
        if (dvAv1) return in.roomstage.player.video.FfVideo.av1
            ? "Dolby Vision profile 10 plays its HDR10 base layer on the app's own dav1d (this phone declares no DV10 decoder)"
            : "Dolby Vision profile 10 on the phone's system AV1 decoder (capped at 2048\u00d72048 \u2014 turn on the AV1 switch in Picture to use the app's own dav1d at full size)";
        String why = in.roomstage.player.video.VideoDecodePolicy.reason(f.width, f.height,
            in.roomstage.player.video.Av1Caps.maxWidth(), in.roomstage.player.video.Av1Caps.maxHeight(), hdr);
        if (in.roomstage.player.video.FfVideo.userAv1 && !hdr) // 0.13.2: the viewer's choice, not the automatic rules
            why += " · you chose this: the app's dav1d, from Picture (AV1 decode threads / the AV1 switch)";
        if (in.roomstage.player.video.FfVideo.av1 && !hdr
            && !in.roomstage.player.video.FfVideo.userAv1
            && !in.roomstage.player.video.Av1Caps.phoneSupports(f.width, f.height, f.frameRate))
            why += " · 8-bit output (SDR only); the AV1 switch in Picture turns this off";
        return why;
    }

    /**
     * 0.13.2: after an AV1 control changes, say what the film plays on now. A control the viewer cannot see working is
     * indistinguishable from a broken one, so every AV1 choice answers with the decoder it produced — or the honest
     * reason it produced none: an HDR film stays on the phone's decoder, because the app's dav1d output is 8-bit SDR.
     */
    private void av1ChoiceFeedback(boolean appDav1d, int threads) {
        androidx.media3.common.Format f = videoFormat;
        boolean onAv1 = f != null && in.roomstage.player.video.VideoDecodePolicy.AV1.equals(f.sampleMimeType);
        boolean hdr = onAv1 && in.roomstage.player.video.FfVideo.isHdr(f);
        String what = appDav1d ? "the app's dav1d" + (threads > 0 ? " (" + threads + " threads)" : "") : "the phone's own AV1 decoder";
        Toast.makeText(this, hdr
            ? "This film is HDR \u2014 it stays on the phone's decoder (the app's dav1d shows 8-bit SDR)"
            : onAv1 ? "This film now plays on " + what + " \u2014 restarting in place, position kept"
            : "AV1: " + what + " (no AV1 film is playing)", Toast.LENGTH_LONG).show();
    }

    /**
     * 0.13.1: what the app's own decoder is doing, in two rows. Until now these numbers existed only inside the Picture
     * dialog, so a viewer watching a slideshow had no way to learn whether the decoder was late or the screen was.
     */
    private String[] decodeLoadLine() {
        in.roomstage.player.video.FfVideoDecoder d = in.roomstage.player.video.FfVideo.active;
        if (d == null || videoDecoder == null || !videoDecoder.startsWith("ffmpeg-")) return null;
        float ms = d.msPerInput();
        float fps = videoFormat != null && videoFormat.frameRate > 0 ? videoFormat.frameRate
            : VideoProbe.current != null && VideoProbe.current.fpsEstimate > 0 ? VideoProbe.current.fpsEstimate : 25f;
        String timing = d.dropStats();
        String body = String.format(Locale.US, "%.1f ms a frame \u00b7 %d threads \u00b7 %d pictures%s", ms, d.threadsUsed, d.framesOut,
            timing.isEmpty() ? "" : " \u00b7 " + timing);
        return new String[]{ body, in.roomstage.player.video.DecodeSpeed.verdict(ms, fps, d.drawingMs()) }; // 0.13.7 DG-7: drawing counted too
    }

    /** 0.13.1: the size limit, appended only to a verdict that is already short of frames. */
    private String decodeLimitClause() {
        androidx.media3.common.Format f = videoFormat;
        String lim = in.roomstage.player.video.Av1Caps.limit();
        if (f == null || lim == null || !in.roomstage.player.video.VideoDecodePolicy.AV1.equals(f.sampleMimeType)) return "";
        if (!in.roomstage.player.video.VideoDecodePolicy.beyond(f.width, f.height,
            in.roomstage.player.video.Av1Caps.maxWidth(), in.roomstage.player.video.Av1Caps.maxHeight())) return "";
        return " \u2014 this film is " + f.width + "\u00d7" + f.height + " and the phone's AV1 decoders top out at " + lim;
    }

    /** The rate, not the totals: does the renderer deliver about what the film needs? */
    /** 0.13.1: is the app's own FFmpeg/dav1d decoder the one on screen? */
    private boolean appDecoderActive() {
        return videoDecoder != null && videoDecoder.startsWith("ffmpeg-") && in.roomstage.player.video.FfVideo.active != null;
    }

    private String frameVerdict() {
        if (frameRingFill < 3) return "too early to say (the counters restart with the player)";
        float fps = videoFormat != null && videoFormat.frameRate > 0 ? videoFormat.frameRate
            : (VideoProbe.current != null && VideoProbe.current.fpsEstimate > 0 ? VideoProbe.current.fpsEstimate : 24f);
        // 0.13.7 (GOAL I, DG-2): the recent rate from the one-second ring, never rendered/wall-age since the
        // player was built — one lifetime average hid a stall, a recovery and a pause behind a single number.
        long[][] s = ringSeries();
        float rate = in.roomstage.player.video.DecodeSpeed.recentRate(s[0], s[2]);
        if (rate < 0) return "too early to say (the counters restart with the player)";
        long spanS = Math.max(1, (s[0][s[0].length - 1] - s[0][0]) / 1000);
        if (rate >= fps * 0.9f) return String.format(Locale.US, "healthy \u2014 the screen is getting %.0f of the film's %.0f frames a second (last %d s)", rate, fps, spanS);
        if (stallSeconds >= 3) return "stalled before the renderer \u2014 the decoder is being fed and the screen is getting nothing";
        if (appDecoderActive())   // 0.13.1: this decoder reports its own timing in the Decoding row
            return String.format(Locale.US, "the screen is getting %.0f of the film's %.0f frames a second (last %d s)", rate, fps, spanS) + decodeLimitClause();
        long dropsRecent = s[3][s[3].length - 1] - s[3][0];
        if (dropsRecent > 0) return "dropped at the renderer \u2014 " + dropsRecent + " frames thrown away after decoding in the last " + spanS + " s" + decodeLimitClause();
        if (rate < fps * 0.5f) return String.format(Locale.US, "waiting on the surface \u2014 the screen is getting %.0f of %.0f frames a second (last %d s)", rate, fps, spanS) + decodeLimitClause();
        return String.format(Locale.US, "near \u2014 %.0f of the film's %.0f frames a second (last %d s)", rate, fps, spanS);
    }

    /** 0.13.7 (DG-2): the sample ring oldest-to-newest as [time, in, rendered, dropped] columns. */
    private long[][] ringSeries() {
        int n = Math.min(10, frameRingFill);
        long[][] s = new long[4][n];
        for (int i = 0; i < n; i++) {
            long[] r = frameRing[(frameRingAt - n + i + 10) % 10];
            for (int c = 0; c < 4; c++) s[c][i] = r[c];
        }
        return s;
    }

    /** The last ten seconds of samples, newest last, for Details. */
    private String frameSamples() {
        if (frameRingFill == 0) return "no samples yet";
        StringBuilder b = new StringBuilder();
        int n = Math.min(10, frameRingFill);
        for (int i = 0; i < n; i++) {
            long[] r = frameRing[(frameRingAt - n + i + 10) % 10];
            if (b.length() > 0) b.append(" \u00b7 ");
            b.append(r[1]).append('/').append(r[2]).append(r[3] > 0 ? "/" + r[3] : "");
        }
        return b + "   (input / rendered / dropped, once a second)";
    }

    private int renderedFrames() {
        androidx.media3.exoplayer.DecoderCounters c = player == null ? null : player.getVideoDecoderCounters();
        if (c == null) return -1;
        c.ensureUpdated();
        return c.renderedOutputBufferCount;
    }
    /**
     * 0.4.51 (register A4): what the decoder was handed, in words. The decoder's NAME is the same whether Dolby Vision is
     * on or off (OMX.qcom.video.decoder.hevc in both), so the name could never answer the only question that mattered.
     */
    private String decoderMimeLine() {
        String m = videoDecoderMime;
        boolean dvFile = videoFormat != null && DvCompat.profileOf(videoFormat) >= 0;
        if (androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(m)) {
            // 0.13.7 (GOAL I, DG-1): never claim Dolby Vision reaches the panel unless a declared DV decoder serves it.
            if (appDecoderActive()) return m + " \u2014 the app's own dav1d is decoding the AV1 base layer as HDR10; the Dolby Vision data is not shown (this phone declares no DV10 decoder)";
            int p = DvCompat.profileOf(videoFormat);
            return m + (p >= 0 && DvCompat.deviceSupports(p)
                ? " \u2014 the phone's decoder list declares profile " + p + " Dolby Vision"
                : " \u2014 sent to the phone's Dolby Vision decoder");
        }
        if (androidx.media3.common.MimeTypes.VIDEO_H265.equals(m))
            return m + " \u2014 plain HEVC: " + (dvFile
                ? "the Dolby Vision metadata was taken out before the decoder, so the panel is given HDR10"
                : "this file carries no Dolby Vision");
        return m;
    }

    /** 0.4.51 (register A4): what the platform's own decoder list says about this video's Dolby Vision profile. */
    private String dvDecoderLine(androidx.media3.common.Format f) {
        int p = DvCompat.profileOf(f);
        boolean can = DvCompat.deviceSupports(p);
        StringBuilder b = new StringBuilder("profile ").append(p).append(can
            ? " \u00b7 the phone's decoder list declares it"
            : " \u00b7 the phone's decoder list does NOT declare it");
        if (videoDecoder != null && !videoDecoder.isEmpty() && !"\u2014".equals(videoDecoder)) b.append(" \u00b7 served by ").append(videoDecoder);
        if (DvCompat.isStripped(f)) b.append(" \u00b7 this track is being sent as HDR10 by your own choice");
        else if (DvCompat.dvDropped(f)) b.append(" \u00b7 only its base layer is sent, as HDR10"); // 0.4.51 (A4): profile 7
        return b.toString();
    }

    /** 0.4.50 (register C1): which session this player owns, so another player's counters can be spotted. */
    private long mySession;
    /** 0.4.52: the last Dolby Vision detail line that went to the log, so it is not logged on every redraw. */
    private String lastDvDiag = "";
    /** 0.4.51 (register A4): the sample mime the decoder was actually handed. The decoder NAME was identical with Dolby
     *  Vision on and off, so the name alone could never say whether DV reached a DV decoder. This does. */
    private String videoDecoderMime = "";
    private DisplayManager.DisplayListener displayListener;
    private String hdrDisplayCache = null;
    private long hdrDisplayAt;
    private final Runnable abTick = new Runnable() {
        @Override public void run() {
            if (player == null || ab.state() != 2) return;
            long t = ab.jumpTarget(player.getCurrentPosition());
            if (t >= 0) player.seekTo(t);
            ui.postDelayed(this, 100);
        }
    };
    private static final String ACTION_PIP = "in.roomstage.player.PIP";
    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int cmd = i.getIntExtra("cmd", 0);
            if (player == null) return;
            if (cmd == 1) seekBy(-10000);
            else if (cmd == 3) seekBy(10000);
            else if (cmd == 2) { if (player.isPlaying()) player.pause(); else player.play(); }
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = new Prefs(this);
        pushTuning();   // 0.4.19: adopt the stored effect-tuning knobs before the first frame
        watchDisplayChanges(); // 0.4.51 (A3): the panel's HDR state is read when it changes, not from a 5-second cache
        // 0.4.52 (prompt part 2): the per-video "HDR10 base layer" switch is gone, so its remembered choices go too — a film
        // must not stay stuck on its base layer for ever with no switch left to undo it.
        int clearedDv = prefs.clearDvHdr10Overrides();
        if (clearedDv > 0) Logx.note("cleared " + clearedDv + " per-video HDR10 choices (the switch they came from is gone)");
        if (prefs.clearDvSharpen()) Logx.note("cleared the stored Dolby Vision detail-pass choice: the switch that set it is gone");
        UiTheme.current = UiTheme.decode(prefs.str("uiTheme")); // 0.4.6 interface colours
        OrbTheme.current = OrbTheme.decode(prefs.str("orbTheme")); // 0.4.8 water orb look
        FxTheme.live[0] = FxTheme.decode(prefs.fxPalette(0)); // 0.4.10: the front-phoenix palette
        geo = prefs.geometry(null);
        applyOrientation();
        // 0.2.1 kept UTF-8 copies of external subtitles in the cache; 0.2.2 keeps them in memory only -> remove old copies.
        java.io.File oldSubs = new java.io.File(getCacheDir(), "subs");
        java.io.File[] old = oldSubs.listFiles();
        if (old != null) for (java.io.File f : old) f.delete();
        oldSubs.delete();
        // 0.4.0 battery: the screen is kept on only while a video plays or buffers (updateKeepScreenOn), so a paused video lets it sleep
        if (getWindow().getAttributes() != null) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        buildUi();
        ui.post(breathTick);   // 0.13.0 #1: starts sensing when there is something to sense, and only then
        immersive();
        try {
            if (dataset == null) try (InputStream in = getAssets().open("sadie-d1-grid.bin")) { dataset = new Binaural.Dataset(in); }
        } catch (Exception e) {
            lastError = "HRTF load failed: " + e;
        }
        Uri u = getIntent() != null ? getIntent().getData() : null;
        if (state != null && state.getString("uri") != null) u = Uri.parse(state.getString("uri"));
        AudioManager am = getSystemService(AudioManager.class);
        if (am != null) am.registerAudioDeviceCallback(deviceCallback, ui);
        if (prefs.autoMode()) { int want = headphonesConnected() ? Prefs.MODE_ROOMSTAGE : Prefs.MODE_SPEAKER; prefs.outputMode(want); mode = want; updateModeButton(); }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pipReceiver, new IntentFilter(ACTION_PIP), Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(pipReceiver, new IntentFilter(ACTION_PIP));
        initDvCaps();
        Intent in = getIntent();
        if (in != null && in.getData() != null && (state == null || in.getData().toString().equals(state.getString("uri")))) handleIntent(in);
        else if (u != null) open(u, true);
        maybeShowIntro(state);
    }

    /* ------------------------------------------------------------------ 0.4.34 startup intro */
    /** Shown once per cold start (not on rotation), unless turned off in Look. Tap anywhere — or SKIP — ends it. */
    private static boolean introShownThisProcess;
    private IntroView introView;      // 0.4.34: the drawn intro, now only the fallback
    private IntroVideo introFilm;     // 0.4.44: the user's own film, played by the player's own engine
    private View introSkip;
    private MediaPlayer introSound;
    private android.media.AudioManager.OnAudioFocusChangeListener introFocus;
    private final Runnable introFade = new Runnable() {
        int step = 5;
        @Override public void run() {
            MediaPlayer mp = introSound;
            if (mp == null) return;
            step--;
            float v = Math.max(0f, step / 5f);
            try { mp.setVolume(v, v); } catch (RuntimeException ignored) { }
            if (step <= 0) { stopIntroSound(); return; }
            ui.postDelayed(this, 32);
        }
    };

    private void maybeShowIntro(Bundle state) {
        if (state != null || introShownThisProcess || !prefs.showIntro()) return;
        introShownThisProcess = true;
        try {
            FrameLayout layer = new FrameLayout(this);
            // 0.4.44: the user's medallion film first. The drawn intro is the fallback only, for a device
            // where the film cannot be decoded at all — the app must still open.
            IntroVideo film = new IntroVideo(this);
            layer.addView(film, new FrameLayout.LayoutParams(-1, -1));

            // 0.4.36: a small, quiet SKIP in the top-right corner, clear of the cutout and rounded corners
            TextView skip = new TextView(this);
            skip.setText("SKIP");
            skip.setTextSize(11);
            skip.setLetterSpacing(0.22f);
            skip.setAlpha(0.62f);
            skip.setTextColor(0xFFE8E2D8);
            skip.setPadding(dp(14), dp(8), dp(14), dp(8));
            skip.setOnClickListener(x -> endIntro());
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            slp.setMargins(0, dp(18), dp(16), 0);
            layer.addView(skip, slp);
            introSkip = skip;

            root.addView(layer, new FrameLayout.LayoutParams(-1, -1));
            if (film.start(this::endIntro)) {
                introFilm = film;
                revealIntroSkip(layer);
            } else {
                // no usable film: fall back to the drawn intro and its own soundtrack
                root.removeView(layer);
                FrameLayout drawn = new FrameLayout(this);
                IntroView v = new IntroView(this);
                introView = v;
                drawn.addView(v, new FrameLayout.LayoutParams(-1, -1));
                TextView skip2 = new TextView(this);
                skip2.setText("SKIP");
                skip2.setTextSize(11);
                skip2.setLetterSpacing(0.22f);
                skip2.setAlpha(0.62f);
                skip2.setTextColor(0xFFE8E2D8);
                skip2.setPadding(dp(14), dp(8), dp(14), dp(8));
                skip2.setOnClickListener(x -> endIntro());
                FrameLayout.LayoutParams slp2 = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
                slp2.setMargins(0, dp(18), dp(16), 0);
                drawn.addView(skip2, slp2);
                introSkip = skip2;
                root.addView(drawn, new FrameLayout.LayoutParams(-1, -1));
                v.start(this::endIntro);
                revealIntroSkip(drawn);
                playIntroSound();
            }
        } catch (Throwable t) {
            introView = null;   // never let a decoration stop the player from opening
            introFilm = null;
        }
    }

    /** Fades the SKIP in after a beat, so it never competes with the bird appearing. */
    private void revealIntroSkip(View layer) {
        View s = introSkip;
        if (s == null) return;
        s.setAlpha(0f);
        s.postDelayed(() -> { if (introView != null || introFilm != null) s.animate().alpha(0.62f).setDuration(220).start(); }, 420);
    }

    private void endIntro() {
        IntroVideo film = introFilm;
        introFilm = null;
        if (film != null) {
            if (film.getParent() instanceof android.view.ViewGroup) root.removeView((android.view.ViewGroup) film.getParent());
            film.release();
        }
        IntroView v = introView;
        introView = null;
        if (v != null && v.getParent() instanceof android.view.ViewGroup) {
            android.view.ViewGroup parent = (android.view.ViewGroup) v.getParent();
            root.removeView(parent);
            v.release();
        }
        introSkip = null;
        fadeOutIntroSound();
    }

    /**
     * The whole soundtrack is one 2.55 s mix, played once from zero, so the two wing hits, the cry, the bass impact and
     * the sweep are synchronised with the picture by construction rather than by timers.
     *
     * <p>Volume: the device's own media volume, never raised. Silent when the phone is muted. A transient audio-focus
     * request that stops the sound if anything else takes the focus; released when it ends.
     */
    private void playIntroSound() {
        try {
            AudioManager am = getSystemService(AudioManager.class);
            if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return;   // muted: stay silent
            android.content.res.AssetFileDescriptor afd = getAssets().openFd("intro_audio.wav");
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            mp.setVolume(1f, 1f);
            mp.setOnCompletionListener(x -> stopIntroSound());
            mp.prepare();
            if (am != null) {
                introFocus = focus -> { if (focus != android.media.AudioManager.AUDIOFOCUS_GAIN) fadeOutIntroSound(); };
                int r = am.requestAudioFocus(introFocus, android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
                if (r != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { mp.release(); return; }
            }
            mp.start();
            introSound = mp;
        } catch (Throwable t) {
            stopIntroSound();
        }
    }

    /** Skipped or interrupted: fade over 160 ms rather than cutting the tail off with a click. */
    private void fadeOutIntroSound() {
        if (introSound == null) return;
        ui.removeCallbacks(introFade);
        ui.post(introFade);
    }

    private void stopIntroSound() {
        ui.removeCallbacks(introFade);
        MediaPlayer mp = introSound;
        introSound = null;
        if (mp != null) {
            try { if (mp.isPlaying()) mp.stop(); } catch (RuntimeException ignored) { }
            try { mp.release(); } catch (RuntimeException ignored) { }
        }
        try {
            AudioManager am = getSystemService(AudioManager.class);
            if (am != null && introFocus != null) am.abandonAudioFocus(introFocus);
        } catch (RuntimeException ignored) { }
        introFocus = null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getData() != null) { setIntent(intent); handleIntent(intent); }
    }

    // ------------------------------------------------------------------ 0.2.6 intents: local files and http/https streams (MX Player extras)
    private void handleIntent(Intent in) {
        Uri u = in.getData();
        if (u == null) return;
        if (!StreamLink.isHttp(u.toString())) { stream = null; open(u, true); return; }
        Stream s = new Stream();
        s.uri = u;
        s.title = in.getStringExtra("title");
        try { s.headers = StreamLink.headers(in.getStringArrayExtra("headers")); } catch (RuntimeException ignored) { }
        s.returnResult = in.getBooleanExtra("return_result", false);
        Object posx = null;
        try { posx = in.getExtras() != null ? in.getExtras().get("position") : null; } catch (RuntimeException ignored) { }
        long pos = StreamLink.position(posx);
        List<Uri> subUris = new ArrayList<>();
        java.util.Set<String> enabled = new java.util.HashSet<>();
        try {
            android.os.Parcelable[] ps = in.getParcelableArrayExtra("subs");
            if (ps != null) for (android.os.Parcelable x : ps) if (x instanceof Uri) subUris.add((Uri) x);
            android.os.Parcelable[] en = in.getParcelableArrayExtra("subs.enable");
            if (en != null) for (android.os.Parcelable x : en) if (x != null) enabled.add(x.toString());
        } catch (RuntimeException ignored) { }
        String[] names = null;
        try { names = in.getStringArrayExtra("subs.name"); } catch (RuntimeException ignored) { }
        for (int i = 0; i < subUris.size() && i < 20; i++) {
            Uri su = subUris.get(i);
            String name = names != null && i < names.length && names[i] != null ? names[i] : "Subtitle " + (i + 1);
            String mime = StreamLink.subtitleMime(su.toString());
            if (mime == null) mime = StreamLink.subtitleMime(name);
            if (mime == null) mime = MimeTypes.APPLICATION_SUBRIP;
            s.subs.add(new MediaItem.SubtitleConfiguration.Builder(su).setMimeType(mime).setId("rs-stream-sub-" + i).setLabel(name)
                .setSelectionFlags(enabled.contains(su.toString()) ? C.SELECTION_FLAG_DEFAULT : 0).build());
        }
        stream = s;
        forcedStartMs = pos > 0 ? pos : -1;
        open(u, true);
    }

    /** Resume / per-video settings key: torrents by URL, debrid links (expiring tokens) by title, else file name. */
    private String posKey(Uri u) {
        if (u == null) return "";
        if (stream != null && u.equals(stream.uri)) return StreamLink.resumeKey(u.toString(), stream.title);
        return StreamLink.isHttp(u.toString()) ? StreamLink.resumeKey(u.toString(), null) : u.toString();
    }

    private boolean isStream(Uri u) { return u != null && StreamLink.isHttp(u.toString()); }

    private boolean isBd(Uri u) { return u != null && bdTitle != null && u.equals(bdUri); }

    /** Dolby Vision decoders on this phone (for profile 7: base layer only when none can decode DV profile 7). */
    private void initDvCaps() {
        boolean any = false, p7 = false;
        List<Integer> bits = new ArrayList<>(), levels = new ArrayList<>();
        try {
            for (android.media.MediaCodecInfo ci : new android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).getCodecInfos()) {
                if (ci.isEncoder()) continue;
                for (String t : ci.getSupportedTypes()) {
                    if (!MimeTypes.VIDEO_DOLBY_VISION.equalsIgnoreCase(t)) continue;
                    any = true;
                    try {
                        for (android.media.MediaCodecInfo.CodecProfileLevel pl : ci.getCapabilitiesForType(t).profileLevels) {
                            if (pl.profile == android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtb) p7 = true;
                            bits.add(pl.profile);
                            levels.add(pl.level);
                        }
                    } catch (RuntimeException ignored) { }
                }
            }
        } catch (RuntimeException ignored) { }
        DvCompat.deviceHasDv = any;
        DvCompat.deviceCanP7 = p7;
        int[] b = new int[bits.size()];
        for (int i = 0; i < b.length; i++) b[i] = bits.get(i);
        DvCompat.deviceDvProfiles = DvCompat.profilesFromCodecBits(b); // 0.2.6.1 (e.g. Xiaomi Pad 6: profiles 4, 5, 8, 9)
        int[] lv = new int[levels.size()];
        for (int i = 0; i < lv.length; i++) lv[i] = levels.get(i);
        DvCompat.deviceDvMaxLevel = DvCompat.maxLevelsFromCodec(b, lv); // 0.2.6.2
        applyDvPrefs();
    }

    /**
     * 0.4.0: Dolby Vision settings for the next player. "Dolby Vision \u2192 HDR10" (off by default) lets video this phone cannot
     * show in Dolby Vision play as HDR10; for one video the same happens after a Dolby Vision decoder failure (switch on) or when
     * chosen in the Dolby Vision info. Profile 8 on a phone without a Dolby Vision decoder plays as HDR10 regardless (Android).
     */
    private void applyDvPrefs() {
        DvCompat.enabled = prefs.dvHdr10();
        DvCompat.convert81 = prefs.dv81();
        DvCompat.fixL5 = true;
        DvCompat.fallbackActive = current != null && (current.equals(dvFallbackUri) || prefs.dvHdr10For(current.toString()));
        DvCompat.rpuDetect = !DvCompat.fallbackActive;
        DvCompat.stripDv = DvCompat.fallbackActive;
    }

    /** 0.4.0: Dolby Vision did not play. Switch on: this video goes to HDR10; off: say once where to change it. */
    private void dvFailed(String why) {
        if (current == null) return;
        lastError = "Dolby Vision: " + why;
        if (prefs.dvHdr10()) {
            dvFallbackUri = current;
            Toast.makeText(this, why + " Playing in HDR10.", Toast.LENGTH_LONG).show();
            rebuildKeepingPosition();
            return;
        }
        if (current.equals(dvFailTold)) return;
        dvFailTold = current;
        new AlertDialog.Builder(this).setTitle("Dolby Vision didn't play")
            .setMessage(why + "\n\nTurn on Picture \u203a \"Unsupported Dolby Vision \u2192 HDR10\" to watch it in HDR10.")
            .setPositiveButton("Picture settings", (d, w) -> pictureDialog()).setNegativeButton("Close", null).show();
    }

    /** 0.4.0: the phone's Dolby Vision decoder failed to start or decode (profiles with an HDR10 base layer). */
    private boolean dvDecoderFailed(PlaybackException e) {
        if (!(e instanceof androidx.media3.exoplayer.ExoPlaybackException) || current == null || DvCompat.fallbackActive) return false;
        androidx.media3.exoplayer.ExoPlaybackException x = (androidx.media3.exoplayer.ExoPlaybackException) e;
        if (x.type != androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER || x.rendererFormat == null
            || !MimeTypes.VIDEO_DOLBY_VISION.equals(x.rendererFormat.sampleMimeType)) return false;
        int p = DvCompat.profileOf(x.rendererFormat);
        if (x.rendererFormat.customData instanceof DvCompat.Info) p = ((DvCompat.Info) x.rendererFormat.customData).profile;
        if (!DvCompat.hevcCompatible(p)) return false; // profile 5: no HDR10 picture inside
        if (spinner != null) spinner.setVisibility(View.GONE);
        dvFailed("The Dolby Vision decoder failed (" + e.getErrorCodeName() + ").");
        return true;
    }

    @Override
    public void finish() {
        if (stream != null && stream.returnResult) { // MX Player result contract (Stremio "external player" resume)
            Intent r = new Intent("com.mxtech.intent.result.VIEW");
            r.setData(stream.uri);
            long pos = player != null ? player.getCurrentPosition() : 0, dur = player != null ? player.getDuration() : 0;
            r.putExtra("position", (int) Math.max(0, Math.min(Integer.MAX_VALUE, pos)));
            r.putExtra("duration", (int) Math.max(0, Math.min(Integer.MAX_VALUE, dur == C.TIME_UNSET ? 0 : dur)));
            r.putExtra("end_by", endBy);
            setResult(RESULT_OK, r);
        }
        super.finish();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (current != null) out.putString("uri", current.toString());
    }

    @Override
    protected void onPause() {
        stopHeadTracking();
        super.onPause();
        savePosition();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        ui.removeCallbacks(ticker); // 0.2.4 battery: no 2 Hz UI ticks while the screen/app is not visible
        ui.removeCallbacks(breathTick);   // 0.13.0 #1: and no second frame a second either
        stopBreathing(null);
        sampleBattery();
        savePosition();
        if (player == null) return;
        if (prefs.backgroundPlay() && player.getPlayWhenReady() && PlaybackService.instance != null) enterBackground();
        else player.pause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        ui.post(breathTick);   // 0.13.0 #1
        if (inBackground) leaveBackground();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // A1-7: the laboratory transport owns threads and possibly a socket; it must not outlive the screen.
        satellite.stop();
        if (satelliteSink != null) {
            satelliteSink.close();
            satelliteSink = null;
        }
        if (processor != null) processor.satelliteTap = null;
        MkvTolerant.noticeListener = null; // 0.4.5
        ui.removeCallbacksAndMessages(null);
        if (displayListener != null) { // 0.4.51 (A3)
            DisplayManager dm = getSystemService(DisplayManager.class);
            if (dm != null) dm.unregisterDisplayListener(displayListener);
            displayListener = null;
        }
        try { unregisterReceiver(pipReceiver); } catch (Exception ignored) { }
        AudioManager am = getSystemService(AudioManager.class);
        if (am != null) am.unregisterAudioDeviceCallback(deviceCallback);
        stopBackgroundService();
        hideFloatSubs();
        if (assView != null) assView.release();
        if (in.roomstage.player.subs.AssFeed.current == (assView != null ? assView.feed : null)) in.roomstage.player.subs.AssFeed.current = null;
        releasePlayer();
        if (vgl != null) { vgl.release(); vgl = null; }
        if (fgSession != null) { fgSession.release(); fgSession = null; }
        AppDataSource.clear();
    }

    // ------------------------------------------------------------------ background playback
    /** App left the screen while playing with background playback ON: stop decoding video (battery), keep audio. */
    private void enterBackground() {
        inBackground = true;
        showFloatSubs();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build());
    }

    private void leaveBackground() {
        inBackground = false;
        hideFloatSubs();
        if (player != null) player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build());
    }

    private void ensureBackgroundService() {
        if (!prefs.backgroundPlay() || player == null) return;
        PlaybackService.player = player;
        PlaybackService.title = current != null ? displayName(current) : "Phoenix Player";
        try { startService(new Intent(this, PlaybackService.class).setAction(PlaybackService.ACTION_START)); } catch (RuntimeException ignored) { }
        if (fgSession != null) fgSession.setActive(false); // the service's session takes over
    }

    private void stopBackgroundService() {
        if (PlaybackService.instance != null) PlaybackService.instance.shutdown();
        PlaybackService.player = null;
        if (fgSession != null && player != null) fgSession.setActive(true);
    }

    private void toggleBackground() {
        boolean on = !prefs.backgroundPlay();
        prefs.put("bgPlay", on);
        if (on) {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
            if (player != null) player.setWakeMode(C.WAKE_MODE_LOCAL);
            if (player != null && player.isPlaying()) ensureBackgroundService();
            Toast.makeText(this, "Background playback on: the sound keeps playing when you leave the app. Stop it from the notification.", Toast.LENGTH_LONG).show();
        } else {
            stopBackgroundService();
            if (player != null) player.setWakeMode(C.WAKE_MODE_NONE);
        }
        updateBgButton();
    }

    private void updateBgButton() {
        if (bgButton != null) bgButton.setText(prefs.backgroundPlay() ? "Background: On" : "Background: Off");
    }

    // ------------------------------------------------------------------ orientation
    private void applyOrientation() {
        int o = prefs.orientation();
        setRequestedOrientation(o == Prefs.ORIENT_PORTRAIT ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            : o == Prefs.ORIENT_AUTO ? ActivityInfo.SCREEN_ORIENTATION_FULL_USER : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private void cycleOrientation() {
        prefs.orientation((prefs.orientation() + 1) % 3);
        applyOrientation();
        rotateButton.setText("Rotate: " + Prefs.ORIENT_NAMES[prefs.orientation()]);
        updateRotateIcon();
        showOsd(Prefs.ORIENT_NAMES[prefs.orientation()]);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    private void immersive() {
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    // ------------------------------------------------------------------ UI
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + .5f); }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x40FFFFFF);
        bg.setCornerRadius(dp(18));
        b.setBackground(bg);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setOnClickListener(v -> { l.onClick(v); scheduleHide(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        videoBox = new FrameLayout(this) {
            @Override
            protected void onMeasure(int ws, int hs) {
                int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
                setMeasuredDimension(w, h);
                int[] r = videoRect(w, h);
                surface.measure(MeasureSpec.makeMeasureSpec(r[2] - r[0], MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(r[3] - r[1], MeasureSpec.EXACTLY));
                // 0.4.54: the copy that covers a picture switch sits exactly on the video rectangle, never the black bars
                if (freezeShot != null) freezeShot.measure(MeasureSpec.makeMeasureSpec(r[2] - r[0], MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(r[3] - r[1], MeasureSpec.EXACTLY));
                if (chronoView != null) chronoView.measure(MeasureSpec.makeMeasureSpec(r[2] - r[0], MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(r[3] - r[1], MeasureSpec.EXACTLY));
            }

            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                int[] v = videoRect(r - l, b - t);
                surface.layout(v[0], v[1], v[2], v[3]);
                subs.setVideoRect(v[0], v[1], v[2], v[3]);
                if (assView != null) assView.setVideoRect(v[0], v[1], v[2], v[3]);
                if (freezeShot != null) freezeShot.layout(v[0], v[1], v[2], v[3]);
                if (chronoView != null) {
                    chronoView.layout(v[0], v[1], v[2], v[3]);
                    chronoApplyMatrix();          // the composite is drawn through the same fit as the picture
                }
            }
        };
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(new android.view.SurfaceHolder.Callback() { // 0.2.6.4: frame rate again on a new surface
            @Override public void surfaceCreated(android.view.SurfaceHolder h) {
                // 0.4.46 (register B2): a hint issued before this surface existed is flushed now instead of being lost
                if (videoFormat != null) ui.post(() -> applyRefresh());
                else if (frameRateHintFps >= 0) ui.post(() -> { if (frameRateHintPending) { applyFrameRateHint(frameRateHintFps); refreshBase = ""; } });
                if (recreating) ui.post(PlayerActivity.this::finishRecreate); // 0.2.7.1
            }
            @Override public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int hh) { }
            @Override public void surfaceDestroyed(android.view.SurfaceHolder h) {
                in.roomstage.player.video.FfVideo.forgetCpuDrawn(h.getSurface()); // 0.2.7.1: the next surface is a fresh one
                if (recreating) {
                    ui.removeCallbacks(recreateShow);
                    ui.post(recreateShow);
                }
            }
        });
        videoBox.addView(surface);
        // 0.13.0 #14: the motion study is drawn in the picture rectangle, above the video, below the controls.
        chronoView = new ImageView(this);
        chronoView.setVisibility(View.GONE);
        chronoView.setScaleType(ImageView.ScaleType.MATRIX);
        chronoView.setBackgroundColor(Color.BLACK);
        videoBox.addView(chronoView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(videoBox, new FrameLayout.LayoutParams(-1, -1));
        subs = new SubtitleOverlay(this);
        subs.scale = prefs.subtitleScale();
        subs.margin = prefs.subtitleMargin();
        subs.screenRef = prefs.subtitleScreenRef();
        subs.bgAlpha = prefs.subtitleBgAlpha();
        loadSubStyle();
        assView = new in.roomstage.player.subs.AssView(this); // 0.2.8: libass pictures, drawn in the video rectangle
        assView.setScale(prefs.assScale());
        assView.start();
        root.addView(assView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(subs, new FrameLayout.LayoutParams(-1, -1));

        info = new TextView(this);
        info.setTypeface(Typeface.MONOSPACE);
        info.setTextSize(9); // 0.4.10: small enough to hug the corner (placeInfo re-asserts while playing)
        info.setTextColor(UiTheme.current.text);
        info.setPadding(dp(6), dp(4), dp(6), dp(4)); // 0.4.10: compact padding
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        ilp.setMargins(dp(6), dp(50), dp(6), dp(6)); // 0.4.10: top-left, clear of the glass top row
        root.addView(info, ilp);

        // 0.2.4 on-screen display for gestures (zoom, volume, brightness, seek) and the touch-lock unlock button
        osd = new TextView(this);
        osd.setTextColor(Color.WHITE);
        osd.setTextSize(22);
        osd.setGravity(Gravity.CENTER);
        GradientDrawable ob = new GradientDrawable();
        ob.setColor(0xA0000000);
        ob.setCornerRadius(dp(12));
        osd.setBackground(ob);
        osd.setPadding(dp(18), dp(10), dp(18), dp(10));
        osd.setVisibility(View.GONE);
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        olp.topMargin = dp(84); // 0.2.5: above the centre play button
        root.addView(osd, olp);
        unlockButton = button("🔒 Tap to unlock", v -> setLocked(false));
        unlockButton.setVisibility(View.GONE);
        unlockButton.setBackground(GlassUi.touchable(this, false, false));
        FrameLayout.LayoutParams ulp = new FrameLayout.LayoutParams(-2, dp(44), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        ulp.bottomMargin = dp(40);
        root.addView(unlockButton, ulp);

        buildGlassControls();
        root.addView(controls, new FrameLayout.LayoutParams(-1, -1));
        // 0.2.6: buffering ring (around the play button when the controls show) and the "up next" card
        spinner = new android.widget.ProgressBar(this);
        spinner.setIndeterminate(true);
        spinner.setVisibility(View.GONE);
        spinner.setClickable(false);
        root.addView(spinner, new FrameLayout.LayoutParams(dp(96), dp(96), Gravity.CENTER));
        upNext = new LinearLayout(this);
        upNext.setGravity(Gravity.CENTER_VERTICAL);
        upNext.setBackground(GlassUi.touchable(this, false, false));
        upNext.setPadding(dp(14), dp(6), dp(6), dp(6));
        upNextText = new TextView(this);
        upNextText.setTextColor(Color.WHITE);
        upNextText.setTextSize(14);
        upNextText.setMaxWidth(dp(320));
        upNext.addView(upNextText);
        upNext.setOnClickListener(v -> { hideUpNext(); playFolderOffset(1); });
        ImageView cancelNext = GlassUi.circle(this, GlassIcons.CLOSE, 38, false, v -> hideUpNext());
        LinearLayout.LayoutParams cnl = new LinearLayout.LayoutParams(dp(38), dp(38));
        cnl.setMargins(dp(10), 0, 0, 0);
        upNext.addView(cancelNext, cnl);
        upNext.setVisibility(View.GONE);
        FrameLayout.LayoutParams unl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        unl.setMargins(dp(16), dp(16), dp(24), dp(132));
        root.addView(upNext, unl);
        root.setOnApplyWindowInsetsListener((v, ins) -> { // keep the glass rows clear of the camera cutout
            android.view.DisplayCutout dc = ins.getDisplayCutout();
            int pad = dp(12);
            // 0.4.6: and clear of rounded screen corners (Android 12+): the end buttons of the top and bottom rows sit near them
            int[] rc = cornerInsets(ins, pad);
            sideInsetL = Math.max(dc != null ? dc.getSafeInsetLeft() : 0, rc[0]);
            sideInsetR = Math.max(dc != null ? dc.getSafeInsetRight() : 0, rc[1]);
            controls.setPadding(pad + sideInsetL, pad + (dc != null ? dc.getSafeInsetTop() : 0),
                pad + sideInsetR, dp(8) + (dc != null ? dc.getSafeInsetBottom() : 0));
            infoPlace = -1; // 0.4.0: the info text follows the top row down (portrait cutout)
            ui.post(this::placeInfo);
            return ins;
        });

        buildGestures();
        root.setOnTouchListener((v, e) -> {
            if (locked) { // 0.2.4 touch lock: every touch only reveals the unlock button
                if (e.getAction() == MotionEvent.ACTION_UP) { unlockButton.setVisibility(View.VISIBLE); ui.removeCallbacks(hideUnlock); ui.postDelayed(hideUnlock, 3000); v.performClick(); }
                return true;
            }
            if (!prefs.anyGesture()) { // gestures OFF (default): exactly the 0.2.3 behaviour
                if (e.getAction() == MotionEvent.ACTION_UP) { setControlsVisible(controls.getVisibility() != View.VISIBLE); v.performClick(); }
                return true;
            }
            if (prefs.gPinch()) pinch.onTouchEvent(e);
            gestures.onTouchEvent(e);
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) endGesture();
            if (a == MotionEvent.ACTION_UP) v.performClick();
            return true;
        });
        setContentView(root);
        mode = prefs.outputMode();
        updateModeButton();
    }

    private void setControlsVisible(boolean v) {
        if (locked || inPip) v = false;
        controls.setVisibility(v ? View.VISIBLE : View.GONE);
        if (subs != null) subs.setTopInset(v ? controls.getPaddingTop() + dp(52) : 0); // 0.2.6.1: subtitles not under the top row
        if (subs != null) { // 0.2.6.3: and not under the bottom buttons / seek bar
            if (!v) subs.setBottomInset(0);
            else subs.post(() -> { if (controls.getVisibility() == View.VISIBLE && bottomBar != null)
                subs.setBottomInset(bottomBar.getHeight() > 0 ? controls.getHeight() - bottomBar.getTop() + dp(4) : dp(120)); });
        }
        if (!v) closePanel();
        updateInfoVisibility();
        if (v) { scheduleHide(); tickNow(); }
    }

    /** Info overlay: pinned (Info button) or only while the controls are showing, so it does not cover the picture. */
    private void updateInfoVisibility() {
        placeInfo();
        info.setVisibility(infoShown() ? View.VISIBLE : View.GONE);
    }

    private int infoPlace = -1;
    private int sideInsetL, sideInsetR; // 0.4.6: cutout / rounded-corner insets left and right

    /**
     * 0.4.6: horizontal room the rounded screen corners take at distance {@code edge} from the top/bottom edge (left, right).
     */

    private int[] cornerInsets(WindowInsets ins, int edge) {
        int l = 0, r = 0;
        if (Build.VERSION.SDK_INT >= 31) {
            int[][] pos = {{android.view.RoundedCorner.POSITION_TOP_LEFT, 0}, {android.view.RoundedCorner.POSITION_BOTTOM_LEFT, 0},
                {android.view.RoundedCorner.POSITION_TOP_RIGHT, 1}, {android.view.RoundedCorner.POSITION_BOTTOM_RIGHT, 1}};
            for (int[] p : pos) {
                android.view.RoundedCorner c = ins.getRoundedCorner(p[0]);
                if (c == null) continue;
                int x = Math.max(0, UiTheme.cornerX(c.getRadius(), edge) - edge / 2);
                if (p[1] == 0) l = Math.max(l, x); else r = Math.max(r, x);
            }
        }
        return new int[]{l, r};
    }

    /**
     * 0.4.0: start screen = short centred text under the folder button; while playing = the monospace info panel just below the
     * glass top row (its height includes the camera cutout, so it never covers the top row as it could in portrait).
     */
    private void placeInfo() {
        if (info == null || controls == null) return;
        int want = player == null ? 0 : 1;
        int top = controls.getPaddingTop() + dp(46 + 4); // 0.4.10: 4 dp gap under the top row
        if (want == infoPlace && (want == 0 || ((FrameLayout.LayoutParams) info.getLayoutParams()).topMargin == top)) return;
        infoPlace = want;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) info.getLayoutParams();
        if (want == 0) {
            lp.gravity = Gravity.CENTER;
            lp.setMargins(dp(24), dp(136), dp(24), 0); // centre + 68 dp: below the 76 dp folder button, above the bottom row
            info.setTypeface(Typeface.DEFAULT);
            info.setTextSize(13);
            info.setGravity(Gravity.CENTER_HORIZONTAL);
            info.setLineSpacing(dp(2), 1f);
            info.setBackground(null);
            info.setShadowLayer(dp(3), 0, 0, 0xC0000000);
            info.setMaxWidth(Integer.MAX_VALUE); // idle hint stays free to centre
        } else {
            // 0.4.10: compact top-left overlay — just enough to read, hugging the corner
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.setMargins(dp(6) + sideInsetL, top, dp(6) + sideInsetR, dp(6)); // clear of cutout / corners
            info.setTypeface(Typeface.MONOSPACE);
            info.setTextSize(9);
            info.setGravity(Gravity.START);
            info.setLineSpacing(0, 1f);
            info.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.58f)); // ≈58 % of the screen
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(UiTheme.current.info()); // 0.4.6 theme
            bg.setCornerRadius(dp(12));
            info.setBackground(bg);
            info.setShadowLayer(0, 0, 0, 0);
        }
        info.setLayoutParams(lp);
    }

    private boolean infoShown() {
        return Prefs.infoVisible(prefs.infoMode(), controls.getVisibility() == View.VISIBLE, player == null, inPip || locked); // 0.2.6
    }

    private void scheduleHide() {
        ui.removeCallbacks(hideControls);
        ui.postDelayed(hideControls, 5000);
    }

    private void updateModeButton() {
        modeButton.setText("Mode: " + (prefs.autoMode() ? "Auto · " : "") + Prefs.MODE_NAMES[mode]);
        if (boostButton != null) {
            float b = prefs.boostDb(mode);
            boostButton.setText(mode == Prefs.MODE_DIRECT ? "Boost: n/a" : b == 0 ? "Boost: off" : String.format(Locale.US, "Boost %+.1f dB", b));
        }
    }

    // ------------------------------------------------------------------ 0.2.5 glass controls
    private ImageView circleBtn(String icon, float sizeDp, View.OnClickListener l) {
        ImageView v = GlassUi.circle(this, icon, sizeDp, false, x -> { l.onClick(x); scheduleHide(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        lp.setMargins(dp(4), 0, dp(4), 0);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView pillBtn(String text, View.OnClickListener l) {
        TextView t = GlassUi.pill(this, text, l == null ? null : x -> { l.onClick(x); scheduleHide(); });
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        lp.setMargins(dp(4), 0, dp(4), 0);
        t.setLayoutParams(lp);
        return t;
    }

    private static View longPress(View v, Runnable r) {
        v.setOnLongClickListener(x -> { r.run(); return true; });
        return v;
    }

    /** Builds the glass overlay modelled on the user's reference screenshot. Every 0.2.4 function stays reachable: the
     *  common ones as buttons, the rest in the side panel (⋮ or the ‹ at the right edge). */
    private void buildGlassControls() {
        controls = new FrameLayout(this);
        controls.setPadding(dp(12), dp(12), dp(12), dp(8)); // cutout insets are added when they arrive
        // 0.4.7: the rows are built from the customisable layout (ControlsLayout; default = the 0.4.6 layout), see applyControlsLayout
        topRow = new LinearLayout(this);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(topRow, new FrameLayout.LayoutParams(-1, dp(46), Gravity.TOP));
        centreRow = new LinearLayout(this);
        centreRow.setGravity(Gravity.CENTER);
        centreRow.setClipChildren(false);
        controls.setClipChildren(false);
        controls.addView(centreRow, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // --- bottom: buttons row + segmented seek bar
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottomRow = new LinearLayout(this);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        bottom.addView(bottomRow, new LinearLayout.LayoutParams(-1, dp(46)));
        // 0.4.7: a long press on an empty part of a bar opens "Customise controls"; a tap there still hides the controls
        for (LinearLayout bar : new LinearLayout[]{topRow, bottomRow}) {
            bar.setOnLongClickListener(v -> { openControlsEditor(); return true; });
            bar.setOnClickListener(v -> setControlsVisible(false));
        }

        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        elapsedText = new TextView(this);
        elapsedText.setTextColor(Color.WHITE);
        elapsedText.setTextSize(13);
        elapsedText.setShadowLayer(dp(2), 0, 0, 0xC0000000);
        elapsedText.setGravity(Gravity.CENTER);
        elapsedText.setMinWidth(dp(64));
        seekRow.addView(elapsedText);
        gseek = new GlassUi.SeekBar(this);
        gseek.setListener(new GlassUi.SeekBar.Listener() {
            @Override public void onStart() { seeking = true; ui.removeCallbacks(hideControls); }
            @Override public void onMove(long pos) {
                if (player == null) return;
                long d = player.getDuration();
                elapsedText.setText(fmtTime(pos));
                int ci = Chapters.indexAt(chapters, pos);
                showOsd(fmtTime(pos) + (ci >= 0 ? "\n" + Chapters.label(chapters, ci) : "") + (d > 0 ? "" : ""));
            }
            @Override public void onStop(long pos) {
                seeking = false;
                if (player != null && player.getDuration() > 0) player.seekTo(pos);
                scheduleHide();
            }
        });
        seekRow.addView(gseek, new LinearLayout.LayoutParams(0, dp(40), 1));
        totalText = new TextView(this);
        totalText.setTextColor(Color.WHITE);
        totalText.setTextSize(13);
        totalText.setShadowLayer(dp(2), 0, 0, 0xC0000000);
        totalText.setGravity(Gravity.CENTER);
        totalText.setMinWidth(dp(64));
        totalText.setOnClickListener(v -> { showRemaining = !showRemaining; if (player != null) updateTimeUi(player.getCurrentPosition(), player.getDuration()); });
        seekRow.addView(totalText);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(-1, dp(44));
        srp.topMargin = dp(10);
        bottom.addView(seekRow, srp);
        controls.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        bottomBar = bottom;

        // --- right edge chevron and the side panel with everything else
        ImageView chev = new ImageView(this);
        chev.setImageDrawable(new GlassUi.IconDrawable(GlassIcons.CHEVRON_LEFT));
        chev.setPadding(dp(6), dp(10), dp(2), dp(10));
        chev.setOnClickListener(v -> openPanel());
        chevron = chev;
        controls.addView(chev, new FrameLayout.LayoutParams(dp(34), dp(56), Gravity.END | Gravity.CENTER_VERTICAL));
        scrim = new View(this);
        scrim.setBackgroundColor(0x40000000);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(v -> closePanel());
        controls.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        panel = buildPanel();
        panel.setVisibility(View.GONE);
        controls.addView(panel, new FrameLayout.LayoutParams(dp(300), -1, Gravity.END));

        // 0.4.7: buttons that don't fit move into More (and come back): re-fitted when the width changes (rotation, insets)
        controls.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || v.getPaddingLeft() + v.getPaddingRight() != lastFitPadding) ui.post(this::applyControlsLayout);
        });
        controlsConfig = ControlsLayout.decode(prefs.str("controlsLayout"));
        applyControlsLayout();
    }

    // ------------------------------------------------------------------ 0.4.7 customisable controls
    private ControlsLayout.Config controlsConfig;
    private LinearLayout centreRow, bottomRow, panelExtras;
    private String builtLayoutKey;
    private int lastFitPadding = -1;
    private ControlsLayout.Fit currentFit;
    private ControlsEditor controlsEditor;

    private boolean portraitNow() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return m.heightPixels > m.widthPixels;
    }

    /** Width of the bars (dp), after the cutout / rounded-corner padding of the controls. */
    private float barWidthDp() {
        int w = controls != null && controls.getWidth() > 0 ? controls.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int pad = controls == null ? dp(24) : controls.getPaddingLeft() + controls.getPaddingRight();
        return Math.max(0, w - pad) / getResources().getDisplayMetrics().density;
    }

    /**
     * Builds the three rows and the "not on the bars" part of More from the layout of this orientation. Runs only when the
     * layout, the orientation or the fitting result changes (never on show / hide of the controls).
     */
    private void applyControlsLayout() {
        if (controls == null || controlsConfig == null) return;
        boolean portrait = portraitNow();
        ControlsLayout.Layout L = controlsConfig.forOrientation(portrait);
        ControlsLayout.Fit fit = ControlsLayout.fit(L, barWidthDp());
        lastFitPadding = controls.getPaddingLeft() + controls.getPaddingRight();
        String key = L.encode() + "#" + fit.overflow + "#" + portrait + "#" + prefs.playButtonStyle() + "#" + UiTheme.current.encode();
        if (key.equals(builtLayoutKey)) return;
        builtLayoutKey = key;
        currentFit = fit;
        topRow.removeAllViews();
        centreRow.removeAllViews();
        bottomRow.removeAllViews();
        if (panelExtras != null) panelExtras.removeAllViews();
        float bm = ControlsLayout.BAR_MARGIN[L.spacing];
        // top bar: left group, the title fills what is left (it shortens with an ellipsis), right group
        int topH = barHeight(L, ControlsLayout.TOP_LEFT);
        boolean title = fit.shown.get(ControlsLayout.TOP_LEFT).contains("title") || fit.shown.get(ControlsLayout.TOP_RIGHT).contains("title");
        for (String id : fit.shown.get(ControlsLayout.TOP_LEFT)) topRow.addView(barButton(id, ControlsLayout.TOP_LEFT, L, bm, topH));
        if (!title) topRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        for (String id : fit.shown.get(ControlsLayout.TOP_RIGHT)) topRow.addView(barButton(id, ControlsLayout.TOP_RIGHT, L, bm, topH));
        topRow.getLayoutParams().height = dp(topH);
        // centre row
        List<String> cz = fit.shown.get(ControlsLayout.CENTER);
        float gap = ControlsLayout.CENTER_GAP[L.spacing];
        for (int i = 0; i < cz.size(); i++) {
            View v = centreButton(cz.get(i), L);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            int extra = "play".equals(cz.get(i)) ? lp.leftMargin : 0; // the orb's negative margins stay
            lp.setMargins(extra + (i > 0 ? dp(gap / 2) : 0), lp.topMargin, extra + (i < cz.size() - 1 ? dp(gap / 2) : 0), lp.bottomMargin);
            centreRow.addView(v, lp);
        }
        // bottom bar: split (left group, space, right group) or centred
        int botH = barHeight(L, ControlsLayout.BOTTOM_LEFT);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL | (L.centred ? Gravity.CENTER_HORIZONTAL : Gravity.START));
        for (String id : fit.shown.get(ControlsLayout.BOTTOM_LEFT)) bottomRow.addView(barButton(id, ControlsLayout.BOTTOM_LEFT, L, bm, botH));
        if (!L.centred) bottomRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        for (String id : fit.shown.get(ControlsLayout.BOTTOM_RIGHT)) bottomRow.addView(barButton(id, ControlsLayout.BOTTOM_RIGHT, L, bm, botH));
        bottomRow.getLayoutParams().height = dp(botH);
        // More: removed buttons + those that didn't fit, each with its tap and long-press action
        List<String> more = new ArrayList<>(L.removed());
        for (String id : fit.overflow) if (!more.contains(id)) more.add(id);
        if (panelExtras != null && !more.isEmpty()) {
            panelHeader(panelExtras, "Buttons not on the bars");
            for (String id : more) panelExtras.addView(panelEntry(id, fit.overflow.contains(id)));
        }
        topRow.requestLayout();
        bottomRow.requestLayout();
        GlassUi.restyle(controls);
        updateRotateIcon();
        updateRepeatIcon();
        updateAbUi();
        updatePlayIcon(player != null && player.isPlaying());
        if (player != null) updateStatusPills();
        if (controlsEditor != null) controlsEditor.layoutApplied(fit);
    }

    /** Bar height (dp): the tallest touch area of the zone's scale (0.4.6: 46 dp). */
    private static int barHeight(ControlsLayout.Layout L, int zone) {
        return Math.round(ControlsLayout.touchDp(ControlsLayout.drawnDp(ControlsLayout.BAR_BUTTON_DP, L.scale(zone))));
    }

    /** A bar button at the zone's size; small ones keep a 44 dp touch area around the drawn circle. */
    private View barButton(String id, int zone, ControlsLayout.Layout L, float marginDp, int barH) {
        int sc = L.scale(zone);
        ControlsLayout.Button b = ControlsLayout.button(id);
        View v = makeControl(id, sc);
        if (b.kind == ControlsLayout.KIND_TITLE || b.kind == ControlsLayout.KIND_PILL) {
            LinearLayout.LayoutParams lp = b.kind == ControlsLayout.KIND_TITLE ? new LinearLayout.LayoutParams(0, dp(barH), 1)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(barH));
            lp.setMargins(dp(marginDp), 0, dp(marginDp), 0);
            v.setLayoutParams(lp);
            if (v instanceof TextView) ((TextView) v).setTextSize(15f * sc / 100f);
            return v;
        }
        float drawn = ControlsLayout.drawnDp(ControlsLayout.BAR_BUTTON_DP, sc), touch = ControlsLayout.touchDp(drawn);
        return touchWrap(v, drawn, touch, marginDp);
    }

    private View centreButton(String id, ControlsLayout.Layout L) {
        if ("play".equals(id)) {
            makeControl(id, 100);
            int size = dp(L.playDp);
            // the orb and the animated effects glow past the button edge (same footprint)
            boolean orb = playBig instanceof WaterOrbView && ((WaterOrbView) playBig).style() != WaterOrbView.STYLE_GLASS;
            int view = orb ? Math.round(size / 0.78f) : size;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(view, view);
            int neg = -(view - size) / 2;
            lp.setMargins(neg, neg, neg, neg);
            playBig.setLayoutParams(lp);
            return playBig;
        }
        int sc = L.scale(ControlsLayout.CENTER);
        View v = makeControl(id, sc);
        ControlsLayout.Button b = ControlsLayout.button(id);
        if (b.kind != ControlsLayout.KIND_CIRCLE) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(b.kind == ControlsLayout.KIND_TITLE ? dp(ControlsLayout.TITLE_MIN_DP) : ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
            v.setLayoutParams(lp);
            return v;
        }
        float drawn = ControlsLayout.drawnDp(ControlsLayout.CENTER_BUTTON_DP, sc), touch = ControlsLayout.touchDp(drawn);
        return touchWrap(v, drawn, touch, 0);
    }

    /** Drawn circle of {@code drawn} dp inside a touch area of {@code touch} dp (same view when they are equal). */
    private View touchWrap(View v, float drawn, float touch, float marginDp) {
        int pad = Math.round(dp(drawn) * 0.24f);
        v.setPadding(pad, pad, pad, pad);
        if (touch <= drawn + 0.5f) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(drawn), dp(drawn));
            lp.setMargins(dp(marginDp), 0, dp(marginDp), 0);
            v.setLayoutParams(lp);
            return v;
        }
        FrameLayout f = new FrameLayout(this);
        f.addView(v, new FrameLayout.LayoutParams(dp(drawn), dp(drawn), Gravity.CENTER));
        f.setOnClickListener(x -> v.performClick());
        f.setOnLongClickListener(x -> v.performLongClick());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(touch), dp(touch));
        lp.setMargins(dp(marginDp), 0, dp(marginDp), 0);
        f.setLayoutParams(lp);
        return f;
    }

    /** One entry of "Buttons not on the bars" in More: the button + its name; tap and long press do what the button does. */
    private View panelEntry(String id, boolean overflow) {
        ControlsLayout.Button b = ControlsLayout.button(id);
        View v = makeControl(id, 87);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(3), 0, dp(3));
        if (b.kind == ControlsLayout.KIND_CIRCLE) {
            int pad = Math.round(dp(40) * 0.24f);
            v.setPadding(pad, pad, pad, pad);
            row.addView(v, new LinearLayout.LayoutParams(dp(40), dp(40)));
        } else {
            row.addView(v, new LinearLayout.LayoutParams(0, dp(40), 1));
        }
        TextView t = new TextView(this);
        t.setText(b.label + (overflow ? "  (no room on the bar)" : ""));
        t.setTextColor(UiTheme.current.text);
        GlassUi.kind(t, GlassUi.KIND_TEXT);
        t.setTextSize(14);
        t.setPadding(dp(12), 0, dp(6), 0);
        if (b.kind == ControlsLayout.KIND_CIRCLE) row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        else { t.setTextSize(12); row.addView(t, new LinearLayout.LayoutParams(-2, -2)); }
        row.setOnClickListener(x -> v.performClick());
        row.setOnLongClickListener(x -> v.performLongClick());
        return row;
    }

    /**
     * 0.13.1: a control that cannot act now says why in one line instead of swallowing the tap. The reason comes from
     * {@link ControlsHealth}, the same function Details reads, so the button and the information cannot disagree.
     */
    private View.OnClickListener guard(String id, View.OnClickListener real) {
        return v -> {
            String why = ControlsHealth.blocked(id, controlFacts());
            if (why == null) { real.onClick(v); return; }
            showOsd(why);
            Logx.note("button " + id + " cannot act: " + why);
        };
    }

    /** The live state the controls are judged against. Read fresh on every tap: never cached. */
    ControlsHealth.Facts controlFacts() {
        ControlsHealth.Facts f = new ControlsHealth.Facts();
        f.hasFile = current != null;
        f.hasPlayer = player != null;
        f.playing = player != null && player.isPlaying();
        f.durationMs = player != null ? Math.max(0, player.getDuration()) : 0;
        try { f.seekable = player != null && player.isCurrentMediaItemSeekable(); } catch (RuntimeException e) { f.seekable = false; }
        f.audioTracks = trackCount(C.TRACK_TYPE_AUDIO);
        f.textTracks = trackCount(C.TRACK_TYPE_TEXT);
        f.chapters = chapters != null ? chapters.size() : 0;
        f.pipSupported = pipSupported();
        f.screenReadable = videoFormat == null || videoFormat.cryptoType == C.CRYPTO_TYPE_NONE;
        f.locked = locked;
        return f;
    }

    /** Tracks of one type in the current item (0 when nothing is loaded). */
    private int trackCount(int type) {
        if (player == null) return 0;
        int n = 0;
        try {
            for (Tracks.Group g : player.getCurrentTracks().getGroups()) if (g.getType() == type) n += g.length;
        } catch (RuntimeException ignored) { }
        return n;
    }

    /** Creates the control (tap + long-press action as in 0.4.6) and keeps the field the rest of the activity updates. */
    private View makeControl(String id, int scale) {
        float s = ControlsLayout.drawnDp(ControlsLayout.BAR_BUTTON_DP, scale);
        switch (id) {
            case "back": return circleBtn(GlassIcons.BACK, s, v -> onBackPressed());
            case "title": {
                title = pillBtn("Phoenix Player " + BuildInfo.VERSION, v -> { if (current == null) openPicker(); else recentDialog(); });
                title.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                if (current != null) title.setText(displayName(current));
                longPress(title, this::openPicker);
                return title;
            }
            case "chapter": chapterPill = pillBtn("", v -> chaptersDialog()); return chapterPill;
            case "sound": soundBtn = circleBtn(GlassIcons.EQUALIZER, s, v -> phoenixSoundDialog()); return longPress(soundBtn, this::modeDialog);
            case "audio": return circleBtn(GlassIcons.AUDIO, s, guard("audio", v -> pickTrack(C.TRACK_TYPE_AUDIO)));
            case "subs": return longPress(circleBtn(GlassIcons.SUBS, s, guard("subs", v -> pickTrack(C.TRACK_TYPE_TEXT))), this::subtitleDialog);
            case "details": detailsBtn = circleBtn(GlassIcons.DETAILS, s, v -> showDetails()); return longPress(detailsBtn, this::codecDialog);
            case "more": return circleBtn(GlassIcons.MORE, s, v -> openPanel());
            case "rew": return circleBtn(GlassIcons.REPLAY10, s, guard("rew", v -> seekBy(-10000)));
            case "fwd": return circleBtn(GlassIcons.FORWARD10, s, guard("fwd", v -> seekBy(10000)));
            case "play": {
                int st = prefs.playButtonStyle();
                View.OnClickListener playClick = v -> { // shared by the orb styles and the Rive plasma ring
                    if (player == null) openPicker();
                    else if (player.isPlaying()) player.pause();
                    else {
                        if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
                        if (player.getPlaybackState() == Player.STATE_IDLE) { netRetries = 0; player.prepare(); } // 0.2.6: try again after an error
                        player.play();
                    }
                    scheduleHide();
                };
                if (!(playBig instanceof WaterOrbView)) {
                    WaterOrbView o = new WaterOrbView(this, st);
                    o.setImageDrawable(new GlassUi.IconDrawable(GlassIcons.FOLDER));
                    o.setOnClickListener(playClick);
                    o.setEffectsEnabled(prefs.buttonFx()); // 0.4.19: the button-effects switch means both animations
                    playBig = o;
                } else ((WaterOrbView) playBig).setStyle(st);
                wirePlayLongPress();
                if (playBig.getParent() instanceof ViewGroup) ((ViewGroup) playBig.getParent()).removeView(playBig);
                return playBig;
            }
            case "mode": modeIcon = circleBtn(GlassIcons.HEADPHONES, s, v -> modeDialog()); return longPress(modeIcon, this::roomStageDialog);
            case "lock": lockIcon = circleBtn(GlassIcons.LOCK_OPEN, s, v -> setLocked(true)); return longPress(lockIcon, this::gesturesDialog);
            case "rotate": rotateIcon = circleBtn(GlassIcons.ROTATE_AUTO, s, v -> cycleOrientation()); return longPress(rotateIcon, this::orientationDialog);
            case "speed": speedIcon = circleBtn(GlassIcons.SPEED, s, guard("speed", v -> speedDialog())); return speedIcon;
            case "repeat": repeatIcon = circleBtn(GlassIcons.REPEAT, s, guard("repeat", v -> toggleRepeat())); return longPress(repeatIcon, this::repeatDialog);
            case "ab": {
                abButton = circleBtn(GlassIcons.REPEAT, s, guard("ab", v -> pressAb()));
                abButton.setImageDrawable(abIcon);
                return longPress(abButton, () -> { ab.clear(); updateAbUi(); showOsd("A-B repeat off"); });
            }
            case "camera": return circleBtn(GlassIcons.CAMERA, s, guard("camera", v -> screenshot()));
            case "sync": return circleBtn(GlassIcons.SYNC_DELAY, s, guard("sync", v -> syncDialog()));
            case "zoom": return longPress(circleBtn(GlassIcons.ZOOM, s, v -> cropBars()), this::aspectDialog);
            case "pip": return circleBtn(GlassIcons.PIP, s, guard("pip", v -> enterPip()));
            case "fit": return longPress(circleBtn(GlassIcons.FIT, s, v -> cycleAspectQuick()), this::aspectDialog);
            case "sparkle": return longPress(circleBtn(GlassIcons.SPARKLE, s, v -> pictureDialog()), this::codecDialog);
            // 0.4.53: the refresh pill is back. It was removed in 0.4.52 as part of taking the technical readouts off the
            // screen; on the tablet that read as a missing control, because it is the only place the current rate is shown.
            case "hz": hzPill = pillBtn("\u2014 Hz", v -> displayDialog()); return hzPill; // a readout: never blocked
            default: return new View(this);
        }
    }

    /** Saves and applies a new controls configuration (editor, paste, reset). */
    void setControlsConfig(ControlsLayout.Config c) {
        controlsConfig = c;
        prefs.putString("controlsLayout", c.encode());
        builtLayoutKey = null;
        applyControlsLayout();
    }

    ControlsLayout.Config controlsConfig() { return controlsConfig; }

    private void openControlsEditor() {
        if (controlsEditor != null || controls == null) return;
        closePanel();
        setControlsVisible(true);
        ui.removeCallbacks(hideControls);
        controlsEditor = new ControlsEditor(this, controlsConfig.copy(), portraitNow(), new ControlsEditor.Host() {
            @Override public void apply(ControlsLayout.Config c) { setControlsConfig(c); }
            @Override public ControlsLayout.Fit fitFor(ControlsLayout.Layout l, boolean portrait) {
                return ControlsLayout.fit(l, portrait == portraitNow() ? barWidthDp() : otherOrientationWidthDp());
            }
            @Override public void closed() { controlsEditor = null; scheduleHide(); }
        });
        ((FrameLayout) controls.getParent()).addView(controlsEditor.view(), new FrameLayout.LayoutParams(-1, -1));
    }

    /** Bar width (dp) the other orientation would have (screen sides swapped, same padding). */
    private float otherOrientationWidthDp() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        int pad = controls == null ? dp(24) : controls.getPaddingLeft() + controls.getPaddingRight();
        return Math.max(0, m.heightPixels - pad) / m.density;
    }

    private TextView panelHeader(LinearLayout l, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(UiTheme.current.header);
        GlassUi.kind(t, GlassUi.KIND_HEADER);
        t.setTextSize(12);
        t.setAllCaps(true);
        t.setPadding(dp(6), dp(14), 0, dp(4));
        l.addView(t);
        return t;
    }

    private Button panelButton(LinearLayout l, String label, View.OnClickListener c) {
        Button b = button(label, c);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setBackground(GlassUi.touchable(this, false, false));
        b.setTextColor(UiTheme.current.text);
        GlassUi.kind(b, GlassUi.KIND_GLASS);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(44));
        lp.setMargins(0, dp(3), 0, dp(3));
        b.setLayoutParams(lp);
        l.addView(b);
        return b;
    }

    private FrameLayout buildPanel() {
        FrameLayout p = new FrameLayout(this);
        p.setBackground(GlassUi.panelBackground(this)); // 0.4.6 theme
        p.setClickable(true);
        ScrollView sv = new ScrollView(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(14), dp(10), dp(14), dp(18));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView ht = new TextView(this);
        ht.setText("More");
        ht.setTextColor(UiTheme.current.text);
        GlassUi.kind(ht, GlassUi.KIND_TEXT);
        ht.setTextSize(18);
        head.addView(ht, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView close = GlassUi.circle(this, GlassIcons.CHEVRON_RIGHT, 40, false, v -> closePanel());
        head.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
        l.addView(head);
        panelExtras = new LinearLayout(this); // 0.4.7: buttons removed from the bars / with no room on them
        panelExtras.setOrientation(LinearLayout.VERTICAL);
        l.addView(panelExtras);
        panelHeader(l, "File");
        panelButton(l, "Open video…", v -> { closePanel(); openPicker(); });
        panelButton(l, "Open folder… (incl. Blu-ray)", v -> { closePanel(); openFolder(); });
        panelButton(l, "Recent", v -> { closePanel(); recentDialog(); });
        panelButton(l, "Next video in folder", v -> playFolderOffset(1));
        autoNextButton = panelButton(l, autoNextLabel(), v -> { prefs.put("autoNext", !prefs.autoNext()); autoNextButton.setText(autoNextLabel()); if (!prefs.autoNext()) hideUpNext(); });
        longPress(autoNextButton, this::repeatDialog);
        panelButton(l, "Chapters", v -> chaptersDialog());
        panelButton(l, "Convert video to audio…", v -> convertDialog()); // 0.4.8
        panelHeader(l, "Sound");
        panelButton(l, "Phoenix Sound (Whisper Lift, surround, leveler)", v -> phoenixSoundDialog());
        modeButton = panelButton(l, "", v -> modeDialog());
        longPress(modeButton, this::roomStageDialog);
        boostButton = panelButton(l, "", v -> boostDialog());
        panelButton(l, "Audio / subtitle sync", v -> syncDialog());
        panelButton(l, "Channel test", v -> channelTestDialog());
        directFloatButton = panelButton(l, directFloatLabel(), v -> {
            prefs.put("directFloat", !prefs.directFloat());
            directFloatButton.setText(directFloatLabel());
            if (mode == Prefs.MODE_DIRECT && player != null) rebuildKeepingPosition();
            Toast.makeText(this, prefs.directFloat() ? "Device Dolby/Direct: 24-bit sources stay 24-bit (float output)."
                : "Device Dolby/Direct: 16-bit output", Toast.LENGTH_LONG).show();
        });
        longPress(directFloatButton, this::modeDialog);
        panelHeader(l, "Picture & subtitles");
        panelButton(l, "Aspect & zoom", v -> aspectDialog());
        panelButton(l, "Crop black bars", v -> cropBars());
        panelButton(l, "Picture (contours)", v -> pictureDialog());
        panelButton(l, "Subtitle style", v -> subtitleDialog());
        panelButton(l, "Display refresh", v -> displayDialog());
        panelButton(l, "Screenshot", v -> { closePanel(); screenshot(); });
        panelHeader(l, "Playback");
        panelButton(l, "Speed", v -> speedDialog());
        sleepButton = panelButton(l, "Sleep", v -> sleepDialog());
        longPress(panelButton(l, "Repeat this video on/off", v -> toggleRepeat()), this::repeatDialog);
        panelButton(l, "A-B repeat (set A / set B / off)", v -> pressAb());
        panelButton(l, "Picture-in-picture", v -> { closePanel(); enterPip(); });
        longPress(panelButton(l, "Lock screen", v -> { closePanel(); setLocked(true); }), this::gesturesDialog);
        bgButton = panelButton(l, "", v -> toggleBackground());
        longPress(bgButton, this::sleepDialog);
        updateBgButton();
        rotateButton = panelButton(l, "Rotate: " + Prefs.ORIENT_NAMES[prefs.orientation()], v -> cycleOrientation());
        longPress(rotateButton, this::orientationDialog);
        panelButton(l, "Gestures", v -> gesturesDialog());
        panelHeader(l, "Info");
        panelButton(l, "Details (file, video, audio, HDR, device codecs)", v -> { closePanel(); showDetails(); });
        panelButton(l, "Scan this film for scene changes", v -> { closePanel(); runSceneScan(); });
        infoButton = panelButton(l, "Info overlay: " + Prefs.INFO_NAMES[prefs.infoMode()], v -> infoModeDialog());
        panelButton(l, "Full codec report (text)", v -> codecDialog());
        panelHeader(l, "Look");
        panelButton(l, "Interface colours", v -> themeDialog());
        panelButton(l, "Customise controls", v -> openControlsEditor()); // 0.4.7
        playStyleButton = panelButton(l, playStyleLabel(), v -> pickPlayStyle()); // 0.4.7 toggle → 0.5.0 picker (5 styles)
        // 0.4.38: the Phoenix (front) colours and the button-effects switch were two rows doing one job — they now sit
        // together behind one entry, as asked, so Look does not fill up with variants of the same subject.
        panelButton(l, "Phoenix effects", v -> phoenixEffectsDialog());
        panelButton(l, "Startup intro: " + (prefs.showIntro() ? "On" : "Off"), v -> { // 0.4.34 phoenix intro
            prefs.showIntro(!prefs.showIntro());
            ((Button) v).setText("Startup intro: " + (prefs.showIntro() ? "On" : "Off"));
        });
        panelButton(l, "Water orb (colours & effects)", v -> orbDialog()); // 0.4.8
        panelButton(l, "Effect tuning (intensity, brightness, depth, colour, particles)", v -> tuningDialog()); // 0.4.19
        sv.addView(l);
        p.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        return p;
    }

    private Button infoButton, autoNextButton, directFloatButton;

    private void infoModeDialog() {
        String[] items = {"Off", "With the controls", "Always on screen"};
        new AlertDialog.Builder(this).setTitle("Info overlay").setSingleChoiceItems(items, prefs.infoMode(), (d, w) -> {
            d.dismiss();
            prefs.infoMode(w);
            if (infoButton != null) infoButton.setText("Info overlay: " + Prefs.INFO_NAMES[w]);
            updateInfoVisibility();
        }).setNegativeButton("Cancel", null).show();
    }

    private boolean panelOpen() { return controlsEditor != null || (panel != null && panel.getVisibility() == View.VISIBLE); }

    private void openPanel() {
        if (panel == null) return;
        panel.setVisibility(View.VISIBLE);
        scrim.setVisibility(View.VISIBLE);
        panel.setTranslationX(dp(300));
        panel.animate().translationX(0).setDuration(180).start();
        ui.removeCallbacks(hideControls);
    }

    private void closePanel() {
        if (!panelOpen()) return;
        scrim.setVisibility(View.GONE);
        panel.animate().translationX(dp(300)).setDuration(150).withEndAction(() -> panel.setVisibility(View.GONE)).start();
        scheduleHide();
    }

    /** 0.4.0: keep the screen on while playing or buffering to play; a paused, ended or failed video lets it time out. */
    private void updateKeepScreenOn() {
        int st = player == null ? Player.STATE_IDLE : player.getPlaybackState();
        boolean on = player != null && player.getPlayWhenReady() && (st == Player.STATE_READY || st == Player.STATE_BUFFERING);
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        updateHdrWindow();
    }

    /** 0.4.2: the window asked for HDR mode (COLOR_MODE_HDR) for the current video. */
    private boolean hdrModeOn;
    /** 0.4.54: 1 = HDR mode was the last request, 0 = SDR mode was, -1 = nothing has been asked yet. */
    private int hdrModeAsserted = -1;
    /** 0.4.54: the app asked the window for SDR mode (the "Always" tone-map direction), so the overlay can say so. */
    private boolean hdrSdrAsked;

    /**
     * 0.4.2: Android 14+: while an HDR video (HDR10 / HLG / Dolby Vision) is shown as HDR, ask the window for HDR mode. Android
     * normally switches by itself for an HDR SurfaceView, but some phones (seen on a vivo/iQOO with Android 16) keep the panel
     * at SDR brightness unless the window asks. Not when the app or the decoder tone-maps to SDR, not on a screen without HDR.
     */
    private void updateHdrWindow() {
        boolean toneMapped = Boolean.TRUE.equals(decoderToneMapped) || (vgl != null && vgl.plan.toneMap);
        // 0.4.52 (prompt part 2): the HDR-mode request switch is gone. Asking is what makes the panel enter HDR/Dolby Vision
        // on this hardware, so it is simply always done — there is nothing left for a user to decide.
        boolean want = Build.VERSION.SDK_INT >= 34 && player != null && videoFormat != null
            && VideoInfoText.isHdr(videoFormat) && (screenPq || screenHlg) && !toneMapped;
        // 0.4.54 (the user's "screen still stays HDR on Always" report — he was right): the app used to send its colour-mode
        // request only when the state *changed*, and the only request it ever made was COLOR_MODE_HDR. Nothing in the app
        // ever asked for SDR. So a panel that had taken an HDR request, or that switched itself to HDR for an HDR surface,
        // simply stayed in HDR once "Always" began tone-mapping — SDR picture values on an HDR panel, which is what he saw.
        // Both directions are now asserted, and the assert is repeated whenever the wanted state is not the asserted one.
        boolean hdrVideo = videoFormat != null && VideoInfoText.isHdr(videoFormat);
        boolean sdrAsk = Build.VERSION.SDK_INT >= 34 && !want && (screenPq || screenHlg || hdrModeAsserted == 1);
        boolean changed = want != hdrModeOn;
        hdrModeOn = want;
        hdrSdrAsked = sdrAsk;
        if (changed || (!want && hdrModeAsserted != 0) || (want && hdrModeAsserted != 1)) {
            hdrModeAsserted = want ? 1 : 0;
            try { getWindow().setColorMode(want ? ActivityInfo.COLOR_MODE_HDR : ActivityInfo.COLOR_MODE_DEFAULT); }
            // 0.4.49 (register C2): a refused HDR request used to be indistinguishable from a granted one
            catch (RuntimeException e) { Logx.quiet("setColorMode(" + (want ? "HDR" : "default") + ")", e); }
            // 0.4.46 (register A3): 1.5 s later, ask the panel whether it took the request, and keep the answer for the overlay
            ui.removeCallbacks(hdrVerify);
            ui.postDelayed(hdrVerify, 1500);
        }
        if (!hdrVideo && !want) hdrVerdict = ""; // nothing HDR in play: there is no question to answer
    }

    private void updatePlayIcon(boolean playing) {
        if (playBig == null) return;
        // 0.4.21: every play-button style is a WaterOrbView again (the Rive plasma view is gone), and none of the
        // animated styles paint a glyph — setPlaying drives the animation instead.
        if (playBig instanceof WaterOrbView) {
            ((WaterOrbView) playBig).setPlaying(playing);
            if (((WaterOrbView) playBig).style() == WaterOrbView.STYLE_GLASS) {
                GlassUi.setIcon((ImageView) playBig, player == null ? GlassIcons.FOLDER : playing ? GlassIcons.PAUSE : GlassIcons.PLAY);
            } else {
                GlassUi.setIcon((ImageView) playBig, GlassIcons.FOLDER); // never drawn (no super.onDraw); keeps the drawable non-null
            }
            return;
        }
        GlassUi.setIcon((ImageView) playBig, player == null ? GlassIcons.FOLDER : playing ? GlassIcons.PAUSE : GlassIcons.PLAY);
    }

    /**
     * 0.4.21: the play button's long press. Water orb / classic glass → the water orb settings; every animated
     * style (Phoenix, the twenty effects, Plasma Shockwave, the iridescent orb) → that animation's Effect
     * tuning. The button now runs this gesture itself (WaterOrbView.setOnSettingsLongPress) instead of a
     * View long-click listener, so nothing else can steal it and open the Play button list instead.
     */
    private void wirePlayLongPress() {
        if (!(playBig instanceof WaterOrbView)) return;
        final WaterOrbView o = (WaterOrbView) playBig;
        o.setOnSettingsLongPress(() -> {
            if (o.style() <= WaterOrbView.STYLE_GLASS) orbDialog();
            else if (o.style() == WaterOrbView.STYLE_PHX_FRONT) phoenixDialog();   // 0.4.34: colours, not tuning
            else if (WaterOrbView.isClip(o.style())) clipMenu(ClipFrames.slotOfStyle(o.style()));  // 0.4.32
            else tuningDialog();
        });
    }

    private Button playStyleButton;

    private String playStyleLabel() {
        int st = prefs.playButtonStyle();
        int slot = ClipFrames.slotOfStyle(st);
        if (slot >= 0 && !ClipFrames.readName(this, slot).isEmpty()) return "Play button: " + clipTitle(slot);
        return "Play button: " + WaterOrbView.STYLE_NAMES[st];
    }

    /**
     * 0.4.32: the picker labels. A clip slot shows its own name, and an empty slot says so instead of looking like a
     * broken effect — the eight imported-clip slots are otherwise indistinguishable from each other.
     */
    private CharSequence[] stylePickerLabels() {
        CharSequence[] out = new CharSequence[WaterOrbView.STYLE_NAMES.length];
        for (int i = 0; i < out.length; i++) {
            int slot = ClipFrames.slotOfStyle(i);
            if (slot < 0) {
                out[i] = WaterOrbView.STYLE_NAMES[i];
            } else if (ClipFrames.count(this, slot) > 0) {
                out[i] = WaterOrbView.STYLE_NAMES[i] + " — " + clipTitle(slot);
            } else {
                out[i] = WaterOrbView.STYLE_NAMES[i] + " — empty";
            }
        }
        return out;
    }

    /**
     * 0.4.34: the Play button list, rebuilt as a real list with a drag handle on every row.
     *
     * <p>What it fixes: the old picker was a fixed AlertDialog radio list — 34 rows in shipped order, with no way to
     * put the two styles you actually use at the top. Now every row carries a ⠿ handle: drag it and the row follows
     * your finger (the list reorders live), and the order is remembered in Prefs. Tapping the row still chooses the
     * style exactly as before, and the retired numbers (Tiger Roar 13, Angel Wings 15) are not in the list at all.
     */
    private void pickPlayStyle() {
        final LinearLayout shell = column();
        hint(shell, "Tap a style to use it. Drag the ⠿ handle beside any row to rearrange the list — your order is "
            + "remembered.");

        final StyleOrderList list = new StyleOrderList(this);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(list);
        list.scroll = sv;
        shell.addView(sv, new LinearLayout.LayoutParams(-1, dp(390)));

        final AlertDialog[] holder = new AlertDialog[1];
        list.onOrderChanged = () -> prefs.styleOrder(list.orderArray());
        list.onPick = style -> {
            // 0.4.37: close the dialog first and let it go, then rebuild the controls on the next loop. Rebuilding the
            // play button while a dialog is still dismissing on top of it is asking for a window teardown race.
            if (holder[0] != null) holder[0].dismiss();
            ui.post(() -> {
                try {
                    prefs.playButtonStyle(style);
                    if (playStyleButton != null) playStyleButton.setText(playStyleLabel());
                    builtLayoutKey = null;
                    applyControlsLayout();
                    if (WaterOrbView.isClip(style)) clipMenu(ClipFrames.slotOfStyle(style)); // needs a clip to show
                } catch (Throwable t) {
                    // a decorative choice must never take the player down
                    android.widget.Toast.makeText(this, "Could not apply that style: " + t, android.widget.Toast.LENGTH_LONG).show();
                }
            });
        };

        LinearLayout br = new LinearLayout(this);
        Button mine = new Button(this);
        mine.setAllCaps(false);
        mine.setText("My animations…");
        mine.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            clipMenu(prefs.playButtonStyle() >= WaterOrbView.STYLE_MY_CLIP
                ? ClipFrames.slotOfStyle(prefs.playButtonStyle()) : firstFreeClipSlot());
        });
        br.addView(mine, new LinearLayout.LayoutParams(0, -2, 1));
        Button reset = new Button(this);
        reset.setAllCaps(false);
        reset.setText("Reset order");
        reset.setOnClickListener(v -> {
            prefs.putString("styleOrder", "");
            list.rebuild();
        });
        br.addView(reset, new LinearLayout.LayoutParams(0, -2, 1));
        shell.addView(br);

        AlertDialog d = new AlertDialog.Builder(this).setTitle("Play button").setView(scrolled(shell))
            .setNegativeButton("Cancel", null).create();
        holder[0] = d;
        d.show();
        if (d.getWindow() != null) d.getWindow().setDimAmount(0.35f);
    }

    /**
     * 0.4.34: a vertical list whose rows can be dragged by the handle on the right. The container intercepts the
     * gesture (not the row), so the row being dragged can be re-parented without cancelling the touch; the dragged
     * row is moved, never rebuilt, and the ScrollView is scrolled by hand while the finger is near an edge.
     */
    private final class StyleOrderList extends LinearLayout {
        private final java.util.ArrayList<Integer> order = new java.util.ArrayList<>();
        final int rowH = dp(50);
        /** Hit area of the handle on the right edge — a little wider than the glyph, so a thumb can find it. */
        final int HANDLE_W = dp(64);
        private int dragIndex = -1;
        private float under;
        ScrollView scroll;
        Runnable onOrderChanged;
        StyleSink onPick;

        StyleOrderList(Context c) {
            super(c);
            setOrientation(VERTICAL);
            rebuild();
        }

        void rebuild() {
            removeAllViews();
            order.clear();
            for (int v : prefs.styleOrder()) order.add(v);
            for (int i = 0; i < order.size(); i++) addView(rowFor(order.get(i)));
        }

        private View rowFor(final int style) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setTag(style);
            // 0.4.37: the rows MUST be exactly rowH tall. Without this the drag maths divided a finger position by a
            // height the rows did not have, so every move computed the wrong index and the list never reordered.
            row.setLayoutParams(new LinearLayout.LayoutParams(-1, rowH));
            boolean sel = style == prefs.playButtonStyle();
            TextView name = new TextView(getContext());
            name.setText(styleLabel(style));
            name.setTextSize(15);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setTextColor(sel ? UiTheme.current.accentA : UiTheme.current.text);
            name.setPadding(dp(18), 0, dp(6), 0);
            row.addView(name, new LinearLayout.LayoutParams(0, -1, 1));
            if (sel) {  // a quiet marker instead of a radio button, so the handle stays the only chrome
                View dot = new View(getContext());
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(UiTheme.current.accentA);
                dot.setBackground(g);
                row.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
            }
            TextView handle = new TextView(getContext());
            handle.setText("\u2807");           // ⠿ braille dots — reads as "drag me" at any size
            handle.setTextSize(19);
            handle.setAlpha(sel ? 1f : .55f);
            handle.setGravity(Gravity.CENTER);
            handle.setTextColor(UiTheme.current.text);
            row.addView(handle, new LinearLayout.LayoutParams(dp(52), -1));
            row.setOnClickListener(v -> { if (onPick != null) onPick.pick(style); });
            return row;
        }

        int[] orderArray() {
            int[] a = new int[order.size()];
            for (int i = 0; i < a.length; i++) a[i] = order.get(i);
            return a;
        }

        /**
         * Which row is under this y? Measured from the children themselves, so it stays right even if a row ever ends
         * up a pixel or two off the nominal height.
         */
        private int indexAtY(float y) {
            int n = getChildCount();
            if (n == 0) return -1;
            for (int i = 0; i < n; i++) {
                View c = getChildAt(i);
                if (y < c.getBottom()) return i;
            }
            return n - 1;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                int i = indexAtY(e.getY());
                if (e.getX() >= getWidth() - HANDLE_W && i >= 0 && i < getChildCount()) {
                    dragIndex = i;
                    under = e.getY();
                    View v = getChildAt(i);
                    v.setAlpha(.55f);
                    v.setTranslationX(-dp(10));   // the row lifts toward the finger
                    // 0.4.37: without this the ScrollView takes the gesture after ~8 dp and the drag dies. The list
                    // owns the finger from the handle until it is released.
                    ViewParent p = getParent();
                    if (p != null) p.requestDisallowInterceptTouchEvent(true);
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (dragIndex < 0) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    int target = indexAtY(e.getY());
                    if (target != dragIndex) {
                        int from = dragIndex;
                        View v = getChildAt(from);
                        removeViewAt(from);
                        addView(v, target);
                        Integer moved = order.remove(from);
                        order.add(target, moved);
                        dragIndex = target;
                        if (onOrderChanged != null) onOrderChanged.run();
                    }
                    // hand-scroll while the finger is at an edge: the ScrollView never sees this gesture
                    if (scroll != null) {
                        float y = e.getY() - getTop();
                        if (y < dp(30)) scroll.scrollBy(0, -dp(14));
                        else if (y > getHeight() - dp(30)) scroll.scrollBy(0, dp(14));
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    View v = dragIndex >= 0 && dragIndex < getChildCount() ? getChildAt(dragIndex) : null;
                    if (v != null) { v.setAlpha(1f); v.setTranslationX(0f); }
                    dragIndex = -1;
                    ViewParent p = getParent();
                    if (p != null) p.requestDisallowInterceptTouchEvent(false);
                    if (onOrderChanged != null) onOrderChanged.run();
                    break;
                }
                default:
                    break;
            }
            return true;
        }
    }

    private interface StyleSink { void pick(int style); }

    /** 0.4.34: one label for one style number, shared by the list and the Look row. */
    private String styleLabel(int style) {
        if (StyleIndex.isRetired(style)) return "";
        int slot = ClipFrames.slotOfStyle(style);
        if (slot < 0) return WaterOrbView.STYLE_NAMES[style];
        String name = WaterOrbView.STYLE_NAMES[style];
        return ClipFrames.count(this, slot) > 0 ? name + " — " + clipTitle(slot) : name + " — empty";
    }

    // ---- 0.4.26: "My animation" — the user's own clips on the play button ---------------------------------

    /** 0.4.30: slot the clip menu was opened for (0…7), and the slot waiting for the picker. */
    private int clipSlot = 0;
    private int pendingClipSlot = 0;

    private int firstFreeClipSlot() {
        for (int i = 0; i < ClipFrames.SLOTS; i++) if (ClipFrames.count(this, i) == 0) return i;
        return 0;
    }

    private String clipSlotName(int slot) { return WaterOrbView.STYLE_NAMES[ClipFrames.styleOfSlot(slot)]; }

    /** 0.4.30: one menu per slot — import, remove, erase strength, hand mask, rename, ping-pong, diagnostics. */
    private void clipMenu(int slot) {
        clipSlot = Math.max(0, Math.min(ClipFrames.SLOTS - 1, slot));
        boolean has = ClipFrames.has(this, clipSlot);
        String erase = eraseOf(clipSlot);
        String[] items = has
            ? new String[]{"Choose a different video…", "Remove this clip",
                "Loop: " + (ClipFrames.pingPong(this, clipSlot) ? "ping-pong (no visible join)" : "forward"),
                "Erase background: " + erase + " (re-reads the clip)",
                "Fix the background by hand…",
                "Rename this clip…",
                "Diagnostics",
                "Preview: " + ClipFrames.describe(this, clipSlot)}
            : new String[]{"Choose a video…", "Erase background: " + erase + " (applies next import)",
                "Pick a different slot…"};
        new AlertDialog.Builder(this)
            .setTitle(clipTitle(clipSlot))
            .setItems(items, (d, which) -> {
                if (!has) {
                    if (which == 0) pickClipVideo();
                    else if (which == 1) toggleErase(clipSlot);
                    else clipSlotPicker();
                    return;
                }
                if (which == 0) pickClipVideo();
                else if (which == 1) {
                    ClipFrames.clear(this, clipSlot);
                    if (prefs.playButtonStyle() == ClipFrames.styleOfSlot(clipSlot)) {
                        prefs.playButtonStyle(WaterOrbView.STYLE_PLASMA_VORTEX); // nothing to draw: fall back
                        playStyleButton.setText(playStyleLabel());
                        builtLayoutKey = null;
                        applyControlsLayout();
                    }
                    toast(clipTitle(clipSlot) + " removed");
                } else if (which == 2) {
                    ClipFrames.setPingPong(this, clipSlot, !ClipFrames.pingPong(this, clipSlot));
                    rebuilt(3);
                    toast("Loop: " + (ClipFrames.pingPong(this, clipSlot) ? "ping-pong" : "forward"));
                } else if (which == 3) toggleErase(clipSlot);
                else if (which == 4) maskEditor(clipSlot);
                else if (which == 5) renameClip(clipSlot);
                else if (which == 6) clipDiagnostics(clipSlot);
                else toast(ClipFrames.describe(this, clipSlot));
            })
            .setNegativeButton("Close", null)
            .show();
    }

    /** The label the user gave a clip, or the style name. */
    private String clipTitle(int slot) {
        String n = ClipFrames.readName(this, slot);
        return n.isEmpty() ? WaterOrbView.STYLE_NAMES[ClipFrames.styleOfSlot(slot)] : n;
    }

    private String eraseOf(int slot) {
        String e = prefs.str("clipErase" + slot);
        return e == null ? ClipMatte.ERASE_AUTO : e;
    }

    /** Rebuild the button after a setting that changes how it draws (loop mode, fps, mask). */
    private void rebuilt(int unused) {
        builtLayoutKey = null;
        applyControlsLayout();
        if (playBig instanceof WaterOrbView) ((WaterOrbView) playBig).themeChanged();
    }

    /** Erase strength cycles auto → strong → glow → off; the clip is re-baked from the same video when possible. */
    private void toggleErase(int slot) {
        String cur = eraseOf(slot);
        String next = ClipMatte.ERASE_AUTO.equals(cur) ? ClipMatte.ERASE_STRONG
            : ClipMatte.ERASE_STRONG.equals(cur) ? ClipMatte.ERASE_GLOW
            : ClipMatte.ERASE_GLOW.equals(cur) ? ClipMatte.ERASE_OFF : ClipMatte.ERASE_AUTO;
        prefs.putString("clipErase" + slot, next);
        rebake(slot, "erase " + next);
    }

    /** Re-bake a slot from its original video (needs the persisted read permission). */
    private void rebake(int slot, String why) {
        String uri = ClipFrames.readSource(this, slot);
        if (ClipFrames.has(this, slot) && uri != null) {
            toast("Re-reading the clip with " + why + "…");
            importClip(Uri.parse(uri), slot);
        } else {
            toast("Erase background: " + eraseOf(slot) + " — applies to the next import");
        }
    }

    // ---- 0.4.32: "Fix the background by hand" — the escape hatch for a subject that matches its own background

    private void maskEditor(final int slot) {
        if (!ClipFrames.has(this, slot)) {
            toast("Import a clip first");
            return;
        }
        final ClipMaskEditor editor = new ClipMaskEditor(this);
        editor.load(this, slot, ClipFrames.hasMask(this, slot) ? ClipFrames.readMask(this, slot) : null);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(10);

        final Button keep = new Button(this);
        keep.setText("Keep (paint the subject)");
        keep.setOnClickListener(v -> { editor.setErasing(false); keep.setSelected(true); });
        final Button erase = new Button(this);
        erase.setText("Erase (paint the background)");
        erase.setOnClickListener(v -> { editor.setErasing(true); erase.setSelected(true); });

        final Button fit = new Button(this);
        fit.setText("Fit");
        fit.setOnClickListener(v -> editor.resetZoom());

        final SeekBar size = new SeekBar(this);
        size.setMax(60);
        size.setProgress(14);
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int value, boolean fromUser) {
                editor.setBrushRadius(4f + value);
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });

        row.setPadding(pad, pad, pad, 0);
        row.addView(keep, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f));
        row.addView(erase, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f));
        row.addView(fit, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.6f));
        box.addView(row);
        box.addView(size);
        box.addView(editor, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, (int) (getResources().getDisplayMetrics().heightPixels * 0.55f)));
        keep.setSelected(true);

        new AlertDialog.Builder(this)
            .setTitle("Fix the background — " + clipTitle(slot))
            .setMessage("One finger paints: white what must stay, black what must go. Two fingers pinch to zoom and "
                + "drag to move, so a small subject can be painted accurately. Unpainted area is left to the "
                + "automatic matte.")
            .setView(scrolled(box))
            .setPositiveButton("Save & re-bake", (d, w) -> {
                if (editor.save(this, slot)) {
                    rebake(slot, "your hand mask");
                } else {
                    toast("Could not save the mask");
                }
            })
            .setNeutralButton("Clear mask", (d, w) -> {
                ClipFrames.clearMask(this, slot);
                rebake(slot, "no mask");
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Rename a clip — the name is what the picker shows instead of "My animation 3". */
    private void renameClip(final int slot) {
        final EditText input = new EditText(this);
        input.setText(ClipFrames.readName(this, slot));
        input.setHint("e.g. plasma loop");
        new AlertDialog.Builder(this)
            .setTitle("Rename " + clipTitle(slot))
            .setView(scrolled(input))
            .setPositiveButton("Save", (d, w) -> {
                ClipFrames.writeName(this, slot, input.getText().toString());
                builtLayoutKey = null;
                playStyleButton.setText(playStyleLabel());
                toast("Renamed");
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Which slot to work on — 0.4.32: empty slots are hidden, and adding a clip is its own entry. */
    private void clipSlotPicker() {
        final java.util.ArrayList<Integer> slots = new java.util.ArrayList<>();
        for (int i = 0; i < ClipFrames.SLOTS; i++) if (ClipFrames.count(this, i) > 0) slots.add(i);
        String[] labels = new String[slots.size() + 1];
        for (int k = 0; k < slots.size(); k++) {
            int slot = slots.get(k);
            labels[k] = clipTitle(slot) + " — " + ClipFrames.describe(this, slot);
        }
        labels[labels.length - 1] = "Add a clip…";
        new AlertDialog.Builder(this)
            .setTitle("My animations")
            .setItems(labels, (d, which) -> {
                if (which == labels.length - 1) {
                    clipSlot = firstFreeClipSlot();
                    pickClipVideo();
                } else {
                    clipMenu(slots.get(which));
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    /**
     * 0.4.28: everything the importer decided, on one screen — which decode path actually ran, what the source is,
     * how the matte was made and whether the loop really moves. This is the screen that turns "it looks wrong" into
     * a diagnosis instead of another guess.
     */
    private void clipDiagnostics(int slot) {
        String diag = ClipFrames.readDiag(this, slot);
        String meta = ClipFrames.readMeta(this, slot);
        String text = (meta.isEmpty() ? "" : meta + "\n\n") + diag;
        new AlertDialog.Builder(this)
            .setTitle(clipSlotName(slot) + " — diagnostics")
            .setMessage(text.trim())
            .setPositiveButton("Choose a different video…", (d, w) -> { clipSlot = slot; pickClipVideo(); })
            .setNegativeButton("Close", null)
            .show();
    }

    /** The system document picker, filtered to video (and gif, which some players export). */
    private void pickClipVideo() {
        pendingClipSlot = clipSlot;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "image/gif"});
        try {
            startActivityForResult(i, REQ_CLIP);
        } catch (Exception e) {
            toast("No file picker available");
        }
    }

    /** Bake the picked video into the button loop, off the main thread, then select that clip's style. */
    private void importClip(final Uri u, final int slot) {
        toast("Reading that video…");
        final String erase = eraseOf(slot);
        new Thread(() -> {
            final ClipImporter.Result res;
            try {
                res = ClipImporter.importFrom(this, u, slot, erase);
            } catch (Throwable t) {   // 0.4.33: a bad clip must never take the app down with it
                runOnUiThread(() -> toast("That video could not be read (" + t.getClass().getSimpleName() + ")"));
                return;
            }
            runOnUiThread(() -> {
                toast(res.message);
                if (!res.ok) return;
                prefs.playButtonStyle(ClipFrames.styleOfSlot(slot));
                playStyleButton.setText(playStyleLabel());
                builtLayoutKey = null;
                applyControlsLayout();   // rebuilds the orb, which loads the frames
                if (playBig instanceof WaterOrbView) ((WaterOrbView) playBig).themeChanged();
            });
        }, "clip-import").start();
    }

    private void toast(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    // 0.4.19: "Play button colours" is gone. One tuning mode drives every animated effect instead — the five
    // knobs are stored in Prefs and pushed straight into the renderers, live.
    /** Pushes the five stored knobs into the renderers (called at startup and on every slider move). */
    private void pushTuning() {
        FxTuning.apply(prefs.tuneIntensity(), prefs.tuneBrightness(), prefs.tuneDepth(),
            prefs.tuneColour(), prefs.tuneParticles());
    }

    private void tuningDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        box.setPadding(pad, dp(10), pad, dp(4));
        // 0.4.32: the sliders run to 200 % (they were capped at the 100 % default), so every knob can push past the
        // shipped look as well as pull it down to nothing.
        addTuningSlider(box, "Intensity", Prefs.TUNE_MAX, () -> prefs.tuneIntensity(), v -> prefs.tuneIntensity(v));
        addTuningSlider(box, "Brightness", Prefs.TUNE_MAX, () -> prefs.tuneBrightness(), v -> prefs.tuneBrightness(v));
        addTuningSlider(box, "Immersiveness (depth)", Prefs.TUNE_MAX, () -> prefs.tuneDepth(), v -> prefs.tuneDepth(v));
        addTuningSlider(box, "Colour richness", Prefs.TUNE_MAX, () -> prefs.tuneColour(), v -> prefs.tuneColour(v));
        addTuningSlider(box, "Particles", Prefs.TUNE_MAX, () -> prefs.tuneParticles(), v -> prefs.tuneParticles(v));
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle("Effect tuning")
            .setView(scrolled(box))
            .setPositiveButton("Done", null)
            .setNeutralButton("Reset", (d, w) -> {
                prefs.resetTuning();
                pushTuning();
                if (playBig instanceof WaterOrbView) ((WaterOrbView) playBig).themeChanged();
                tuningDialog();
            })
            .create();
        dlg.show();
    }

    /** Progress bar + live label; every change persists and is pushed into {@link FxTuning} immediately. */
    private void addTuningSlider(LinearLayout box, String label, int max, java.util.function.IntSupplier get,
                                 java.util.function.IntConsumer set) {
        int cur = get.getAsInt();
        TextView t = new TextView(this);
        t.setText(label + ": " + cur + "%");
        t.setTextSize(15f);
        box.addView(t);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        sb.setProgress(cur);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                t.setText(label + ": " + value + "%");
                if (!fromUser) return;
                set.accept(value);
                pushTuning();
                if (playBig instanceof WaterOrbView) ((WaterOrbView) playBig).themeChanged();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        box.addView(sb);
    }

    private void updateTimeUi(long p, long d) {
        // 0.13.0 #14: a study belongs to a paused picture; the moment the film runs again it goes away.
        if (chronoView != null && chronoView.getVisibility() == View.VISIBLE && player != null && player.isPlaying()) chronoDismiss();
        if (gseek == null) return;
        long buf = player != null ? player.getBufferedPosition() : 0;
        if (!gseek.dragging()) gseek.setProgress(p, buf, d);
        if (d > 0 && d != chapterSegDuration) { chapterSegDuration = d; gseek.setChapters(Chapters.segments(chapters, d)); }
        gseek.setAb(ab.a, ab.b);
        elapsedText.setText(fmtTime(p));
        totalText.setText(d <= 0 ? "--:--" : showRemaining ? "−" + fmtTime(Math.max(0, d - p)) : fmtTime(d));
    }

    /** Chapter / clock pill, aspect pill, refresh pill, speed state (every 2 s while visible). */
    private void updateStatusPills() {
        if (controls == null || controls.getVisibility() != View.VISIBLE) return;
        long p = player != null ? player.getCurrentPosition() : 0, d = player != null ? player.getDuration() : 0;
        String clock = android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date());
        int ci = Chapters.indexAt(chapters, p);
        String chap = ci >= 0 ? Chapters.label(chapters, ci) : "";
        if (chap.length() > 26) chap = chap.substring(0, 25) + "…";
        String ends = "";
        if (player != null && d > 0 && player.isPlaying())
            ends = " · ends " + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(System.currentTimeMillis() + (long) ((d - p) / Math.max(.25f, speed))));
        chapterPill.setText(chap.isEmpty() ? clock + ends : clock + " · " + chap);
        android.view.Display disp = getDisplay();
        float hz = disp != null ? disp.getRefreshRate() : 0;
        if (hzPill != null) hzPill.setText(hz > 0 ? Math.round(hz) + " Hz" : "Display"); // 0.4.52: normally absent
        GlassUi.setActive(speedIcon, Math.abs(speed - 1f) > 0.001f);
        GlassUi.setActive(modeIcon, mode == Prefs.MODE_ROOMSTAGE);
    }

    static String aspectShort(int a) {
        switch (a) {
            case Prefs.ASPECT_FIT: return "Fit";
            case Prefs.ASPECT_FILL: return "Fill";
            case Prefs.ASPECT_STRETCH: return "Stretch";
            case Prefs.ASPECT_ORIGINAL: return "Original";
            case Prefs.ASPECT_CUSTOM: return "Custom";
            default: return a >= 0 && a < Prefs.ASPECT_NAMES.length ? Prefs.ASPECT_NAMES[a] : "Fit";
        }
    }

    /** Fit → Stretch → Original size → Fit (0.4.0: Fill removed; Custom → Fit); zoom/pan of the current setting are kept. */
    private void cycleAspectQuick() {
        int[] order = {Prefs.ASPECT_FIT, Prefs.ASPECT_STRETCH, Prefs.ASPECT_ORIGINAL};
        int next = Prefs.ASPECT_FIT;
        for (int i = 0; i < order.length; i++) if (order[i] == geo.aspect) { next = order[(i + 1) % order.length]; break; }
        geo.aspect = next;
        geoBeforeCrop = null;
        saveGeo();
        videoBox.requestLayout();
        showOsd(Prefs.ASPECT_NAMES[next]);
        updateStatusPills();
    }

    private void updateRotateIcon() {
        if (rotateIcon == null) return;
        int o = prefs.orientation();
        GlassUi.setIcon(rotateIcon, o == Prefs.ORIENT_AUTO ? GlassIcons.ROTATE_AUTO : o == Prefs.ORIENT_PORTRAIT ? GlassIcons.ROTATE_PORTRAIT : GlassIcons.ROTATE_LANDSCAPE);
    }

    // ------------------------------------------------------------------ 0.2.5 repeat and A-B repeat
    private void toggleRepeat() {
        boolean on = !prefs.flag("repeatOne");
        prefs.put("repeatOne", on);
        if (player != null) player.setRepeatMode(on ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        updateRepeatIcon();
        showOsd(on ? "Repeat this video: on" : "Repeat: off");
    }

    private void updateRepeatIcon() {
        if (repeatIcon == null) return;
        boolean on = prefs.flag("repeatOne");
        GlassUi.setIcon(repeatIcon, on ? GlassIcons.REPEAT_ONE : GlassIcons.REPEAT);
        GlassUi.setActive(repeatIcon, on);
    }

    private void pressAb() {
        if (player == null) return;
        int st = ab.press(player.getCurrentPosition());
        updateAbUi();
        showOsd(st == 1 ? "A set at " + fmtTime(ab.a) + "\nTap again at the end point (B)" : st == 2 ? "Repeating " + fmtTime(ab.a) + " – " + fmtTime(ab.b) : "A-B repeat off");
    }

    private void updateAbUi() {
        abIcon.setState(ab.state());
        if (abButton != null) GlassUi.setActive(abButton, ab.state() == 2);
        if (gseek != null) gseek.setAb(ab.a, ab.b);
        ui.removeCallbacks(abTick);
        if (ab.state() == 2) ui.post(abTick);
    }

    // ------------------------------------------------------------------ 0.2.5 chapters
    private void loadChapters(final Uri uri) {
        chapters = new ArrayList<>();
        chapterSegDuration = -1;
        if (gseek != null) gseek.setChapters(null);
        // 0.2.8: fonts attached to an MKV (for full ASS subtitles) are read with the chapters, from the same source
        final boolean wantFonts = assView != null && prefs.assFull() && in.roomstage.player.subs.Ass.available()
            && uri != null && !"asset".equals(uri.getScheme()) && !isBd(uri);
        if (assView != null) assView.feed.newVideo(wantFonts);
        if (uri == null || "asset".equals(uri.getScheme())) return;
        if (isBd(uri)) { chapters = bdTitle.chapters(); return; } // 0.2.6: playlist marks
        final boolean http = isStream(uri);
        final java.util.Map<String, String> hdrs = stream != null && uri.equals(stream.uri) ? stream.headers : null;
        final Uri bdTree = clipBdTree; final String bdDoc = clipBdDoc;
        new Thread(() -> {
            List<Chapters.Chapter> r = new ArrayList<>();
            List<MkvFonts.Font> fonts = new ArrayList<>();
            if (http) { // 0.2.6: MKV/MP4 chapters over HTTP range requests (a few 64 KB blocks)
                HttpSource hs = null;
                try { hs = new HttpSource(uri.toString(), hdrs, 15000); r = Chapters.read(hs); } catch (Exception | OutOfMemoryError ignored) { }
                if (wantFonts && hs != null) try { fonts = MkvFonts.read(hs, 24L << 20); } catch (Exception | OutOfMemoryError ignored) { }
            } else if (bdTree != null) { // 0.2.6: .m2ts from a disc folder: chapters from the playlist of this clip
                try {
                    BdFolder f = BdFolder.load(getContentResolver(), bdTree, bdDoc, null);
                    String id = Bluray.clipId(queryName(uri));
                    Bluray.Playlist p = f == null || id == null ? null : Bluray.forSingleClip(f.playlists, id);
                    if (p != null) r = p.chapters();
                } catch (Exception ignored) { }
            } else try (android.os.ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
                if (pfd != null) {
                    final java.io.FileInputStream in = new java.io.FileInputStream(pfd.getFileDescriptor());
                    final java.nio.channels.FileChannel ch = in.getChannel();
                    final long size = pfd.getStatSize() > 0 ? pfd.getStatSize() : ch.size();
                    Chapters.Source src = new Chapters.Source() {
                        public long length() { return size; }
                        public int read(long pos, byte[] b, int off, int len) throws java.io.IOException {
                            return ch.read(java.nio.ByteBuffer.wrap(b, off, len), pos);
                        }
                    };
                    r = Chapters.read(src);
                    if (wantFonts) try { fonts = MkvFonts.read(src, 64L << 20); } catch (Exception | OutOfMemoryError ignored) { }
                }
            } catch (Exception | OutOfMemoryError ignored) { }
            final List<Chapters.Chapter> res = r;
            final List<MkvFonts.Font> fres = fonts;
            ui.post(() -> {
                if (!uri.equals(current)) return;
                if (assView != null) { // 0.2.8
                    for (MkvFonts.Font f : fres) assView.feed.font(f.name, f.data);
                    assView.feed.fontsDone(fres.size());
                }
                chapters = res;
                chapterSegDuration = -1;
                if (player != null) updateTimeUi(player.getCurrentPosition(), player.getDuration());
                updateStatusPills();
            });
        }, "chapters").start();
    }

    private void chaptersDialog() {
        if (player == null) return;
        if (chapters.isEmpty()) { Toast.makeText(this, "This file has no chapters (MKV and MP4 chapters are read).", Toast.LENGTH_LONG).show(); return; }
        String[] items = new String[chapters.size()];
        for (int i = 0; i < items.length; i++) items[i] = fmtTime(chapters.get(i).startMs) + "   " + Chapters.label(chapters, i);
        int cur = Chapters.indexAt(chapters, player.getCurrentPosition());
        new AlertDialog.Builder(this).setTitle("Chapters (" + chapters.size() + ")")
            .setSingleChoiceItems(items, cur, (d, w) -> { player.seekTo(chapters.get(w).startMs); d.dismiss(); showOsd(Chapters.label(chapters, w)); })
            .setNeutralButton("Previous", (d, w) -> player.seekTo(Chapters.previousStart(chapters, player.getCurrentPosition())))
            .setPositiveButton("Next", (d, w) -> { long n = Chapters.nextStart(chapters, player.getCurrentPosition(), player.getDuration()); if (n >= 0) player.seekTo(n); })
            .setNegativeButton("Close", null).show();
    }

    /** Tells the user once per file when the video track cannot be decoded on this phone (sound still plays). */
    private void checkVideoSupported(Tracks t) {
        if (current == null || current.equals(unsupportedToldFor)) return;
        boolean hasVideo = false, supported = false; String mime = null; Format uf = null;
        for (Tracks.Group g : t.getGroups()) if (g.getType() == C.TRACK_TYPE_VIDEO) {
            hasVideo = true;
            for (int i = 0; i < g.length; i++) { if (g.isTrackSupported(i)) supported = true; else if (mime == null) { uf = g.getTrackFormat(i); mime = uf.sampleMimeType; } }
        }
        if (!hasVideo || supported) return;
        unsupportedToldFor = current;
        if (MimeTypes.VIDEO_DOLBY_VISION.equals(mime) && uf != null && DvCompat.deviceSupports(DvCompat.profileOf(uf))) {
            // 0.2.6.1: the phone lists this profile (its decoder may under-declare the level): let it try, no "has none" message
            unsupportedToldFor = null;
            return;
        }
        if (MimeTypes.VIDEO_DOLBY_VISION.equals(mime) && uf != null) { // 0.2.6
            String m = DvCompat.unsupportedMessage(uf);
            lastError = m;
            AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Dolby Vision").setMessage(m);
            if (DvCompat.hevcCompatible(DvCompat.profileOf(uf)) && !DvCompat.enabled) // 0.4.0: points to the HDR10 switch
                b.setPositiveButton("Picture settings", (d, w) -> pictureDialog()).setNegativeButton("Close", null);
            else b.setPositiveButton("OK", null);
            b.show();
            return;
        }
        String name = MimeTypes.VIDEO_VC1.equals(mime) ? "VC-1" : MimeTypes.VIDEO_MPEG2.equals(mime) ? "MPEG-2" : String.valueOf(mime);
        lastError = "No " + name + " video decoder on this phone";
        boolean ffCould = in.roomstage.player.video.FfVideo.codecForFormat(uf, true) != null; // 0.13.7: DV-AV1 included
        Toast.makeText(this, "This video is " + name + ". This phone has no decoder for it, so only the sound plays."
            + (ffCould && !prefs.swVideo() ? " Turn on Picture \u203a Software video decoder to play it." : ""), Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------------ 0.2.5 screenshot and crop black bars
    private interface FrameSink { void onFrame(android.graphics.Bitmap b); }

    /** Copies the current video frame from the SurfaceView (no subtitles), scaled to w x h. */
    private void grabFrame(int w, int h, FrameSink sink) { grabFrame(w, h, sink, false, null); }

    private void grabFrame(int w, int h, FrameSink sink, boolean quiet) { grabFrame(w, h, sink, quiet, null); }

    /**
     * @param quiet 0.13.0 #1: no toasts. Aspect breathing grabs once a second and reports in Details instead.
     * @param onFail 0.13.0 #14: where a quiet failure is reported (chrono cannot borrow breathing's state)
     */
    private void grabFrame(int w, int h, FrameSink sink, boolean quiet, java.util.function.Consumer<String> onFail) {
        android.view.Surface sf = surface.getHolder().getSurface();
        if (player == null || sf == null || !sf.isValid() || w <= 0 || h <= 0) {
            if (!quiet) Toast.makeText(this, "No video frame yet", Toast.LENGTH_SHORT).show();
            else if (onFail != null) onFail.accept("no surface to read");
            else breathState = "no surface to read";
            return;
        }
        final android.graphics.Bitmap bmp;
        try { bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888); }
        catch (OutOfMemoryError e) {
            if (!quiet) Toast.makeText(this, "Not enough memory for the frame", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            android.view.PixelCopy.request(surface, bmp, res -> {
                if (res == android.view.PixelCopy.SUCCESS) sink.onFrame(bmp);
                else {
                    bmp.recycle();
                    if (!quiet) Toast.makeText(this, "Could not copy the video frame (code " + res + "; HDR or protected video?)", Toast.LENGTH_LONG).show();
                    else if (onFail != null) onFail.accept("could not read the picture (code " + res + ")");
                    else breathState = "could not read the picture (code " + res + (res == android.view.PixelCopy.ERROR_SOURCE_INVALID ? ", protected video?" : "") + ")";
                }
            }, ui);
        } catch (IllegalArgumentException e) {
            bmp.recycle();
            if (!quiet) Toast.makeText(this, "Could not copy the video frame: " + e.getMessage(), Toast.LENGTH_LONG).show();
            else if (onFail != null) onFail.accept("could not read the picture: " + e.getMessage());
            else breathState = "could not read the picture: " + e.getMessage();
        }
    }

    private void screenshot() {
        if (player == null) return;
        VideoSize vs = player.getVideoSize();
        int w = vs.width > 0 ? Math.round(vs.width * vs.pixelWidthHeightRatio) : surface.getWidth(), h = vs.height > 0 ? vs.height : surface.getHeight();
        float k = Math.min(1f, 3840f / Math.max(1, Math.max(w, h)));
        w = Math.max(2, Math.round(w * k)); h = Math.max(2, Math.round(h * k));
        final long pos = player.getCurrentPosition();
        final String base = current != null ? displayName(current).replaceAll("\\.[A-Za-z0-9]{2,4}$", "").replaceAll("[^A-Za-z0-9._ -]", "_") : "video";
        grabFrame(w, h, bmp -> new Thread(() -> {
            String name = (base.length() > 60 ? base.substring(0, 60) : base) + "_" + fmtTime(pos).replace(':', '-') + ".jpg";
            String msg;
            try {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Phoenix Player");
                cv.put(android.provider.MediaStore.Images.Media.IS_PENDING, 1);
                Uri out = getContentResolver().insert(android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
                if (out == null) throw new java.io.IOException("MediaStore refused the file");
                try (java.io.OutputStream os = getContentResolver().openOutputStream(out)) { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, os); }
                cv.clear();
                cv.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(out, cv, null, null);
                msg = "Screenshot saved: Pictures/Phoenix Player/" + name;
            } catch (Exception e) {
                msg = "Screenshot failed: " + e.getMessage();
            } finally {
                bmp.recycle();
            }
            final String m = msg;
            ui.post(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
        }, "screenshot").start());
    }

    /** One-shot black-bar crop: analyses the current frame and zooms/pans so the picture inside the bars fills the screen.
     *  Tap again to undo. Not saved (the next video starts with the normal setting). */
    private void cropBars() {
        if (player == null) return;
        if (geoBeforeCrop != null) {
            geo = geoBeforeCrop;
            geoBeforeCrop = null;
            videoBox.requestLayout();
            showOsd("Black-bar crop undone");
            updateStatusPills();
            return;
        }
        VideoSize vs = player.getVideoSize();
        if (vs.width <= 0 || vs.height <= 0) { Toast.makeText(this, "No video yet", Toast.LENGTH_SHORT).show(); return; }
        final int fw = 240, fh = Math.max(16, Math.round(240f * vs.height / (vs.width * vs.pixelWidthHeightRatio)));
        grabFrame(fw, fh, bmp -> {
            int[] px = new int[fw * fh];
            bmp.getPixels(px, 0, fw, 0, 0, fw, fh);
            bmp.recycle();
            for (int i = 0; i < px.length; i++) px[i] = BarCrop.luma(px[i]);
            int[] c = BarCrop.detect(px, fw, fh);
            if (c == null) { showOsd("Scene too dark to find the bars\nTry again on a bright scene"); return; }
            int W = videoBox.getWidth(), H = videoBox.getHeight();
            float[] zp = BarCrop.zoomPan(W, H, videoRect(W, H), c, fw, fh);
            if (zp == null) { showOsd("No black bars to crop"); return; }
            geoBeforeCrop = geo.copy();
            float sx0 = geo.sx;
            VideoGeometry.zoom(geo, zp[0]);
            float za = geo.sx / sx0;
            geo.px = Math.max(-VideoGeometry.MAX_PAN, Math.min(VideoGeometry.MAX_PAN, -zp[1] * za));
            geo.py = Math.max(-VideoGeometry.MAX_PAN, Math.min(VideoGeometry.MAX_PAN, -zp[2] * za));
            videoBox.requestLayout();
            showOsd(String.format(Locale.US, "Black bars cropped (×%.2f)\nTap again to undo", za));
            updateStatusPills();
        });
    }

    // ------------------------------------------------------------------ video geometry
    /**
     * Video rectangle {left, top, right, bottom}: aspect mode (presets or a custom W:H ratio), then independent width and
     * height scale and pan (mpv video-zoom / video-scale-x/y / video-pan-x/y style). May extend off-screen.
     */
    private int[] videoRect(int w, int h) {
        float ar = 16f / 9f;
        int pw = 0, ph = 0;
        if (player != null) {
            VideoSize vs = player.getVideoSize();
            if (vs.width > 0 && vs.height > 0) {
                ar = vs.width * vs.pixelWidthHeightRatio / vs.height;
                pw = Math.round(vs.width * vs.pixelWidthHeightRatio);
                ph = vs.height;
            }
        }
        int[] rect = VideoGeometry.rect(w, h, ar, geo, pw, ph);
        float[] bw = breathWin;
        // 0.13.0 #1: a window enlarges the picture and lets the rest fall outside the view; a full window IS this rect.
        return (bw != null && breathLive()) ? BreathRect.crop(w, h, rect, bw) : rect;
    }

    /** 0.2.4: geometry is saved to this video's own entry ("remember for this video") or to the global default. */
    private void saveGeo() {
        prefs.saveGeometry(geo, geoPerFile && current != null ? currentKey : null);
    }

    // ------------------------------------------------------------------ 0.13.0 #1 Aspect Breathing (step B)
    /**
     * Whether breathing may act at all right now. Read from {@link #videoRect}, so the user's own choice wins instantly:
     * a preset, a zoom, a pan or a one-shot crop stands the feature down on the very next layout, with no extra call
     * sites to keep in step.
     */
    private boolean breathLive() {
        if (videoBox == null || !prefs.aspectBreathing()) return false;
        return BreathRect.eligible(prefs.aspect(), geo.sx, geo.sy, geo.px, geo.py, geoBeforeCrop != null);
    }

    /** Once a second: is there anything to sense, and is the senser still wanted? */
    private final Runnable breathTick = new Runnable() {
        @Override public void run() {
            try {
                if (breathLive()) breathSample();
                else stopBreathing(null);
            } catch (RuntimeException e) {
                stopBreathing("stopped: " + e);
            }
            ui.postDelayed(this, 1000);
        }
    };

    /**
     * One frame a second, copied from the surface the viewer is already looking at.
     *
     * <p><b>Why this and not a second decoder.</b> The first attempt in this build sampled the film with
     * {@code MediaMetadataRetriever}. That opened a second decoder, returned keyframes rather than the current frame,
     * and — the reason it is gone — could fail outright on the user's own file, in which case breathing did nothing at
     * all and said so only in Details. This app already owns a proven way to look at the current picture: the same
     * {@code PixelCopy} grab that the one-shot "crop black bars" button uses. It needs no second decoder, it is the
     * frame that is on screen right now (so no keyframe lag), it works on every file that plays at all, and it costs
     * one small copy a second.</p>
     *
     * <p>The grab is the <em>video frame</em>, bars included, laid out at 16:9 — not the screen — so what the detector
     * measures is the film's own letterbox, exactly as breathing needs it.</p>
     */
    private void breathSample() {
        if (player == null || !player.isPlaying()) return;
        VideoSize vs = player.getVideoSize();
        if (vs.width <= 0 || vs.height <= 0) return;
        final long pos = player.getCurrentPosition();
        if (breathLastPos >= 0 && Math.abs(pos - breathLastPos) > 1500) breathTracker.onDiscontinuity();  // a seek
        breathLastPos = pos;
        final int gw = 192;
        final int gh = Math.max(16, Math.round(gw * vs.height / (vs.width * vs.pixelWidthHeightRatio)));
        grabFrame(gw, gh, bmp -> {
            try {
                if (bmp.getWidth() != gw || bmp.getHeight() != gh) { breathState = "grab came back the wrong size"; return; }
                int[] px = new int[gw * gh];
                bmp.getPixels(px, 0, gw, 0, 0, gw, gh);
                int N = ActiveRectDetector.N;
                for (int y = 0; y < N; y++) {
                    int sy = y * gh / N;
                    for (int x = 0; x < N; x++) {
                        int v = BarCrop.luma(px[sy * gw + x * gw / N]);
                        breathProbe[(y * N + x) * 4] = (byte) v;
                    }
                }
                long now = SystemClock.uptimeMillis();
                int code = breathDetect.detect(false, breathRect);
                RectTracker.Event ev = breathTracker.onSample(now, code,
                    code == ActiveRectDetector.OK ? breathRect.clone() : null);
                int[] rect = breathFlap.filter(now, breathTracker.committed());
                breathState = describeBreath(code, ev, rect, breathFlap, now);
                if (ev.changed) postBreathTarget(rect);
                else if (breathWin == null && !ActiveRectDetector.isFull(rect)) postBreathTarget(rect);
                if (breathToldFile == null && code != ActiveRectDetector.BLACK) {
                    breathToldFile = current;
                    showOsd(ActiveRectDetector.isFull(rect) || code == ActiveRectDetector.AMBIGUOUS
                        ? "Aspect breathing: no bars inside this picture\nthe film is already the shape of its own frame"
                        : "Aspect breathing: growing into the bars");
                }
            } catch (RuntimeException e) {
                breathState = "stopped: " + e;
            } finally {
                bmp.recycle();
            }
        }, true);
    }

    private void stopBreathing(String why) {
        breathToldFile = null;
        breathTracker.reset();
        breathFlap.reset();
        breathLastPos = -1;
        if (why != null) breathState = why;
        ui.removeCallbacks(breathEaseTick);
        if (breathWin != null) {
            breathWin = null;                       // back to the untouched picture, exactly
            if (videoBox != null) videoBox.requestLayout();
        }
    }

    /** A new rectangle has been committed: ease towards it, on the UI thread, and re-lay the picture out as it moves. */
    private void postBreathTarget(final int[] rect) {
        if (rect == null) return;
        ui.post(() -> {
            if (videoBox == null) return;
            if (!breathLive()) { stopBreathing(null); return; }
            long key = ((long) videoBox.getWidth() << 32) ^ videoBox.getHeight();
            breathAnim.retarget(SystemClock.uptimeMillis(), BreathRect.fromGrid(rect),
                prefs.breathEase() ? BREATH_EASE_MS : 0, key);
            ui.removeCallbacks(breathEaseTick);
            ui.post(breathEaseTick);
        });
    }

    /** ~60 Hz while an ease is running, then it stops: no idle tick, no layout churn when nothing is moving. */
    private final Runnable breathEaseTick = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            float[] w = breathAnim.sample(now).clone();
            if (breathWin == null || !java.util.Arrays.equals(w, breathWin)) {
                breathWin = w;
                if (videoBox != null) videoBox.requestLayout();
            }
            if (breathAnim.isAnimating(now)) ui.postDelayed(this, 16);
        }
    };

    private static String describeBreath(int code, RectTracker.Event ev, int[] rect, FlapGuard flap, long now) {
        String what = code == ActiveRectDetector.OK ? "picture" : code == ActiveRectDetector.BLACK ? "dark" : "unclear";
        StringBuilder b = new StringBuilder(what);
        if (ev != null && ev.changed) b.append(ev.expand ? ", wider" : ", narrower");
        b.append(", rect ").append(rect == null ? "-" : rect[0] + "," + rect[1] + "-" + rect[2] + "," + rect[3]);
        if (flap != null && flap.locked(now)) b.append(flap.stuck() ? " (locked for this film)" : " (locked briefly)");
        return b.toString();
    }

    // ------------------------------------------------------------------ 0.13.0 #14 Chronophotograph Pause (step D)
    /**
     * Hold on a paused picture. Eight frames are taken from the film itself, 150 ms apart, and painted into one study.
     *
     * <p>They come from the file, by seeking while paused, rather than from a ring recorded during playback: a ring
     * would cost every viewer a copy several times a second for a gesture most never use. Eight seeks on a paused
     * player cost about half a second once, and they are <em>exactly</em> the frames asked for rather than whatever a
     * buffer happened to hold.</p>
     */
    private void chronoPress() {
        if (chronoView == null || !prefs.chrono()) return;
        if (chronoView.getVisibility() == View.VISIBLE) { chronoDismiss(); return; }
        if (player == null) return;
        if (player.isPlaying()) { showOsd("Pause first, then hold"); return; }
        VideoSize vs = player.getVideoSize();
        if (vs.width <= 0 || vs.height <= 0) { showOsd("No picture yet"); return; }
        int[] cs = ChronoBlend.captureSize(Math.round(vs.width * vs.pixelWidthHeightRatio), vs.height, ChronoBlend.MAX_SIDE);
        chronoW = cs[0];
        chronoH = cs[1];
        chronoAt = player.getCurrentPosition();
        chronoTimes = new long[ChronoTiming.COUNT];
        ChronoTiming.sampleTimes(chronoAt, chronoTimes);
        for (int i = 0; i < chronoFrames.length; i++) chronoFrames[i] = null;
        chronoStep = 0;
        showOsd("Motion study: eight frames\nof the second behind you");
        chronoCaptureStep();
    }

    private void chronoCaptureStep() {
        if (chronoStep >= ChronoTiming.COUNT) { chronoShow(); return; }
        if (player == null || current == null) { chronoAbort("Stopped"); return; }
        if (player.isPlaying()) { chronoAbort(null); return; }        // the viewer pressed play: let them go
        final int step = chronoStep;
        player.seekTo(chronoTimes[step]);
        ui.removeCallbacks(chronoTimeout);
        ui.postDelayed(chronoTimeout, 1600);                          // a grab that never comes back must not hang
        ui.postDelayed(() -> grabFrame(chronoW, chronoH, bmp -> {
            if (step != chronoStep || player == null) { bmp.recycle(); return; }
            int[] px = new int[chronoW * chronoH];
            try { bmp.getPixels(px, 0, chronoW, 0, 0, chronoW, chronoH); }
            catch (RuntimeException e) { chronoAbort("Could not read the picture"); return; }
            finally { bmp.recycle(); }
            chronoFrames[chronoStep++] = px;
            ui.removeCallbacks(chronoTimeout);
            chronoCaptureStep();
        }, true, why -> chronoAbort("Motion study: " + why)), 280);
    }

    private final Runnable chronoTimeout = () -> chronoAbort("Motion study: the picture did not come back");

    private void chronoAbort(String why) {
        ui.removeCallbacks(chronoTimeout);
        for (int i = 0; i < chronoFrames.length; i++) chronoFrames[i] = null;
        chronoStep = 0;
        if (why != null) showOsd(why);
    }

    /** Paints the eight poses, shows the study, and puts the film back where it was paused. */
    private void chronoShow() {
        ui.removeCallbacks(chronoTimeout);
        if (player != null) player.seekTo(chronoAt);
        int w = chronoW, h = chronoH;
        int[] out = new int[w * h];
        ChronoBlend.composite(chronoFrames, w, h, out);
        if (chronoBmp != null) chronoBmp.recycle();
        chronoBmp = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
        chronoLine = ChronoBlend.describe(w, h, ChronoTiming.COUNT) + " · " + ChronoTiming.describe();
        chronoView.setImageBitmap(chronoBmp);
        chronoView.setAlpha(0f);
        chronoView.setVisibility(View.VISIBLE);
        chronoView.animate().alpha(1f).setDuration(200).start();
        chronoApplyMatrix();
        for (int i = 0; i < chronoFrames.length; i++) chronoFrames[i] = null;
        showOsd("Hold again to put the film back");
    }

    /** The study is drawn through the same fit as the picture: the window of the frame that is on screen, to the view. */
    private void chronoApplyMatrix() {
        if (chronoView == null || chronoBmp == null) return;
        int vw = chronoView.getWidth(), vh = chronoView.getHeight();
        if (vw <= 0 || vh <= 0) return;
        float[] src = ChronoBlend.windowSource(chronoBmp.getWidth(), chronoBmp.getHeight(), breathWin);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setRectToRect(new android.graphics.RectF(src[0], src[1], src[2], src[3]),
            new android.graphics.RectF(0, 0, vw, vh), android.graphics.Matrix.ScaleToFit.FILL);
        chronoView.setImageMatrix(m);
    }

    private void chronoDismiss() {
        ui.removeCallbacks(chronoTimeout);
        if (chronoView == null) return;
        chronoView.setVisibility(View.GONE);
        chronoView.setImageDrawable(null);
        if (chronoBmp != null) { chronoBmp.recycle(); chronoBmp = null; }
        for (int i = 0; i < chronoFrames.length; i++) chronoFrames[i] = null;
    }

    /**
     * 0.13.1: what the speaker fold is doing, in numbers a reader can check. Estimate and peak sit side by side
     * because their difference is the fault this build corrects: a power-sum estimate is 4.65 dB optimistic on
     * coherent content, and the limiter pays for it.
     */
    private String foldStatusLine() {
        in.roomstage.player.dsp.SpeakerDownmix f = engine == null ? null : engine.speakerFold();
        if (f == null) return null;
        in.roomstage.player.dsp.SpeakerDownmix k = f;
        String est = String.format(Locale.US, "told %.2f / real gain %.2f", k.lastEstimate, k.lastRealGain);
        String dyn = String.format(Locale.US, "leveler %+.1f dB \u00b7 limiter %.1f dB",
            20 * Math.log10(Math.max(1e-6, k.dynamics.levelerGain)), k.reductionDb);
        return (in.roomstage.player.dsp.SpeakerDownmix.corrected ? "corrected" : "original behaviour")
            + " \u00b7 " + est + " \u00b7 " + dyn + (k.lfe ? " \u00b7 LFE in, low-passed at 120 Hz" : " \u00b7 LFE out");
    }

    /** One line for Details. */
    private String chronoReport() {
        if (!prefs.chrono()) return "off";
        return chronoView != null && chronoView.getVisibility() == View.VISIBLE ? "showing " + chronoLine : chronoLine;
    }

    /** One line for Details: what the sensor sees and what the picture is doing about it. */
    private String breathReport() {
        if (!prefs.aspectBreathing()) return "off";
        if (!breathLive()) return "standing down \u2014 you set the picture by hand";
        float[] w = breathWin;
        return (w == null || BreathRect.isFull(w) ? "full frame" : "window " + BreathRect.describe(w)) + " \u00b7 " + breathState;
    }

    // ------------------------------------------------------------------ player
    private void releasePlayer() {
        if (cpuHint != null) { cpuHint.close(); cpuHint = null; }
        if (player != null) {
            player.release(); // the decoder lets go of the SurfaceView / SurfaceTexture here
            player = null;
        }
    }

    // ------------------------------------------------------------------ video output (0.2.2)
    /**
     * Direct (default): decoder -> SurfaceView. 0.2.7: when the picture plan needs it (Enhanced contours, HDR -> SDR tone mapping
     * by GL, deinterlacing of hardware-decoded interlaced video): decoder -> SurfaceTexture -> GL ({@link VideoGl}) -> SurfaceView.
     */
    private void attachVideoOutput() { applyPlan(currentPlan(), true); }

    private VideoGl.Plan currentPlan() {
        boolean contoursOn = prefs.contours() && !(current != null && current.equals(contourBlockedUri));
        String dec = videoDecoder == null || "\u2014".equals(videoDecoder) ? null : videoDecoder;
        // 0.4.48 (register A2): Dolby Vision goes through GL only when the user asked for it here, and never twice for a
        // video whose attempt was refused — the fallback is per video, so a bad result costs one film, not the feature
        boolean dvSharpen = prefs.dvSharpen() && !(current != null && current.equals(dvGlRefusedUri));
        return PicturePlan.plan(videoFormat, contoursOn, prefs.toneMap(), prefs.deinterlace(), screenPq, screenHlg, decoderToneMapped,
            PicturePlan.interlaced(videoFormat), dec, Build.VERSION.SDK_INT, dvSharpen);
    }

    /** Re-evaluates the plan (new format / decoder / tone-mapping answer / setting) and switches the video output if needed. */
    private void replan() {
        if (player == null) return;
        applyPlan(currentPlan(), false);
        updateHdrWindow(); // 0.4.2: after the plan (tone mapping on/off)
        if (videoFormat != null && fieldRateOutput() != refreshFieldRate) applyRefresh(); // 0.2.7.1
    }

    private boolean directAttached;

    /** Moves the decoder output to the GL pipeline or straight to the SurfaceView; no player rebuild (Media3 swaps the surface). */
    private void applyPlan(VideoGl.Plan p, boolean newPlayer) {
        if (player == null) return;
        if (recreating) return; // finishRecreate() applies the plan once the new surface exists
        boolean need = p.needed() && !(current != null && current.equals(glFailedUri));
        // 0.2.7.1: the software decoder drew into the GL input surface (CPU connection): a new player may use a hardware
        // decoder, which cannot attach to it -> new pipeline (new input surface)
        boolean vglInputCpu = vgl != null && in.roomstage.player.video.FfVideo.wasCpuDrawn(vgl.inputSurface());
        if (vgl != null && need && vgl.plan.sameSetup(p) && !(newPlayer && vglInputCpu)) {
            vgl.strength = prefs.contourStrength();
            if (newPlayer) player.setVideoSurface(vgl.inputSurface());
            return;
        }
        boolean viewCpu = in.roomstage.player.video.FfVideo.wasCpuDrawn(surface.getHolder().getSurface());
        if (vgl == null && !need) {
            if (newPlayer && viewCpu) { player.clearVideoSurface(); directAttached = false; recreateViewSurface(); return; } // 0.2.7.1
            if (newPlayer || !directAttached) { player.setVideoSurfaceView(surface); directAttached = true; }
            return;
        }
        // one EGL window per SurfaceView at a time: detach the decoder, drop the old pipeline, then attach the new output
        player.clearVideoSurface();
        directAttached = false;
        if (vgl != null) { vgl.release(); vgl = null; }
        if (need && viewCpu) { recreateViewSurface(); return; } // 0.2.7.1: EGL cannot attach to a CPU-drawn surface
        if (need) {
            String[] why = new String[1];
            VideoGl n = VideoGl.create(surface, this::onGlFailed, p, why);
            if (n != null) {
                n.strength = prefs.contourStrength();
                n.splineOn = prefs.spline36(); // 0.4.0
                VideoSize vs = player.getVideoSize();
                if (vs.width > 0 && vs.height > 0) { n.videoW = vs.width; n.videoH = vs.height; }
                else if (videoFormat != null && videoFormat.width > 0) { n.videoW = videoFormat.width; n.videoH = videoFormat.height; }
                vgl = n;
                player.setVideoSurface(n.inputSurface());
                return;
            }
            glUnavailable(p, why[0]);
            return;
        }
        player.setVideoSurfaceView(surface);
        directAttached = true;
    }

    /** GL setup failed for a plan: contours-only plans switch contours off (as before); HDR contours pause for this video. */
    private void glUnavailable(VideoGl.Plan p, String why) {
        // 0.4.48 (register A2): the Dolby Vision detail pass is the one plan whose refusal must not touch a setting the user
        // chose for everything else: this video goes back to the direct DV path, the switch stays as the user left it
        if (videoFormat != null && MimeTypes.VIDEO_DOLBY_VISION.equals(videoFormat.sampleMimeType) && prefs.dvSharpen()) {
            dvGlRefusedUri = current;
            Logx.note("Dolby Vision sharpening refused to start (" + why + ") \u2014 direct DV path for this video"); // 0.4.49 (C2)
            Toast.makeText(this, "Dolby Vision sharpening could not start (" + why + ") \u2014 this video stays on the direct "
                + "Dolby Vision path. The switch is remembered for the next one.", Toast.LENGTH_LONG).show();
            player.setVideoSurfaceView(surface);
            directAttached = true;
            return;
        }
        if (p.contours && p.hdrOut) {
            contourBlockedUri = current;
            contourBlockedWhy = "no 10-bit HDR GL output on this phone (" + why + ")";
            Toast.makeText(this, "Enhanced contours paused for this HDR video: " + why, Toast.LENGTH_LONG).show();
        } else if (p.contours && !p.toneMap && !p.deint) {
            Toast.makeText(this, "Enhanced contours could not start (" + why + ") \u2014 using the normal video path.", Toast.LENGTH_LONG).show();
            prefs.put("contours", false);
        } else {
            glFailedUri = current;
            Toast.makeText(this, "Picture processing (" + p + ") could not start: " + why + " \u2014 normal video path.", Toast.LENGTH_LONG).show();
        }
        VideoGl.Plan q = currentPlan();
        if (q.needed() && !(current != null && current.equals(glFailedUri))) { applyPlan(q, false); return; }
        player.setVideoSurfaceView(surface);
        directAttached = true;
    }

    // ---------------------------------------------------------------- 0.2.7.1 SurfaceView surface recreation
    /** True between hiding the SurfaceView (its surface is destroyed) and its new surface being created. */
    private boolean recreating;
    private boolean glWindowRetried;

    /**
     * The software decoder locks the SurfaceView's surface with the CPU; Android keeps that connection until the surface is
     * destroyed, so neither EGL nor a hardware decoder can use it afterwards ("Enhanced contours failed (window:
     * eglCreateWindowSurface)", "Decoder init failed: OMX.qcom.video.decoder.mpeg2" in 0.2.7). Hiding the SurfaceView for a
     * moment destroys the surface; when it is visible again the system gives it a fresh one, and the plan is applied to that.
     */
    private void recreateViewSurface() {
        android.view.Surface s = surface.getHolder().getSurface();
        if (s == null || !s.isValid() || surface.getVisibility() != View.VISIBLE) { // nothing to recreate now (in background)
            in.roomstage.player.video.FfVideo.forgetCpuDrawn(s);
            applyPlan(currentPlan(), true);
            return;
        }
        recreating = true;
        surface.setVisibility(View.INVISIBLE);
        ui.postDelayed(recreateShow, 400);          // in case surfaceDestroyed does not come
        ui.postDelayed(recreateGiveUp, 2500);
    }

    private final Runnable recreateShow = () -> { if (surface != null) surface.setVisibility(View.VISIBLE); };
    private final Runnable recreateGiveUp = () -> { if (recreating) finishRecreate(); };

    private void finishRecreate() {
        if (!recreating) return;
        recreating = false;
        ui.removeCallbacks(recreateShow);
        ui.removeCallbacks(recreateGiveUp);
        if (surface.getVisibility() != View.VISIBLE) surface.setVisibility(View.VISIBLE);
        in.roomstage.player.video.FfVideo.forgetCpuDrawn(surface.getHolder().getSurface());
        if (player != null) applyPlan(currentPlan(), true);
        if (videoFormat != null) applyRefresh(); // the frame-rate wish belongs to the old surface
    }

    private void onGlFailed(String why) {
        if (why != null && why.startsWith("window") && !glWindowRetried && player != null) { // 0.2.7.1: one retry on a fresh surface
            glWindowRetried = true;
            player.clearVideoSurface();
            directAttached = false;
            if (vgl != null) { vgl.release(); vgl = null; }
            recreateViewSurface();
            return;
        }
        // 0.4.48: a Dolby Vision pass that dies mid-film is the same story — back to the direct path for this video only
        if (videoFormat != null && MimeTypes.VIDEO_DOLBY_VISION.equals(videoFormat.sampleMimeType) && prefs.dvSharpen()) {
            dvGlRefusedUri = current;
            Logx.note("Dolby Vision sharpening stopped mid-film (" + why + ") \u2014 back to the direct DV path"); // 0.4.49 (C2)
            if (vgl != null) { vgl.release(); vgl = null; }
            Toast.makeText(this, "Dolby Vision sharpening stopped (" + why + ") \u2014 this video is back on the direct Dolby "
                + "Vision path.", Toast.LENGTH_LONG).show();
            replan();
            return;
        }
        boolean contoursOnly = vgl != null && vgl.plan.contours && !vgl.plan.toneMap && !vgl.plan.deint && !vgl.plan.hdrOut;
        if (contoursOnly) {
            Toast.makeText(this, "Enhanced contours failed on this device (" + why + ") \u2014 switched off.", Toast.LENGTH_LONG).show();
            prefs.put("contours", false);
        } else {
            glFailedUri = current;
            Toast.makeText(this, "Picture processing failed (" + why + ") \u2014 normal video path for this video.", Toast.LENGTH_LONG).show();
        }
        replan();
    }

    /**
     * 0.2.7.1: the phone's video decoder could not start or failed for a codec the app's own decoder handles (VC-1, MPEG-2,
     * H.264): play this video with the software decoder instead (once per video) rather than stopping with an error.
     */
    private boolean trySoftwareDecoderAfter(PlaybackException e) {
        if (!(e instanceof androidx.media3.exoplayer.ExoPlaybackException) || current == null || videoFormat == null) return false;
        androidx.media3.exoplayer.ExoPlaybackException x = (androidx.media3.exoplayer.ExoPlaybackException) e;
        if (x.type != androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER || x.rendererFormat == null
            || !MimeTypes.isVideo(x.rendererFormat.sampleMimeType)) return false;
        if (e.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED && e.errorCode != PlaybackException.ERROR_CODE_DECODING_FAILED
            && e.errorCode != PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED) return false;
        if (!prefs.swVideo() || !in.roomstage.player.video.FfVideo.available() || swForced.contains(current.toString())) return false;
        if (videoDecoder != null && videoDecoder.startsWith("ffmpeg-")) return false;
        if (in.roomstage.player.video.FfVideo.codecForFormat(x.rendererFormat, true) == null) return false; // 0.13.7: DV-AV1 included
        swForced.add(current.toString());
        Toast.makeText(this, "The phone's video decoder failed (" + e.getErrorCodeName() + ") \u2014 playing with the software decoder.", Toast.LENGTH_LONG).show();
        rebuildKeepingPosition();
        return true;
    }

    /** Which HDR transfers the screen can show (HDR10 for PQ, HLG). */
    private void updateScreenHdr() {
        String t = " " + displayHdrTypes() + " ";
        screenPq = t.contains(" HDR10 ") || t.contains(" HDR10+ ");
        screenHlg = t.contains(" HLG ");
    }

    /** 0.2.7: HDR is allowed now (10-bit PQ output); still not Dolby Vision (left to the DV decoder) or above 4K. */
    static String contourUnsupported(Format f) { return contourUnsupported(f, false); }

    /**
     * 0.4.48 (register A2): with the Dolby Vision detail pass switched on, "Dolby Vision video" stops being a reason to
     * pause the contours — but above 4K still is, for every source.
     */
    static String contourUnsupported(Format f, boolean dvSharpen) {
        if (f == null) return null;
        if (MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType) && !dvSharpen) return "Dolby Vision video";
        if ((long) f.width * f.height > 3840L * 2160L) return "resolution above 4K";
        return null;
    }

    // ------------------------------------------------------------------ foreground MediaSession (0.2.2)
    /** Publishes "a video is playing" (title, duration, state) while the app is in front; the background service has its own. */
    private void updateFgSession() {
        if (player == null || current == null) return;
        if (fgSession == null) {
            fgSession = new MediaSession(this, "PhoenixPlayerForeground");
            fgSession.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { if (player != null) player.play(); }
                @Override public void onPause() { if (player != null) player.pause(); }
                @Override public void onSeekTo(long pos) { if (player != null) player.seekTo(pos); }
                @Override public void onFastForward() { seekBy(10000); }
                @Override public void onRewind() { seekBy(-10000); }
            });
        }
        boolean playing = player.isPlaying();
        fgSession.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND)
            .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, player.getCurrentPosition(), playing ? player.getPlaybackParameters().speed : 0f).build());
        long dur = player.getDuration();
        MediaMetadata.Builder mb = new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, displayName(current));
        if (dur > 0) mb.putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
        fgSession.setMetadata(mb.build());
        fgSession.setActive(PlaybackService.instance == null);
    }

    // ------------------------------------------------------------------ floating subtitles in the background (0.2.2)
    private void showFloatSubs() {
        if (floatSubs != null || !prefs.subtitleFloat() || !Settings.canDrawOverlays(this)) return;
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(18 * prefs.subtitleScale());
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setGravity(Gravity.CENTER);
        t.setShadowLayer(6, 0, 0, Color.BLACK);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        bg.setColor(Color.argb(Math.round(Math.max(.5f, prefs.subtitleBgAlpha()) * 255), 0, 0, 0));
        t.setBackground(bg);
        t.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * .9f));
        t.setVisibility(View.GONE);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(56);
        try { getSystemService(WindowManager.class).addView(t, lp); floatSubs = t; } catch (Exception e) { floatSubs = null; }
    }

    private void hideFloatSubs() {
        if (floatSubs == null) return;
        try { getSystemService(WindowManager.class).removeView(floatSubs); } catch (Exception ignored) { }
        floatSubs = null;
    }

    private void updateFloatSubs(List<androidx.media3.common.text.Cue> cues) {
        if (floatSubs == null) return;
        StringBuilder sb = new StringBuilder();
        for (androidx.media3.common.text.Cue c : cues) if (c.text != null && c.text.length() > 0) { if (sb.length() > 0) sb.append('\n'); sb.append(c.text); }
        floatSubs.setText(sb);
        floatSubs.setVisibility(sb.length() > 0 ? View.VISIBLE : View.GONE);
    }

    private DefaultMediaSourceFactory buildSourceFactory() {
        boolean net = stream != null && current != null && current.equals(stream.uri) || isStream(current);
        dsf = new AppDataSource.Factory(this, net && stream != null ? stream.headers : null);
        msf = new DefaultMediaSourceFactory(dsf, new RsExtractorsFactory());
        // 0.2.8: Full ASS styling -> Media3 leaves muxed ASS/SSA raw for AssRenderer (Simple text: the default factory, as before)
        msf.setSubtitleParserFactory(new in.roomstage.player.subs.AssParserFactory(in.roomstage.player.subs.Ass.active()));
        if (net) msf.setLoadErrorHandlingPolicy(new androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(6)); // slow torrents: retry loads longer
        return msf;
    }

    private void buildPlayer() {
        releasePlayer();
        mode = prefs.outputMode();
        engine = dataset == null ? null : new RoomStageEngine(dataset, prefs.engineSettings(mode));
        if (engine == null) mode = Prefs.MODE_DIRECT;
        updateModeButton();
        processor = engine == null ? null : new RoomStageAudioProcessor(engine);
        applyRoomPrefs(); // 0.5.0: the fold and evening mode are read before the first block is queued
        RoomStageChain chain = processor == null ? null : new RoomStageChain(processor);
        // RoomStage and Speaker stereo: decode to PCM and render stereo in the app. Direct: Android/device does everything.
        rf = new PlayerRenderersFactory(this, mode != Prefs.MODE_DIRECT, prefs.ffmpegFirst(), chain, prefs.directFloat());
        applyDvPrefs(); // 0.4.0 (convert81/fixL5/fallback/strip for this video)
        dvWatchMs = 0; dvWatchRendered = -1;
        // 0.4.50 (register C1): this player takes a session id; the counters belong to it from here
        mySession = Session.begin();
        pathSinceMs = SystemClock.elapsedRealtime(); // 0.4.52: the counters both restart here, so both ages are the same
        frameRingAt = 0; frameRingFill = 0; stallSeconds = 0;
        MkvTolerant.status = ""; // 0.4.5: incomplete / damaged MKV files
        in.roomstage.player.video.FrameSkip.status = "";
        MkvTolerant.clearLog(); // 0.4.6
        MkvTolerant.noticeListener = msg -> ui.post(() -> { if (!isFinishing()) showNotice(msg); }); // 0.4.6: small chip, coalesced
        // 0.2.7 picture: software video decoder, deinterlacing, tone-mapping request to the decoder
        in.roomstage.player.video.FfVideo.enabled = prefs.swVideo();
        in.roomstage.player.video.FfVideo.av1 = prefs.av1Dav1d(); // 0.3.0
        in.roomstage.player.video.FfVideo.av1Threads = prefs.av1Threads(); // 0.13.1
        in.roomstage.player.video.FfVideo.preferForThis = current != null && swForced.contains(current.toString());
        in.roomstage.player.video.FfVideo.deinterlace = prefs.deinterlace() != PicturePlan.DEINT_OFF;
        updateScreenHdr();
        PlayerRenderersFactory.toneMapPref = prefs.toneMap();
        PlayerRenderersFactory.screenPq = screenPq;
        PlayerRenderersFactory.screenHlg = screenHlg;
        decoderToneMapped = null;
        PlayerRenderersFactory.toneMapListener = sdr -> ui.post(() -> { if (player != null) { decoderToneMapped = sdr; replan(); } });
        PlayerRenderersFactory.dvListener = (ev, why) -> ui.post(() -> onDvInputEvent(ev, why)); // 0.4.7
        // 0.2.4 sync: renderers are wrapped only when an offset is set (0 = exactly the 0.2.3 renderers)
        long audioDelay = prefs.audioDelayMs();
        in.roomstage.player.subs.Ass.fullStyling = prefs.assFull(); // 0.2.8
        in.roomstage.player.subs.AssFeed.current = assView != null ? assView.feed : null;
        rf.assRenderer = in.roomstage.player.subs.Ass.available() && assView != null;
        rf.wrapText = subDelayMs != 0;
        rf.textOffsetUs = -subDelayMs * 1000;
        rf.wrapVideo = audioDelay != 0;
        rf.videoOffsetUs = audioDelay * 1000;
        player = new ExoPlayer.Builder(this, rf)
            .setMediaSourceFactory(new in.roomstage.player.subs.AssSourceFactory(buildSourceFactory(), dsf, in.roomstage.player.subs.Ass.active()))
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .setSpatializationBehavior(mode == Prefs.MODE_ROOMSTAGE ? C.SPATIALIZATION_BEHAVIOR_NEVER : C.SPATIALIZATION_BEHAVIOR_AUTO).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build();
        attachVideoOutput();
        player.setPlaybackParameters(new PlaybackParameters(speed));
        player.setRepeatMode(prefs.flag("repeatOne") ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        player.setWakeMode(prefs.backgroundPlay() ? C.WAKE_MODE_LOCAL : C.WAKE_MODE_NONE);
        if (processor != null && prefs.cpuHint() && Build.VERSION.SDK_INT >= 31) { cpuHint = new CpuHint(this); processor.workListener = cpuHint; }
        if (PlaybackService.instance != null) ensureBackgroundService(); // re-attach the service to the new player
        player.addListener(new Player.Listener() {
            @Override public void onIsPlayingChanged(boolean playing) {
                updatePlayIcon(playing);
                updateKeepScreenOn();
                if (playing) { scheduleHide(); ensureBackgroundService(); tickNow(); } else if (!inBackground) setControlsVisible(true);
                if (floatSubs != null) floatSubs.setVisibility(playing && floatSubs.getText().length() > 0 ? View.VISIBLE : View.GONE);
                updateFgSession();
                updatePip();
            }
            @Override public void onVideoSizeChanged(VideoSize vs) {
                videoBox.requestLayout();
                updatePip();
                if (vgl != null && vs.width > 0 && vs.height > 0) { vgl.videoW = vs.width; vgl.videoH = vs.height; }
                if (assView != null && vs.width > 0 && vs.height > 0) assView.setVideoSize(vs.width, vs.height); // 0.2.8: pixel aspect for libass
            }
            @Override public void onCues(CueGroup g) { subs.setCues(g.cues); updateFloatSubs(g.cues); }
            @Override public void onPlayerError(PlaybackException e) {
                lastError = e.getErrorCodeName() + ": " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
                if (trySoftwareDecoderAfter(e)) return; // 0.2.7.1
                if (dvDecoderFailed(e)) return; // 0.4.0
                String nd = MkvTolerant.notDownloadedText(e); // 0.4.5: file still downloading / cut off -> not "finished"
                if (nd != null) {
                    if (spinner != null) spinner.setVisibility(View.GONE);
                    lastError = nd;
                    Toast.makeText(PlayerActivity.this, nd + "\nWhen more of it has been downloaded, tap play to continue.", Toast.LENGTH_LONG).show();
                    return;
                }
                if (spinner != null) spinner.setVisibility(View.GONE);
                if (isStream(current)) {
                    String why = netErrorText(e);
                    lastError = why + " (" + e.getErrorCodeName() + ")";
                    if (e.errorCode >= 2000 && e.errorCode < 3000 && e.errorCode != PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED && netRetries < 3) {
                        netRetries++;
                        final Uri at = current;
                        Toast.makeText(PlayerActivity.this, why + "\nRetrying (" + netRetries + "/3)…", Toast.LENGTH_SHORT).show();
                        ui.postDelayed(() -> { if (player != null && at.equals(current)) { player.prepare(); player.play(); } }, 2000L * netRetries);
                        return;
                    }
                    Toast.makeText(PlayerActivity.this, why + "\nTap play to try again.", Toast.LENGTH_LONG).show();
                    return;
                }
                Toast.makeText(PlayerActivity.this, "Playback error: " + lastError, Toast.LENGTH_LONG).show();
            }
            @Override public void onTracksChanged(Tracks t) { checkVideoSupported(t); }
            @Override public void onPlaybackStateChanged(int s) {
                if (spinner != null) spinner.setVisibility(s == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                updateKeepScreenOn();
                if (s == Player.STATE_ENDED && current != null) { prefs.position(currentKey != null ? currentKey : posKey(current), 0); onEnded(); }
                if (s == Player.STATE_READY) { updateFgSession(); netRetries = 0; if (!lastError.isEmpty()) lastError = ""; } // 0.2.7.1: recovered
            }
        });
        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(EventTime t, String name, long a, long b) { videoDecoder = name; ui.post(PlayerActivity.this::replan); }
            @Override public void onAudioDecoderInitialized(EventTime t, String name, long a, long b) { audioDecoder = name; }
            @Override public void onVideoInputFormatChanged(EventTime t, Format f, DecoderReuseEvaluation e) {
                videoFormat = f;
                // 0.4.51 (register A4): the mime that actually reached the decoder. Recorded here, not from the file, so a
                // rewrite upstream (the Dolby Vision strip, the 7→8.1 convert) is visible in the number.
                String m = f == null ? null : f.sampleMimeType;
                videoDecoderMime = m == null ? "" : m;
                if (VideoPath.owner() == mySession) VideoPath.c.decoderMime = videoDecoderMime;
                if (DvCompat.wrongColoursWarning(f)) ui.post(() -> { // 0.2.6.1
                    // 0.4.52 (prompt part 1): no dialog in the middle of playback. A profile 5 file has no HDR10 base layer to
                    // fall back to, so nothing can be done for it silently; it is recorded once and left alone.
                    if (current == null || current.equals(dvWarnedFor)) return;
                    dvWarnedFor = current;
                    Logx.note("Dolby Vision profile 5 without a Dolby Vision decoder: colours will be wrong (no HDR10 base layer to fall back to)");
                });
                ui.post(PlayerActivity.this::applyRefresh);
                ui.post(PlayerActivity.this::updateHdrWindow); // 0.4.2
                final String why = prefs.contours() ? contourUnsupported(f, prefs.dvSharpen()) : null; // 0.4.48
                ui.post(() -> {
                    if (why != null && current != null && !current.equals(contourBlockedUri)) {
                        contourBlockedUri = current;
                        contourBlockedWhy = why;
                        Toast.makeText(PlayerActivity.this, "Enhanced contours paused for this video: " + why, Toast.LENGTH_LONG).show();
                    }
                    replan(); // 0.2.7: tone mapping / HDR contours / deinterlacing follow the format
                });
            }
            @Override public void onAudioInputFormatChanged(EventTime t, Format f, DecoderReuseEvaluation e) { audioFormat = f; }
            @Override public void onDroppedVideoFrames(EventTime t, int n, long ms) { droppedFrames += n; }
            @Override public void onAudioUnderrun(EventTime t, int size, long ms, long since) { underruns++; }
            @Override public void onAudioTrackInitialized(EventTime t, AudioSink.AudioTrackConfig c) {
                audioTrackInfo = encodingName(c.encoding) + " " + c.sampleRate + " Hz, " + Integer.bitCount(c.channelConfig) + " ch" + (c.offload ? ", offload" : "") + (c.tunneling ? ", tunneled" : "");
            }
        });
    }

    private void open(Uri uri, boolean resume) {
        savePosition();
        hideUpNext();
        // 0.2.6: contexts belong to one URI; opening anything else (Recent, picker) clears them
        if (stream != null && !uri.equals(stream.uri)) stream = null;
        if (folderItems != null && !folderItems.contains(uri)) { folderItems = null; folderNames = null; folderIndex = -1; clipBdTree = null; clipBdDoc = null; }
        if (folderItems != null) folderIndex = folderItems.indexOf(uri);
        if (bdTitle != null && !uri.equals(bdUri)) { bd = null; bdTitle = null; bdClipping = null; bdUri = null; }
        endBy = "user";
        netRetries = 0;
        current = uri;
        droppedFrames = 0;
        underruns = 0;
        lastError = "";
        glWindowRetried = false;
        videoDecoder = audioDecoder = audioTrackInfo = "—";
        videoDecoderMime = ""; // 0.4.51 (A4)
        videoFormat = audioFormat = null;
        updateHdrWindow(); // 0.4.2: back to normal until the new video's format is known
        // 0.2.4: per-video geometry override (else the global default), per-video live subtitle delay, Recent list, battery readout
        String key = posKey(uri);
        currentKey = key;
        geoPerFile = prefs.hasFileGeometry(key);
        geo = prefs.geometry(key);
        subDelayMs = prefs.subDelayMs(key);
        // Recent: local files and Stremio torrent links (stable); not debrid links (tokens expire) or Blu-ray playlists
        if (!"asset".equals(uri.getScheme()) && !isBd(uri) && (!isStream(uri) || StreamLink.isLocalServer(uri.toString())))
            prefs.recent(Recents.push(prefs.recent(), uri.toString(), Recents.MAX));
        battery.reset();
        ab.clear();
        updateAbUi();
        geoBeforeCrop = null;
        videoBox.requestLayout();
        buildPlayer();
        if (!uri.equals(contourBlockedUri)) { contourBlockedUri = null; contourBlockedWhy = ""; }
        if (!uri.equals(dvGlRefusedUri)) dvGlRefusedUri = null; // 0.4.48: a refusal belongs to the video that caused it
        ext = isBd(uri) ? null : restoreExternal(uri);
        setSource(uri, C.TIME_UNSET);
        player.prepare();
        if (ext != null) restoreTrackChoice(Tracks.EMPTY, true);
        long pos = forcedStartMs >= 0 ? forcedStartMs : resume ? prefs.position(key) : 0;
        boolean forced = forcedStartMs >= 0;
        forcedStartMs = -1;
        if (pos > 10000 || (forced && pos > 0)) player.seekTo(pos);
        player.play();
        title.setText(displayName(uri));
        loadChapters(uri);
        updatePlayIcon(player.isPlaying());
        updateStatusPills();
        updateFgSession();
    }

    /**
     * 0.4.54: the frame that covers a rebuild. Toggling a Picture switch (Dolby Vision 8.1 / HDR10) used to fade the
     * picture to black for about a second, because the switch rebuilt the whole player — new decoder, new surface,
     * nothing to show until the first frame came out. The picture now stops being thrown away: the last frame is
     * copied off the SurfaceView <em>before</em> the player is torn down, laid exactly on the video rectangle, and the
     * rebuild happens behind it. The new player's first rendered frame removes the copy. A toggle therefore shows the
     * same picture from the touch to the first new frame — no black, no fade.
     */
    private ImageView freezeShot;
    private boolean rebuildQueued;

    /** True when a copy was requested: the caller rebuilds from the callback, behind the copy. */
    /** A rebuild deferred for a clean frame. If the frame copy never reports back, this still runs, once. */
    private Runnable pendingRebuild;

    private void runPendingRebuild(Runnable then) {
        Runnable r = pendingRebuild;
        pendingRebuild = null;
        if (r != null) r.run();
    }

    private boolean freezeForRebuild(final Runnable then) {
        if (rebuildQueued) {
            // 0.13.3: joining used to mean swallowing. The flag stays true for up to 4 s (or forever when a
            // PixelCopy never calls back), while the pending rebuild runs after 350 ms — so a toggle in between
            // scheduled nothing at all, and a switch that needs the rebuild (the stereo fold's six-channel bed)
            // silently never landed: the switch moved, the sound did not. Not yet run: the last request wins.
            // Already run: this one goes behind it; the 4 s thaw clears the flag either way.
            if (pendingRebuild != null) pendingRebuild = then;
            else ui.postDelayed(then, 400);
            return true;
        }
        if (surface == null || videoBox == null || player == null) return false;
        android.view.Surface sf = surface.getHolder().getSurface();
        if (sf == null || !sf.isValid() || surface.getWidth() <= 0 || surface.getHeight() <= 0) return false;
        final android.graphics.Bitmap bmp;
        try {
            bmp = android.graphics.Bitmap.createBitmap(surface.getWidth(), surface.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) { Logx.quiet("allocate the frame for the switch", e); return false; }
        rebuildQueued = true;
        pendingRebuild = then;
        // Fail-safe: if the frame never arrives (paused video, secure surface, no redraw), the change still lands.
        ui.postDelayed(() -> runPendingRebuild(then), 350);
        try {
            android.view.PixelCopy.request(surface, bmp, res -> {
                if (res == android.view.PixelCopy.SUCCESS && !isFinishing() && !isDestroyed()) {
                    ImageView iv = new ImageView(this);
                    iv.setScaleType(ImageView.ScaleType.FIT_XY);
                    iv.setImageBitmap(bmp);
                    iv.setBackgroundColor(0xFF000000);
                    if (freezeShot != null && freezeShot.getParent() instanceof ViewGroup) ((ViewGroup) freezeShot.getParent()).removeView(freezeShot);
                    freezeShot = iv;
                    videoBox.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                    videoBox.requestLayout();
                } else {
                    bmp.recycle();
                }
                runPendingRebuild(then);
                ui.postDelayed(this::thawAfterRebuild, 4000); // never leave the copy on screen, whatever happens
            }, ui);
            ui.postDelayed(this::thawAfterRebuild, 4000); // clears the queue flag even if the copy never reports back
            return true;
        } catch (RuntimeException e) {
            Logx.quiet("copy the frame for the switch", e);
            bmp.recycle();
            rebuildQueued = false;
            return false;
        }
    }

    /** The new player drew a frame (or the 4 s safety fired): fade the copy away and let the picture through. */
    private void thawAfterRebuild() {
        rebuildQueued = false;
        final ImageView iv = freezeShot;
        if (iv == null) return;
        freezeShot = null;
        videoBox.requestLayout();
        iv.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (iv.getParent() instanceof ViewGroup) ((ViewGroup) iv.getParent()).removeView(iv);
            iv.setImageDrawable(null);
        }).start();
    }

    /** Rebuilds the player at the same position (audio mode / decoder priority changes need a new audio sink). */
    private void rebuildKeepingPosition() {
        if (current == null || player == null) { buildPlayer(); return; }
        final long pos = player.getCurrentPosition();
        final boolean playing = player.getPlayWhenReady();
        final Tracks tracks = player.getCurrentTracks();
        final Uri u = current;
        if (freezeForRebuild(() -> rebuildNow(u, pos, playing, tracks))) return;
        rebuildNow(u, pos, playing, tracks);
    }

    /** The rebuild itself, unchanged, plus the hook that removes the copy when the new decoder draws. */
    private void rebuildNow(Uri u, long pos, boolean playing, Tracks tracks) {
        buildPlayer();
        setSource(u, C.TIME_UNSET);
        player.prepare();
        player.seekTo(pos);
        player.setPlayWhenReady(playing);
        restoreTrackChoice(tracks, false);
        if (freezeShot != null) player.addListener(new Player.Listener() {
            @Override public void onRenderedFirstFrame() { player.removeListener(this); thawAfterRebuild(); }
        });
    }

    private void restoreTrackChoice(Tracks old, boolean selectExternal) {
        // Re-select the same audio/text language+label after a rebuild (track groups are re-created).
        // selectExternal: the external subtitle file was just loaded/changed -> select it instead of the old text track.
        final List<Format> wanted = new ArrayList<>();
        for (Tracks.Group g : old.getGroups()) for (int i = 0; i < g.length; i++)
            if (g.isTrackSelected(i) && !(selectExternal && g.getType() == C.TRACK_TYPE_TEXT)) wanted.add(g.getTrackFormat(i));
        player.addListener(new Player.Listener() {
            @Override public void onTracksChanged(Tracks t) {
                if (t.getGroups().isEmpty()) return;
                player.removeListener(this);
                androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon();
                for (Tracks.Group g : t.getGroups()) for (int i = 0; i < g.length; i++) {
                    Format f = g.getTrackFormat(i);
                    for (Format w : wanted) if (g.getType() != C.TRACK_TYPE_VIDEO && same(f, w)) b.setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), i));
                    if (selectExternal && g.getType() == C.TRACK_TYPE_TEXT && EXT_ID.equals(f.id)) {
                        if (ext != null && !ext.shown) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true); // remembered as hidden
                        else b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), i));
                    }
                }
                player.setTrackSelectionParameters(b.build());
            }
        });
    }

    private static boolean same(Format a, Format b) {
        return eq(a.id, b.id) && eq(a.sampleMimeType, b.sampleMimeType) && eq(a.language, b.language) && a.channelCount == b.channelCount;
    }

    private static boolean eq(Object a, Object b) { return a == null ? b == null : a.equals(b); }

    private void savePosition() {
        if (player != null && current != null && player.getDuration() > 0) {
            long p = player.getCurrentPosition();
            prefs.position(currentKey != null ? currentKey : posKey(current), p > player.getDuration() - 30000 ? 0 : p);
        }
    }

    private void seekBy(long ms) {
        if (player != null) player.seekTo(Math.max(0, player.getCurrentPosition() + ms));
    }

    private void openPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*", "application/octet-stream", "application/x-matroska"});
        startActivityForResult(i, REQ_OPEN);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_OPEN && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            open(u, true);
        }
        if (req == REQ_SUB && res == RESULT_OK && data != null && data.getData() != null) loadExternal(data.getData());
        if (req == REQ_CLIP && res == RESULT_OK && data != null && data.getData() != null) { // 0.4.26
            try {   // 0.4.30: keep read access so the clip can be re-baked later (erase strength)
                getContentResolver().takePersistableUriPermission(data.getData(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { }
            Uri u = data.getData();
            try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            importClip(u, pendingClipSlot);
        }
        if (req == REQ_TREE && res == RESULT_OK && data != null && data.getData() != null) {
            Uri t = data.getData();
            try { getContentResolver().takePersistableUriPermission(t, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            prefs.putStr("videoTree", t.toString());
            browseStack = new ArrayList<>();
            browse(t, null);
        }
        if (req == REQ_SUBDIR && res == RESULT_OK && data != null && data.getData() != null) {
            Uri t = data.getData();
            try { getContentResolver().takePersistableUriPermission(t, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            prefs.putStr("subTree", t.toString());
            Toast.makeText(this, "Subtitle folder set. Matching .srt/.ass/.vtt files are loaded automatically when a video opens.", Toast.LENGTH_LONG).show();
            if (current != null && ext == null) {
                prefs.remove("subOff:" + current);
                ExtSub found = autoFind(current);
                if (found != null) { ext = found; reloadMedia(true); toastLoaded(); }
            }
        }
        if (req == REQ_CONVERT && res == RESULT_OK && data != null) { // 0.4.8: videos for audio conversion
            android.content.ClipData cd = data.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null) {
                        try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
                        convertSrcs.add(new AudioConvert.Source(u, displayName(u)));
                    }
                }
            } else if (data.getData() != null) {
                Uri u = data.getData();
                try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
                convertSrcs.add(new AudioConvert.Source(u, displayName(u)));
            }
            if (convertRebuild != null) convertRebuild.run();
        }
    }

    // ------------------------------------------------------------------ external subtitle files (0.2.1)
    private static final String EXT_ID = "rs-external";

    private MediaItem mediaItem(Uri u) {
        MediaItem.Builder b = new MediaItem.Builder().setUri(u);
        List<MediaItem.SubtitleConfiguration> sc = new ArrayList<>();
        if (ext != null && ext.cacheFile != null) {
            sc.add(new MediaItem.SubtitleConfiguration.Builder(ext.cacheFile)
                .setMimeType(ExternalSubtitles.mimeFor(ext.name)).setId(EXT_ID).setLabel("External: " + ext.name)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build());
        }
        if (stream != null && u.equals(stream.uri)) sc.addAll(stream.subs); // 0.2.6: subtitles passed by the calling app
        if (!sc.isEmpty()) b.setSubtitleConfigurations(sc);
        return b.build();
    }

    /** 0.2.6: one media item, or for a Blu-ray playlist all its clips as one timeline (clipped to the play items). */
    private void setSource(Uri u, long startMs) {
        if (isBd(u) && bd != null && msf != null) {
            androidx.media3.exoplayer.source.ConcatenatingMediaSource2.Builder b = new androidx.media3.exoplayer.source.ConcatenatingMediaSource2.Builder()
                .setMediaSourceFactory(msf).setMediaItem(new MediaItem.Builder().setUri(u).setMediaId(bdTitle.name).build());
            for (int i = 0; i < bdTitle.items.size(); i++) {
                Bluray.PlayItem it = bdTitle.items.get(i);
                MediaItem.Builder mb = new MediaItem.Builder().setUri(bd.streams.get(it.clip));
                long[] c = bdClipping != null && i < bdClipping.size() ? bdClipping.get(i) : null;
                if (c != null) mb.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c[0])
                    .setEndPositionMs(c[1] < 0 ? C.TIME_END_OF_SOURCE : c[1]).build());
                b.add(mb.build(), Math.max(1, it.durationMs()));
            }
            if (startMs == C.TIME_UNSET) player.setMediaSource(b.build()); else player.setMediaSource(b.build(), startMs);
            return;
        }
        if (startMs == C.TIME_UNSET) player.setMediaItem(mediaItem(u)); else player.setMediaItem(mediaItem(u), startMs);
    }

    /** Re-prepares the same video at the same position with the current external subtitle (brief re-buffer). */
    private void reloadMedia(boolean selectExternal) {
        if (player == null || current == null) return;
        long pos = player.getCurrentPosition();
        boolean playing = player.getPlayWhenReady();
        Tracks old = player.getCurrentTracks();
        setSource(current, pos);
        player.prepare();
        player.setPlayWhenReady(playing);
        restoreTrackChoice(old, selectExternal);
    }

    private void pickSubtitleFile() {
        if (current == null) { Toast.makeText(this, "Open a video first", Toast.LENGTH_SHORT).show(); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*"); // .srt/.ass often have no registered MIME type; the extension is checked after picking
        startActivityForResult(i, REQ_SUB);
    }

    private void loadExternal(Uri src) {
        if (current == null) return;
        String name = queryName(src);
        String why = ExternalSubtitles.unsupportedReason(name);
        if (why != null) { Toast.makeText(this, why, Toast.LENGTH_LONG).show(); return; }
        try { getContentResolver().takePersistableUriPermission(src, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
        ExtSub e = new ExtSub();
        e.src = src; e.name = name;
        String err = prepareExternal(e);
        if (err != null) { Toast.makeText(this, "Can't load subtitle: " + err, Toast.LENGTH_LONG).show(); return; }
        ext = e;
        rememberExternal();
        reloadMedia(true);
        toastLoaded();
    }

    private void toastLoaded() {
        if (ext == null) return;
        Toast.makeText(this, (ext.auto ? "Auto-loaded " : "Loaded ") + ext.name + " · " + ext.charset + (ext.guessed ? " (guessed \u00b7 wrong letters? Subtitles › Encoding)" : "")
            + (ext.sample.isEmpty() ? "" : "\n“" + ext.sample + "”"), Toast.LENGTH_LONG).show();
    }

    /** Reads the file, decodes it, applies the delay, writes a UTF-8 copy to the cache. Returns an error text or null. */
    private String prepareExternal(ExtSub e) {
        byte[] raw;
        try (InputStream in = getContentResolver().openInputStream(e.src)) {
            if (in == null) return "file not readable";
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > ExternalSubtitles.MAX_BYTES) return "file larger than 8 MB";
            }
            raw = bo.toByteArray();
        } catch (SecurityException se) {
            return "no permission any more (pick the file again)";
        } catch (Exception ex) {
            return ex.getClass().getSimpleName() + ": " + ex.getMessage();
        }
        try {
            ExternalSubtitles.Decoded d = ExternalSubtitles.decode(raw, e.enc);
            e.charset = d.charset; e.guessed = d.guessed;
            e.sample = firstCueText(d.text);
            String text = ExternalSubtitles.shift(d.text, ExternalSubtitles.extension(e.name), e.delayMs);
            // 0.2.2: kept in memory only (no copy in app storage); Media3 reads it through AppDataSource
            e.cacheFile = AppDataSource.hold(ExternalSubtitles.utf8(text));
            return null;
        } catch (Exception ex) {
            return ex.getClass().getSimpleName() + ": " + ex.getMessage();
        }
    }

    private static String firstCueText(String t) {
        for (String l : t.split("\r\n|\r|\n")) {
            String x = l.trim();
            if (x.isEmpty() || x.contains("-->") || x.matches("\\d+") || x.startsWith("WEBVTT") || x.startsWith("[") || x.contains(":") && !x.startsWith("Dialogue:")) continue;
            if (x.startsWith("Dialogue:")) { int c = 0, k = 0; for (; k < x.length() && c < 9; k++) if (x.charAt(k) == ',') c++; x = x.substring(k).replaceAll("\\{[^}]*\\}", "").replace("\\N", " "); }
            x = x.replaceAll("<[^>]*>", "");
            if (!x.isEmpty()) return x.length() > 60 ? x.substring(0, 60) + "…" : x;
        }
        return "";
    }

    private void rememberExternal() {
        if (current == null || ext == null) return;
        String v = current.toString();
        if (ext.auto) { prefs.remove("sub:" + v, "subName:" + v); } // auto-found files are found again by name
        else { prefs.putStr("sub:" + v, ext.src.toString()); prefs.putStr("subName:" + v, ext.name); }
        prefs.putStr("subEnc:" + v, ext.enc);
        prefs.putLong("subDelay:" + v, ext.delayMs);
        prefs.remove("subOff:" + v);
        if (ext.shown) prefs.remove("subHidden:" + v); else prefs.put("subHidden:" + v, true);
    }

    /** Remembered file for this video, else folder auto-find (if a folder was granted and the user didn't remove it). */
    private ExtSub restoreExternal(Uri video) {
        String v = video.toString();
        String s = prefs.str("sub:" + v);
        ExtSub e = null;
        if (s != null) {
            e = new ExtSub();
            e.src = Uri.parse(s);
            e.name = prefs.str("subName:" + v);
            if (e.name == null) e.name = queryName(e.src);
        } else if (!prefs.flag("subOff:" + v)) {
            e = autoFind(video);
        }
        if (e == null) return null;
        String enc = prefs.str("subEnc:" + v);
        if (enc != null) e.enc = enc;
        e.delayMs = prefs.getLong("subDelay:" + v);
        e.shown = !prefs.flag("subHidden:" + v);
        String err = prepareExternal(e);
        if (err != null) {
            Toast.makeText(this, "Saved subtitle " + e.name + " not loaded: " + err, Toast.LENGTH_LONG).show();
            return null;
        }
        return e;
    }

    private void removeExternal() {
        if (current == null) return;
        String v = current.toString();
        prefs.remove("sub:" + v, "subName:" + v, "subEnc:" + v, "subDelay:" + v, "subHidden:" + v);
        prefs.put("subOff:" + v, true);
        ext = null;
        reloadMedia(false);
    }

    /** Looks for VideoName.srt / VideoName.en.srt / … in the video's own folder (when inside the granted folder) or
     *  in the granted folder itself, plus a "Subs"/"Subtitles" sub-folder. Read-only listing, only when a video opens. */
    private ExtSub autoFind(Uri video) {
        if (isStream(video) || isBd(video)) return null; // 0.2.6: streams have no folder
        String treeS = prefs.str("subTree");
        if (treeS == null) return null;
        String vname = queryName(video);
        if (vname == null) return null;
        try {
            Uri tree = Uri.parse(treeS);
            String root = DocumentsContract.getTreeDocumentId(tree);
            String folder = root;
            try {
                String vid = DocumentsContract.getDocumentId(video); // e.g. primary:Movies/Pirates/Pirates.mkv
                int slash = vid.lastIndexOf('/');
                if (slash > 0 && (vid.startsWith(root + "/") || root.endsWith(":"))) {
                    String parent = vid.substring(0, slash);
                    if (parent.equals(root) || parent.startsWith(root.endsWith(":") ? root : root + "/")) folder = parent;
                }
            } catch (Exception ignored) { }
            String[] best = {null, null};
            double[] score = {0};
            List<String> subDirs = new ArrayList<>();
            scanFolder(tree, folder, vname, best, score, subDirs);
            if (best[0] == null && !folder.equals(root)) scanFolder(tree, root, vname, best, score, null);
            for (String d : subDirs) scanFolder(tree, d, vname, best, score, null);
            if (best[0] == null) return null;
            ExtSub e = new ExtSub();
            e.src = DocumentsContract.buildDocumentUriUsingTree(tree, best[0]);
            e.name = best[1];
            e.auto = true;
            return e;
        } catch (Exception ex) {
            return null; // folder permission revoked / provider without tree support: no auto-find
        }
    }

    private void scanFolder(Uri tree, String docId, String vname, String[] best, double[] score, List<String> subDirs) {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String lang = Locale.getDefault().getLanguage();
        try (Cursor c = getContentResolver().query(kids, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                if (name == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    String n = name.toLowerCase(Locale.ROOT);
                    if (subDirs != null && (n.equals("subs") || n.equals("sub") || n.equals("subtitles"))) subDirs.add(id);
                    continue;
                }
                double sc = ExternalSubtitles.matchScore(vname, name);
                if (sc == 2) {
                    String tag = String.valueOf(ExternalSubtitles.tagOf(vname, name)).toLowerCase(Locale.ROOT);
                    if (tag.contains("forced")) sc -= .3;
                    else if (tag.startsWith(lang) || tag.startsWith("en") || tag.contains("english")) sc += .5;
                }
                if (sc > score[0]) { score[0] = sc; best[0] = id; best[1] = name; }
            }
        }
    }

    private final java.util.Map<String, String> nameCache = new java.util.HashMap<>();

    /** File name from the content provider (OpenableColumns.DISPLAY_NAME), cached; null if the provider has none. */
    private String providerName(Uri u) {
        String k = u.toString();
        if (nameCache.containsKey(k)) return nameCache.get(k);
        String n = null;
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null && !c.getString(0).isEmpty()) n = c.getString(0);
        } catch (Exception ignored) { }
        if (nameCache.size() > 500) nameCache.clear();
        nameCache.put(k, n);
        return n;
    }

    private String queryName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { }
        return displayName(u);
    }

    /** On/off for the loaded external file without forgetting it (remembered per video). No re-buffering. */
    private void toggleExternalShown() {
        if (ext == null || player == null) return;
        ext.shown = !ext.shown;
        rememberExternal();
        androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon();
        if (!ext.shown) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true);
        else for (Tracks.Group g : player.getCurrentTracks().getGroups()) for (int i = 0; i < g.length; i++)
            if (g.getType() == C.TRACK_TYPE_TEXT && EXT_ID.equals(g.getTrackFormat(i).id))
                b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), i));
        player.setTrackSelectionParameters(b.build());
        Toast.makeText(this, ext.name + (ext.shown ? " shown" : " hidden (still remembered)"), Toast.LENGTH_SHORT).show();
    }

    private void subtitleDelayDialog() {
        if (ext == null) return;
        final long[] d = {ext.delayMs};
        LinearLayout l = column();
        TextView value = new TextView(this);
        value.setTextSize(26);
        value.setGravity(Gravity.CENTER);
        value.setText(ExternalSubtitles.delayLabel(d[0]));
        l.addView(value);
        TextView help = new TextView(this);
        help.setText("Positive = subtitles appear later, negative = earlier. Applies to the loaded file " + ext.name
            + " and is remembered for this video. Applying re-buffers the video for a moment.");
        l.addView(help);
        LinearLayout r1 = new LinearLayout(this), r2 = new LinearLayout(this);
        long[] steps = {-1000, -100, 100, 1000};
        String[] names = {"−1 s", "−0.1 s", "+0.1 s", "+1 s"};
        for (int i = 0; i < 4; i++) {
            final long st = steps[i];
            Button b = new Button(this);
            b.setText(names[i]);
            b.setOnClickListener(v -> { d[0] = Math.max(-600000, Math.min(600000, d[0] + st)); value.setText(ExternalSubtitles.delayLabel(d[0])); });
            (i < 2 ? r1 : r2).addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        l.addView(r1);
        l.addView(r2);
        Button reset = new Button(this);
        reset.setText("Reset to 0");
        reset.setOnClickListener(v -> { d[0] = 0; value.setText(ExternalSubtitles.delayLabel(0)); });
        l.addView(reset);
        new AlertDialog.Builder(this).setTitle("Subtitle delay").setView(scrolled(l))
            .setPositiveButton("Apply", (dl, w) -> {
                if (ext == null || d[0] == ext.delayMs) return;
                long before = ext.delayMs;
                ext.delayMs = d[0];
                String err = prepareExternal(ext);
                if (err != null) { ext.delayMs = before; Toast.makeText(this, err, Toast.LENGTH_LONG).show(); return; }
                rememberExternal();
                reloadMedia(true);
            }).setNegativeButton("Cancel", null).show();
    }

    private void subtitleEncodingDialog() {
        if (ext == null) return;
        int checked = java.util.Arrays.asList(ExternalSubtitles.ENCODINGS).indexOf(ext.enc);
        String[] items = ExternalSubtitles.ENCODING_LABELS.clone();
        items[0] = "Auto-detect (now: " + ext.charset + (ext.guessed ? ", guessed" : "") + ")";
        new AlertDialog.Builder(this).setTitle("Subtitle text encoding").setSingleChoiceItems(items, Math.max(0, checked), (dl, w) -> {
            dl.dismiss();
            String before = ext.enc;
            ext.enc = ExternalSubtitles.ENCODINGS[w];
            String err = prepareExternal(ext);
            if (err != null) { ext.enc = before; Toast.makeText(this, err, Toast.LENGTH_LONG).show(); return; }
            rememberExternal();
            reloadMedia(true);
            Toast.makeText(this, ext.charset + (ext.sample.isEmpty() ? "" : ": “" + ext.sample + "”"), Toast.LENGTH_LONG).show();
        }).setNegativeButton("Cancel", null).show();
    }

    private void subtitleFolderDialog() {
        String t = prefs.str("subTree");
        String msg = "Grant read access to a folder (for example Movies, or your SD card) once. When a video opens, the player looks in "
            + "the video's own folder (if it is inside the granted folder), in the granted folder and in a \"Subs\"/\"Subtitles\" folder "
            + "for a file named like the video: Movie.srt, Movie.en.srt, Movie.ass, Movie.vtt. A file you load by hand always wins.\n\n"
            + "Current folder: " + (t == null ? "not set (auto-find off)" : Uri.decode(Uri.parse(t).getLastPathSegment()));
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Auto-find subtitles").setMessage(msg)
            .setPositiveButton(t == null ? "Choose folder…" : "Change folder…", (d, w) -> {
                try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_SUBDIR); }
                catch (Exception e) { Toast.makeText(this, "No folder picker on this device", Toast.LENGTH_LONG).show(); }
            }).setNegativeButton("Close", null);
        if (t != null) b.setNeutralButton("Turn off", (d, w) -> {
            try { getContentResolver().releasePersistableUriPermission(Uri.parse(t), Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            prefs.putStr("subTree", null);
        });
        b.show();
    }

    private String displayName(Uri u) {
        if (isBd(u)) return (bd != null && bd.name != null ? bd.name + " · " : "Blu-ray · ") + bdTitle.name + " (" + Bluray.fmt(bdTitle.durationMs()) + ")";
        if (isStream(u)) return StreamLink.displayTitle(u.toString(), stream != null && u.equals(stream.uri) ? stream.title : null);
        if (folderItems != null && folderNames != null) { int i = folderItems.indexOf(u); if (i >= 0) return folderNames.get(i); }
        if ("content".equals(u.getScheme())) { String n = providerName(u); if (n != null) return n; } // 0.2.6.1: not "video:1000285338"
        String s = u.getLastPathSegment();
        if (s == null) return u.toString();
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }

    // ------------------------------------------------------------------ dialogs
    private void pickTrack(int type) {
        if (player == null) return;
        final List<Tracks.Group> groups = new ArrayList<>();
        final List<Integer> idx = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        if (type == C.TRACK_TYPE_TEXT) { labels.add("Off"); groups.add(null); idx.add(-1); }
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != type) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                StringBuilder s = new StringBuilder();
                if (g.isTrackSelected(i)) s.append("● ");
                s.append(f.label != null ? f.label + " · " : "").append(f.language != null ? f.language + " · " : "").append(codecName(f.sampleMimeType));
                if (f.channelCount > 0) s.append(" · ").append(channelLabel(f.channelCount));
                if (f.sampleRate > 0) s.append(" · ").append(f.sampleRate / 1000f).append(" kHz");
                if (!g.isTrackSupported(i)) s.append(" · NOT SUPPORTED");
                labels.add(s.toString());
                groups.add(g);
                idx.add(i);
            }
        }
        if (type == C.TRACK_TYPE_TEXT) {
            labels.add("＋ Load subtitle file… (.srt .ass .ssa .vtt)"); groups.add(null); idx.add(-2);
            if (ext != null) {
                labels.add("   External subtitle: " + (ext.shown ? "ON (tap to hide)" : "OFF (tap to show)")); groups.add(null); idx.add(-7);
                labels.add("   Delay: " + ExternalSubtitles.delayLabel(ext.delayMs) + "…"); groups.add(null); idx.add(-3);
                labels.add("   Encoding: " + ext.charset + (ext.guessed ? " (guessed)" : "") + "…"); groups.add(null); idx.add(-4);
                labels.add("   Remove external file (" + ext.name + ")"); groups.add(null); idx.add(-5);
            }
            labels.add("   Auto-find folder: " + (prefs.str("subTree") == null ? "off" : "on") + "…"); groups.add(null); idx.add(-6);
        }
        new AlertDialog.Builder(this).setTitle(type == C.TRACK_TYPE_AUDIO ? "Audio track" : "Subtitles")
            .setItems(labels.toArray(new String[0]), (d, w) -> {
                int action = idx.get(w);
                if (action == -2) { pickSubtitleFile(); return; }
                if (action == -3) { subtitleDelayDialog(); return; }
                if (action == -4) { subtitleEncodingDialog(); return; }
                if (action == -5) { removeExternal(); return; }
                if (action == -6) { subtitleFolderDialog(); return; }
                if (action == -7) { toggleExternalShown(); return; }
                androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon();
                if (groups.get(w) == null) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true);
                else b.setTrackTypeDisabled(type, false).setOverrideForType(new TrackSelectionOverride(groups.get(w).getMediaTrackGroup(), idx.get(w)));
                player.setTrackSelectionParameters(b.build());
            }).show();
    }

    private static final String[] MODE_HELP = {
        "Virtual 5.1/7.1 surround for headphones. Turn off the phone's Dolby Atmos / spatial audio for headphones.",
        "Clean stereo downmix for the built-in speakers, about 6 dB louder than Android's. Boost available.",
        "Audio goes to Android unchanged (Dolby/DTS passthrough where supported). No boost."};

    private void modeDialog() {
        String[] items = new String[4];
        items[0] = "Auto\nPhoenix Surround on headphones, Speaker stereo on the speaker";
        for (int i = 0; i < 3; i++) items[i + 1] = Prefs.MODE_NAMES[i] + "\n" + MODE_HELP[i];
        int checked = prefs.autoMode() ? 0 : prefs.outputMode() + 1;
        new AlertDialog.Builder(this).setTitle("Output mode").setSingleChoiceItems(items, checked, (d, w) -> {
            d.dismiss();
            if (w == 0) { prefs.put("autoMode", true); applyAutoMode(true); return; }
            prefs.put("autoMode", false);
            setMode(w - 1);
        }).setNegativeButton("Cancel", null).show();
    }

    private void setMode(int m) {
        boolean changed = m != prefs.outputMode() || m != mode;
        prefs.outputMode(m);
        if (changed) { if (player != null && current != null) rebuildKeepingPosition(); else { mode = m; updateModeButton(); } }
        else updateModeButton();
    }

    // ------------------------------------------------------------------ auto mode (headphones vs speaker)
    private final Runnable autoCheck = () -> applyAutoMode(false);
    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { ui.removeCallbacks(autoCheck); ui.postDelayed(autoCheck, 400); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { ui.removeCallbacks(autoCheck); ui.postDelayed(autoCheck, 400); }
    };

    /** True when a personal listening device is connected (wired, USB audio, Bluetooth audio). */
    private boolean headphonesConnected() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return false;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET: case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_USB_DEVICE: case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: case 26 /* TYPE_BLE_HEADSET, API 31 */:
                    return true;
                default: break;
            }
        }
        return false;
    }

    private void applyAutoMode(boolean announce) {
        if (!prefs.autoMode()) return;
        int want = headphonesConnected() ? Prefs.MODE_ROOMSTAGE : Prefs.MODE_SPEAKER;
        if (want != prefs.outputMode() || want != mode) {
            Toast.makeText(this, "Auto: " + Prefs.MODE_NAMES[want], Toast.LENGTH_SHORT).show();
            setMode(want);
        } else {
            updateModeButton();
            if (announce) Toast.makeText(this, "Auto: " + Prefs.MODE_NAMES[want], Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ volume boost
    private void boostDialog() {
        LinearLayout l = column();
        final int m = mode;
        if (m == Prefs.MODE_DIRECT) {
            TextView t = new TextView(this);
            t.setText("Not available in Device Dolby/Direct (Android sets the level).\n\nFor the speaker, use Mode › Speaker stereo or Auto: louder, and it can be boosted.");
            l.addView(t);
            showLive("Volume boost", l);
            return;
        }
        if (m == Prefs.MODE_SPEAKER) {
            TextView hint = new TextView(this);
            hint.setText("For the built-in speaker. Separate from the system volume and the headphone boost.");
            hint.setPadding(0, 0, 0, dp(6));
            l.addView(hint);
        }
        slider(l, m == Prefs.MODE_SPEAKER ? "Speaker boost" : "Headphone boost (" + Prefs.MODE_NAMES[m] + ")", "%+.1f dB", 0, Prefs.boostMax(m), .5f, prefs.boostDb(m), v -> {
            prefs.boostDb(m, v);
            if (engine != null) { engine.setDynamics(prefs.dynamics(m)); engine.setSpeakerPreGainDb(prefs.speakerPreDb(m)); }
            updateModeButton();
        });
        boostStatus = new TextView(this);
        boostStatus.setTypeface(Typeface.MONOSPACE);
        boostStatus.setPadding(0, dp(6), 0, dp(6));
        l.addView(boostStatus);
        if (m == Prefs.MODE_SPEAKER) {
            CheckBox lfe = new CheckBox(this);
            lfe.setText("Include LFE (bass channel, \u22123 dB). Off is louder on small speakers");
            lfe.setChecked(prefs.speakerLfe());
            lfe.setOnCheckedChangeListener((b, v) -> { prefs.put("speakerLfe", v); applyEngineSettings(); });
            l.addView(lfe);
        }
        TextView note = new TextView(this);
        note.setText(m == Prefs.MODE_SPEAKER
            ? "Never clips: a peak limiter catches the extra. Above +6 dB the gain gets smaller and loud scenes may pump; lower it if they do."
            : "Never clips: a peak limiter catches the extra (max +6 dB). Quiet dialogue? Try Phoenix Surround settings › Centre level +2 dB.");
        note.setPadding(0, dp(8), 0, 0);
        l.addView(note);
        showLive("Volume boost", l);
    }

    private Switch sw(LinearLayout parent, String label, boolean value, android.widget.CompoundButton.OnCheckedChangeListener l) {
        return sw(parent, label, value, l, null);
    }

    /** 0.3.0: Phoenix-style switch; a long press opens its settings when there are any (settings may be null). */
    private Switch sw(LinearLayout parent, String label, boolean value, android.widget.CompoundButton.OnCheckedChangeListener l, Runnable settings) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setChecked(value);
        s.setPadding(0, dp(8), 0, dp(8));
        GlassUi.styleSwitch(s);
        s.setOnCheckedChangeListener(l);
        if (settings != null) longPress(s, settings);
        parent.addView(s);
        return s;
    }

    /**
     * 0.4.52 (prompt parts 1 and 3): is Dolby Vision actually running — one word, no explanation. It is derived from what
     * reached the decoder and what the panel reports, never from the file's own labels, so the picture and the readout
     * cannot disagree the way they did when the switches were toggled.
     */
    private String dvPlayingWord() {
        if (videoFormat == null || (DvCompat.profileOf(videoFormat) < 0 && VideoPath.c.decRpu == 0)) return "not playing";
        boolean dvAtDecoder = androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(videoDecoderMime)
            || androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(videoFormat.sampleMimeType);
        if (!dvAtDecoder) return "not playing";
        String now = hdrShowingNow();
        return now != null && now.toLowerCase(Locale.US).contains("dolby vision") ? "playing" : "not playing";
    }

    /** 0.4.52 (prompt part 5): "Match: yes" when the panel runs at twice the film's rate (or the rate itself), else no. */
    private String matchWord() {
        if (!prefs.matchRefresh()) return "Match: off";
        Display d = getDisplay();
        if (d == null) return "Match: no";
        // 0.4.53: the film's rate is read from the format itself, not from whatever applyRefresh last stored. That was why
        // the word flipped between yes and no: before the first applyRefresh, refreshFps was still 0.
        float fps = videoFormat != null && videoFormat.frameRate > 0 ? videoFormat.frameRate
            : (VideoProbe.current != null && VideoProbe.current.fpsEstimate > 0 ? VideoProbe.current.fpsEstimate : 0);
        if (!(fps > 0)) return "Match: no";
        float target = refreshTarget(fps);
        float now = d.getRefreshRate();
        // yes when the panel runs at the rate asked for (48/50/60), at the film's own rate, or at any whole multiple of it
        boolean ok = Math.abs(now - target) < 0.6f || Math.abs(now - fps) < 0.6f || DisplayRefresh.isEven(fps, now);
        return ok ? "Match: yes" : "Match: no";
    }

    // ------------------------------------------------------------------ 0.4.52 (prompt part 4): the frames question
    /** When this video's frame counters started (they restart with the player, so the age matters more than the totals). */
    private long pathSinceMs;
    /** The last ten one-second samples: {ms, decoder input, rendered, dropped}. */
    private final long[][] frameRing = new long[10][4];
    private int frameRingAt, frameRingFill;
    private int stallSeconds;

    // 0.4.52 (prompt part 2): the Dolby Vision sharpening dialog went with its switch.

    private void repeatDialog() {
        LinearLayout l = column();
        sw(l, "Repeat this video", prefs.flag("repeatOne"), (b, v) -> { if (v != prefs.flag("repeatOne")) toggleRepeat(); });
        sw(l, "Play the next video in the folder", prefs.autoNext(), (b, v) -> {
            prefs.put("autoNext", v);
            if (autoNextButton != null) autoNextButton.setText(autoNextLabel());
            if (!v) hideUpNext();
        });
        TextView n = new TextView(this);
        n.setText("A-B repeat: tap to set A, again for B, a third time (or long-press) to stop.");
        n.setPadding(0, dp(8), 0, 0);
        l.addView(n);
        showLive("Repeat & next", l);
    }

    /**
     * 0.4.52 (restored): the orientation choices behind a long press on the rotate button. Removed in error while taking the
     * Dolby Vision sharpening block out; put back exactly as it behaved — three choices, the same order the button cycles.
     */
    private void orientationDialog() {
        LinearLayout l = column();
        choice(l, "Screen orientation", Prefs.ORIENT_NAMES, prefs.orientation(), w -> {
            prefs.orientation(w);
            applyOrientation();
            if (rotateButton != null) rotateButton.setText("Rotate: " + Prefs.ORIENT_NAMES[prefs.orientation()]);
            updateRotateIcon();
            showOsd(Prefs.ORIENT_NAMES[prefs.orientation()]);
        });
        TextView n = new TextView(this);
        n.setText("Auto-rotate follows the tablet's own sensor. The rotate button cycles these three.");
        n.setPadding(0, dp(8), 0, 0);
        l.addView(n);
        showLive("Orientation", l);
    }

    /** Dolby Vision: what this phone can decode, what happened to this video, and the two ways back. */
    private void dvInfoDialog() {
        StringBuilder s = new StringBuilder();
        String prof = "";
        for (int p = 0; p <= 10; p++) if (DvCompat.deviceSupports(p)) {
            int lv = DvCompat.deviceDvMaxLevel != null && p < DvCompat.deviceDvMaxLevel.length ? DvCompat.deviceDvMaxLevel[p] : 0;
            prof += (prof.isEmpty() ? "" : ", ") + p + (lv > 0 ? " (level " + lv + ")" : "");
        }
        s.append(prof.isEmpty() ? "No Dolby Vision decoder on this phone." : "Decoder: profile " + prof + ".");
        s.append("\n7 \u2192 8.1: ").append(DvCompat.deviceCanP7 ? "not needed (profile 7 decoder)"
            : !DvCompat.deviceSupports(8) ? "not possible (no profile 8 decoder)" : prefs.dv81() ? "on" : "off");
        // 0.4.52 (prompt part 3): no "Unsupported -> HDR10" line and no RPU/letterbox report on screen any more.
        String cur = DvCompat.describe(videoFormat);
        s.append("\n\nThis video: ").append(cur == null ? (videoFormat == null ? "nothing playing" : "not Dolby Vision") : cur);
        DvConvert.Stats st = DvConvert.stats;
        if (videoFormat != null && DvConvert.wants(videoFormat) && st.converted + st.kept > 0)
            s.append(String.format(Locale.US, "\nConverted: %d RPUs", st.converted)).append(st.elDropped > 0 ? ", enhancement layer skipped" : "").append('.');
        String dg = DvCompat.diag(videoFormat, st);
        if (dg != null && !dg.equals(lastDvDiag)) { lastDvDiag = dg; Logx.note("Dolby Vision: " + dg); }
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Dolby Vision").setMessage(s.toString()).setPositiveButton("OK", null);
        // The one manual escape that survives 0.4.52: with the per-video switch gone, this button is the only way to watch a
        // Dolby Vision film in HDR10 if the Dolby Vision rendition itself is wrong.
        final String key = current == null ? null : current.toString();
        boolean dvNow = videoFormat != null && (cur != null) && key != null;
        if (dvNow && DvCompat.fallbackActive) b.setNeutralButton("Play in Dolby Vision", (d, w) -> {
            prefs.dvHdr10For(key, false);
            if (current != null && current.equals(dvFallbackUri)) dvFallbackUri = null;
            dvFailTold = current;
            rebuildKeepingPosition();
        });
        else if (dvNow && MimeTypes.VIDEO_DOLBY_VISION.equals(videoFormat.sampleMimeType)) b.setNeutralButton("Play this video in HDR10", (d, w) -> {
            prefs.dvHdr10For(key, true);
            rebuildKeepingPosition();
        });
        b.show();
    }

    private void applyEngineSettings() {
        if (engine != null) { engine.setHead(headTrack.facingDeg(), fitPreset()); engine.refreshHead(); }
        if (engine != null) engine.setSettings(prefs.engineSettings());
        in.roomstage.player.dsp.SpeakerDownmix.corrected = !prefs.foldClassic();   // 0.13.1
        applyRoomPrefs(); // 0.5.0
    }

    /**
     * 0.5.0: hand the fold and evening-mode settings to the processor. The audio thread reads these flags per
     * block, so a change is audible on the next block; the fold also reconfigures on the next flush, which is what
     * a rebuild does anyway (the same covered rebuild that removes the black fade).
     */
    // ---- 0.5.0 A1-2 / A1-4: the tracker and the by-ear profile. The engine takes them as scene parameters, so
    // no frozen binaural maths changes and nothing is rebuilt until the head crosses a 15 deg step.
    private final HeadTracking headTrack = new HeadTracking();
    private SensorManager sensors;
    private Sensor rotVec, accelSensor;
    private final float[] accelVec = new float[3];
    private final float[] quat = new float[4];
    private final float[] rotMat = new float[9];
    private Handler headHandler;
    private volatile String headStatus = "Head anchoring: off";

    private HrtfFit.Preset fitPreset() {
        HrtfFit.Preset p = HrtfFit.decode(prefs.hrtfFit());
        return p == null ? HrtfFit.neutral() : p;
    }

    private final SensorEventListener headListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent e) {
            if (e.sensor.getType() == Sensor.TYPE_ROTATION_VECTOR) {
                SensorManager.getQuaternionFromVector(quat, e.values);
                float mag = (float) Math.sqrt(accelVec[0] * accelVec[0] + accelVec[1] * accelVec[1] + accelVec[2] * accelVec[2]);
                headTrack.update(quat, mag > 0f ? mag : HeadTracking.G, e.timestamp);
                headStatus = headTrack.status();
            } else if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                accelVec[0] = e.values[0];
                accelVec[1] = e.values[1];
                accelVec[2] = e.values[2];
            }
        }

        @Override
        public void onAccuracyChanged(Sensor s, int a) { }
    };

    private final Runnable headTick = new Runnable() {
        @Override
        public void run() {
            boolean want = prefs.headTrack() && mode == Prefs.MODE_ROOMSTAGE;
            if (!want) {
                headTrack.setEnabled(false);
                if (engine != null) { engine.setHead(0f, fitPreset()); engine.refreshHead(); }
                headStatus = "Head anchoring: off";
                return;
            }
            headTrack.setEnabled(true);
            if (engine != null) {
                engine.setHead(headTrack.facingDeg(), fitPreset());
                engine.refreshHead();     // prepares a bank only when the 15 deg step changed
            }
            headStatus = headTrack.status();
            if (headHandler != null) headHandler.postDelayed(this, 100);
        }
    };

    private void startHeadTracking() {
        if (sensors == null) sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensors == null) return;
        if (rotVec == null) rotVec = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (accelSensor == null) accelSensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (rotVec != null) sensors.registerListener(headListener, rotVec, SensorManager.SENSOR_DELAY_GAME);
        if (accelSensor != null) sensors.registerListener(headListener, accelSensor, SensorManager.SENSOR_DELAY_GAME);
        if (headHandler == null) headHandler = new Handler(android.os.Looper.getMainLooper());
        headHandler.removeCallbacks(headTick);
        headHandler.post(headTick);
    }

    private void stopHeadTracking() {
        if (sensors != null) sensors.unregisterListener(headListener);
        if (headHandler != null) headHandler.removeCallbacks(headTick);
        headTrack.setEnabled(false);
        headStatus = "Head anchoring: off";
    }

    /** 0.12.0: the depth row's label and the dialog behind it. Both state the measured cost of the step. */
    private Button xtcDepthButton;
    private Button foldDepthButton;

    /** 0.12.0 A1-1: the fold's depth, as a label a person can read and a dialog they can act on. */
    private String foldDepthLabel() {
        float s = prefs.foldStrength();
        int pct = Math.round(s * 100);
        String tail = s >= 0.999f ? "the full fold" : s <= 0.001f ? "off, bit-identical to no fold" : pct + " of the folded bed";
        return "\u25b8 Fold depth: " + pct + " % \u00b7 " + tail;
    }

    private void foldDepthDialog() {
        final float[] values = {1f, 0.75f, 0.5f, 0.25f, 0f};
        final String[] items = {
                "Full (100 %) \u00b7 the fold as designed",
                "Most (75 %) \u00b7 a little less around you",
                "Half (50 %) \u00b7 surrounds at half, fronts kept",
                "Taste (25 %) \u00b7 barely any fold",
                "Off (0 %) \u00b7 identical to no fold"};
        int cur = 0;
        for (int i = 0; i < values.length; i++) if (Math.abs(values[i] - prefs.foldStrength()) < 0.01f) cur = i;
        new AlertDialog.Builder(this)
                .setTitle("How much stereo fold?")
                .setSingleChoiceItems(items, cur, (d, w) -> {
                    prefs.setFoldStrength(values[w]);
                    applyRoomPrefs();
                    d.dismiss();
                    if (foldDepthButton != null) foldDepthButton.setText(foldDepthLabel());
                    toast(items[w].split(" \\u00b7")[0] + " fold");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private String xtcDepthLabel() {
        float s = prefs.xtcStrength();
        String name = s >= 0.95f ? "Full (100 %)" : s >= 0.8f ? "Matched (85 %)" : "Soft (70 %)";
        return "\u25b8 Virtualisation depth: " + name + " \u00b7 " + xtcDepthMeasure(s);
    }

    /** Measured on a 0.55 / 14-sample head at 1 kHz (V81Tests `xtc.leak`); 85 % is not the middle setting by luck. */
    private String xtcDepthMeasure(float s) {
        if (s >= 0.95f) return "cancels -19.0 dB \u00b7 over-subtracts, most colouration";
        if (s >= 0.8f) return "cancels -22.6 dB \u00b7 the matched setting";
        return "cancels -14.4 dB \u00b7 lightest, for material that still sounds hollow";
    }

    private void xtcDepthDialog() {
        final float[] values = {1.0f, 0.85f, 0.7f};
        final String[] items = {
                "Full (100 %) \u00b7 " + xtcDepthMeasure(1.0f),
                "Matched (85 %) \u00b7 " + xtcDepthMeasure(0.85f),
                "Soft (70 %) \u00b7 " + xtcDepthMeasure(0.7f)};
        int cur = 0;
        for (int i = 0; i < values.length; i++) if (Math.abs(values[i] - prefs.xtcStrength()) < 0.01f) cur = i;
        new AlertDialog.Builder(this)
                .setTitle("How hard should the virtualisation cancel?")
                .setSingleChoiceItems(items, cur, (d, w) -> {
                    prefs.setXtcStrength(values[w]);
                    applyRoomPrefs();
                    d.dismiss();
                    if (xtcDepthButton != null) xtcDepthButton.setText(xtcDepthLabel());
                    toast("Virtualisation " + items[w].split(" \\u00b7")[0]);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void applyRoomPrefs() {
        if (processor != null) {
            boolean fold = prefs.stereoFold() && mode == Prefs.MODE_ROOMSTAGE;
            boolean evening = prefs.eveningMode() && mode != Prefs.MODE_DIRECT;
            boolean changed = processor.foldEnabled != fold;
            processor.foldEnabled = fold;
            processor.foldStrength = prefs.foldStrength();
            processor.eveningEnabled = evening;
            processor.eveningTargetLufs = prefs.eveningTarget();
            processor.xtcEnabled = prefs.xtc();
            processor.xtcStrength = prefs.xtcStrength();
            processor.avr.load(prefs.avr());          // A1-6: neutral text is a no-op, so nothing re-opens
            applySatelliteConfig();
            processor.headphones = mode == Prefs.MODE_ROOMSTAGE;
            HrtfFit.Preset fit = fitPreset();
            processor.fitWidth = fit.width;
            processor.fitTrimDb = fit.trimDb;
            if (!prefs.routeXfade()) processor.routeFade.finish();
            if (changed && player != null) rebuildKeepingPosition(); // the bed's channel count changes: reopen once, behind the frame
        }
        if (prefs.headTrack() && mode == Prefs.MODE_ROOMSTAGE) startHeadTracking(); else stopHeadTracking();
    }

    private final Runnable applyLayout = this::applyEngineSettings;

    /** Slider moves are debounced (filter bank preparation runs on the UI thread, off the audio thread). */
    private void layoutPut(String key, float v) {
        prefs.put(key, v);
        ui.removeCallbacks(applyLayout);
        ui.postDelayed(applyLayout, 120);
    }

    /** 0.4.6: the Phoenix Sound button on the main controls. */
    private void phoenixSoundDialog() { roomStageDialog(); }

    private void roomStageDialog() {
        LinearLayout l = column();
        // 0.4.6: output + boost at a glance
        section(l, "Output", false);
        LinearLayout outRow = new LinearLayout(this);
        Button outB = new Button(this);
        outB.setAllCaps(false);
        outB.setText(Prefs.MODE_NAMES[mode]);
        outB.setOnClickListener(v -> modeDialog());
        outRow.addView(outB, new LinearLayout.LayoutParams(0, -2, 1));
        Button boostB = new Button(this);
        boostB.setAllCaps(false);
        boostB.setText(String.format(Locale.US, "Boost %+.1f dB", prefs.boostDb(mode)));
        boostB.setOnClickListener(v -> boostDialog());
        outRow.addView(boostB, new LinearLayout.LayoutParams(-2, -2));
        l.addView(outRow);

        // 0.4.6 Whisper Lift
        section(l, "Whisper Lift \u00b7 quiet sounds audible", true);
        hint(l, "Raises whispers, breathing and soft ambience in quiet scenes. Every channel gets exactly the same gain, so the "
            + "surround image (directions, centre, LFE balance) is unchanged; loud scenes are not touched and nothing is lifted above -6 dBFS. "
            + "Works in Phoenix Surround and Speaker stereo.");
        android.widget.RadioGroup wg = new android.widget.RadioGroup(this);
        wg.setOrientation(android.widget.RadioGroup.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setText(in.roomstage.player.dsp.WhisperLift.SHORT[i]);
            rb.setId(4600 + i);
            rb.setButtonTintList(android.content.res.ColorStateList.valueOf(UiTheme.current.accentA));
            wg.addView(rb, new android.widget.RadioGroup.LayoutParams(0, -2, 1));
        }
        wg.check(4600 + prefs.whisperLift());
        wg.setOnCheckedChangeListener((g, id) -> { prefs.putInt("whisperLift", id - 4600); applyEngineSettings(); });
        l.addView(wg);
        final TextView liveLift = hint(l, "");
        final Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (!liveLift.isAttachedToWindow()) return;
            int lv = prefs.whisperLift();
            liveLift.setText(mode == Prefs.MODE_DIRECT ? "Device Dolby/Direct: Whisper Lift is not used (the device decodes the sound)."
                : engine == null || lv == 0 ? (lv == 0 ? "Off" : "Starts with playback")
                : String.format(Locale.US, "%s \u00b7 lifting now %+.1f dB (scene level %.0f dBFS)", in.roomstage.player.dsp.WhisperLift.NAMES[lv],
                    engine.whisperLiftDb(), Math.max(-99, engine.whisperLevelDb())) + guardLine());
            ui.postDelayed(tick[0], 400);
        };
        liveLift.post(tick[0]);

        section(l, "Phoenix Surround", true);
        TextView note = new TextView(this);
        note.setText("5.1/7.1 tracks: each channel gets its own virtual speaker. Stereo tracks: virtual surround from stereo.");
        l.addView(note);
        sw(l, "Stereo sources: 7.1-style (off = 5.1-style)", prefs.stereo71(), (b, v) -> { prefs.put("stereo71", v); applyEngineSettings(); });
        sw(l, "Top Center (default off)", prefs.top(), (b, v) -> { prefs.put("top", v); applyEngineSettings(); });
        sw(l, "LFE: Standard (off = LFE muted). Only acts if the track has LFE; never boosted", prefs.lfe(), (b, v) -> { prefs.put("lfe", v); applyEngineSettings(); });
        sw(l, "Dialogue Clarity (real Center channel)", prefs.clarity(), (b, v) -> { prefs.put("clarity", v); applyEngineSettings(); });
        TextView cl = new TextView(this);
        cl.setText("Clarity strength");
        l.addView(cl);
        SeekBar cs = new SeekBar(this);
        cs.setMax(100);
        cs.setProgress(Math.round(prefs.clarityValue() * 100));
        cs.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) { if (u) { prefs.put("clarityValue", p / 100f); applyEngineSettings(); } }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        l.addView(cs);
        sw(l, "Leveler (evens out loud and quiet)", prefs.leveler(), (b, v) -> { prefs.put("leveler", v); applyEngineSettings(); });
        sw(l, "Corrected fold (truthful headroom, LFE low-pass below 120 Hz)", !prefs.foldClassic(), (b, v) -> {
            prefs.setFoldClassic(!v);          // 0.13.1: off restores the 0.13 fold, sample for sample
            applyEngineSettings();
            showOsd(v ? "Fold corrected" : "Fold: original behaviour");
        });
        sw(l, "Maximum headroom (quieter, never limits)", prefs.maxHeadroom(), (b, v) -> { prefs.put("maxHeadroom", v); applyEngineSettings(); });
        sw(l, "Corrected discrete headroom (content-aware, opt-in)", prefs.correctedDiscrete(), (b, v) -> {
            prefs.put("correctedDiscrete", v);
            applyEngineSettings();
        });
        hint(l, "Multichannel Phoenix Surround only. Off preserves the power default; Maximum headroom still selects the linear estimate. "
            + "Stereo and the speaker fold are unchanged.");
        sw(l, "Prefer FFmpeg audio decoders (use if a device decoder downmixes)", prefs.ffmpegFirst(), (b, v) -> { prefs.put("ffmpegFirst", v); rebuildKeepingPosition(); }, this::codecDialog);
        sw(l, "CPU boost hint (can help 4K stutter; more battery)", prefs.cpuHint(), (b, v) -> { prefs.put("cpuHint", v); rebuildKeepingPosition(); });

        section(l, "Speaker layout \u00b7 5.1 / 7.1", true);
        DiscreteRenderer.Layout ly = prefs.layout();
        final SeekBar[] lsb = new SeekBar[6];
        lsb[0] = slider(l, "Front L/R angle", "±%.0f°", 20, 45, 1, (float) ly.frontAz, v -> layoutPut("lyFront", v));
        lsb[1] = slider(l, "5.1 surround angle", "±%.0f°", 90, 135, 1, (float) ly.surroundAz, v -> layoutPut("lySurround", v));
        lsb[2] = slider(l, "7.1 side angle", "±%.0f°", 60, 110, 1, (float) ly.sideAz, v -> layoutPut("lySide", v));
        lsb[3] = slider(l, "7.1 back angle", "±%.0f°", 120, 165, 1, (float) ly.backAz, v -> layoutPut("lyBack", v));
        lsb[4] = slider(l, "Centre (dialogue) level", "%+.1f dB", -10, 6, .5f, ly.centreDb, v -> layoutPut("lyCentreDb", v));
        lsb[5] = slider(l, "Surround level", "%+.1f dB", -10, 6, .5f, ly.surroundDb, v -> layoutPut("lySurroundDb", v));
        Button reset = new Button(this);
        reset.setText("Reset speaker layout");
        reset.setAllCaps(false);
        reset.setOnClickListener(v -> {
            prefs.resetLayout();
            DiscreteRenderer.Layout d = DiscreteRenderer.Layout.DEFAULT;
            lsb[0].setProgress((int) (d.frontAz - 20)); lsb[1].setProgress((int) (d.surroundAz - 90)); lsb[2].setProgress((int) (d.sideAz - 60));
            lsb[3].setProgress((int) (d.backAz - 120)); lsb[4].setProgress(20); lsb[5].setProgress(20);
            applyEngineSettings();
        });
        l.addView(reset);
        // ---- 0.5.0 The Room: the discrete stereo fold and measured evening mode
        section(l, "The Room \u00b7 0.5.2", true);
        // The measurements go first. Below the switches they were pushed off the bottom of a half-screen panel,
        // which is exactly where nobody scrolls.
        final TextView foldLive = hint(l, "Starting with playback");
        hint(l, "Stereo fold: a stereo film is split into a real 5.1 bed by direction and coherence, band by band, then "
            + "rendered like a real 5.1 file. Coherent sound goes to the three front speakers, the diffuse part goes around you. "
            + "Nothing is invented: the LFE stays empty. Six channels means a rebuild of the decoder, which happens behind the "
            + "frame on screen \u2014 no black, no fade.");
        sw(l, "Stereo fold (discrete 5.1 from stereo)", prefs.stereoFold(), (b, v) -> {
            prefs.setStereoFold(v);
            applyRoomPrefs();
            toast(v ? "Stereo fold on \u2014 restarting in place, position kept" : "Stereo fold off \u2014 stereo pass-through"); // 0.13.3: the toggle must answer
        });
        // 0.12.0 A1-1: the fold was all-or-nothing. On some material it is too much, and the only alternative was off.
        foldDepthButton = panelButton(l, foldDepthLabel(), v -> foldDepthDialog());
        hint(l, "Evening mode: the film's own loudness is measured (ITU-R BS.1770), and only the gain that is needed is "
            + "applied, with a hard -1 dBTP ceiling. A quiet film stays quiet; a loud one stops waking the house.");
        sw(l, "Evening mode (measured, -20 LUFS)", prefs.eveningMode(), (b, v) -> {
            prefs.setEveningMode(v);
            applyRoomPrefs();
        });
        sw(l, "Head anchoring (picture stays in the room when you turn)", prefs.headTrack(), (b, v) -> {
            prefs.setHeadTrack(v);
            applyRoomPrefs();
        });
        HrtfFit.Preset fitted = fitPreset();
        sw(l, "HRTF fit by ear \u00b7 " + (HrtfFit.isNeutral(fitted) ? "not fitted (neutral)" : HrtfFit.describe(fitted)),
            !HrtfFit.isNeutral(fitted), (b, v) -> {
            if (!v) { prefs.setHrtfFit(""); applyEngineSettings(); b.setText("HRTF fit by ear \u00b7 not fitted (neutral)"); return; }
            b.setChecked(true);
            fitByEar();
        });
        // A1-4: always reachable. In 0.5.0 the only way back to the questions was to switch the fit off first.
        panelButton(l, "\u25b8 Fit by ear again (3 questions, each answer plays on your headphones)", v -> fitByEar());
        sw(l, "Speaker virtualisation (two speakers in front, headphones)", prefs.xtc(), (b, v) -> {
            prefs.setXtc(v);
            applyRoomPrefs();
            toast(v ? "Speaker virtualisation on \u2014 audible immediately" : "Speaker virtualisation off"); // 0.13.3: the toggle must answer
        });
        // 0.12.0: the depth is its own knob, because "on" was previously the only setting and full cancellation
        // is not always what a listener wants -- but it is the default, and the label says what each step measures.
        xtcDepthButton = panelButton(l, xtcDepthLabel(), v -> xtcDepthDialog());
        xtcDepthButton.setTag("xtc.depth");

        // A1-6: the phone as a transport into a receiver. Distances are real samples, trims are real dB.
        section(l, "Speaker layout \u00b7 receiver (A1-6)", true);
        final TextView avrNow = hint(l, avrSummary());
        panelButton(l, "\u25b8 Distances and trims for the six speakers", v -> avrDialog(avrNow));
        panelButton(l, "\u25b8 Walk the speakers (a short soft tone from each, in order)", v -> {
            AvrCalibration a = new AvrCalibration();
            a.load(prefs.avr());
            walkSpeakers(a);
        });
        // 0.8.1: A2-6 made reachable. Off by default because it changes the mix, and it says so on the same line.
        // 0.8.2: A1-7 made reachable. Prototype, off by default, and the only feature in the app that opens a socket.
        sw(l, "Satellite surrounds \u00b7 send the rear pair to this Wi-Fi (prototype, opens a LAN socket)", prefs.satelliteOn(), (b, v) -> {
            prefs.setSatelliteOn(v);
            if (v && "off".equals(prefs.satelliteMode())) prefs.setSatelliteMode("send");
            applySatelliteConfig();
        });
        sw(l, "This phone is a satellite \u00b7 receive and play the rear pair", "recv".equals(prefs.satelliteMode()), (b, v) -> {
            prefs.setSatelliteMode(v ? "recv" : "send");
            applySatelliteConfig();
        });
        sw(l, "Crossfade on route change (200 ms, equal power)", prefs.routeXfade(), (b, v) -> {
            prefs.setRouteXfade(v);
            applyRoomPrefs();
        });
        final Runnable[] foldTick = new Runnable[1];
        foldTick[0] = () -> {
            if (!foldLive.isAttachedToWindow()) return;
            if (processor == null) { foldLive.setText("Starts with playback"); return; }
            // 0.13.3: the fold needs the six-channel reconfiguration, which only a rebuild performs. If the switch
            // is on but the running graph never received it (a swallowed rebuild, a player replaced mid-toggle),
            // heal it here: the viewer is looking at this line, and within a second of the toggle it must show the
            // fold actually running. Playing only, and not while a rebuild is already on its way.
            if (player != null && player.isPlaying() && !rebuildQueued && processor.foldEnabled
                && processor.stereoInput() && !processor.foldBedActive()) rebuildKeepingPosition();
            String a = processor.foldStatus.isEmpty() ? "Stereo fold: not in use for this audio" : processor.foldStatus;
            String b = processor.loudnessLine.isEmpty() ? "" : "\n" + processor.loudnessLine;
            String x = processor.xtcLine.isEmpty() ? "" : "\n" + processor.xtcLine;
            String c = processor.activityLine.isEmpty() ? "" : "\n" + processor.activityLine;
            String p = processor.pacingLine.isEmpty() ? "" : "\n" + processor.pacingLine;
            foldLive.setText(a + b + x + c + p + "\n" + headStatus);
            foldLive.postDelayed(foldTick[0], 700);
        };
        foldTick[0].run();

        showLive("Phoenix Sound", l);
    }

    /**
     * A1-4: three questions, one deterministic profile, and every answer is audible before it is saved.
     *
     * <p>0.5.0 shipped this dialog with the options labelled "first / second / third", which is not a question any
     * listener can answer -- which is why you could not find it in the app. The labels now come from
     * {@link HrtfFit#OPTIONS}, each tap renders that profile through {@link HrtfFit#preview} and plays it, and the
     * line under the questions reads back the three numbers that will be saved.</p>
     */
    private void fitByEar() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(18), dp(8), dp(18), dp(8));
        final int[] answers = {1, 1, 1};
        HrtfFit.Preset current = fitPreset();
        // start from the profile already in force, so "again" means "adjust", not "start over"
        if (current != null && !HrtfFit.isNeutral(current)) {
            int id = 0;
            for (int i = 0; i < 27; i++) if (HrtfFit.byId(i).toString().equals(HrtfFit.encode(current))) { id = i; break; }
            answers[0] = id / 9;
            answers[1] = (id % 9) / 3;
            answers[2] = id % 3;
        }
        TextView now = new TextView(this);
        now.setTextSize(13);
        now.setTextColor(0xFF9AA0A6);
        final Runnable readback = () -> {
            HrtfFit.Preset p = HrtfFit.choose(answers[0], answers[1], answers[2]);
            now.setText((HrtfFit.isNeutral(p) ? "Neutral \u00b7 " : "Will save: ") + HrtfFit.describe(p));
        };
        for (int q = 0; q < 3; q++) {
            TextView t = new TextView(this);
            t.setText((q + 1) + ". " + HrtfFit.QUESTIONS[q]);
            t.setTextSize(14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setPadding(0, dp(12), 0, dp(2));
            l.addView(t);
            RadioGroup g = new RadioGroup(this);
            g.setOrientation(RadioGroup.VERTICAL);
            for (int a = 0; a < 3; a++) {
                RadioButton rb = new RadioButton(this);
                rb.setId(1000 + q * 10 + a);
                rb.setText(HrtfFit.OPTIONS[q][a]);
                rb.setButtonTintList(android.content.res.ColorStateList.valueOf(UiTheme.current.accentA));
                g.addView(rb);
            }
            final int qq = q;
            g.setOnCheckedChangeListener((grp, id) -> {
                answers[qq] = (id % 10);
                readback.run();
                playFit(answers[0], answers[1], answers[2]);   // hear the answer you just chose
            });
            int checked = 1000 + q * 10 + answers[q];
            if (g.findViewById(checked) != null) g.check(checked);
            l.addView(g);
        }
        readback.run();
        l.addView(now);
        TextView scope = new TextView(this);
        scope.setTextSize(13);
        scope.setText("Scope: stereo binaural receives elevation, width and trim; the stereo fold receives width and bed-level trim. "
                + "Elevation and direct 5.1/7.1 input do not use this fit. Dynamics may normalize overall level.");
        l.addView(scope);
        panelButton(l, "\u25b8 Hear this fit (two soft bursts, headphones)", v -> playFit(answers[0], answers[1], answers[2]));
        new AlertDialog.Builder(this)
                .setTitle("HRTF fit by ear")
                .setView(scrolled(l))
                .setPositiveButton("Save", (d, w) -> {
                    prefs.setHrtfFit(HrtfFit.encode(HrtfFit.choose(answers[0], answers[1], answers[2])));
                    applyEngineSettings();
                    toast("HRTF fit saved: " + HrtfFit.describe(fitPreset()));
                })
                .setNeutralButton("Neutral", (d, w) -> { prefs.setHrtfFit(""); applyEngineSettings(); })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Renders the profile the listener is choosing between and plays it, dry, on the current output. */
    private void playFit(int q1, int q2, int q3) {
        playStereo(HrtfFit.preview(HrtfFit.choose(q1, q2, q3), 48000), 48000);
    }

    /** One-shot stereo playback for a short cue. Never touches the player's AudioTrack or its session. */
    private void playStereo(float[] stereo, int sampleRate) {
        try {
            int frames = stereo.length / 2;
            android.media.AudioTrack t = new android.media.AudioTrack.Builder()
                    .setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new android.media.AudioFormat.Builder()
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(frames * 8)
                    .build();
            t.setVolume(in.roomstage.player.dsp.Audition.VOLUME);
            t.write(stereo, 0, stereo.length, android.media.AudioTrack.WRITE_BLOCKING);
            t.play();
            ui.postDelayed(t::release, (long) (frames * 1000L / sampleRate) + 300L);
        } catch (Throwable ignored) {
            // a phone without a usable output at this moment must not crash the settings screen
        }
    }

    /** A1-6: one line that says exactly what the six speakers are set to, or that nothing is set. */
    private String avrSummary() {
        AvrCalibration a = new AvrCalibration();
        a.load(prefs.avr());
        if (a.neutral()) return "Neutral \u00b7 0.0 dB at 0.00 m on all six (bit-identical to no calibration)";
        StringBuilder sb = new StringBuilder();
        for (int c = 0; c < 6; c++) {
            if (a.trimDb[c] == 0f && a.metres[c] == 0f) continue;
            if (sb.length() > 0) sb.append(" \u00b7 ");
            sb.append(AvrCalibration.NAMES[c]).append(String.format(Locale.US, " %+.1f dB", a.trimDb[c]));
            int d = a.delaySamples(c, 48000);
            if (d > 0) sb.append(String.format(Locale.US, " %.1f m / %d smp", a.metres[c], d));
        }
        return sb.toString();
    }

    private String guardLine() {
        RoomStageAudioProcessor pr = processor;
        if (prefs.whisperLift() == 0) return "";
        if (pr == null || pr.noiseFloorDb <= -119f) return " \u00b7 guard: measuring the noise floor";
        return " \u00b7 " + in.roomstage.player.dsp.WhisperGuard.line(
                in.roomstage.player.dsp.WhisperLift.maxDb(prefs.whisperLift()), pr.noiseFloorDb);
    }

    /** A1-6: the six speakers, their trim and their measured distance, saved as one line. */
    private void avrDialog(final TextView summary) {
        final AvrCalibration draft = new AvrCalibration();
        draft.load(prefs.avr());
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(18), dp(6), dp(18), dp(6));
        for (int c = 0; c < 6; c++) {
            final int ch = c;
            final TextView head = new TextView(this);
            head.setTextSize(13);
            head.setTypeface(Typeface.DEFAULT_BOLD);
            head.setPadding(0, dp(12), 0, dp(2));
            l.addView(head);
            final Runnable show = () -> head.setText(String.format(Locale.US, "%s \u00b7 %+.1f dB \u00b7 %.1f m \u00b7 %d samples late",
                    AvrCalibration.NAMES[ch], draft.trimDb[ch], draft.metres[ch], draft.delaySamples(ch, 48000)));
            SeekBar dist = new SeekBar(this);
            dist.setMax(120);                                   // 0.0 .. 12.0 m in 0.1 m steps
            dist.setProgress(Math.round(draft.metres[ch] * 10));
            dist.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { draft.setMetres(ch, p / 10f); show.run(); }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });
            l.addView(dist);
            SeekBar trim = new SeekBar(this);
            trim.setMax(36);                                    // -12 .. +6 dB in 0.5 dB steps
            trim.setProgress(Math.round((draft.trimDb[ch] + 12f) * 2));
            trim.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { draft.setTrim(ch, p / 2f - 12f); show.run(); }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });
            l.addView(trim);
            show.run();
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        new AlertDialog.Builder(this)
                .setTitle("Speaker layout")
                .setView(sv)
                .setPositiveButton("Save", (d, w) -> {
                    prefs.setAvr(draft.serialize());
                    applyRoomPrefs();
                    if (summary != null) summary.setText(avrSummary());
                    toast("Speaker layout saved: " + avrSummary());
                })
                .setNeutralButton("Walk", (d, w) -> walkSpeakers(draft))
                .setNegativeButton("Neutral", (d, w) -> {
                    prefs.setAvr("");
                    applyRoomPrefs();
                    if (summary != null) summary.setText(avrSummary());
                })
                .show();
    }

    /**
     * A1-6: one pink burst per speaker in channel order, through the layout that is set, so a person can hear which
     * speaker is which and how far away it is. 5.1 at 48 kHz; the schedule is {@link AvrCalibration#litChannel}.
     */
    private void walkSpeakers(AvrCalibration a) {
        final int sr = 48000;
        final double slot = AvrCalibration.WALK_ON_S + AvrCalibration.WALK_GAP_S;
        int total = (int) Math.round(sr * 6 * slot);
        float[] buf = new float[total * 6];
        // 0.12.0: the same pleasant, band-limited, -16 dBFS burst as the fit cue -- one per speaker.
        float[] burst = in.roomstage.player.dsp.Audition.burst(sr, in.roomstage.player.dsp.Audition.WALK_MS, 0xB0DE7L);
        int slotLen = (int) Math.round(slot * sr);
        for (int n = 0; n < total; n++) {
            double t = n / (double) sr;
            int lit = AvrCalibration.litChannel(t, true);
            if (lit < 0) continue;
            int within = n % slotLen;
            if (within >= burst.length) continue;
            buf[n * 6 + lit] = burst[within];
        }
        a.apply(buf, total);                                    // hear your own trims, not the defaults
        playSurround(buf, sr);
    }

    /** Six discrete channels out, for the speaker walk. */
    private void playSurround(float[] bed, int sampleRate) {
        try {
            int frames = bed.length / 6;
            android.media.AudioTrack t = new android.media.AudioTrack.Builder()
                    .setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new android.media.AudioFormat.Builder()
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_5POINT1).build())
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(frames * 24)
                    .build();
            t.setVolume(in.roomstage.player.dsp.Audition.VOLUME);
            t.write(bed, 0, bed.length, android.media.AudioTrack.WRITE_BLOCKING);
            t.play();
            ui.postDelayed(t::release, (long) (frames * 1000L / sampleRate) + 300L);
        } catch (Throwable ignored) {
        }
    }


    /** Live-adjust dialog: no background dim, docked to the side/bottom so the picture stays visible while adjusting. */
    /**
     * 0.13.1: a dialog's content, made scrollable. Eight dialogs used to hand their LinearLayout straight to
     * {@code setView}, so anything longer than the dialog — the ear fit's third question, the effect tuning sliders —
     * was simply cut off with no way to reach it. The owner found it on "HRTF fit by ear", where question 3 and the
     * preview button were unreachable. A dialog that cannot show its own content is a fake dialog.
     */
    private View scrolled(View content) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private AlertDialog showLive(String title, View content) {
        ScrollView sv = new ScrollView(this);
        sv.addView(content);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(title).setView(sv).setPositiveButton("Done", null).create();
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().setDimAmount(0f);
            boolean landscape = getResources().getDisplayMetrics().widthPixels > getResources().getDisplayMetrics().heightPixels;
            WindowManager.LayoutParams lp = d.getWindow().getAttributes();
            lp.gravity = landscape ? (Gravity.END | Gravity.CENTER_VERTICAL) : Gravity.BOTTOM;
            lp.width = landscape ? Math.min(dp(420), getResources().getDisplayMetrics().widthPixels / 2) : ViewGroup.LayoutParams.MATCH_PARENT;
            if (!landscape) lp.height = getResources().getDisplayMetrics().heightPixels / 2;
            d.getWindow().setAttributes(lp);
        }
        return d;
    }

    private interface FloatSink { void set(float v); }

    /** Labelled slider over [min, max] in steps; label shows the value via fmt. */
    private SeekBar slider(LinearLayout parent, String label, String fmt, float min, float max, float step, float value, FloatSink sink) {
        TextView t = new TextView(this);
        t.setPadding(0, dp(10), 0, 0);
        parent.addView(t);
        SeekBar sb = new SeekBar(this);
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(UiTheme.current.accentA)); // 0.4.6 theme
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(UiTheme.lighten(UiTheme.current.accentA, .2f)));
        int steps = Math.round((max - min) / step);
        sb.setMax(steps);
        sb.setProgress(Math.round((Math.max(min, Math.min(max, value)) - min) / step));
        t.setText(label + ": " + String.format(Locale.US, fmt, value));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                float v = min + p * step;
                t.setText(label + ": " + String.format(Locale.US, fmt, v));
                if (u) sink.set(v);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        // 0.2.4: one-step − / + buttons for exact values (mpv-style fine adjustment)
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button minus = new Button(this), plus = new Button(this);
        minus.setText("−");
        plus.setText("+");
        for (Button b : new Button[]{minus, plus}) {
            final int dir = b == minus ? -1 : 1;
            b.setOnClickListener(v -> {
                if (!sb.isEnabled()) return;
                int np = Math.max(0, Math.min(sb.getMax(), sb.getProgress() + dir));
                if (np == sb.getProgress()) return;
                sb.setProgress(np);
                sink.set(min + np * step);
            });
        }
        row.addView(minus, new LinearLayout.LayoutParams(dp(44), dp(40)));
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(plus, new LinearLayout.LayoutParams(dp(44), dp(40)));
        parent.addView(row);
        return sb;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), dp(8), dp(20), dp(8));
        return l;
    }

    /** 0.4.0: section title in settings dialogs (accent colour, small caps style). */
    private TextView section(LinearLayout parent, String text, boolean gapAbove) {
        TextView t = new TextView(this);
        t.setText(text.toUpperCase(Locale.ROOT));
        t.setTextSize(12);
        t.setLetterSpacing(.08f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(UiTheme.current.title);
        t.setPadding(0, dp(gapAbove ? 18 : 4), 0, dp(2));
        parent.addView(t);
        return t;
    }

    /** 0.4.0: short explanation under settings (smaller, dimmed). */
    private TextView hint(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12.5f);
        t.setAlpha(.72f);
        t.setLineSpacing(dp(1), 1f);
        t.setPadding(0, dp(4), 0, dp(6));
        parent.addView(t);
        return t;
    }

    private void aspectDialog() {
        LinearLayout l = column();
        CheckBox perFile = new CheckBox(this);
        perFile.setText("This video only");
        perFile.setChecked(geoPerFile);
        perFile.setEnabled(current != null);
        l.addView(perFile);
        RadioGroup g = new RadioGroup(this);
        for (int idx : Prefs.ASPECT_ORDER) {
            RadioButton rb = new RadioButton(this);
            rb.setText(Prefs.ASPECT_NAMES[idx]);
            rb.setId(1000 + idx);
            g.addView(rb);
        }
        g.check(1000 + geo.aspect);
        g.setOnCheckedChangeListener((gr, id) -> { geo.aspect = id - 1000; saveGeo(); videoBox.requestLayout(); });
        l.addView(g);
        LinearLayout ratio = new LinearLayout(this);
        ratio.setGravity(Gravity.CENTER_VERTICAL);
        TextView rl = new TextView(this);
        rl.setText("Ratio  ");
        ratio.addView(rl);
        EditText ew = new EditText(this), eh = new EditText(this);
        for (EditText e : new EditText[]{ew, eh}) { e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL); e.setEms(4); }
        ew.setText(trim(geo.customW));
        eh.setText(trim(geo.customH));
        ratio.addView(ew);
        TextView colon = new TextView(this);
        colon.setText(" : ");
        ratio.addView(colon);
        ratio.addView(eh);
        Button apply = new Button(this);
        apply.setText("Apply");
        apply.setAllCaps(false);
        apply.setOnClickListener(v -> {
            try {
                float w = Float.parseFloat(ew.getText().toString()), h = Float.parseFloat(eh.getText().toString());
                if (!(w > 0 && h > 0 && w / h > .1f && w / h < 10f)) throw new NumberFormatException();
                geo.customW = w;
                geo.customH = h;
                geo.aspect = Prefs.ASPECT_CUSTOM;
                saveGeo();
                g.check(1000 + Prefs.ASPECT_CUSTOM);
                videoBox.requestLayout();
            } catch (NumberFormatException e) {
                Toast.makeText(this, "Enter a ratio like 2.35 : 1 or 21 : 9", Toast.LENGTH_SHORT).show();
            }
        });
        ratio.addView(apply);
        l.addView(ratio);
        CheckBox link = new CheckBox(this);
        link.setText("Link width and height");
        link.setChecked(Math.abs(geo.sx - geo.sy) < 1e-4f);
        l.addView(link);
        final SeekBar[] sbs = new SeekBar[2];
        sbs[0] = slider(l, "Width", "%.0f %%", 25, 300, 1, geo.sx * 100, v -> {
            if (link.isChecked()) { geo.sy = Math.max(.25f, Math.min(3f, geo.sy * (v / 100f) / geo.sx)); sbs[1].setProgress(Math.round(geo.sy * 100 - 25)); }
            geo.sx = v / 100f;
            saveGeo();
            videoBox.requestLayout();
        });
        sbs[1] = slider(l, "Height", "%.0f %%", 25, 300, 1, geo.sy * 100, v -> {
            if (link.isChecked()) { geo.sx = Math.max(.25f, Math.min(3f, geo.sx * (v / 100f) / geo.sy)); sbs[0].setProgress(Math.round(geo.sx * 100 - 25)); }
            geo.sy = v / 100f;
            saveGeo();
            videoBox.requestLayout();
        });
        SeekBar px = slider(l, "Move horizontally", "%+.0f %%", -50, 50, 1, geo.px * 100, v -> { geo.px = v / 100f; saveGeo(); videoBox.requestLayout(); });
        SeekBar py = slider(l, "Move vertically", "%+.0f %%", -50, 50, 1, geo.py * 100, v -> { geo.py = v / 100f; saveGeo(); videoBox.requestLayout(); });
        Button reset = new Button(this);
        reset.setText("Reset");
        reset.setAllCaps(false);
        reset.setOnClickListener(v -> { // 0.4.0: back to Fit, 100 %, centred
            geo.aspect = Prefs.ASPECT_FIT;
            geo.sx = geo.sy = 1f;
            geo.px = geo.py = 0f;
            geoBeforeCrop = null;
            saveGeo();
            g.check(1000 + Prefs.ASPECT_FIT);
            link.setChecked(true);
            sbs[0].setProgress(75); sbs[1].setProgress(75); px.setProgress(50); py.setProgress(50);
            videoBox.requestLayout();
        });
        l.addView(reset);
        perFile.setOnCheckedChangeListener((b, on) -> {
            if (current == null) return;
            geoPerFile = on;
            if (on) { saveGeo(); Toast.makeText(this, "This video now keeps its own aspect/zoom", Toast.LENGTH_SHORT).show(); }
            else {
                prefs.clearFileGeometry(currentKey);
                geo = prefs.geometry(null);
                videoBox.requestLayout();
                Toast.makeText(this, "Back to the global default", Toast.LENGTH_SHORT).show();
            }
            // refresh the controls to the now-active setting
            g.check(1000 + geo.aspect);
            sbs[0].setProgress(Math.round(geo.sx * 100 - 25)); sbs[1].setProgress(Math.round(geo.sy * 100 - 25));
            px.setProgress(Math.round(geo.px * 100 + 50)); py.setProgress(Math.round(geo.py * 100 + 50));
        });
        TextView note = new TextView(this);
        note.setText("Original size: one video pixel per screen pixel. Pinch to zoom: turn it on in Gestures.");
        note.setTextSize(12.5f);
        note.setAlpha(.72f);
        note.setPadding(0, dp(8), 0, 0);
        l.addView(note);
        showLive("Aspect & zoom", l);
    }

    private static String trim(float v) {
        return v == Math.round(v) ? String.valueOf(Math.round(v)) : String.format(Locale.US, "%.3f", v).replaceAll("0+$", "");
    }

    private void subtitleDialog() {
        LinearLayout l = column();
        slider(l, "Size", "%.0f %%", 30, 300, 5, prefs.subtitleScale() * 100, v -> { subs.scale = v / 100f; prefs.subtitleScale(subs.scale); subs.invalidate(); });
        final SeekBar pos = slider(l, "Height above bottom", "%.0f %%", 0, 100, 1, prefs.subtitleMargin() * 100, v -> { subs.margin = v / 100f; prefs.subtitleMargin(subs.margin); subs.invalidate(); });
        CheckBox screen = new CheckBox(this);
        screen.setText("Measure from the whole screen (lets subtitles sit in the black bars)");
        screen.setChecked(prefs.subtitleScreenRef());
        screen.setOnCheckedChangeListener((b, v) -> { prefs.put("subScreenRef", v); subs.screenRef = v; subs.invalidate(); });
        l.addView(screen);
        slider(l, "Background box opacity (text subtitles)", "%.0f %%", 0, 100, 5, prefs.subtitleBgAlpha() * 100, v -> { subs.bgAlpha = v / 100f; prefs.put("subBgAlpha", subs.bgAlpha); subs.invalidate(); });
        CheckBox fl = new CheckBox(this);
        fl.setText("Show subtitles over other apps during background playback (needs \"Display over other apps\", asked once)");
        fl.setChecked(prefs.subtitleFloat() && Settings.canDrawOverlays(this));
        fl.setOnCheckedChangeListener((b, v) -> {
            prefs.put("subFloat", v);
            if (v && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow \"Display over other apps\" for Phoenix Player, then come back.", Toast.LENGTH_LONG).show();
                try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); } catch (Exception ignored) { }
            }
        });
        l.addView(fl);
        subtitleStyleSection(l);
        // 0.2.8: full ASS/SSA
        choice(l, "ASS/SSA subtitles", new String[]{"Full ASS styling", "Simple text"}, prefs.assFull() ? 0 : 1, w -> {
            prefs.put("assFull", w == 0);
            if (player != null) rebuildKeepingPosition();
        });
        slider(l, "ASS text size (full styling)", "%.0f %%", 50, 200, 5, prefs.assScale() * 100, v -> {
            prefs.put("assScale", v / 100f);
            if (assView != null) assView.setScale(v / 100f);
        });
        TextView assNote = new TextView(this);
        assNote.setText("Full styling draws ASS/SSA exactly as authored (MKV fonts, signs, karaoke). Simple text uses the style above."
            + (in.roomstage.player.subs.Ass.available() ? "" : "\nlibass could not be loaded on this phone: Simple text is used."));
        assNote.setPadding(0, dp(4), 0, dp(4));
        l.addView(assNote);
        Button reset = new Button(this);
        reset.setText("Reset position (6 %)");
        reset.setAllCaps(false);
        reset.setOnClickListener(v -> { subs.margin = Prefs.SUB_DEFAULT_MARGIN; prefs.subtitleMargin(subs.margin); pos.setProgress(6); subs.invalidate(); });
        l.addView(reset);
        TextView note = new TextView(this);
        note.setText("Height: 0 % = bottom edge, 100 % = top edge.");
        note.setPadding(0, dp(8), 0, 0);
        l.addView(note);
        showLive("Subtitles", l);
    }

    // ------------------------------------------------------------------ picture (0.2.2)
    private void pictureDialog() {
        LinearLayout l = column();
        // 0.13.0 #1: the release's own switch, at the top of the panel where it can be found and turned off.
        section(l, "Aspect breathing", false);
        sw(l, "Grow into the black bars", prefs.aspectBreathing(), (b, v) -> {
            prefs.setAspectBreathing(v);
            if (!v) { stopBreathing(null); }
            ui.removeCallbacks(breathTick);
            ui.post(breathTick);
        });
        sw(l, "Ease the change (0.4 s)", prefs.breathEase(), (b, v) -> prefs.put("breathEase", v));
        section(l, "Motion study", false);
        sw(l, "Hold a paused picture for eight poses", prefs.chrono(), (b, v) -> prefs.setChrono(v));
        hint(l, "Pause, then press and hold on the picture. The last second of film is taken out of the file itself, one "
            + "frame every 150 ms, and painted into a single picture: the newest pose sharp, each older one fainter. "
            + "Hold again to put the film back. Nothing is recorded while you watch, so it costs nothing until used.");
        hint(l, "When a film carries its own black bars \u2014 a 2.39:1 picture in a 16:9 frame \u2014 the picture grows to fill "
            + "the screen, and shrinks back when the film changes shape. Nothing is stretched and nothing is cut off: "
            + "only the bars are used. It stands down by itself when you set the picture by hand (a preset, a zoom or a pan).");

        // ---- Dolby Vision (0.4.0: two switches; the letterbox fix is always on, profile 8 "plain HDR10" became the HDR10 switch)
        section(l, "Dolby Vision", false);
        // 0.4.52 (prompt parts 1 and 2): two switches, and only the ones that can change something for the video on
        // screen are live. The per-video "HDR10 base layer" switch, its paragraph, the Dolby Vision sharpening block and
        // the HDR-mode request switch are gone: the picture falls back to HDR10 by itself and says so in one word.
        boolean dvThisFile = videoFormat != null && DvCompat.profileOf(videoFormat) >= 0;
        int dvProf = dvThisFile ? DvCompat.profileOf(videoFormat) : -1;
        boolean p7Applies = videoFormat == null || dvProf == 7;                       // 7 -> 8.1 only ever touches profile 7
        boolean hdr10Applies = videoFormat == null || (dvThisFile && !DvCompat.deviceSupports(dvProf));
        Switch p7 = sw(l, "Dolby Vision 7 \u2192 8.1", prefs.dv81(), (b, v) -> { // 0.3.0
            prefs.put("dv81", v);
            DvCompat.convert81 = v;
            if (player != null) rebuildKeepingPosition();
        }, this::dvInfoDialog);
        Switch h10 = sw(l, "Unsupported Dolby Vision \u2192 HDR10", prefs.dvHdr10(), (b, v) -> { // 0.4.0
            prefs.put("dvHdr10", v);
            DvCompat.enabled = v;
            if (v && current != null && current.equals(dvFailTold)) dvFallbackUri = current; // this video failed: HDR10 now
            if (!v && current != null && current.equals(dvFallbackUri)) dvFallbackUri = null;
            if (player != null) rebuildKeepingPosition();
        }, this::dvInfoDialog);
        // 0.4.53: the switches are live again. 0.4.52 greyed out the ones that could not change anything for the video on
        // screen; on the owner's tablet that left both of them dead and unreachable, and a switch you cannot touch is worse
        // than one that does nothing. They stay enabled, they keep their long press, and the line below says what applies.
        if (!p7Applies || !hdr10Applies)
            Logx.note("Dolby Vision switches: 7->8.1 " + (p7Applies ? "applies" : "does not apply") + ", unsupported->HDR10 "
                + (hdr10Applies ? "applies" : "does not apply") + " to this video");
        hint(l, !dvThisFile ? "Dolby Vision: this video is not Dolby Vision."
            : DvCompat.deviceSupports(dvProf) ? "Dolby Vision: this phone can decode this profile; it plays in Dolby Vision."
            : "Dolby Vision: this phone cannot decode this profile; it plays in HDR10 by itself.");
        // ---- contours
        section(l, "Enhanced contours", true);
        final TextView status = new TextView(this);
        status.setTypeface(Typeface.MONOSPACE);
        status.setTextSize(11);
        status.setAlpha(.8f);
        sw(l, "Enhanced contours", prefs.contours(), (b, v) -> {
            prefs.put("contours", v);
            if (v && current != null && current.equals(contourBlockedUri)) { contourBlockedUri = null; contourBlockedWhy = ""; }
            rebuildKeepingPosition(); // switches the video path; brief re-buffer
        });
        slider(l, "Strength", "%.0f %%", 0, 100, 5, prefs.contourStrength() * 100, v -> {
            prefs.put("contourStrength", v / 100f);
            if (vgl != null) { vgl.strength = v / 100f; vgl.redraw(); }
        });
        CheckBox cmp = new CheckBox(this);
        cmp.setText("Compare: left before, right after");
        cmp.setOnCheckedChangeListener((b, v) -> { if (vgl != null) { vgl.compare = v; vgl.redraw(); } });
        l.addView(cmp);
        l.addView(status);
        hint(l, "Sharper outlines on brightness only; fine grain stays. One GPU pass per frame (a little battery). HDR stays HDR; "
            + "not used above 4K.");
        // 0.4.52 (prompt part 2): the GPU detail-pass block that used to sit here is gone — its switch, its paragraph and
        // its explanation. The plan in PicturePlan is untouched; there is simply no longer a switch that spends the
        // Dolby Vision signal.
        // ---- 0.2.7 picture processing
        section(l, "Processing", true);
        choice(l, "HDR \u2192 SDR tone mapping", new String[]{"Off", "Auto", "Always"}, prefs.toneMap(), w -> {
            prefs.putInt("toneMap", w);
            if (player != null) rebuildKeepingPosition(); // the request goes to the decoder when it starts
        });
        final int[] deintIds = {PicturePlan.DEINT_OFF, PicturePlan.DEINT_SW, PicturePlan.DEINT_AUTO};
        int deintSel = prefs.deinterlace() == PicturePlan.DEINT_OFF ? 0 : prefs.deinterlace() == PicturePlan.DEINT_SW ? 1 : 2;
        choice(l, "Deinterlace (1080i / 576i)", new String[]{"Off", "Software decoder", "All (GPU too)"}, deintSel, w -> {
            prefs.putInt("deint", deintIds[w]);
            if (player != null) rebuildKeepingPosition();
        });
        sw(l, "Sharp scaling (Spline36)", prefs.spline36(), (b, v) -> { // 0.4.0: live, no re-buffer
            prefs.put("spline36", v);
            if (vgl != null) { vgl.splineOn = v; vgl.redraw(); }
            status.postDelayed(() -> status.setText(contourStatus()), 300);
        });
        final Switch[] thisVideo = {null}; // 0.3.0: "This video" needs the software decoder switch on (as in 0.2.8) -> shown greyed out when off
        sw(l, "Software decoder for VC-1 / MPEG-2", prefs.swVideo(), (b, v) -> {
            prefs.put("swVideo", v);
            if (thisVideo[0] != null) thisVideo[0].setEnabled(v);
            if (player != null) rebuildKeepingPosition();
        }, this::codecDialog);
        boolean hwAv1 = PlayerRenderersFactory.hasHardwareAv1();
        boolean phoneAv1 = PlayerRenderersFactory.phoneHasGoodAv1(); // 0.4.1
        // 0.13.1: how many cores the app's dav1d may use. Eight is not always the fastest choice on a big.LITTLE phone:
        // work handed to the four small cores finishes late, and the frame threads wait for it.
        int th = prefs.av1Threads();
        choice(l, "AV1 decode threads", new String[]{"Auto", "2", "4", "6", "8"},
            th == 2 ? 1 : th == 4 ? 2 : th == 6 ? 3 : th == 8 ? 4 : 0, pick -> {
                int n = pick == 1 ? 2 : pick == 2 ? 4 : pick == 3 ? 6 : pick == 4 ? 8 : 0;
                prefs.setAv1Threads(n);
                in.roomstage.player.video.FfVideo.av1Threads = n;
                in.roomstage.player.video.FfVideo.userAv1 = n != 0; // 0.13.2: a number means "the app's dav1d takes this film now"
                if (player != null) rebuildKeepingPosition();
                av1ChoiceFeedback(n != 0, n);
            });
        sw(l, "AV1: app's dav1d decoder" + (phoneAv1 ? " (phone has its own)" : ""), prefs.av1Dav1d(), (b, v) -> { // 0.3.0
            prefs.put("av1Dav1d", v);
            in.roomstage.player.video.FfVideo.av1 = v;
            in.roomstage.player.video.FfVideo.userAv1 = v; // 0.13.2: switching it on means it plays this film now; off hands the film back
            if (player != null) rebuildKeepingPosition();
            av1ChoiceFeedback(v, 0);
        }, this::codecDialog);
        final String curKey = current == null ? null : current.toString();
        thisVideo[0] = sw(l, "This video: software decoder", curKey != null && swForced.contains(curKey), (b, v) -> {
            if (curKey == null) return;
            if (v) swForced.add(curKey); else swForced.remove(curKey);
            if (player != null) rebuildKeepingPosition();
        }, this::codecDialog);
        thisVideo[0].setEnabled(prefs.swVideo());
        hint(l, "Tone mapping \u2014 Auto: only when this screen can't show the video's HDR (this screen: "
            + (screenPq ? "HDR10" : "no HDR10") + ", " + (screenHlg ? "HLG" : "no HLG") + "). Always: HDR shown as SDR. Never for Dolby Vision.\n"
            + "Deinterlace \u2014 interlaced video at full motion. Software decoder: video the app decodes; All: hardware-decoded video too.\n"
            + (Build.VERSION.SDK_INT >= 34 ? "HDR mode \u2014 asks the screen for HDR brightness while an HDR video plays (some phones "
                + "only switch when asked). Turn off if HDR looks too dark or too bright.\n" : "")
            + "Sharp scaling \u2014 crisper enlarging (Spline36) when contours, tone mapping or GPU deinterlace is on. Two more GPU passes.\n"
            + "Software decoder \u2014 only when the phone can't decode the video. Uses the CPU (more battery).\n"
            + "AV1 \u2014 the phone's own AV1 decoder always goes first (smoother timing, full 10-bit HDR); the app's dav1d only "
            + "plays AV1 on phones without one" + (phoneAv1 ? " (this phone has one: " + (hwAv1 ? "hardware" : "system dav1d") + ")."
            + " To see the app's dav1d on this film right now: pick a thread count below, or toggle the AV1 switch \u2014 the film restarts"
            + " in place on the chosen decoder and Details shows it; Auto hands it back." : "."));
        status.setText(contourStatus());
        AlertDialog d = showLive("Picture", l);
        d.setOnDismissListener(x -> { if (vgl != null && vgl.compare) { vgl.compare = false; vgl.redraw(); } });
    }

    private String contourStatus() {
        String sw = swDecoderLine();
        if (vgl != null) return vgl.status() + (sw.isEmpty() ? "" : "\n" + sw); // 0.4.53: no Dolby Vision detail-pass sentence
        if (current != null && current.equals(glFailedUri)) return "Enhanced contours: not possible for this video" + (sw.isEmpty() ? "" : "\n" + sw);
        if (!sw.isEmpty()) return (prefs.contours() ? "Enhanced contours: on" : "Enhanced contours: off") + "\n" + sw;
        if (prefs.contours() && current != null && current.equals(contourBlockedUri)) return "Enhanced contours: paused for this video (" + contourBlockedWhy + ")";
        if (isDolbyVisionVideo() && prefs.contours())
            return "Enhanced contours: paused for this video (Dolby Vision video) \u00b7 Dolby Vision goes straight from the "
                + "decoder to the screen, so no sharpening stage can touch it";
        return prefs.contours() ? "Enhanced contours: on (starts with the next video frame)" : "Enhanced contours: off";
    }


    private boolean isDolbyVisionVideo() {
        Format f = videoFormat;
        return f != null && MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType);
    }

    /** 0.2.7: the app's own FFmpeg video decoder, when it is the active one: codec, deinterlacing, speed. */
    private String swDecoderLine() {
        in.roomstage.player.video.FfVideoDecoder d = in.roomstage.player.video.FfVideo.active;
        if (d == null || videoDecoder == null || !videoDecoder.startsWith("ffmpeg-")) return "";
        float ms = d.msPerInput();
        float fps = videoFormat != null && videoFormat.frameRate > 0 ? videoFormat.frameRate : VideoProbe.current.fpsEstimate > 0 ? VideoProbe.current.fpsEstimate : 25f;
        String pf = d.pictureFormat(), ds = d.dropStats(); // 0.4.3
        return String.format(Locale.US, "Software decoder: FFmpeg %s%s · %.1f ms per frame%s · %d pictures%s%s", in.roomstage.player.video.FfVideo.label(d.codec),
            d.deinterlace ? (d.interlacedSeen ? " + bwdif (interlaced: one picture per field)" : " (progressive)") : "",
            ms, ms > 0 ? String.format(Locale.US, " = %.1f\u00d7 real time at %.3f fps", 1000f / ms / fps, fps) : "", d.framesOut,
            pf.isEmpty() ? "" : "\n  Decoded picture: " + pf, (ds.isEmpty() ? "" : "\n  Timing: " + ds)
                + (d.timesReordered() ? "\n  Frame times: the file stores them in decode order \u2192 re-sorted for display" : "")); // 0.4.4
    }

    private void speedDialog() {
        LinearLayout l = column();
        final SeekBar[] sb = new SeekBar[1];
        sb[0] = slider(l, "Speed", "%.2f×", .25f, 4f, .05f, speed, v -> setSpeed(v));
        LinearLayout r = new LinearLayout(this);
        for (float f : new float[]{.5f, .75f, 1f, 1.25f, 1.5f, 2f}) {
            Button b = new Button(this);
            b.setText(trim(f) + "×");
            b.setAllCaps(false);
            b.setOnClickListener(v -> { setSpeed(f); sb[0].setProgress(Math.round((f - .25f) / .05f)); });
            r.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        l.addView(r);
        TextView n = new TextView(this);
        n.setText("0.25× – 4×, pitch kept (Media3 Sonic). Kept for the next videos until the app is closed; not saved.");
        n.setPadding(0, dp(8), 0, 0);
        l.addView(n);
        showLive("Speed", l);
    }

    private void setSpeed(float v) {
        speed = Math.max(.25f, Math.min(4f, Math.round(v * 100) / 100f));
        if (player != null) player.setPlaybackParameters(new PlaybackParameters(speed));
    }

    // ------------------------------------------------------------------ 0.4.6 notices: one small chip instead of large repeated toasts
    private TextView noticeChip;
    private long noticeAt;
    private int noticeCount;
    private final Runnable hideNotice = () -> { if (noticeChip != null) noticeChip.animate().alpha(0f).setDuration(250).withEndAction(() -> noticeChip.setVisibility(View.GONE)).start(); };

    /** Small, quiet notice under the top row; repeats within 20 s are merged into one line with a count. */
    private void showNotice(String msg) {
        if (root == null) return;
        if (noticeChip == null) {
            noticeChip = new TextView(this);
            noticeChip.setTextSize(12.5f);
            noticeChip.setSingleLine(true);
            noticeChip.setEllipsize(android.text.TextUtils.TruncateAt.END);
            noticeChip.setPadding(dp(14), dp(6), dp(14), dp(6));
            noticeChip.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.7f));
            noticeChip.setOnClickListener(v -> showDetails());
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            root.addView(noticeChip, lp);
        }
        long now = SystemClock.elapsedRealtime();
        noticeCount = now - noticeAt < 20_000 ? noticeCount + 1 : 1;
        noticeAt = now;
        UiTheme t = UiTheme.current;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(UiTheme.withAlpha(UiTheme.darken(t.panelB, .3f), 0xD8));
        bg.setCornerRadius(dp(999));
        bg.setStroke(Math.max(1, dp(1)), UiTheme.withAlpha(t.rim, 0x40));
        noticeChip.setBackground(bg);
        noticeChip.setTextColor(UiTheme.withAlpha(t.text, 0xE8));
        noticeChip.setText(msg + (noticeCount > 1 ? "  (" + noticeCount + "\u00d7)" : ""));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) noticeChip.getLayoutParams();
        lp.topMargin = (controls != null ? controls.getPaddingTop() : dp(12)) + dp(46 + 10);
        noticeChip.setLayoutParams(lp);
        noticeChip.setAlpha(0f);
        noticeChip.setVisibility(View.VISIBLE);
        noticeChip.bringToFront();
        noticeChip.animate().alpha(1f).setDuration(180).start();
        ui.removeCallbacks(hideNotice);
        ui.postDelayed(hideNotice, 3500);
    }

    // ------------------------------------------------------------------ 0.4.6 interface colours
    /** Applies a theme to the live interface and remembers it. */
    private void applyTheme(UiTheme t) {
        UiTheme.current = t;
        prefs.putStr("uiTheme", t.encode());
        if (controls != null) GlassUi.restyle(controls);
        if (panel != null) panel.setBackground(GlassUi.panelBackground(this));
        if (unlockButton != null) { unlockButton.setBackground(GlassUi.touchable(this, false, false)); unlockButton.setTextColor(t.text); }
        if (upNext != null) { upNext.setBackground(GlassUi.touchable(this, false, false)); GlassUi.restyle(upNext); upNextText.setTextColor(t.text); }
        if (info != null) { info.setTextColor(t.text); infoPlace = -1; placeInfo(); }
        updateAbUi();
    }

    private void themeDialog() {
        LinearLayout l = column();
        final List<Runnable> refresh = new ArrayList<>();
        // live preview
        LinearLayout prev = new LinearLayout(this);
        prev.setGravity(Gravity.CENTER_VERTICAL);
        prev.setPadding(dp(10), dp(10), dp(10), dp(10));
        TextView pPill = GlassUi.pill(this, "Preview", null);
        prev.addView(pPill, new LinearLayout.LayoutParams(-2, dp(40)));
        ImageView pIcon = GlassUi.circle(this, GlassIcons.EQUALIZER, 40, false, null);
        LinearLayout.LayoutParams pil = new LinearLayout.LayoutParams(dp(40), dp(40));
        pil.setMargins(dp(8), 0, dp(8), 0);
        prev.addView(pIcon, pil);
        ImageView pOn = GlassUi.circle(this, GlassIcons.REPEAT, 40, false, null);
        GlassUi.setActive(pOn, true);
        prev.addView(pOn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        GlassUi.SeekBar pSeek = new GlassUi.SeekBar(this);
        pSeek.setChapters(new float[]{0f, .3f, .55f, 1f});
        pSeek.setProgress(4200, 6500, 10000);
        LinearLayout.LayoutParams psl = new LinearLayout.LayoutParams(0, dp(34), 1);
        psl.setMargins(dp(10), 0, 0, 0);
        prev.addView(pSeek, psl);
        final View prevBox = prev;
        refresh.add(() -> {
            prevBox.setBackground(GlassUi.panelFill(this, dp(16), dp(16), 0)); // 0.4.7: ribbon panels too
            GlassUi.restyle(prevBox);
            GlassUi.setActive(pOn, true);
        });
        l.addView(prev);

        section(l, "Presets", true);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout presets = new LinearLayout(this);
        for (UiTheme pt : UiTheme.PRESETS) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(6), dp(4), dp(6), dp(4));
            View sw = new View(this);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{pt.accentA, pt.accentB, pt.panelB});
            g.setShape(GradientDrawable.OVAL);
            g.setStroke(dp(2), 0x80FFFFFF);
            sw.setBackground(g);
            cell.addView(sw, new LinearLayout.LayoutParams(dp(44), dp(44)));
            TextView n = new TextView(this);
            n.setText(pt.name);
            n.setTextSize(11);
            n.setGravity(Gravity.CENTER);
            n.setMaxWidth(dp(76));
            cell.addView(n);
            cell.setOnClickListener(v -> { applyTheme(pt.copy()); for (Runnable r : refresh) r.run(); });
            presets.addView(cell);
        }
        hs.addView(presets);
        l.addView(hs);

        section(l, "Colours", true);
        hint(l, "Tap a colour to change it. Buttons and the side panel use a gradient from the start to the end colour.");
        for (int i = 0; i < UiTheme.SLOT_NAMES.length; i++) {
            final int slot = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            View sw = new View(this);
            row.addView(sw, new LinearLayout.LayoutParams(dp(30), dp(30)));
            TextView name = new TextView(this);
            name.setText(UiTheme.SLOT_NAMES[i]);
            name.setPadding(dp(12), 0, 0, 0);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            TextView hex = new TextView(this);
            hex.setTypeface(Typeface.MONOSPACE);
            hex.setAlpha(.75f);
            row.addView(hex);
            Runnable upd = () -> {
                int c = UiTheme.current.slot(slot);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(c);
                g.setStroke(dp(1), 0x80FFFFFF);
                sw.setBackground(g);
                hex.setText(UiTheme.hex(c));
            };
            upd.run();
            refresh.add(upd);
            row.setOnClickListener(v -> colorPicker(UiTheme.SLOT_NAMES[slot], UiTheme.current.slot(slot), c -> {
                UiTheme t = UiTheme.current.copy();
                t.slot(slot, c);
                applyTheme(t);
                for (Runnable r : refresh) r.run();
            }));
            l.addView(row);
        }

        section(l, "Gradient", true);
        RadioGroup gg = new RadioGroup(this);
        for (int i = 0; i < UiTheme.GRADIENT_NAMES.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(UiTheme.GRADIENT_NAMES[i]);
            rb.setId(4700 + i);
            gg.addView(rb);
            if (i == UiTheme.GRADIENT_RIBBON) { // 0.4.7: only for themes that have colour stops (Aqua Frost / Aqua Deep and their edits)
                final RadioButton ribbonRb = rb;
                ribbonRb.setEnabled(UiTheme.current.stops != null);
                refresh.add(() -> ribbonRb.setEnabled(UiTheme.current.stops != null));
            }
        }
        gg.check(4700 + UiTheme.current.gradient);
        gg.setOnCheckedChangeListener((g, id) -> { UiTheme t = UiTheme.current.copy(); t.gradient = id - 4700; t.name = "Custom"; applyTheme(t); for (Runnable r : refresh) r.run(); });
        refresh.add(() -> { if (gg.getCheckedRadioButtonId() != 4700 + UiTheme.current.gradient) { gg.setOnCheckedChangeListener(null); gg.check(4700 + UiTheme.current.gradient);
            gg.setOnCheckedChangeListener((g, id) -> { UiTheme t = UiTheme.current.copy(); t.gradient = id - 4700; t.name = "Custom"; applyTheme(t); for (Runnable r : refresh) r.run(); }); } });
        l.addView(gg);

        section(l, "Transparency", true);
        final SeekBar[] al = new SeekBar[4];
        al[0] = slider(l, "Button glass", "%.0f %%", 15, 100, 1, UiTheme.current.glassAlpha * 100f / 255f, v -> themeAlpha(0, v, refresh));
        al[1] = slider(l, "Side panel", "%.0f %%", 40, 100, 1, UiTheme.current.panelAlpha * 100f / 255f, v -> themeAlpha(1, v, refresh));
        al[2] = slider(l, "Info overlay background", "%.0f %%", 0, 100, 1, UiTheme.current.infoAlpha * 100f / 255f, v -> themeAlpha(2, v, refresh));
        al[3] = slider(l, "Glass rim", "%.0f %%", 0, 100, 1, UiTheme.current.rimAlpha * 100f / 255f, v -> themeAlpha(3, v, refresh));
        refresh.add(() -> {
            al[0].setProgress(Math.round(UiTheme.current.glassAlpha * 100f / 255f) - 15);
            al[1].setProgress(Math.round(UiTheme.current.panelAlpha * 100f / 255f) - 40);
            al[2].setProgress(Math.round(UiTheme.current.infoAlpha * 100f / 255f));
            al[3].setProgress(Math.round(UiTheme.current.rimAlpha * 100f / 255f));
        });

        section(l, "Theme", true);
        LinearLayout br = new LinearLayout(this);
        Button reset = new Button(this);
        reset.setAllCaps(false);
        reset.setText("Reset to Phoenix");
        reset.setOnClickListener(v -> { applyTheme(UiTheme.reset()); for (Runnable r : refresh) r.run(); });
        br.addView(reset, new LinearLayout.LayoutParams(0, -2, 1));
        Button copy = new Button(this);
        copy.setAllCaps(false);
        copy.setText("Copy code");
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Phoenix theme", UiTheme.current.encode()));
            Toast.makeText(this, "Theme code copied", Toast.LENGTH_SHORT).show();
        });
        br.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        Button paste = new Button(this);
        paste.setAllCaps(false);
        paste.setText("Paste code");
        paste.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence cs = cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0 ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
            if (cs == null || !cs.toString().trim().startsWith("v1|")) { Toast.makeText(this, "No Phoenix theme code on the clipboard", Toast.LENGTH_SHORT).show(); return; }
            applyTheme(UiTheme.decode(cs.toString().trim()));
            for (Runnable r : refresh) r.run();
        });
        br.addView(paste, new LinearLayout.LayoutParams(0, -2, 1));
        l.addView(br);
        for (Runnable r : refresh) r.run();
        showLive("Interface colours", l);
    }

    private void themeAlpha(int which, float pct, List<Runnable> refresh) {
        UiTheme t = UiTheme.current.copy();
        int a = Math.round(pct * 255f / 100f);
        if (which == 0) t.glassAlpha = a; else if (which == 1) t.panelAlpha = a; else if (which == 2) t.infoAlpha = a; else t.rimAlpha = a;
        t.name = "Custom";
        applyTheme(t);
        refresh.get(0).run(); // preview only (the sliders themselves are already where the finger is)
    }

    // ------------------------------------------------------------------ 0.4.8 water orb customisation (like Interface colours)
    private WaterOrbView orbPreview;

    private void applyOrbTheme(OrbTheme t) {
        OrbTheme.current = t;
        prefs.putStr("orbTheme", t.encode());
        if (playBig instanceof WaterOrbView) ((WaterOrbView) playBig).themeChanged();
        if (orbPreview != null) orbPreview.themeChanged();
    }

    // ------------------------------------------------------------------ 0.4.34 Phoenix (front) colours

    private WaterOrbView phxPreview;

    private void applyFxTheme(FxTheme t) {
        FxTheme.live[0] = t;
        prefs.fxPalette(0, t.encode());
        if (playBig instanceof WaterOrbView) ((WaterOrbView) playBig).themeChanged();
        if (phxPreview != null) phxPreview.themeChanged();
    }

    /**
     * 0.4.34: the colour option for Phoenix (front) that went missing.
     *
     * <p>{@link FxTheme} — the five-slot fire palette (core, body, deep, spark, glow) — has been stored and applied
     * since 0.4.10, but no screen has opened it since the 0.4.19 dialog clean-up, so the style was stuck on gold fire.
     * This restores it with the same shape as the water orb editor: four presets, one colour row per slot, a live
     * preview that restyles as you edit, reset, and a copy/paste code for the palette.
     */
    /**
     * 0.4.38: one entry for everything that changes how the Phoenix button looks and moves — the palette editor that
     * was restored in 0.4.34 and the button-effects switch from 0.4.11, which used to be separate rows.
     */
    private void phoenixEffectsDialog() {
        LinearLayout l = column();
        hint(l, "Everything about the phoenix button: its fire colours, and whether its embers and sparks run on tap.");
        final AlertDialog[] holder = new AlertDialog[1];

        panelButton(l, "Phoenix (front) · colours", v -> {
            if (holder[0] != null) holder[0].dismiss();
            ui.post(this::phoenixDialog);
        });
        final Button fx = panelButton(l, "Button effects: " + (prefs.buttonFx() ? "On" : "Off"), v -> { // 0.4.11
            prefs.buttonFx(!prefs.buttonFx());
            ((Button) v).setText("Button effects: " + (prefs.buttonFx() ? "On" : "Off"));
            if (playBig instanceof WaterOrbView) ((WaterOrbView) playBig).setEffectsEnabled(prefs.buttonFx());
        });
        hint(l, "Button effects off keeps the animation but drops the extra sparks and shockwaves the button throws "
            + "when you touch it.");

        AlertDialog d = new AlertDialog.Builder(this).setTitle("Phoenix effects").setView(scrolled(l))
            .setPositiveButton("Done", null).create();
        holder[0] = d;
        d.show();
        if (d.getWindow() != null) d.getWindow().setDimAmount(0.35f);
    }

    private void phoenixDialog() {
        LinearLayout l = column();
        final List<Runnable> refresh = new ArrayList<>();

        LinearLayout prev = new LinearLayout(this);
        prev.setGravity(Gravity.CENTER_VERTICAL);
        prev.setPadding(0, dp(6), 0, dp(6));
        try {
            phxPreview = new WaterOrbView(this, WaterOrbView.STYLE_PHX_FRONT);
            phxPreview.setPlaying(true);
            prev.addView(phxPreview, new LinearLayout.LayoutParams(dp(76), dp(76)));
        } catch (Throwable t) {
            phxPreview = null;   // 0.4.37: no live preview is a shame; a dead app is a disaster
            TextView err = new TextView(this);
            err.setText("Preview unavailable");
            err.setAlpha(.6f);
            prev.addView(err, new LinearLayout.LayoutParams(0, -2, 1));
        }
        TextView pv = new TextView(this);
        pv.setText("Live preview — the play button restyles as you edit");
        pv.setPadding(dp(12), 0, 0, 0);
        pv.setAlpha(.75f);
        prev.addView(pv, new LinearLayout.LayoutParams(0, -2, 1));
        l.addView(prev);

        section(l, "Presets", true);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout presets = new LinearLayout(this);
        for (int i = 0; i < FxTheme.PRESET_NAMES.length; i++) {
            final int idx = i;
            FxTheme pt = FxTheme.preset(i);
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(8), dp(4), dp(8), dp(4));
            View sw = new View(this);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{pt.c[0], pt.c[1], pt.c[2]});
            g.setShape(GradientDrawable.OVAL);
            g.setStroke(dp(2), 0x80FFFFFF);
            sw.setBackground(g);
            cell.addView(sw, new LinearLayout.LayoutParams(dp(46), dp(46)));
            TextView n = new TextView(this);
            n.setText(pt.name);
            n.setTextSize(11);
            n.setGravity(Gravity.CENTER);
            cell.addView(n);
            cell.setOnClickListener(v -> { applyFxTheme(FxTheme.preset(idx)); for (Runnable r : refresh) r.run(); });
            presets.addView(cell);
        }
        hs.addView(presets);
        l.addView(hs);

        section(l, "Colours", true);
        hint(l, "Core is the hottest part of the flame, body is the fire itself, deep the shadow behind it, spark the "
            + "embers and glow the halo around the bird.");
        for (int i = 0; i < FxTheme.SLOT_NAMES.length; i++) {
            final int slot = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            View sw = new View(this);
            row.addView(sw, new LinearLayout.LayoutParams(dp(30), dp(30)));
            TextView name = new TextView(this);
            name.setText(FxTheme.SLOT_NAMES[i]);
            name.setPadding(dp(12), 0, 0, 0);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            TextView hex = new TextView(this);
            hex.setTypeface(Typeface.MONOSPACE);
            hex.setAlpha(.75f);
            row.addView(hex);
            Runnable upd = () -> {
                int c = FxTheme.live[0].slot(slot);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(c);
                g.setStroke(dp(1), 0x80FFFFFF);
                sw.setBackground(g);
                hex.setText(UiTheme.hex(c));
            };
            upd.run();
            refresh.add(upd);
            row.setOnClickListener(v -> colorPicker(FxTheme.SLOT_NAMES[slot], FxTheme.live[0].slot(slot), c -> {
                FxTheme t = FxTheme.live[0].copy();
                t.slot(slot, c);
                applyFxTheme(t);
                for (Runnable r : refresh) r.run();
            }));
            l.addView(row);
        }

        section(l, "Theme", true);
        LinearLayout br = new LinearLayout(this);
        Button reset = new Button(this);
        reset.setAllCaps(false);
        reset.setText("Reset");
        reset.setOnClickListener(v -> { applyFxTheme(FxTheme.preset(0)); for (Runnable r : refresh) r.run(); });
        br.addView(reset, new LinearLayout.LayoutParams(0, -2, 1));
        Button copy = new Button(this);
        copy.setAllCaps(false);
        copy.setText("Copy code");
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Phoenix palette", FxTheme.live[0].encode()));
            Toast.makeText(this, "Phoenix palette copied", Toast.LENGTH_SHORT).show();
        });
        br.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        Button paste = new Button(this);
        paste.setAllCaps(false);
        paste.setText("Paste code");
        paste.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence cs = cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0
                ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
            String code = cs == null ? "" : cs.toString().trim();
            if (!code.startsWith("FX1|")) { Toast.makeText(this, "No phoenix palette on the clipboard", Toast.LENGTH_SHORT).show(); return; }
            applyFxTheme(FxTheme.decode(code));
            for (Runnable r : refresh) r.run();
        });
        br.addView(paste, new LinearLayout.LayoutParams(0, -2, 1));
        l.addView(br);
        for (Runnable r : refresh) r.run();
        AlertDialog d = showLive("Phoenix (front) · colours", l);
        d.setOnDismissListener(x -> phxPreview = null);
    }

    private void orbDialog() {
        LinearLayout l = column();
        final List<Runnable> refresh = new ArrayList<>();

        // live preview: a real spinning orb that restyles as you edit (the play button restyles too)
        LinearLayout prev = new LinearLayout(this);
        prev.setGravity(Gravity.CENTER_VERTICAL);
        prev.setPadding(0, dp(6), 0, dp(6));
        orbPreview = new WaterOrbView(this, WaterOrbView.STYLE_ORB);
        orbPreview.setPlaying(true);
        prev.addView(orbPreview, new LinearLayout.LayoutParams(dp(76), dp(76)));
        TextView pv = new TextView(this);
        pv.setText("Live preview — the play button restyles as you edit");
        pv.setPadding(dp(12), 0, 0, 0);
        pv.setAlpha(.75f);
        prev.addView(pv, new LinearLayout.LayoutParams(0, -2, 1));
        l.addView(prev);

        section(l, "Presets", true);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout presets = new LinearLayout(this);
        for (OrbTheme pt : OrbTheme.PRESETS) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(6), dp(4), dp(6), dp(4));
            View sw = new View(this);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{pt.bands[0], pt.bands[3], pt.bands[7]});
            g.setShape(GradientDrawable.OVAL);
            g.setStroke(dp(2), 0x80FFFFFF);
            sw.setBackground(g);
            cell.addView(sw, new LinearLayout.LayoutParams(dp(44), dp(44)));
            TextView n = new TextView(this);
            n.setText(pt.name);
            n.setTextSize(11);
            n.setGravity(Gravity.CENTER);
            n.setMaxWidth(dp(76));
            cell.addView(n);
            cell.setOnClickListener(v -> { applyOrbTheme(pt.copy()); for (Runnable r : refresh) r.run(); });
            presets.addView(cell);
        }
        hs.addView(presets);
        l.addView(hs);

        section(l, "Colours", true);
        hint(l, "Eight water bands top to bottom, then the light stripe, the foam rim and the glow.");
        for (int i = 0; i < OrbTheme.SLOT_NAMES.length; i++) {
            final int slot = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            View sw = new View(this);
            row.addView(sw, new LinearLayout.LayoutParams(dp(30), dp(30)));
            TextView name = new TextView(this);
            name.setText(OrbTheme.SLOT_NAMES[i]);
            name.setPadding(dp(12), 0, 0, 0);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            TextView hex = new TextView(this);
            hex.setTypeface(Typeface.MONOSPACE);
            hex.setAlpha(.75f);
            row.addView(hex);
            Runnable upd = () -> {
                int c = OrbTheme.current.slot(slot);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(c);
                g.setStroke(dp(1), 0x80FFFFFF);
                sw.setBackground(g);
                hex.setText(UiTheme.hex(c));
            };
            upd.run();
            refresh.add(upd);
            row.setOnClickListener(v -> colorPicker(OrbTheme.SLOT_NAMES[slot], OrbTheme.current.slot(slot), c -> {
                OrbTheme t = OrbTheme.current.copy();
                t.slot(slot, c);
                t.name = "Custom";
                applyOrbTheme(t);
                for (Runnable r : refresh) r.run();
            }));
            l.addView(row);
        }

        section(l, "Motion", true);
        final SeekBar[] ms = new SeekBar[2];
        ms[0] = slider(l, "Turn speed", "%.1f s / turn", 3, 15, .5f, OrbTheme.current.turnSeconds, v -> {
            OrbTheme t = OrbTheme.current.copy(); t.turnSeconds = v; applyOrbTheme(t);
        });
        ms[1] = slider(l, "Ripple / caustic intensity", "%.0f %%", 0, 100, 1, OrbTheme.current.ripple, v -> {
            OrbTheme t = OrbTheme.current.copy(); t.ripple = Math.round(v); applyOrbTheme(t);
        });
        refresh.add(() -> {
            ms[0].setProgress(Math.round((OrbTheme.current.turnSeconds - 3f) / .5f));
            ms[1].setProgress(OrbTheme.current.ripple);
        });
        String[][] toggles = {
            {"caustics", "Caustics (moving light patterns)"}, {"bubbles", "Rising bubbles"},
            {"wobble", "Gentle surface wobble"}, {"tapRipples", "Ripples on tap"},
            {"foamShimmer", "Foam shimmer"}, {"tail", "Water tail"}};
        for (String[] tg : toggles) {
            CheckBox cb = new CheckBox(this);
            cb.setText(tg[1]);
            cb.setChecked(fieldOf(tg[0]));
            final String key = tg[0];
            cb.setOnCheckedChangeListener((b, on) -> {
                OrbTheme t = OrbTheme.current.copy();
                setField(t, key, on);
                applyOrbTheme(t);
            });
            refresh.add(() -> {
                boolean now = fieldOf(key);
                if (cb.isChecked() != now) cb.setChecked(now);
            });
            l.addView(cb);
        }

        section(l, "Glow & water", true);
        hint(l, "The water orb draws no play/pause icon any more (0.4.21): the surface animation is the whole symbol.");
        final SeekBar[] gw = new SeekBar[2];
        gw[0] = slider(l, "Glow strength", "%.0f %%", 0, 100, 1, OrbTheme.current.glowStrength, v -> {
            OrbTheme t = OrbTheme.current.copy(); t.glowStrength = Math.round(v); applyOrbTheme(t);
        });
        gw[1] = slider(l, "Water opacity", "%.0f %%", 40, 100, 1, OrbTheme.current.waterOpacity, v -> {
            OrbTheme t = OrbTheme.current.copy(); t.waterOpacity = Math.round(v); applyOrbTheme(t);
        });
        refresh.add(() -> {
            gw[0].setProgress(OrbTheme.current.glowStrength);
            gw[1].setProgress(OrbTheme.current.waterOpacity - 40);
        });
        hint(l, "The play/pause icon sits at 70 % by default so the water shows through.");

        section(l, "Theme", true);
        LinearLayout br = new LinearLayout(this);
        Button reset = new Button(this);
        reset.setAllCaps(false);
        reset.setText("Reset");
        reset.setOnClickListener(v -> { applyOrbTheme(OrbTheme.reset()); for (Runnable r : refresh) r.run(); });
        br.addView(reset, new LinearLayout.LayoutParams(0, -2, 1));
        Button copy = new Button(this);
        copy.setAllCaps(false);
        copy.setText("Copy code");
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Phoenix orb", OrbTheme.current.encode()));
            Toast.makeText(this, "Orb code copied", Toast.LENGTH_SHORT).show();
        });
        br.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        Button paste = new Button(this);
        paste.setAllCaps(false);
        paste.setText("Paste code");
        paste.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence cs = cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0 ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
            if (cs == null || !OrbTheme.isCode(cs.toString().trim())) { Toast.makeText(this, "No orb code on the clipboard", Toast.LENGTH_SHORT).show(); return; }
            applyOrbTheme(OrbTheme.decode(cs.toString().trim()));
            for (Runnable r : refresh) r.run();
        });
        br.addView(paste, new LinearLayout.LayoutParams(0, -2, 1));
        l.addView(br);
        for (Runnable r : refresh) r.run();
        AlertDialog d = showLive("Water orb", l);
        d.setOnDismissListener(x -> orbPreview = null);
    }

    /** Toggle fields by name (caustics/bubbles/wobble/tapRipples/foamShimmer/tail) without six near-identical blocks. */
    private boolean fieldOf(String key) {
        OrbTheme t = OrbTheme.current;
        switch (key) {
            case "caustics": return t.caustics;
            case "bubbles": return t.bubbles;
            case "wobble": return t.wobble;
            case "tapRipples": return t.tapRipples;
            case "foamShimmer": return t.foamShimmer;
            default: return t.tail;
        }
    }

    private void setField(OrbTheme t, String key, boolean v) {
        switch (key) {
            case "caustics": t.caustics = v; break;
            case "bubbles": t.bubbles = v; break;
            case "wobble": t.wobble = v; break;
            case "tapRipples": t.tapRipples = v; break;
            case "foamShimmer": t.foamShimmer = v; break;
            default: t.tail = v;
        }
    }

    // ------------------------------------------------------------------ 0.4.8 convert video to audio
    private final ArrayList<AudioConvert.Source> convertSrcs = new ArrayList<>();
    private Runnable convertRebuild;        // re-renders the source rows while the dialog is open
    private List<Runnable> convertRefresh;  // enable/state refreshes while the dialog is open
    private long convertDurationUs;         // probe of the single source (µs); 0 = unknown / several sources
    private String convertProbeErr;         // 0.4.9: why the duration probe failed (shown under Trim, not swallowed)

    private static String fmtTrim(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d.%d", s / 60, s % 60, (ms % 1000) / 100);
    }

    /** Reads the single source's duration off the UI thread, then runs onOk on the UI thread (convertDurationUs updated). */
    private void probeDuration(Runnable onOk) {
        if (convertSrcs.size() != 1) {
            convertDurationUs = 0;
            convertProbeErr = null;
            onOk.run();
            return;
        }
        final Uri u = convertSrcs.get(0).uri;
        new Thread(() -> {
            long us = 0;
            String err = null;
            try {
                us = AudioConvert.probe(getApplicationContext(), u).durationUs;
            } catch (Exception e) {
                // 0.4.42: one sentence out of the whole chain (the probe already tried four ways to read it)
                err = AudioFx.convertError(e, convertSrcs.get(0).name);
            }
            final long f = us;
            final String fe = err;
            runOnUiThread(() -> {
                convertDurationUs = f;
                convertProbeErr = f > 0 ? null : fe; // 0.4.9: the failure is shown instead of silently greying the sliders
                onOk.run();
            });
        }, "conv-probe").start();
    }

    private void convertDialog() {
        convertSrcs.clear();
        if (current != null) convertSrcs.add(new AudioConvert.Source(current, displayName(current)));
        convertDurationUs = 0;
        convertProbeErr = null;
        LinearLayout l = column();
        final List<Runnable> refresh = new ArrayList<>();
        convertRefresh = refresh;

        // ---- state first, so every closure below can see it
        final long[] trimMs = {0, 0};
        final int[] fmt = {AudioFx.FMT_COPY};
        final double[] fade = {0, 0};
        final double[] vol = {1};
        final boolean[] norm = {false};
        final int[] ch = {0};
        final SeekBar[] tsb = new SeekBar[2];
        final TextView[] tlab = new TextView[2];
        final TextView[] editHint = new TextView[1];
        final ArrayList<View> editViews = new ArrayList<>();
        final EditText nameField = new EditText(this);
        final LinearLayout srcList = new LinearLayout(this);
        srcList.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] dlg = new AlertDialog[1];

        Runnable syncTrim = () -> {
            boolean one = convertSrcs.size() == 1 && convertDurationUs > 0;
            int max = Math.max(1, (int) (convertDurationUs / 500_000)); // µs → 500 ms steps
            for (int k = 0; k < 2; k++) {
                if (tsb[k] == null) continue;
                tsb[k].setMax(max);
                tsb[k].setEnabled(one);
                if (trimMs[k] > (long) max * 500) trimMs[k] = (long) max * 500;
                tsb[k].setProgress((int) (trimMs[k] / 500));
                tlab[k].setText((k == 0 ? "Start: " : "End: ") + fmtTrim(trimMs[k]));
            }
        };
        refresh.add(syncTrim);

        Runnable doProbe = () -> probeDuration(() -> {
            if (convertDurationUs > 0) { trimMs[0] = 0; trimMs[1] = convertDurationUs / 1000; }
            for (Runnable r : refresh) r.run();
        });

        convertRebuild = () -> {
            srcList.removeAllViews();
            for (int i = 0; i < convertSrcs.size(); i++) {
                final int idx = i;
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                TextView n = new TextView(this);
                n.setText((i + 1) + ". " + convertSrcs.get(i).name);
                n.setSingleLine(true);
                n.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
                String[] lab = {"↑", "↓", "✕"};
                for (int a = 0; a < 3; a++) {
                    final int act = a;
                    Button b = new Button(this);
                    b.setAllCaps(false);
                    b.setText(lab[a]);
                    if (a == 0) b.setEnabled(idx > 0);
                    if (a == 1) b.setEnabled(idx < convertSrcs.size() - 1);
                    b.setOnClickListener(v -> {
                        if (act == 0) {
                            AudioConvert.Source t = convertSrcs.get(idx - 1);
                            convertSrcs.set(idx - 1, convertSrcs.get(idx));
                            convertSrcs.set(idx, t);
                        } else if (act == 1) {
                            AudioConvert.Source t = convertSrcs.get(idx + 1);
                            convertSrcs.set(idx + 1, convertSrcs.get(idx));
                            convertSrcs.set(idx, t);
                        } else convertSrcs.remove(idx);
                        convertRebuild.run();
                    });
                    row.addView(b, new LinearLayout.LayoutParams(dp(44), dp(40)));
                }
                srcList.addView(row);
            }
            if (nameField.getText().length() == 0 && !convertSrcs.isEmpty())
                nameField.setText(AudioFx.sanitiseName(convertSrcs.get(0).name));
            doProbe.run();
            for (Runnable r : refresh) r.run();
        };

        // ---- sources
        section(l, "Videos", true);
        l.addView(srcList);
        Button add = new Button(this);
        add.setAllCaps(false);
        add.setText("Add videos…");
        add.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*", "application/octet-stream", "application/x-matroska"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_CONVERT);
        });
        l.addView(add);
        hint(l, "The video playing now is added automatically. Order the list for merges; only the audio is converted.");

        // ---- format
        section(l, "Format", true);
        hint(l, "Quality ladder: copy > WAV / FLAC > AAC / Opus / MP3. Copy keeps the original audio bit-for-bit.");
        boolean[] avail = AudioConvert.availableFormats();
        RadioGroup fg = new RadioGroup(this);
        StringBuilder missing = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            if (!avail[i]) {
                if (missing.length() > 0) missing.append(", ");
                missing.append(AudioFx.FMT_NAMES[i]);
                continue;
            }
            RadioButton rb = new RadioButton(this);
            rb.setId(4800 + i);
            String note = i == AudioFx.FMT_COPY ? " — container follows the codec"
                : (i == AudioFx.FMT_WAV || i == AudioFx.FMT_FLAC) ? " — lossless"
                : i == AudioFx.FMT_AAC ? "" : "";
            rb.setText(AudioFx.FMT_NAMES[i] + " (." + AudioFx.extFor(i) + ")" + note);
            fg.addView(rb);
        }
        if (missing.length() > 0) hint(l, "Not on this phone: " + missing + ".");
        fg.check(4800 + AudioFx.FMT_COPY);
        fg.setOnCheckedChangeListener((g, id) -> { fmt[0] = id - 4800; for (Runnable r : refresh) r.run(); });
        l.addView(fg);

        // ---- trim (one source)
        section(l, "Trim", true);
        hint(l, "One file only — copy cuts at frame boundaries, WAV / FLAC / AAC are sample-accurate.");
        final TextView[] probeNote = new TextView[1];
        probeNote[0] = hint(l, "");
        refresh.add(() -> {
            if (convertSrcs.size() == 1 && convertDurationUs <= 0) {
                String e = convertProbeErr;
                probeNote[0].setText(e != null ? e : "Duration unknown — trim is off.");
                probeNote[0].setAlpha(.95f);
            } else {
                probeNote[0].setText("");
            }
        });
        for (int k = 0; k < 2; k++) {
            final int which = k;
            TextView lab = new TextView(this);
            lab.setPadding(0, dp(8), 0, 0);
            l.addView(lab);
            tlab[k] = lab;
            SeekBar sb = new SeekBar(this);
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(UiTheme.current.accentA));
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(UiTheme.lighten(UiTheme.current.accentA, .2f)));
            sb.setEnabled(false);
            l.addView(sb);
            tsb[k] = sb;
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int p, boolean u) {
                    if (!u) return;
                    trimMs[which] = p * 500L;
                    if (which == 0 && trimMs[0] > trimMs[1] - 500) { trimMs[0] = Math.max(0, trimMs[1] - 500); syncTrim.run(); }
                    if (which == 1 && trimMs[1] < trimMs[0] + 500) { trimMs[1] = trimMs[0] + 500; syncTrim.run(); }
                    tlab[which].setText((which == 0 ? "Start: " : "End: ") + fmtTrim(trimMs[which]));
                }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            Button m1 = new Button(this), p1 = new Button(this), use = new Button(this);
            m1.setAllCaps(false); p1.setAllCaps(false); use.setAllCaps(false);
            m1.setText("−1 s"); p1.setText("+1 s"); use.setText(which == 0 ? "Start = position" : "End = position");
            Runnable nudge = () -> {
                long dur = convertDurationUs / 1000;
                trimMs[which] = Math.max(0, Math.min(which == 1 ? Math.max(0, dur - 500) : dur, trimMs[which] + (which == 0 ? -1000 : 1000)));
                syncTrim.run();
            };
            if (which == 0) { m1.setOnClickListener(v -> nudge.run()); p1.setOnClickListener(v -> { trimMs[0] = Math.min(trimMs[0] + 1000, Math.max(0, trimMs[1] - 500)); syncTrim.run(); }); }
            else { p1.setOnClickListener(v -> nudge.run()); m1.setOnClickListener(v -> { trimMs[1] = Math.max(trimMs[1] - 1000, trimMs[0] + 500); syncTrim.run(); }); }
            use.setOnClickListener(v -> {
                if (player == null) { Toast.makeText(PlayerActivity.this, "Nothing is playing", Toast.LENGTH_SHORT).show(); return; }
                long pos = player.getCurrentPosition();
                if (which == 0) trimMs[0] = Math.max(0, Math.min(pos, trimMs[1] - 500));
                else trimMs[1] = Math.min(convertDurationUs / 1000, Math.max(pos, trimMs[0] + 500));
                syncTrim.run();
            });
            row.addView(m1, new LinearLayout.LayoutParams(dp(52), dp(40)));
            row.addView(p1, new LinearLayout.LayoutParams(dp(52), dp(40)));
            row.addView(use, new LinearLayout.LayoutParams(0, -2, 1));
            l.addView(row);
        }

        // ---- edit (re-encode only)
        section(l, "Edit", true);
        editHint[0] = hint(l, "Fade, volume, normalise and channels apply to WAV / FLAC / AAC / Opus / MP3 — copy keeps the source untouched.");
        SeekBar fIn = slider(l, "Fade in", "%.1f s", 0, 10, .5f, (float) fade[0], v -> fade[0] = v);
        SeekBar fOut = slider(l, "Fade out", "%.1f s", 0, 10, .5f, (float) fade[1], v -> fade[1] = v);
        SeekBar volSb = slider(l, "Volume", "%.0f %%", 0, 200, 5, (float) (vol[0] * 100), v -> vol[0] = v / 100);
        editViews.add(fIn); editViews.add(fOut); editViews.add(volSb);
        CheckBox normCb = new CheckBox(this);
        normCb.setText("Peak normalise to −1 dBFS (two passes)");
        normCb.setChecked(norm[0]);
        normCb.setOnCheckedChangeListener((b, on) -> norm[0] = on);
        editViews.add(normCb);
        l.addView(normCb);
        RadioGroup chg = new RadioGroup(this);
        for (int i = 0; i < 3; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(4900 + i);
            rb.setText(new String[]{"Keep channels", "Stereo", "Mono"}[i]);
            chg.addView(rb);
        }
        chg.check(4900);
        chg.setOnCheckedChangeListener((g, id) -> ch[0] = id - 4900);
        editViews.add(chg);
        l.addView(chg);
        final RadioGroup chgF = chg;
        refresh.add(() -> {
            boolean reenc = fmt[0] != AudioFx.FMT_COPY;
            for (View v : editViews) v.setEnabled(reenc);
            for (int i = 0; i < chgF.getChildCount(); i++) chgF.getChildAt(i).setEnabled(reenc);
            editHint[0].setAlpha(reenc ? .72f : .35f);
        });

        // ---- output
        section(l, "Output", true);
        nameField.setSingleLine(true);
        nameField.setHint("File name (without extension)");
        l.addView(nameField);
        hint(l, "Saved to Music/Phoenix Player/ — visible to your music apps.");

        // ---- history
        section(l, "Recent conversions", true);
        LinearLayout histList = new LinearLayout(this);
        histList.setOrientation(LinearLayout.VERTICAL);
        String hist = prefs.str("convertHistory");
        String[] hNames = AudioFx.histNames(hist), hUris = AudioFx.histUris(hist);
        if (hNames.length == 0) hint(histList, "Nothing yet.");
        for (int i = 0; i < hNames.length; i++) {
            TextView row = new TextView(this);
            row.setText("▶  " + hNames[i]);
            row.setSingleLine(true);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.setPadding(0, dp(8), 0, dp(8));
            final Uri hu = Uri.parse(hUris[i]);
            row.setOnClickListener(v -> { if (dlg[0] != null) dlg[0].dismiss(); open(hu, true); });
            histList.addView(row);
        }
        l.addView(histList);

        // ---- start
        Button start = new Button(this);
        start.setAllCaps(false);
        start.setText("Start conversion");
        start.setOnClickListener(v -> {
            if (convertSrcs.isEmpty()) { Toast.makeText(PlayerActivity.this, "Add at least one video", Toast.LENGTH_SHORT).show(); return; }
            AudioConvert.Job job = new AudioConvert.Job();
            job.sources.addAll(convertSrcs);
            job.format = fmt[0];
            if (convertSrcs.size() == 1 && convertDurationUs > 0) {
                job.trimStartUs = trimMs[0] * 1000;
                job.trimEndUs = Math.min(trimMs[1] * 1000, convertDurationUs);
                if (job.trimEndUs - job.trimStartUs < 500_000) { job.trimStartUs = -1; job.trimEndUs = -1; }
            }
            job.fadeInS = fade[0];
            job.fadeOutS = fade[1];
            job.volume = vol[0];
            job.normalise = norm[0];
            job.channels = ch[0];
            job.outName = nameField.getText().toString();
            if (dlg[0] != null) dlg[0].dismiss();
            startConversion(job);
        });
        l.addView(start);

        for (Runnable r : refresh) r.run();
        dlg[0] = showLive("Convert video to audio", l);
        dlg[0].setOnDismissListener(x -> { convertRebuild = null; convertRefresh = null; });
        convertRebuild.run();
    }

    /** Progress dialog (percent + Cancel) on one background thread; success → toast + history. */
    private void startConversion(AudioConvert.Job job) {
        final AtomicBoolean cancel = new AtomicBoolean(false);
        TextView pct = new TextView(this);
        pct.setText("0 %");
        pct.setTextSize(16);
        pct.setPadding(dp(24), dp(16), dp(24), dp(8));
        final AlertDialog prog = new AlertDialog.Builder(this)
            .setTitle("Converting to audio")
            .setView(scrolled(pct))
            .setNegativeButton("Cancel", (d, w) -> cancel.set(true))
            .setCancelable(false)
            .create();
        prog.show();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // 0.4.9: long jobs survive a locked screen
        new Thread(() -> AudioConvert.run(getApplicationContext(), job, new AudioConvert.Listener() {
            @Override public void progress(float frac, String stage) {
                runOnUiThread(() -> { if (prog.isShowing()) pct.setText(Math.round(frac * 100) + "% — " + stage); });
            }

            @Override public void done(Uri out, String name, String error) {
                runOnUiThread(() -> {
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    try { prog.dismiss(); } catch (RuntimeException ignored) { }
                    if (error != null) {
                        if (!"Cancelled".equals(error)) Toast.makeText(PlayerActivity.this, error, Toast.LENGTH_LONG).show();
                    } else if (out != null) {
                        prefs.putStr("convertHistory", AudioFx.histAppend(prefs.str("convertHistory"), name, out.toString(), 10));
                        Toast.makeText(PlayerActivity.this, "Saved to Music/Phoenix Player/" + name, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, cancel), "audio-convert").start();
    }

    private interface ColorSink { void set(int c); }

    /** Hue / saturation / brightness picker with hex entry and quick colours. */
    private void colorPicker(String title, int initial, ColorSink sink) {
        LinearLayout l = column();
        final float[] hsv = new float[3];
        Color.colorToHSV(initial, hsv);
        LinearLayout sw = new LinearLayout(this);
        View before = new View(this), after = new View(this);
        before.setBackgroundColor(initial);
        sw.addView(before, new LinearLayout.LayoutParams(0, dp(44), 1));
        sw.addView(after, new LinearLayout.LayoutParams(0, dp(44), 1));
        l.addView(sw);
        final EditText hex = new EditText(this);
        hex.setSingleLine(true);
        hex.setTypeface(Typeface.MONOSPACE);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final boolean[] quiet = {false};
        final SeekBar[] sb = new SeekBar[3];
        Runnable show = () -> {
            int c = Color.HSVToColor(hsv);
            after.setBackgroundColor(c);
            if (!quiet[0]) { quiet[0] = true; hex.setText(UiTheme.hex(c)); quiet[0] = false; }
            GradientDrawable sat = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{Color.HSVToColor(new float[]{hsv[0], 0, hsv[2]}), Color.HSVToColor(new float[]{hsv[0], 1, hsv[2]})});
            sat.setCornerRadius(dp(6));
            sb[1].setBackground(sat);
            GradientDrawable val = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFF000000, Color.HSVToColor(new float[]{hsv[0], hsv[1], 1})});
            val.setCornerRadius(dp(6));
            sb[2].setBackground(val);
        };
        String[] names = {"Hue", "Saturation", "Brightness"};
        int[] max = {359, 100, 100};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setPadding(0, dp(10), 0, dp(2));
            l.addView(t);
            sb[i] = new SeekBar(this);
            sb[i].setMax(max[i]);
            sb[i].setProgress(Math.round(i == 0 ? hsv[0] : hsv[i] * 100));
            sb[i].setPadding(dp(12), dp(10), dp(12), dp(10));
            sb[i].setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int p, boolean u) { if (!u) return; hsv[k] = k == 0 ? p : p / 100f; show.run(); }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            l.addView(sb[i], new LinearLayout.LayoutParams(-1, dp(40)));
        }
        int[] rainbow = new int[7];
        for (int i = 0; i < 7; i++) rainbow[i] = Color.HSVToColor(new float[]{i * 60f % 360f, 1, 1});
        GradientDrawable hue = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, rainbow);
        hue.setCornerRadius(dp(6));
        sb[0].setBackground(hue);
        TextView ht = new TextView(this);
        ht.setText("Hex");
        ht.setPadding(0, dp(10), 0, 0);
        l.addView(ht);
        l.addView(hex);
        hex.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(android.text.Editable e) {
                if (quiet[0]) return;
                Integer c = UiTheme.parseHex(e.toString());
                if (c == null) return;
                Color.colorToHSV(c, hsv);
                sb[0].setProgress(Math.round(hsv[0])); sb[1].setProgress(Math.round(hsv[1] * 100)); sb[2].setProgress(Math.round(hsv[2] * 100));
                quiet[0] = true; show.run(); quiet[0] = false;
            }
        });
        TextView qt = new TextView(this);
        qt.setText("Quick colours");
        qt.setPadding(0, dp(10), 0, dp(4));
        l.addView(qt);
        int[] quick = {0xFFFFFFFF, 0xFFE0E0E0, 0xFF9E9E9E, 0xFF424242, 0xFF000000, 0xFF9D51A9, 0xFF7851A9, 0xFF3D6FD8, 0xFF1FA2A6,
            0xFF2FA866, 0xFFE8A23A, 0xFFF08A4B, 0xFFD2384A, 0xFFE3A49A, 0xFFFFD25A, 0xFF00BCD4};
        LinearLayout qr = null;
        for (int i = 0; i < quick.length; i++) {
            if (i % 8 == 0) { qr = new LinearLayout(this); l.addView(qr); }
            final int qc = quick[i];
            View q = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(qc);
            g.setStroke(dp(1), 0x80808080);
            q.setBackground(g);
            q.setOnClickListener(v -> {
                Color.colorToHSV(qc, hsv);
                sb[0].setProgress(Math.round(hsv[0])); sb[1].setProgress(Math.round(hsv[1] * 100)); sb[2].setProgress(Math.round(hsv[2] * 100));
                show.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(30), dp(30));
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            qr.addView(q, lp);
        }
        show.run();
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        new AlertDialog.Builder(this).setTitle(title).setView(sv)
            .setPositiveButton("Use", (d, w) -> sink.set(Color.HSVToColor(hsv)))
            .setNegativeButton("Cancel", null).show();
    }

    // ------------------------------------------------------------------ 0.4.6 Details
    // ------------------------------------------------------------------ 0.9.0: the thirteen

    /** A5-2: one bounded decode per drag position, cached by 5 s slot and capped by A7-4. */
    /** A6-4: does this phone want less animation right now? */
    private void hapticAt(int percent) {
        if (percent == lastHapticPercent) return;
        lastHapticPercent = percent;
        try {
            root.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        } catch (RuntimeException ignored) {
        }
    }

    /** Scene cuts if a scan has run, otherwise the film's own chapters -- either way, something real to snap to. */
    private float[] seekCutsMs(long durationMs) {
        int[] cuts = sceneCuts;
        if (cuts != null && cuts.length > 0) {
            float[] out = new float[cuts.length + 1];
            for (int i = 0; i < cuts.length; i++) out[i] = cuts[i] * FrameScan.DEFAULT_STEP_MS;
            out[cuts.length] = durationMs;
            return out;
        }
        if (chapters != null && chapters.size() > 1) {
            float[] out = new float[chapters.size()];
            for (int i = 0; i < chapters.size(); i++) out[i] = chapters.get(i).startMs;
            return out;
        }
        return new float[0];
    }

    /** A7-5: the PiP shape is a fit of the film's aspect inside the window, clamped to Android's own limits. */
    /** A5-5: the disc's own play-all order, or the file order when it is ambiguous. */
    /** A8-3: sample the film on a worker thread; the cuts become snap points and a chapter list. */
    private void runSceneScan() {
        if (scanning || current == null || player == null) return;
        final long d = player.getDuration();
        if (d <= 0) {
            Toast.makeText(this, "Play the film for a moment first \u2014 there is no duration yet.", Toast.LENGTH_SHORT).show();
            return;
        }
        scanning = true;
        final String path = pathOf(current);
        Toast.makeText(this, "Scanning for scene changes\u2026", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            float[][] h = FrameScan.sampleHistograms(path, d, FrameScan.DEFAULT_STEP_MS);
            int[] cuts = FrameScan.scenes(path, d, FrameScan.DEFAULT_STEP_MS);
            final String line = h.length == 0 ? "no frames could be decoded for this file"
                : FrameScan.line(cuts, FrameScan.DEFAULT_STEP_MS, h.length);
            ui.post(() -> {
                scanning = false;
                sceneCuts = cuts;
                sceneLine = line;
                Toast.makeText(PlayerActivity.this, line, Toast.LENGTH_LONG).show();
            });
        }, "scene-scan").start();
    }

    /** A4-1: the repeat pattern, read at the film's own rate. Detection only -- it never re-times a frame. */
    /** A5-6: read a bounded slice of the file and report exactly what a rebuild could and could not recover. */
    private String pathOf(Uri u) {
        if (u == null) return null;
        try {
            if ("file".equals(u.getScheme())) return u.getPath();
            if (u.getScheme() == null) return u.toString();
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /**
     * The worst frame interval the app has actually measured in its ten-second ring, in ms. 99 means "nothing measured
     * yet", which keeps motion interpolation off rather than guessing it will be fine.
     */
    private void showDetails() {
        List<DetailsView.Tab> tabs = new ArrayList<>();
        DetailsView.Tab now = new DetailsView.Tab("This video");
        RoomStageAudioProcessor p = processor;
        DetailsView.Section room = new DetailsView.Section("The Room \u00b7 measured");
        room.note(p == null ? "Starts with playback." : p.loudnessLine);
        if (p != null) {
            room.note(p.foldStatus.isEmpty() ? "Stereo fold: not in use for this audio" : p.foldStatus);   // 0.12.0 A1-1
            room.note("Fold depth: " + Math.round(prefs.foldStrength() * 100) + " %");
            room.note(p.activityLine.isEmpty() ? "Activity: measuring" : p.activityLine);
            room.note(p.xtcLine.isEmpty() ? "Speaker virtualisation: off" : p.xtcLine);
            room.note(p.pacingLine.isEmpty() ? "Pacing: measuring" : p.pacingLine);
        }
        room.row("HRTF fit (A1-4)", (HrtfFit.isNeutral(fitPreset()) ? "neutral \u00b7 not fitted"
                : HrtfFit.describe(fitPreset())) + " \u00b7 stereo binaural + fold width/trim; elevation/direct discrete not applied");
        room.row("Speaker calibration (A1-6)", avrSummary());
        room.row("Noise floor (A2-5)", p == null || p.noiseFloorDb <= -119f ? "measuring"
                : String.format(Locale.US, "%.0f dB", p.noiseFloorDb));
        room.row("Whisper guard (A2-5)", p == null || p.noiseFloorDb <= -119f ? "waiting for a measurement"
                : in.roomstage.player.dsp.WhisperGuard.line(in.roomstage.player.dsp.WhisperLift.maxDb(prefs.whisperLift() == 0 ? 3 : prefs.whisperLift()), p.noiseFloorDb));
        now.add(room);
        String name = current == null ? null : displayName(current);
        if (current == null) now.add(new DetailsView.Section("Nothing playing").note("Open a video to see its details. The device's codecs are on the next tab."));
        else {
            now.add(fileSection(name));
            now.add(librarySection(name));
            now.add(answersSection());
            now.add(budgetSection());
            now.add(satelliteSection());
            now.add(videoSection());
            now.add(hdrSection());
            now.add(audioSection());
            now.add(subtitleSection());
            now.add(readingSection());
        }
        now.add(buttonsSection()); // 0.13.1: always, film or not — a list that changes shape is read as a bug
        tabs.add(now);
        DetailsView.Tab dev = new DetailsView.Tab("This device");
        try { for (DetailsView.Section s : CodecReport.deviceSections(this)) dev.add(s); }
        catch (Throwable e) { dev.add(new DetailsView.Section("Device").note("Could not read the codec list: " + e)); }
        // 0.4.49 (register C2): what the app swallowed, newest first - a refused HDR request or a refused surface call
        // used to leave no trace anywhere the user (or a screenshot) could see
        if (Logx.count() > 0) {
            String[] tail = Logx.tail(12);
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < tail.length; i++) { if (i > 0) b.append('\n'); b.append(tail[i]); }
            dev.add(new DetailsView.Section("Recent problems").note(b.toString())
                .row("Kept", Logx.count() + (Logx.count() == 1 ? " entry" : " entries") + " \u00b7 newest first \u00b7 cleared when the app closes"));
        }
        tabs.add(dev);
        // 0.4.7: a video switched to HDR10 (automatically or by hand) can go back to Dolby Vision from here
        final String key = current == null ? null : current.toString();
        boolean dvBack = key != null && (prefs.dvAutoFor(key) != null || DvCompat.fallbackActive);
        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        dlg[0] = DetailsView.show(this, "Details", name, tabs, new String[]{dvBack ? "Try Dolby Vision again" : null, "Full report"},
            new Runnable[]{dvBack ? () -> { if (dlg[0] != null) dlg[0].dismiss(); tryDolbyVisionAgain(); } : null, this::codecDialog});
    }

    /** 0.4.7: back to Dolby Vision for this video (clears the automatic / chosen HDR10 memory) at the same position. */
    private void tryDolbyVisionAgain() {
        if (current == null) return;
        String key = current.toString();
        prefs.dvAutoFor(key, null);
        prefs.dvHdr10For(key, false);
        if (current.equals(dvFallbackUri)) dvFallbackUri = null;
        dvFailTold = current;
        dvAutoTold = null;
        showNotice("Trying Dolby Vision again");
        rebuildKeepingPosition();
    }

    private Uri dvAutoTold;

    /**
     * 0.4.7 safety net (playback thread -> UI): the decoder-input step removed the Dolby Vision data because the plain HEVC
     * decoder got the video (picture already full), or found letterbox data that does not fit and could not be fixed (then the
     * video re-opens as HDR10). Remembered for this video; a small chip says so; Details offers "Try Dolby Vision again".
     */
    private void onDvInputEvent(int event, String detail) {
        if (current == null || isFinishing()) return;
        String key = current.toString();
        Format f = videoFormat;
        int p = f == null ? -1 : DvCompat.profileOf(f);
        if (p < 0 && VideoProbe.current.rpuProfile >= 0) p = VideoProbe.current.rpuProfile;
        if (event == PlayerRenderersFactory.DV_EVENT_STRIPPED) {
            // a phone without a Dolby Vision decoder for this profile always plays it as HDR10: nothing to report or remember
            if (p < 0 || !DvCompat.deviceSupports(p)) return;
            if (prefs.dvAutoFor(key) == null) prefs.dvAutoFor(key, "Dolby Vision data reached the plain HEVC decoder (" + detail + ")");
            prefs.dvHdr10For(key, true);
        } else if (event == PlayerRenderersFactory.DV_EVENT_UNFIXABLE) {
            if (DvCompat.fallbackActive) return;
            prefs.dvAutoFor(key, "letterbox data does not fit the picture: " + detail);
            prefs.dvHdr10For(key, true);
            dvFallbackUri = current;
            rebuildKeepingPosition();
        } else return;
        if (current.equals(dvAutoTold)) return;
        dvAutoTold = current;
        showNotice("Dolby Vision data doesn't fit this picture: playing the full picture in HDR10");
    }

    private long fileSize(Uri u) {
        try {
            if ("file".equals(u.getScheme()) && u.getPath() != null) return new File(u.getPath()).length();
            if ("content".equals(u.getScheme())) {
                try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.SIZE}, null, null, null)) {
                    if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
                }
            }
        } catch (Exception ignored) { }
        return -1;
    }

    static String bytes(long b) {
        if (b < 0) return null;
        if (b >= 1L << 30) return String.format(Locale.US, "%.2f GB", b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.US, "%.1f MB", b / (double) (1L << 20));
        return String.format(Locale.US, "%.0f KB", b / 1024.0);
    }

    static String kbps(int bps) { return bps <= 0 ? null : bps >= 1_000_000 ? String.format(Locale.US, "%.1f Mb/s", bps / 1e6) : String.format(Locale.US, "%d kb/s", bps / 1000); }

    private DetailsView.Section fileSection(String name) {
        DetailsView.Section s = new DetailsView.Section("File");
        s.row("Name", name);
        String path = current.getPath();
        s.row("Source", isStream(current) ? "Network stream" : isBd(current) ? "Blu-ray folder" : "content".equals(current.getScheme()) ? "Local file (" + current.getAuthority() + ")" : current.getScheme());
        String ext = name == null || name.lastIndexOf('.') < 0 ? "" : name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
        String container = videoFormat != null && videoFormat.containerMimeType != null ? videoFormat.containerMimeType
            : audioFormat != null && audioFormat.containerMimeType != null ? audioFormat.containerMimeType : null;
        s.row("Container", (ext.isEmpty() ? "" : ext) + (container != null ? (ext.isEmpty() ? "" : " \u00b7 ") + container : ""));
        long size = isStream(current) || isBd(current) ? -1 : fileSize(current);
        s.row("Size", bytes(size));
        long dur = player != null ? player.getDuration() : C.TIME_UNSET;
        if (dur != C.TIME_UNSET && dur > 0) {
            s.row("Duration", fmtTime(dur));
            if (size > 0) s.row("Overall bitrate", kbps((int) Math.min(Integer.MAX_VALUE, size * 8000L / dur)));
        }
        if (!chapters.isEmpty()) s.row("Chapters", String.valueOf(chapters.size()));
        if (player != null) {
            int nv = 0, na = 0, nt = 0;
            for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() == C.TRACK_TYPE_VIDEO) nv += g.length; else if (g.getType() == C.TRACK_TYPE_AUDIO) na += g.length; else if (g.getType() == C.TRACK_TYPE_TEXT) nt += g.length;
            }
            s.row("Tracks", nv + " video \u00b7 " + na + " audio \u00b7 " + nt + " subtitle");
        }
        return s;
    }

    private DetailsView.Section videoSection() {
        DetailsView.Section s = new DetailsView.Section("Video");
        Format f = videoFormat;
        if (f == null) { s.note(player != null && player.getCurrentTracks().containsType(C.TRACK_TYPE_VIDEO) ? "Waiting for the first picture\u2026" : "No video track."); return s; }
        String prof = VideoInfoText.profile(f);
        s.row("Codec", codecName(f.sampleMimeType) + (prof.isEmpty() ? "" : " \u00b7 " + prof) + (f.codecs != null ? "  (" + f.codecs + ")" : ""));
        String res = f.width + " \u00d7 " + f.height;
        if (f.width > 0 && f.height > 0) {
            float dar = f.width * (f.pixelWidthHeightRatio > 0 ? f.pixelWidthHeightRatio : 1f) / f.height;
            res += String.format(Locale.US, "  \u00b7  %.2f:1", dar) + (f.width >= 3800 ? " \u00b7 4K UHD" : f.width >= 1900 ? " \u00b7 Full HD" : f.width >= 1260 ? " \u00b7 HD" : " \u00b7 SD");
        }
        s.row("Resolution", res);
        float fps = f.frameRate > 0 ? f.frameRate : VideoProbe.current.fpsEstimate;
        if (fps > 0) s.row("Frame rate", fpsLabel(f).trim()); // 0.4.7: with its source / correction
        int bd = VideoInfoText.bitDepth(f, decoderBitDepthHint()); // 0.13.7 DG-5: the active decoder's depth fills the gap
        s.row("Bit depth", bd > 0 ? bd + "-bit" : "unknown");
        ColorInfo ci = f.colorInfo;
        if (ci != null) {
            String cs = VideoInfoText.colorSpace(ci.colorSpace), rg = VideoInfoText.range(ci.colorRange), tr = VideoInfoText.transfer(ci.colorTransfer);
            s.row("Colour", (cs.isEmpty() ? "primaries not signalled" : cs) + " \u00b7 " + (rg.isEmpty() ? "range not signalled" : rg) + " \u00b7 " + (tr.isEmpty() ? "transfer not signalled" : tr));
        }
        String br = kbps(f.averageBitrate > 0 ? f.averageBitrate : f.bitrate); // 0.13.7 DG-5: never a silently missing row
        s.row("Bitrate", br == null ? "not signalled" : br);
        s.row("Decoder", videoDecoder + (videoDecoder.startsWith("c2.android") || videoDecoder.startsWith("OMX.google") || videoDecoder.toLowerCase(Locale.US).contains("ffmpeg") || videoDecoder.contains("dav1d") ? "  (software)" : "  (hardware)"));
        String av1Why = av1RoutingLine(f);          // 0.13.1
        if (av1Why != null) s.row("AV1 routing", av1Why);
        // 0.4.51 (register A4): the decoder name is the same with Dolby Vision on and off, so the name alone could never
        // prove DV had reached a DV decoder. The mime can, and so can the query against the platform's own list.
        s.row("Aspect breathing", breathReport());   // 0.13.0 #1
        s.row("Motion study", chronoReport());       // 0.13.0 #14
        String[] load = decodeLoadLine();            // 0.13.1
        if (load != null) { s.row("Decoding", load[0]); s.row("Decoding, verdict", load[1]); }
        if (!videoDecoderMime.isEmpty()) s.row("Reached the decoder as", decoderMimeLine());
        else if (DvCompat.profileOf(f) >= 0) s.row("Reached the decoder as", "not yet reported \u2014 the first frame has not been decoded");
        if (DvCompat.profileOf(f) >= 0) s.row("Dolby Vision decoder", dvDecoderLine(f));
        // 0.4.52 (prompt part 4): a rate and a verdict, not two totals that mean different stages and were being read as
        // if they should match. The counters restart with the player, so their age is part of the reading.
        int renderedNow = Math.max(0, renderedFrames());
        long ageS = pathSinceMs == 0 ? 0 : Math.max(0, (SystemClock.elapsedRealtime() - pathSinceMs) / 1000);
        // 0.13.1: the app's own decoder keeps its own counters. Printing the platform's next to it read as "0 fed, 1176
        // dropped" and sent the reader looking for a renderer fault that did not exist.
        in.roomstage.player.video.FfVideoDecoder ffNow = appDecoderActive() ? in.roomstage.player.video.FfVideo.active : null;
        s.row("Frames", (ffNow != null
            ? "decoded " + ffNow.inputs + " \u00b7 rendered " + renderedNow + " \u00b7 dropped (platform counter): not used by this decoder"
            : "decoder input " + VideoPath.c.decIn + " \u00b7 rendered " + renderedNow + " \u00b7 dropped " + droppedFrames)
            + "  (since the counters restarted, " + ageS + " s ago)");
        s.row("Frames, verdict", frameVerdict());
        s.row("Frames, last 10 s", frameSamples());
        String fskip = in.roomstage.player.video.FrameSkip.status;
        if (!fskip.isEmpty()) s.row("Frame skip", fskip);
        if (!refreshStatus.isEmpty()) s.row("Display refresh", refreshStatus);
        return s;
    }

    /**
     * 0.13.1: the Buttons section. Every control in the app, where it lives, and whether it can act on what is open
     * right now — with the reason when it cannot. Nothing is hidden: a control that a given film cannot use still
     * appears, so the list never changes shape from film to film and a missing row is never mistaken for a missing
     * button. This is the same {@link ControlsHealth} the tap path uses.
     */
    private DetailsView.Section buttonsSection() {
        DetailsView.Section s = new DetailsView.Section("Buttons");
        ControlsHealth.Facts f = controlFacts();
        String[] ids = new String[ControlsLayout.BUTTONS.length];
        for (int i = 0; i < ids.length; i++) ids[i] = ControlsLayout.BUTTONS[i].id;
        s.row("Working now", ControlsHealth.readyCount(ids, f) + " of " + ids.length + " controls can act on this film");
        for (ControlsLayout.Button b : ControlsLayout.BUTTONS) {
            int zone = controlsConfig == null ? b.home : controlsConfig.forOrientation(portraitNow()).zoneOf(b.id);
            String where = zone < 0 ? "in More" : ControlsLayout.ZONE_NAMES[Math.min(zone, ControlsLayout.ZONE_NAMES.length - 1)];
            String state = ControlsHealth.describe(b.id, f);
            s.row(b.label, where + " · " + state);
        }
        return s;
    }

    /**
     * 0.8.0 A8-2: what the file says about itself, read on the device with no network of any kind. The title, year and
     * edition come from the name (or the tags, when the name is useless), and the line under them states plainly that
     * nothing was looked up -- because "it just knew the film" is exactly the claim a user should be able to check.
     */
    /**
     * A8-6 "The Six Questions", live: what this session actually measured, answered from the facts the app already has.
     * A question whose cause is not present is not shown at all -- the card only speaks when it has a measurement.
     */
    private DetailsView.Section answersSection() {
        DetailsView.Section s = new DetailsView.Section("The Six Questions \u00b7 0.8.0");
        SixQuestions.Facts f = sixFacts();
        int shown = 0;
        for (int i = 0; i < SixQuestions.QUESTIONS.length; i++) {
            SixQuestions.Answer a = SixQuestions.ask(i, f);
            if (SixQuestions.FIX_NONE.equals(a.fix)) continue;
            s.row(SixQuestions.QUESTIONS[i], a.sentence);
            shown++;
        }
        if (shown == 0) s.note("Nothing measured in this session matches a known cause.");
        return s;
    }

    /** The display's own peak luminance in nits, or 0 when the display does not report one (0.13.7, DG-4). */
    private int panelPeakNits() {
        try {
            android.view.Display d = getDisplay();
            if (d != null) {
                android.view.Display.HdrCapabilities hc = d.getHdrCapabilities();
                if (hc != null && hc.getDesiredMaxLuminance() > 0) return Math.round(hc.getDesiredMaxLuminance());
            }
        } catch (RuntimeException ignored) { }
        return 0;
    }

    /** 0.13.7 (DG-5): the bit depth the app's own decoder reports for the stream it is decoding, or -1. */
    private int decoderBitDepthHint() {
        in.roomstage.player.video.FfVideoDecoder d = in.roomstage.player.video.FfVideo.active;
        return d != null && appDecoderActive() ? d.bitDepth : -1;
    }

    /** The facts this activity can measure honestly: panel, content peak, tone mapping, and whether DV is showing. */
    private SixQuestions.Facts sixFacts() {
        SixQuestions.Facts f = new SixQuestions.Facts();
        VideoGl.Plan pl = currentPlan();
        // 0.13.7 (GOAL I, DG-4): real numbers or none. The panel figure is the display's own desired-max
        // luminance (420 on the owner's phone), never the tone-map plan's never-assigned 250 default; the
        // content peak is what the file declares (0 = unknown), never the 1000 planning default.
        f.panelNits = panelPeakNits();
        f.contentPeakNits = videoFormat == null ? 0 : Math.round(PicturePlan.peakNitsMeasured(videoFormat));
        f.toneMapped = pl.toneMap;
        f.dvTitle = videoFormat != null && DvCompat.describe(videoFormat) != null;
        String now = hdrShowingNow();
        f.dvShowing = now != null && now.toLowerCase(java.util.Locale.US).contains("dolby");
        return f;
    }

    /**
     * A1-7 "Satellite Surrounds", live as a prototype. The card says which role this phone is playing, what has been
     * sent or played, and the honest limit: sync was measured in one simulated process, not between two real phones.
     */
    private DetailsView.Section satelliteSection() {
        DetailsView.Section s = new DetailsView.Section("Satellite surrounds \u00b7 0.8.0 prototype");
        if (!prefs.satelliteOn()) {
            s.note("Off. Turn it on in Audio settings to send the two rear channels to another phone on your Wi-Fi.");
            return s;
        }
        s.row("This phone", "recv".equals(prefs.satelliteMode()) ? "satellite (receiving the rear pair)" : "master (sending the rear pair)");
        s.row("Status", satellite.line());
        // UI-4: the playout buffer, in milliseconds of rear-channel audio actually in flight
        in.roomstage.player.dsp.SatelliteTap tap = processor == null ? null : processor.satelliteTap;
        s.row("Playout buffer", tap == null ? "not tapping \u00b7 nothing is queued for the rear pair"
                : (tap.pending() * tap.blockFrames() * 1000L / 48000L) + " ms of rear-channel audio in flight");
        s.note("Prototype: the clock-offset estimate, the 60 ms playout window and the drop counting are measured (5 ms worst"
            + " error over 30 simulated minutes), but two real phones over your own Wi-Fi is a test only your room can run.");
        return s;
    }

    /** Starts or stops the laboratory transport; a no-op when the switches have not changed. */
    private void applySatelliteConfig() {
        String want = prefs.satelliteOn() ? prefs.satelliteMode() : "off";
        if (want.equals(satelliteApplied)) return;
        satelliteApplied = want;
        if (!"send".equals(want)) {
            if (satellite.running()) satellite.stop();
            processor.satelliteTap = null;
        }
        if (!"recv".equals(want) && satelliteSink != null) {
            satelliteSink.close();
            satelliteSink = null;
        }
        if ("send".equals(want)) {
            processor.satelliteTap = satellite.tap();
            satellite.startMaster("255.255.255.255", in.roomstage.player.dsp.SatelliteNet.PORT);
        } else if ("recv".equals(want)) {
            processor.satelliteTap = null;
            if (satelliteSink == null) {
                SatelliteSink s = new SatelliteSink();
                if (s.open()) satelliteSink = s;
                else s.close();
            }
            satellite.setSink(satelliteSink);
            satellite.startSatellite(in.roomstage.player.dsp.SatelliteNet.PORT);
        }
    }

    /** A7-1 "Film Budget", live: from the drain this session measured, how long is left. Nothing else is guessed. */
    private DetailsView.Section budgetSection() {
        DetailsView.Section s = new DetailsView.Section("The Film Budget \u00b7 0.8.0");
        double perHour = battery.pctPerHour();
        int pct = 0;
        try {
            android.os.BatteryManager bm = (android.os.BatteryManager) getSystemService(BATTERY_SERVICE);
            if (bm != null) pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (RuntimeException e) {
            Logx.quiet("budget: battery capacity unavailable", e);
        }
        if (perHour > 0.5 && pct > 0) {
            // both figures scaled the same way (percent -> deci-units, per hour -> per minute), so the ratio is the answer
            float minutes = FilmBudget.forecastMinutes(pct * 10f, (float) (perHour / 6.0));
            s.note(FilmBudget.forecastLine(minutes));
            s.note("Measured drain: " + String.format(java.util.Locale.US, "%.1f", perHour) + " % of the battery per hour, "
                + pct + " % left. The forecast is this session's own measurement, not a guess from the mode.");
        } else {
            s.note("Measuring the drain: this needs three minutes of playback before it will quote a number.");
        }
        return s;
    }

    private DetailsView.Section librarySection(String name) {
        DetailsView.Section s = new DetailsView.Section("The Library \u00b7 read offline");
        if (name == null || name.trim().isEmpty()) return s;
        OfflineMeta.Meta m = OfflineMeta.parse(name, null, null);
        s.row("Title", m.title.isEmpty() ? "not in the name or the tags" : m.title);
        s.row("Year", m.year > 0 ? String.valueOf(m.year) : "not in the name");
        s.row("Edition", m.edition.isEmpty() ? "theatrical, or not stated" : m.edition);
        if (!m.quality.isEmpty() || !m.source.isEmpty())
            s.row("Copy", (m.quality.isEmpty() ? "unknown resolution" : m.quality)
                + (m.source.isEmpty() ? "" : " \u00b7 " + m.source));
        s.note("Read from the file name on this device. Nothing was sent anywhere: 0 network calls during playback.");
        return s;
    }

    private DetailsView.Section hdrSection() {
        DetailsView.Section s = new DetailsView.Section("HDR");
        Format f = videoFormat;
        if (f == null) return s;
        VideoProbe.Result r = VideoProbe.current;
        ColorInfo ci = f.colorInfo;
        String dv = DvCompat.describe(f);
        String fmt = dv != null ? "Dolby Vision" : r != null && r.hdr10plus ? "HDR10+" : ci != null && ci.colorTransfer == C.COLOR_TRANSFER_ST2084 ? "HDR10 (PQ)"
            : ci != null && ci.colorTransfer == C.COLOR_TRANSFER_HLG ? "HLG" : VideoInfoText.isHdr(f) ? "HDR" : "SDR";
        s.row("Format", fmt);
        if (dv != null) s.row("Dolby Vision", dv);
        if (r != null && VideoInfoText.isHdr(f)) s.row("HDR10+ metadata", r.hdr10plus ? "yes (dynamic)" : r.scanned > 0 ? "no (first " + r.scanned + " frames checked)" : "checking\u2026");
        String st = ci != null ? VideoInfoText.staticHdr(ci.hdrStaticInfo) : "";
        s.row("Static metadata", st.isEmpty() ? (VideoInfoText.isHdr(f) ? "not in the file" : null) : st);
        String disp = displayHdrTypes();
        s.row("This screen", disp == null || disp.isEmpty() ? "SDR only" : "HDR " + disp);
        if (VideoInfoText.isHdr(f)) s.row("Showing HDR now", hdrShowingNow() + hdrAskedLine());
        if (VideoInfoText.isHdr(f)) s.row("HDR mode request", hdrAskWhy()); // 0.4.47: asked, and why not
        // 0.4.7: the video path, stage by stage (where frames go and what happens to the Dolby Vision data)
        if (dv != null || r.dvRpu || VideoPath.c.decRpu > 0 || !VideoPath.c.decoderErrors.isEmpty()) {
            String auto = current == null ? null : prefs.dvAutoFor(current.toString());
            if (auto != null) s.row("HDR10 safety net", "on for this video \u00b7 " + auto + " \u00b7 \"Try Dolby Vision again\" below");
            else if (DvCompat.fallbackActive) s.row("HDR10 for this video", "on (chosen) \u00b7 \"Try Dolby Vision again\" below");
            for (String[] row : VideoPath.rows()) s.row(row[0], row[1]);
            // 0.4.50 (register C1): the counters are per process, so when another player has taken them over, say so
            if (mySession != 0 && VideoPath.owner() != mySession)
                s.row("Counters", "belong to session #" + VideoPath.owner() + ", not this video (#" + mySession
                    + ") \u00b7 background playback is writing them; the numbers above are not this video's");
            else if (mySession != 0) s.row("Counters", "session #" + mySession);
        }
        return s;
    }

    private DetailsView.Section audioSection() {
        DetailsView.Section s = new DetailsView.Section("Audio");
        Format f = audioFormat;
        if (f == null) { s.note("No audio track playing."); return s; }
        s.row("Codec", codecName(f.sampleMimeType) + (f.codecs != null ? "  (" + f.codecs + ")" : ""));
        s.row("Channels", channelLabel(f.channelCount) + (f.channelCount > 2 ? "  (" + f.channelCount + " channels)" : ""));
        if (f.sampleRate > 0) s.row("Sample rate", String.format(Locale.US, "%.1f kHz", f.sampleRate / 1000f));
        s.row("Bitrate", kbps(f.averageBitrate > 0 ? f.averageBitrate : f.bitrate));
        s.row("Language", (f.language == null ? "" : new Locale(f.language).getDisplayLanguage(Locale.ENGLISH)) + (f.label != null ? (f.language == null ? "" : " \u00b7 ") + f.label : ""));
        s.row("Decoder", audioDecoder + (audioDecoder.toLowerCase(Locale.US).contains("ffmpeg") ? "  (FFmpeg)" : ""));
        s.row("Output", Prefs.MODE_NAMES[mode] + (prefs.autoMode() ? " (auto)" : ""));
        s.row("AudioTrack", audioTrackInfo + (underruns > 0 ? " \u00b7 underruns " + underruns : ""));
        String foldLine = foldStatusLine();   // 0.13.1
        DiscreteRenderer.Processor dp = engine == null ? null : engine.discreteRenderer();
        if (foldLine != null) s.row("Fold", foldLine);
        if (mode != Prefs.MODE_DIRECT && engine != null && processor != null && processor.processing) {
            RoomStageEngine.Settings st = engine.settings();
            s.row("Phoenix chain", engine.layoutLabel());
            s.row("Whisper Lift", in.roomstage.player.dsp.WhisperLift.NAMES[st.whisper] + (st.whisper > 0 ? String.format(Locale.US, " \u00b7 now %+.1f dB", engine.whisperLiftDb()) : ""));
            s.row("Dynamics", "Leveler " + (st.dynamics.leveler ? "on" : "off") + " \u00b7 Clarity " + (st.clarity.enabled ? "on" : "off") + " \u00b7 " + boostLine());
            // 0.4.7: moved here from the info overlay
            s.row("Top / LFE", "Top " + (st.top ? "on" : "off") + " \u00b7 LFE " + (st.lfe ? "Standard" : "Off"));
            if (engine.channels() > 2 && !st.layout.isDefault()) s.row("Layout", String.valueOf(st.layout));
            float headroomEst = dp != null && Float.isFinite(dp.lastEstimate) ? dp.lastEstimate : engine.diagChainPeak;
            s.row("DSP load", String.format(Locale.US, "avg %.0f \u00b5s / max %.0f \u00b5s per 5.33 ms block \u00b7 slow blocks %d \u00b7 limiter %.1f dB \u00b7 headroom est %.2f",
                engine.diagAvgUs, engine.diagMaxUs, engine.diagSlowBlocks, engine.limiterReductionDb(), headroomEst));
            if (dp != null) {
                String headroomMode = dp.headroomMode == DiscreteRenderer.Bank.HEADROOM_LINEAR ? "maximum/linear" : "power";
                String told = Float.isFinite(dp.lastEstimate) ? String.format(Locale.US, "told %.2f", dp.lastEstimate) : "told: measuring";
                String real = Float.isFinite(dp.lastRealGain) ? String.format(Locale.US, "measured/bounded gain %.2f", dp.lastRealGain) : "gain: not measured";
                String correction = !dp.corrected ? "off" : dp.headroomMode == DiscreteRenderer.Bank.HEADROOM_POWER ? "on" : "on (inactive in linear mode)";
                s.row("Discrete headroom", headroomMode + " · content-aware " + correction + " · " + told + " · " + real);
            }
        }
        return s;
    }

    private DetailsView.Section subtitleSection() {
        DetailsView.Section s = new DetailsView.Section("Subtitles");
        if (player != null) {
            int n = 0;
            for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_TEXT) continue;
                for (int i = 0; i < g.length; i++) {
                    Format f = g.getTrackFormat(i);
                    n++;
                    String lang = f.language == null ? "unknown language" : new Locale(f.language).getDisplayLanguage(Locale.ENGLISH);
                    String kind = f.sampleMimeType == null ? "" : f.sampleMimeType.replace("application/", "").replace("text/", "");
                    if (f.codecs != null && kind.contains("media3-cues")) kind = f.codecs.replace("application/", "").replace("text/", "");
                    s.row("Track " + n, lang + (f.label != null ? " \u00b7 " + f.label : "") + (kind.isEmpty() ? "" : " \u00b7 " + kind) + (g.isTrackSelected(i) ? "  \u2713 showing" : ""));
                }
            }
            if (n == 0) s.note("No subtitle tracks in the file.");
        }
        if (ext != null) s.row("External", ext.name + " \u00b7 " + ext.charset + " \u00b7 delay " + ExternalSubtitles.delayLabel(ext.delayMs));
        return s;
    }

    private DetailsView.Section readingSection() {
        DetailsView.Section s = new DetailsView.Section("Reading");
        String st = MkvTolerant.status;
        if (st.isEmpty() && MkvTolerant.readLogSize() == 0) return s; // nothing unusual: no card
        if (!st.isEmpty()) s.row("Status", st);
        s.row("Recovered", MkvTolerant.recovered > 0 ? MkvTolerant.recovered + " read errors fixed by reading the cluster again (nothing skipped)" : null);
        s.row("Skipped", MkvTolerant.skipped > 0 ? MkvTolerant.skipped + " unreadable stretches" : null);
        String log = MkvTolerant.readLog();
        if (!log.isEmpty()) s.row("Log", log);
        s.note("A skip on a file that is completely downloaded means the bytes there could not be read as video/audio (often a download "
            + "with a bad piece; re-downloading fixes it). Please share this card if it happens on a file that plays elsewhere.");
        return s;
    }

    private void codecDialog() {
        String report;
        try { report = CodecReport.build(this); } catch (Throwable e) { report = "Report failed: " + e; }
        final String text = report + "\n" + diagnostics();
        try {
            File f = new File(getExternalFilesDir(null), "codec-report.txt");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(text.getBytes(StandardCharsets.UTF_8)); }
        } catch (Exception ignored) { }
        TextView t = new TextView(this);
        t.setText(text);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(10);
        t.setTextIsSelectable(true);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this).setTitle("Device codec report").setView(sv)
            .setPositiveButton("Share", (d, w) -> {
                Intent s = new Intent(Intent.ACTION_SEND);
                s.setType("text/plain");
                s.putExtra(Intent.EXTRA_SUBJECT, "Phoenix Player codec report");
                s.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(s, "Share report"));
            })
            .setNegativeButton("Close", null).show();
    }

    private void channelTestDialog() {
        final String[] files = {"channel-test-5.1.flac", "channel-test-7.1.flac", "channel-test-stereo.flac"};
        new AlertDialog.Builder(this).setTitle("Channel identification test")
            .setItems(new String[]{"5.1 (6 channels)", "7.1 (8 channels)", "Stereo"}, (d, w) -> {
                new AlertDialog.Builder(this).setTitle("How to listen").setMessage(
                    "Each channel plays in turn after N beeps (N = channel):\n\n"
                    + "1 Front L · 2 Front R · 3 Centre · 4 LFE (rumble) · 5 Surround L · 6 Surround R"
                    + (w == 1 ? " · 7 Side L · 8 Side R\n(7.1: 5/6 back, 7/8 side)" : "")
                    + "\n\nEach sound should come from that direction.")
                    .setPositiveButton("Play", (d2, w2) -> open(Uri.parse("asset:///" + files[w]), false)).show();
            }).show();
    }

    // ------------------------------------------------------------------ 0.2.4 subtitle style
    private void loadSubStyle() {
        subs.textColor = SubtitleStyle.color(prefs.subColor());
        subs.outlineColor = SubtitleStyle.outlineColor(prefs.subOutlineColor());
        subs.outline = SubtitleStyle.outline(prefs.subOutline());
        subs.shadow = prefs.subShadow();
        subs.bold = prefs.subBold();
        subs.fontIndex = prefs.subFont();
        subs.pgsScale = prefs.pgsScale();
        subs.pgsFollow = prefs.pgsFollow();
        subs.applyStyle();
    }

    private interface IntSink { void set(int v); }

    /** Labelled single-choice row (horizontal radio buttons, scrolls if needed). */
    private void choice(LinearLayout parent, String label, String[] names, int sel, IntSink sink) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setPadding(0, dp(10), 0, 0);
        parent.addView(t);
        RadioGroup g = new RadioGroup(this);
        g.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < names.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(names[i]);
            rb.setId(2000 + i);
            g.addView(rb);
        }
        g.check(2000 + Math.max(0, Math.min(names.length - 1, sel)));
        g.setOnCheckedChangeListener((gr, id) -> sink.set(id - 2000));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(g);
        parent.addView(hs);
    }

    private void subtitleStyleSection(LinearLayout l) {
        TextView h = new TextView(this);
        h.setText("\nText style (SRT / ASS / VTT)");
        h.setTypeface(Typeface.DEFAULT_BOLD);
        l.addView(h);
        choice(l, "Colour", SubtitleStyle.COLOR_NAMES, prefs.subColor(), v -> { prefs.putInt("subColor", v); loadSubStyle(); });
        slider(l, "Outline width", "%.0f %% of text size", 0, SubtitleStyle.MAX_OUTLINE * 100, 1, prefs.subOutline() * 100,
            v -> { prefs.put("subOutline", v / 100f); loadSubStyle(); });
        choice(l, "Outline colour", SubtitleStyle.OUTLINE_NAMES, prefs.subOutlineColor(), v -> { prefs.putInt("subOutlineColor", v); loadSubStyle(); });
        choice(l, "Font", SubtitleStyle.FONT_NAMES, prefs.subFont(), v -> { prefs.putInt("subFont", v); loadSubStyle(); });
        sw(l, "Bold", prefs.subBold(), (b, v) -> { prefs.put("subBold", v); loadSubStyle(); });
        sw(l, "Drop shadow", prefs.subShadow(), (b, v) -> { prefs.put("subShadow", v); loadSubStyle(); });
        TextView h2 = new TextView(this);
        h2.setText("\nPGS image subtitles (Blu-ray)");
        h2.setTypeface(Typeface.DEFAULT_BOLD);
        l.addView(h2);
        final SeekBar[] pg = new SeekBar[1];
        CheckBox same = new CheckBox(this);
        same.setText("PGS size follows the text size");
        same.setChecked(prefs.pgsScale() <= 0);
        l.addView(same);
        pg[0] = slider(l, "PGS size", "%.0f %%", 30, 300, 5, prefs.pgsScale() > 0 ? prefs.pgsScale() * 100 : prefs.subtitleScale() * 100,
            v -> { if (!same.isChecked()) { prefs.put("pgsScale", v / 100f); loadSubStyle(); } });
        pg[0].setEnabled(!same.isChecked());
        same.setOnCheckedChangeListener((b, v) -> {
            pg[0].setEnabled(!v);
            prefs.put("pgsScale", v ? 0f : (30 + pg[0].getProgress() * 5) / 100f);
            loadSubStyle();
        });
        sw(l, "Image subtitles (PGS) follow the height", prefs.pgsFollow(), (b, v) -> { prefs.put("pgsFollow", v); loadSubStyle(); });
    }

    // ------------------------------------------------------------------ 0.2.4 sync (subtitle delay for any track, audio delay)
    private void syncDialog() {
        LinearLayout l = column();
        final boolean[] rebuild = {false};
        TextView sv = new TextView(this);
        sv.setTextSize(22);
        sv.setGravity(Gravity.CENTER);
        TextView av = new TextView(this);
        av.setTextSize(22);
        av.setGravity(Gravity.CENTER);
        Runnable show = () -> {
            sv.setText("Subtitles " + ExternalSubtitles.delayLabel(subDelayMs));
            av.setText("Audio " + ExternalSubtitles.delayLabel(prefs.audioDelayMs()));
        };
        show.run();
        TextView h1 = new TextView(this);
        h1.setText("Subtitle delay \u2014 this video. + = later");
        l.addView(h1);
        l.addView(sv);
        long[] ss = {-1000, -100, -50, 50, 100, 1000};
        String[] sn = {"−1 s", "−0.1", "−0.05", "+0.05", "+0.1", "+1 s"};
        LinearLayout r1 = new LinearLayout(this);
        for (int i = 0; i < ss.length; i++) {
            final long st = ss[i];
            Button b = new Button(this);
            b.setText(sn[i]);
            b.setAllCaps(false);
            b.setOnClickListener(v -> {
                subDelayMs = Math.max(-600000, Math.min(600000, subDelayMs + st));
                if (current != null) prefs.subDelayMs(currentKey, subDelayMs);
                if (rf != null && !rf.textRenderers.isEmpty()) for (OffsetRenderer r : rf.textRenderers) r.setOffsetUs(-subDelayMs * 1000);
                else rebuild[0] = true;
                show.run();
            });
            r1.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        l.addView(r1);
        TextView h2 = new TextView(this);
        h2.setText("\nAudio delay \u2014 all videos (Bluetooth lag). + = sound later");
        l.addView(h2);
        l.addView(av);
        long[] as = {-100, -10, 10, 100};
        String[] an = {"−100 ms", "−10", "+10", "+100 ms"};
        LinearLayout r2 = new LinearLayout(this);
        for (int i = 0; i < as.length; i++) {
            final long st = as[i];
            Button b = new Button(this);
            b.setText(an[i]);
            b.setAllCaps(false);
            b.setOnClickListener(v -> {
                long d = Math.max(-1000, Math.min(1000, prefs.audioDelayMs() + st));
                prefs.audioDelayMs(d);
                if (rf != null && !rf.videoRenderers.isEmpty()) for (OffsetRenderer r : rf.videoRenderers) r.setOffsetUs(d * 1000);
                else rebuild[0] = true;
                show.run();
            });
            r2.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        l.addView(r2);
        Button reset = new Button(this);
        reset.setText("Reset both to 0");
        reset.setAllCaps(false);
        reset.setOnClickListener(v -> {
            subDelayMs = 0;
            if (current != null) prefs.subDelayMs(currentKey, 0);
            prefs.audioDelayMs(0);
            if (rf != null) { for (OffsetRenderer r : rf.textRenderers) r.setOffsetUs(0); for (OffsetRenderer r : rf.videoRenderers) r.setOffsetUs(0); }
            show.run();
        });
        l.addView(reset);
        TextView note = new TextView(this);
        note.setText("Changes apply live (the first change re-buffers once).");
        note.setPadding(0, dp(8), 0, 0);
        l.addView(note);
        AlertDialog d = showLive("Sync", l);
        d.setOnDismissListener(x -> { if (rebuild[0] && player != null) rebuildKeepingPosition(); });
    }

    // ------------------------------------------------------------------ 0.2.4 touch gestures (opt-in)
    private void gesturesDialog() {
        LinearLayout l = column();
        TextView t = new TextView(this);
        t.setText("All off: a tap shows or hides the controls.");
        l.addView(t);
        sw(l, "Pinch to zoom, two fingers to move", prefs.gPinch(), (b, v) -> prefs.put("gPinch", v));
        sw(l, "Double-tap: left −10 s, right +10 s, middle pause", prefs.gDoubleTap(), (b, v) -> prefs.put("gDoubleTap", v));
        sw(l, "Swipe up/down: brightness (left), volume (right)", prefs.gSwipe(), (b, v) -> prefs.put("gSwipe", v));
        sw(l, "Swipe left/right to seek", prefs.gSeek(), (b, v) -> prefs.put("gSeek", v));
        TextView n = new TextView(this);
        n.setText("Swipes from the screen edges stay with Android. Brightness is for this app only.\n\n"
            + "A left/right swipe moves the picture by 90 s for a full screen width, whatever the film's length: a tenth "
            + "of the screen is 9 s, half a screen is 45 s. Small nudges under 2 % do nothing. For a big jump use the "
            + "progress bar.");
        n.setPadding(0, dp(8), 0, 0);
        l.addView(n);
        showLive("Touch gestures", l);
    }

    private void buildGestures() {
        gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                scrollMode = 0;
                pinched = false;
                return true;
            }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (!prefs.gDoubleTap()) setControlsVisible(controls.getVisibility() != View.VISIBLE);
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (prefs.gDoubleTap()) setControlsVisible(controls.getVisibility() != View.VISIBLE);
                return true;
            }
            @Override public void onLongPress(MotionEvent e) {   // 0.13.0 #14: the video had no long press at all
                chronoPress();
            }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (!prefs.gDoubleTap() || player == null) return false;
                float x = e.getX() / Math.max(1, root.getWidth());
                if (x < 1f / 3) { seekBy(-10000); showOsd("−10 s"); }
                else if (x > 2f / 3) { seekBy(10000); showOsd("+10 s"); }
                else { if (player.isPlaying()) { player.pause(); showOsd("Paused"); } else { player.play(); showOsd("Play"); } }
                return true;
            }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (e1 == null || pinched || e2.getPointerCount() > 1 || (pinch != null && pinch.isInProgress())) return false;
                float w = Math.max(1, root.getWidth()), h = Math.max(1, root.getHeight());
                float tx = e2.getX() - e1.getX(), ty = e2.getY() - e1.getY();
                if (scrollMode == 0) {
                    float edge = dp(28);
                    if (e1.getX() < edge || e1.getX() > w - edge || e1.getY() < edge * 2 || e1.getY() > h - edge * 2) { scrollMode = -1; return false; }
                    if (Math.abs(tx) > Math.abs(ty)) scrollMode = prefs.gSeek() && player != null && player.getDuration() > 0 ? 3 : -1;
                    else if (prefs.gSwipe()) {
                        scrollMode = e1.getX() < w / 2 ? 1 : 2;
                        startY0 = e1.getY();
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        startBrightness = lp.screenBrightness >= 0 ? lp.screenBrightness : systemBrightness();
                        AudioManager am = getSystemService(AudioManager.class);
                        startVolume = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 0;
                    } else scrollMode = -1;
                    if (scrollMode == 3) seekStart = player.getCurrentPosition();
                }
                if (scrollMode == 1) {
                    float b = Math.max(.01f, Math.min(1f, startBrightness - ty / (h * .7f)));
                    b = Math.round(b * 100f) / 100f; // A6-3: 1 % steps, one tick per step
                    hapticAt(Math.round(b * 100f));
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = b;
                    getWindow().setAttributes(lp);
                    showOsd(String.format(Locale.US, "Brightness %d %%", Math.round(b * 100)));
                } else if (scrollMode == 2) {
                    AudioManager am = getSystemService(AudioManager.class);
                    if (am != null) {
                        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int v = Math.max(0, Math.min(max, startVolume + Math.round(-ty / (h * .7f) * max)));
                        hapticAt(max <= 0 ? 0 : Math.round(100f * v / max)); // A6-3: 1 % of the range
                        try { if (v != am.getStreamVolume(AudioManager.STREAM_MUSIC)) am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0); } catch (RuntimeException ignored) { }
                        showOsd("Volume " + v + " / " + max);
                    }
                } else if (scrollMode == 3) {
                    long d = player.getDuration();
                    // 0.13.1: the seek and its label come from the same function. Before this the label said ninety
                    // seconds a screen while the seek was scaled to the whole film — minutes per drag on a long film.
                    long delta = GestureZones.seekDelta(tx, (int) w);
                    seekTarget = Math.round(GestureZones.seekTarget(seekStart, tx, (int) w, d, seekCutsMs(d), 1000f));
                    showOsd((delta >= 0 ? "+" : "−") + fmtTime(Math.abs(delta)) + "\n" + fmtTime(seekTarget) + " / " + fmtTime(d));
                }
                return true;
            }
        });
        pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                pinched = true;
                lastFocusX = d.getFocusX();
                lastFocusY = d.getFocusY();
                return true;
            }
            @Override public boolean onScale(ScaleGestureDetector d) {
                VideoGeometry.zoom(geo, d.getScaleFactor());
                VideoGeometry.pan(geo, (d.getFocusX() - lastFocusX) / Math.max(1, root.getWidth()), (d.getFocusY() - lastFocusY) / Math.max(1, root.getHeight()));
                lastFocusX = d.getFocusX();
                lastFocusY = d.getFocusY();
                videoBox.requestLayout();
                showOsd(String.format(Locale.US, "Zoom %.0f %%", Math.sqrt(geo.sx * geo.sy) * 100));
                return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector d) { saveGeo(); }
        });
    }

    private void endGesture() {
        if (scrollMode == 3 && seekTarget >= 0 && player != null) player.seekTo(seekTarget);
        seekTarget = -1;
        scrollMode = 0;
    }

    private float systemBrightness() {
        try { return Math.max(.05f, Math.min(1f, Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS) / 255f)); }
        catch (Exception e) { return .5f; }
    }

    private void showOsd(String text) {
        osd.setText(text);
        osd.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideOsd);
        ui.postDelayed(hideOsd, 900);
    }

    @Override
    public void onBackPressed() {
        if (controlsEditor != null) { ((ViewGroup) controlsEditor.view().getParent()).removeView(controlsEditor.view()); controlsEditor = null; scheduleHide(); return; } // 0.4.7
        if (locked) { // touch lock also blocks Back (like MX Player); unlock with the on-screen button
            unlockButton.setVisibility(View.VISIBLE);
            ui.removeCallbacks(hideUnlock);
            ui.postDelayed(hideUnlock, 3000);
            return;
        }
        if (panelOpen()) { closePanel(); return; }
        super.onBackPressed();
    }

    private void setLocked(boolean on) {
        locked = on;
        if (on) {
            setControlsVisible(false);
            unlockButton.setVisibility(View.VISIBLE);
            ui.removeCallbacks(hideUnlock);
            ui.postDelayed(hideUnlock, 2500);
            showOsd("Screen locked");
        } else {
            unlockButton.setVisibility(View.GONE);
            setControlsVisible(true);
        }
        updateInfoVisibility();
    }

    // ------------------------------------------------------------------ 0.2.4 picture-in-picture
    private boolean pipSupported() {
        return getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private PictureInPictureParams pipParams() {
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
        if (player != null) {
            VideoSize vs = player.getVideoSize();
            if (vs.width > 0 && vs.height > 0) {
                float ar = Math.max(1 / 2.39f, Math.min(2.39f, vs.width * vs.pixelWidthHeightRatio / vs.height)); // Android's PiP limits
                b.setAspectRatio(new Rational(Math.round(ar * 1000), 1000));
            }
        }
        boolean playing = player != null && player.isPlaying();
        List<RemoteAction> acts = new ArrayList<>();
        acts.add(pipAction(1, android.R.drawable.ic_media_rew, "−10 s"));
        acts.add(pipAction(2, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, playing ? "Pause" : "Play"));
        acts.add(pipAction(3, android.R.drawable.ic_media_ff, "+10 s"));
        b.setActions(acts);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(prefs.autoPip() && playing);
            b.setSeamlessResizeEnabled(true);
        }
        return b.build();
    }

    private RemoteAction pipAction(int cmd, int icon, String title) {
        Intent i = new Intent(ACTION_PIP).setPackage(getPackageName()).putExtra("cmd", cmd);
        PendingIntent pi = PendingIntent.getBroadcast(this, cmd, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new RemoteAction(Icon.createWithResource(this, icon), title, title, pi);
    }

    private void updatePip() {
        if (!pipSupported()) return;
        if (inPip || Build.VERSION.SDK_INT >= 31) { // 12+: keeps auto-enter in step with the setting and the play state
            try { setPictureInPictureParams(pipParams()); } catch (Exception ignored) { }
        }
    }

    private void enterPip() {
        if (!pipSupported()) { Toast.makeText(this, "Picture-in-picture is not available on this device", Toast.LENGTH_LONG).show(); return; }
        if (player == null) return;
        try { enterPictureInPictureMode(pipParams()); }
        catch (Exception e) { Toast.makeText(this, "Picture-in-picture is turned off for this app in Android settings", Toast.LENGTH_LONG).show(); }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Android 12+ enters PiP by itself (setAutoEnterEnabled); Android 11 needs the explicit call
        if (Build.VERSION.SDK_INT < 31 && prefs.autoPip() && player != null && player.isPlaying() && pipSupported()) enterPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean in, Configuration cfg) {
        super.onPictureInPictureModeChanged(in, cfg);
        inPip = in;
        if (in) {
            controls.setVisibility(View.GONE);
            osd.setVisibility(View.GONE);
            unlockButton.setVisibility(View.GONE);
        } else immersive();
        updateInfoVisibility();
        updatePip();
    }

    // ------------------------------------------------------------------ 0.2.4 sleep timer
    private void sleepDialog() {
        final int[] mins = {0, 15, 30, 45, 60, 90, 120};
        String[] names = new String[mins.length];
        for (int i = 0; i < mins.length; i++) names[i] = mins[i] == 0 ? "Off" : mins[i] + " minutes";
        new AlertDialog.Builder(this).setTitle("Sleep timer (pauses playback)").setItems(names, (d, w) -> {
            ui.removeCallbacks(sleepFire);
            if (mins[w] == 0) { sleepAtMs = 0; Toast.makeText(this, "Sleep timer off", Toast.LENGTH_SHORT).show(); }
            else {
                sleepAtMs = SystemClock.elapsedRealtime() + mins[w] * 60_000L;
                ui.postDelayed(sleepFire, mins[w] * 60_000L);
                Toast.makeText(this, "Playback pauses in " + mins[w] + " minutes", Toast.LENGTH_SHORT).show();
            }
            updateSleepButton();
        }).show();
    }

    private void sleepNow() {
        sleepAtMs = 0;
        if (player != null) { player.pause(); savePosition(); }
        updateSleepButton();
        Toast.makeText(this, "Sleep timer: paused", Toast.LENGTH_LONG).show();
    }

    private void updateSleepButton() {
        if (sleepButton == null) return;
        if (sleepAtMs == 0) { sleepButton.setText("Sleep"); return; }
        long left = Math.max(0, sleepAtMs - SystemClock.elapsedRealtime());
        sleepButton.setText("Sleep " + (left + 59_999) / 60_000 + " min");
    }

    // ------------------------------------------------------------------ 0.2.4 display refresh + battery
    private void displayDialog() {
        LinearLayout l = column();
        final TextView st = new TextView(this);
        st.setTypeface(Typeface.MONOSPACE);
        st.setText(displayLine());
        sw(l, "Match screen refresh to the video", prefs.matchRefresh(), (b, v) -> {
            prefs.put("matchRefresh", v);
            applyRefresh();
            st.setText(displayLine());
        }, this::openDisplaySettings); // 0.4.47: long press = the phone's own display settings
        l.addView(st);
        sw(l, "Picture-in-picture when leaving the app while playing", prefs.autoPip(), (b, v) -> { prefs.put("autoPip", v); updatePip(); });
        TextView n = new TextView(this);
        n.setText("Match saves battery (e.g. 48 Hz for films instead of 120 Hz); some phones show a short black flash when it switches. "
            + "If the line above says the screen did not change, set the phone's refresh rate to Default/dynamic.\n\n"
            // 0.4.47: the measured case. 24.000 fps at 90 Hz is 3.75 refreshes per frame, which no request can fix from
            // inside an app when the vendor list caps this app's rate; long-press this switch to open that page.
            + "Phones that cap each app's refresh rate (HyperOS, MIUI, some One UI builds) keep this app at 90 Hz whatever it asks for. "
            + "24.000 fps at 90 Hz is 3.75 refreshes per frame \u2014 visible judder in pans. The fix is on their side: add this app to the "
            + "high-refresh-rate list, or set the screen itself to 120/144 Hz. Long-press this switch to open the display settings.");
        n.setPadding(0, dp(8), 0, 0);
        l.addView(n);
        showLive("Display & battery", l);
    }

    /**
     * 0.4.47: the only lever left when a phone caps this app's refresh rate. Long-press on the match switch opens the
     * phone's own display page instead of the app pretending it can override a vendor feature.
     */
    private void openDisplaySettings() {
        try { startActivity(new android.content.Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS)); }
        catch (RuntimeException e) {
            Logx.quiet("open the display settings page", e); // 0.4.49 (C2)
            Toast.makeText(this, "This phone has no display settings page \u2014 open Settings \u2192 Display yourself.", Toast.LENGTH_LONG).show();
        }
    }

    private String displayLine() {
        Display d = getDisplay();
        String now = d == null ? "?" : String.format(Locale.US, "%.0f Hz", d.getRefreshRate());
        return "Screen now: " + now + (refreshStatus.isEmpty() ? "" : "\n" + refreshStatus);
    }

    private boolean refreshUsedEstimate, refreshFieldRate;

    /** 0.2.7.1: the picture rate is the field rate (bwdif in the software decoder, or the GPU deinterlacer). */
    private boolean fieldRateOutput() {
        if (videoDecoder != null && videoDecoder.startsWith("ffmpeg-")) {
            in.roomstage.player.video.FfVideoDecoder d = in.roomstage.player.video.FfVideo.active;
            return d != null && d.deinterlace && (d.interlacedSeen || PicturePlan.interlaced(videoFormat) == 1);
        }
        return vgl != null && vgl.plan.deint;
    }

    /** Applies (or clears) the preferred display mode for the current video frame rate. */
    private void applyRefresh() {
        Display d = getDisplay();
        if (d == null) return;
        int want = 0;
        float wantHz = 0;
        refreshStatus = "";
        float fps = videoFormat != null ? videoFormat.frameRate : Format.NO_VALUE;
        boolean estimated = false;
        if (!(fps > 0) && videoFormat != null && VideoProbe.current.fpsEstimate > 0) { fps = VideoProbe.current.fpsEstimate; estimated = true; } // 0.2.6.1
        refreshUsedEstimate = estimated;
        // 0.2.7.1: deinterlaced output is one picture per field (59.94 for 29.97i): match that, never the frame rate
        // (the lowest multiple of 29.97 is 30 Hz, which would drop every second field)
        boolean fieldRate = fps > 0 && fieldRateOutput();
        refreshFieldRate = fieldRate;
        final float frameFps = fps;
        if (fieldRate) fps = fps * 2;
        if (prefs.matchRefresh()) {
            if (!(fps > 0)) refreshStatus = "Match: video frame rate unknown → system choice";
            else {
                Display.Mode cur = d.getMode();
                List<Display.Mode> same = new ArrayList<>();
                for (Display.Mode m : d.getSupportedModes())
                    if (m.getPhysicalWidth() == cur.getPhysicalWidth() && m.getPhysicalHeight() == cur.getPhysicalHeight()) same.add(m);
                float[] rates = new float[same.size()];
                for (int i = 0; i < rates.length; i++) rates[i] = same.get(i).getRefreshRate();
                // 0.4.52 (prompt part 5): 24 -> 48, 23.976 -> 48, 25 -> 50, 30 -> 60, 29.97 -> 60. That is 2x the source and
                // nothing else: the 0.4.47 escalation asked for the HIGHEST mode (144 Hz on the tablet) and abandoned the 48 Hz
                // the panel had already taken. A panel kept at 48 for 24.000 fps is a success, not something to escalate past.
                int i = nearestTo(rates, refreshTarget(fps));
                String what = fieldRate ? String.format(Locale.US, "%.3f fps interlaced = %.3f pictures/s deinterlaced", frameFps, fps) : String.format(Locale.US, "%.3f fps", fps);
                if (i >= 0) { want = same.get(i).getModeId(); wantHz = rates[i]; refreshStatus = String.format(Locale.US, "Match: %s%s → %.0f Hz requested", what, estimated ? " (from frame times)" : "", rates[i]); }
                else refreshStatus = String.format(Locale.US, "Match: no mode near %.0f Hz among %s → system choice", refreshTarget(fps), java.util.Arrays.toString(rates));
            }
        }
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        if (lp.preferredDisplayModeId != want || lp.preferredRefreshRate != wantHz) { lp.preferredDisplayModeId = want; lp.preferredRefreshRate = wantHz; getWindow().setAttributes(lp); }
        // 0.2.6.4: the window request alone is ignored by some systems (Xiaomi HyperOS kept 144 Hz). Also tell the video surface
        // its content frame rate with "change always" (Media3's own seamless-only call is switched off while matching is on).
        final float hintFps = prefs.matchRefresh() && fps > 0 && want != 0 ? fps : 0;
        setSurfaceFrameRate(hintFps);
        frameRateHintPending = hintFps > 0 && !applyFrameRateHint(hintFps); // 0.4.46: no surface yet -> not lost, waiting
        if (player != null) player.setVideoChangeFrameRateStrategy(prefs.matchRefresh() ? C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF : C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS);
        refreshRetried = false; // 0.4.47: a new video gets its own first ask and its own single retry
        if (frameRateHintPending) refreshStatus += " \u00b7 the frame-rate hint is waiting for the surface"; // 0.4.46 (B2)
        refreshWantHz = wantHz;
        refreshFps = fps;
        refreshBase = refreshStatus;
        ui.removeCallbacks(refreshVerify);
        if (wantHz > 0) ui.postDelayed(refreshVerify, 2500);
    }

    /** 0.4.52 (prompt part 5): 2x the film's rate, never above 60 — the table lives in DisplayRefresh, where it is tested. */
    private static float refreshTarget(float fps) { return DisplayRefresh.target(fps); }

    private static int nearestTo(float[] rates, float target) { return DisplayRefresh.nearest(rates, target); }

    private float refreshWantHz, refreshFps;
    private String refreshBase = "";

    private boolean refreshRetried; // 0.4.47: the second ask has been made (once per video, never a loop)

    /** 0.2.6.4: checks whether the screen really changed and says so (and whether the rate it kept is still even). */
    private final Runnable refreshVerify = () -> {
        Display d = getDisplay();
        if (d == null || refreshWantHz <= 0 || !prefs.matchRefresh()) return;
        float now = d.getRefreshRate();
        float[] modes = new float[d.getSupportedModes().length];
        for (int i = 0; i < modes.length; i++) modes[i] = d.getSupportedModes()[i].getRefreshRate();
        refreshStatus = refreshBase + " · " + DisplayRefresh.verdict(refreshFps, refreshWantHz, now, modes);
        escalateRefresh(d, now);
    };

    /**
     * 0.4.52 (prompt part 5). This replaces the 0.4.47 escalation, which asked the panel for the HIGHEST multiple of the
     * frame rate — that is where "24.000 fps → 144 Hz requested" came from while the panel was already sitting at 48 Hz,
     * which is exactly right for a 24.000 fps film. Now there is one retry, and it re-asserts the SAME target
     * ({@link #refreshTarget}) so a vendor that drops the first request gets a second identical one. It never asks for
     * anything above 60, and when the panel is already correct it does nothing at all.
     */
    private void escalateRefresh(Display d, float now) {
        float target = refreshTarget(refreshFps);
        if (!prefs.matchRefresh() || !(target > 0) || Math.abs(now - target) < 0.6f) return;
        if (refreshRetried) return; // one retry per video, never a loop
        refreshRetried = true;
        refreshWantHz = target;
        refreshBase = String.format(Locale.US, "Match: %.3f fps → %.0f Hz asked again (the panel is at %.0f Hz)",
            refreshFps, target, now);
        Logx.note(refreshBase);
        applyFrameRateHint(refreshFps);
        ui.removeCallbacks(refreshVerify);
        ui.postDelayed(refreshVerify, 2500);
        if (player != null) { // the surface hint alone is enough for most vendors; the window request is re-asserted once
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredRefreshRate = target;
            try { getWindow().setAttributes(lp); } catch (RuntimeException e) { Logx.quiet("request display mode " + Math.round(target) + " Hz (re-assert)", e); } // 0.4.49 (C2)
        }
    }

    /**
     * 0.4.46 (register B2): the hint used to be dropped in silence whenever the surface did not exist yet, and
     * applyRefresh() runs from the format change, which can precede surface creation — so the first video of a session
     * could lose its frame-rate hint entirely and nothing said so. The value is now remembered, flushed the moment the
     * surface is valid, and the overlay says so while it is waiting.
     */
    private float frameRateHintFps = -1f;
    private boolean frameRateHintPending;

    private void setSurfaceFrameRate(float fps) {
        frameRateHintFps = fps;
        applyFrameRateHint(fps);
    }

    /** Pushes the remembered hint at the surface. @return true when a valid surface was there to carry it. */
    private boolean applyFrameRateHint(float fps) {
        if (surface == null) return false;
        android.view.Surface s = surface.getHolder().getSurface();
        if (s == null || !s.isValid()) return false;
        try {
            if (Build.VERSION.SDK_INT >= 31) s.setFrameRate(fps, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, android.view.Surface.CHANGE_FRAME_RATE_ALWAYS);
            else s.setFrameRate(fps, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
            frameRateHintPending = false;
            return true;
        } catch (RuntimeException e) { Logx.quiet("Surface.setFrameRate(" + Math.round(fps) + ")", e); return false; } // 0.4.49 (C2)
    }

    private boolean charging;

    private void sampleBattery() {
        BatteryManager bm = getSystemService(BatteryManager.class);
        if (bm == null) return;
        charging = bm.isCharging();
        battery.sample(SystemClock.elapsedRealtime(), bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER), charging);
    }

    private String batteryLine() {
        BatteryManager bm = getSystemService(BatteryManager.class);
        String cur = "";
        if (bm != null) {
            long now = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            if (now != Long.MIN_VALUE && now != 0) cur = String.format(Locale.US, " · now %d mA (as reported)", Math.abs(now) > 20000 ? Math.abs(now) / 1000 : Math.abs(now));
        }
        return "Battery: " + battery.label(charging) + cur;
    }

    // ------------------------------------------------------------------ 0.2.4 recent files
    private void recentDialog() {
        final List<String> uris = Recents.list(prefs.recent());
        if (uris.isEmpty()) { Toast.makeText(this, "No recent videos yet", Toast.LENGTH_SHORT).show(); return; }
        String[] items = new String[uris.size()];
        for (int i = 0; i < items.length; i++) {
            Uri u = Uri.parse(uris.get(i));
            long pos = prefs.position(uris.get(i));
            items[i] = displayName(u) + (pos > 10000 ? "\n   continue at " + fmtTime(pos) : "");
        }
        new AlertDialog.Builder(this).setTitle("Recent (newest first)").setItems(items, (d, w) -> open(Uri.parse(uris.get(w)), true))
            .setNeutralButton("Clear list", (d, w) -> prefs.recent(""))
            .setNegativeButton("Close", null).show();
    }

    // ------------------------------------------------------------------ diagnostics
    private int pillTick;
    private int tickMs = 500;
    private long batteryAt;
    /**
     * UI tick while the app is visible. 0.4.0 battery: 2 Hz only while something on screen changes (controls, info, live
     * dialog); 1 Hz while playing with the controls hidden (refresh match, Dolby Vision check); every 2 s when idle or paused.
     */
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            boolean shown = controls != null && controls.getVisibility() == View.VISIBLE;
            boolean playing = player != null && player.isPlaying();
            placeInfo();
            boolean infoOn = infoShown();
            boolean live = boostStatus != null && boostStatus.isAttachedToWindow();
            if (shown && (pillTick++ & 3) == 0) updateStatusPills();
            if (videoFormat != null && !(videoFormat.frameRate > 0) && VideoProbe.current.fpsEstimate > 0 && !refreshUsedEstimate) applyRefresh(); // 0.2.6.1
            else if (videoFormat != null && fieldRateOutput() != refreshFieldRate) applyRefresh(); // 0.2.7.1
            if (playing) dvWatchdog(); else dvWatchMs = 0; // 0.2.6.2
            if (playing) sampleFrames(); // 0.4.52 (prompt part 4)
            if (player != null) {
                long d = player.getDuration(), p = player.getCurrentPosition();
                if (!seeking && shown) updateTimeUi(p, d > 0 ? d : 0); // 0.2.6.1: elapsed time also runs while the length is unknown (shows --:--)
                if (infoOn) info.setText(diagnostics());
                if (live) boostStatus.setText(engine != null && processor != null && processor.processing ? boostLine() : "(starts with playback)");
                long now = SystemClock.elapsedRealtime();
                if (batteryAt == 0 || now - batteryAt >= 30_000) { batteryAt = now; sampleBattery(); } // BatteryManager read only
                if (sleepAtMs != 0 && shown) updateSleepButton();
            } else {
                info.setText(idleText());
            }
            tickMs = playing ? (shown || infoOn || live ? 500 : 1000) : shown || live ? 500 : 2000;
            ui.postDelayed(this, tickMs);
        }
    };

    /** Start screen text (0.4.0: short; the error line only when there is one). */
    private String idleText() {
        return "Phoenix Player " + BuildInfo.VERSION + "\nTap the folder button to open a video" + (lastError.isEmpty() ? "" : "\n\n" + lastError);
    }

    /** 0.4.0: run the UI tick now (e.g. the controls just appeared after a slow tick). */
    private void tickNow() {
        if (!started) return;
        pillTick = 0;
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    // ------------------------------------------------------------------ 0.2.6 display HDR, end of video, folder browser, Blu-ray
    private Display display() {
        Display d = null;
        try { d = getDisplay(); } catch (RuntimeException e) { Logx.quiet("getDisplay()", e); } // 0.4.49 (C2)
        return d;
    }

    /** HDR types the screen supports ("HDR10 HLG …") or "" (cached 5 s). */
    private String displayHdrTypes() {
        long now = SystemClock.elapsedRealtime();
        if (hdrDisplayCache != null && now - hdrDisplayAt < 5000) return hdrDisplayCache;
        StringBuilder b = new StringBuilder();
        Display d = display();
        try {
            Display.HdrCapabilities hc = d == null ? null : d.getHdrCapabilities();
            if (hc != null) for (int t : hc.getSupportedHdrTypes()) {
                String n = t == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION ? "Dolby Vision" : t == Display.HdrCapabilities.HDR_TYPE_HDR10 ? "HDR10"
                    : t == Display.HdrCapabilities.HDR_TYPE_HLG ? "HLG" : t == Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS ? "HDR10+" : null;
                if (n != null && b.indexOf(n + " ") < 0 && !b.toString().endsWith(n)) b.append(b.length() > 0 ? " " : "").append(n);
            }
            if (hc != null && hc.getDesiredMaxLuminance() > 0) b.append(String.format(Locale.US, " · peak %.0f nits", hc.getDesiredMaxLuminance()));
        } catch (RuntimeException e) { Logx.quiet("read the screen's HDR capabilities", e); } // 0.4.49 (C2)
        hdrDisplayCache = b.toString();
        hdrDisplayAt = now;
        return hdrDisplayCache;
    }

    /** Whether the screen is in HDR right now (Android 14+: HDR/SDR headroom ratio), else "unknown". */
    /**
     * 0.4.46 (register A3): what the panel is doing <em>right now</em>, asked of the platform, not guessed from the
     * capability list. 0.4.44 printed "not reported by this phone (screen supports Dolby Vision)" on this tablet even
     * while a Dolby Vision picture was on the screen, because it trusted only Display.isHdrSdrRatioAvailable(). The
     * patched framework here does answer Display.isHdr() and the active mode's own HDR list, so the state is readable.
     * When the platform answers nothing, the line says exactly which question went unanswered instead of shrugging.
     */
    private String hdrShowingNow() {
        if (Build.VERSION.SDK_INT < 34) return "unknown (needs Android 14)";
        Display d = display();
        if (d == null) return "unknown (no display)";
        String need = videoFormat == null ? "" : MimeTypes.VIDEO_DOLBY_VISION.equals(videoFormat.sampleMimeType) ? "Dolby Vision"
            : videoFormat.colorInfo != null && videoFormat.colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG ? "HLG"
            : videoFormat.colorInfo != null && videoFormat.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 ? "HDR10" : "";
        // 1) the headroom ratio, where the framework exposes it: a definite answer either way
        try {
            if (d.isHdrSdrRatioAvailable()) {
                float r = d.getHdrSdrRatio();
                if (r > 1.05f) return String.format(Locale.US, "yes: panel in %s, %.2f\u00d7 headroom", hdrActiveModeName(d), r);
                return "no: panel in SDR" + (need.isEmpty() ? "" : " while a " + need + " video plays");
            }
        } catch (RuntimeException e) { Logx.quiet("read the HDR/SDR ratio", e); } // 0.4.49 (C2)
        // 2) no ratio on this framework: isHdr() still answers, and the active mode lists what it carries
        boolean hdr = false;
        try { hdr = d.isHdr(); } catch (RuntimeException e) { Logx.quiet("read Display.isHdr()", e); } // 0.4.49 (C2)
        String types = displayHdrTypes();
        if (hdr) return "yes: panel reports HDR" + (hdrActiveModeName(d).isEmpty() ? "" : " (" + hdrActiveModeName(d) + " mode)");
        // isHdr() false is not proof of SDR when the ratio is missing: say which one we could not read
        return "no: panel reports SDR" + (types.isEmpty() ? "" : " \u00b7 screen lists " + types)
            + (need.isEmpty() ? "" : "") + " \u00b7 isHdr() is the only source here (no HDR/SDR ratio on this phone)";
    }

    /** The HDR flavour the active display mode carries, best first; empty when the mode declares none. */
    private String hdrActiveModeName(Display d) {
        try {
            Display.Mode m = d.getMode();
            int[] t = m == null ? null : m.getSupportedHdrTypes();
            if (t == null) return "";
            boolean dv = false, plus = false, h10 = false, hlg = false;
            for (int x : t) {
                if (x == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) dv = true;
                else if (x == Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS) plus = true;
                else if (x == Display.HdrCapabilities.HDR_TYPE_HDR10) h10 = true;
                else if (x == Display.HdrCapabilities.HDR_TYPE_HLG) hlg = true;
            }
            return dv ? "Dolby Vision" : plus ? "HDR10+" : h10 ? "HDR10" : hlg ? "HLG" : "";
        } catch (RuntimeException e) { Logx.quiet("read the active display mode's HDR list", e); return ""; } // 0.4.49 (C2)
    }

    /**
     * 0.4.46 (register A3, primary 2): the HDR mode request is <em>checked</em> two seconds after it is made instead of
     * assumed. `<code>asked for HDR mode · panel now: HDR10</code>` or `<code>… panel still reports SDR</code>` — the
     * difference between those two sentences is the whole question this app could not answer before.
     */
    private String hdrVerdict = "";
    private final Runnable hdrVerify = () -> {
        Display d = display();
        if (d == null) { hdrVerdict = ""; return; }
        try {
            boolean hdr = d.isHdr() || (d.isHdrSdrRatioAvailable() && d.getHdrSdrRatio() > 1.05f);
            String mode = hdrActiveModeName(d);
            if (hdrModeOn) hdrVerdict = hdr ? "panel now: " + (mode.isEmpty() ? "HDR" : mode) : "panel still reports SDR";
            // 0.4.54: the SDR direction is checked too — this is the sentence that answers "did the screen leave HDR?"
            else hdrVerdict = hdr ? "panel still HDR" + (mode.isEmpty() ? "" : " (" + mode + ")") + ", it kept its HDR mode"
                                  : "panel now: SDR";
        } catch (RuntimeException e) { Logx.quiet("verify the colour-mode request", e); hdrVerdict = ""; } // 0.4.49 (C2)
    };

    /**
     * 0.4.47: <em>why</em> the window was or was not asked for HDR mode. The 0.4.46 overlay printed the answer ("panel
     * reports HDR") but not the request, so a screenshot could not settle whether the app had asked at all. Every branch
     * of updateHdrWindow()'s condition now has a sentence, and if none of them is the cause the app re-asks on the spot
     * instead of silently believing it already had.
     */
    private String hdrAskWhy() {
        if (Build.VERSION.SDK_INT < 34) return "no request possible: needs Android 14";
        String v = hdrVerdict.isEmpty() ? "checking\u2026" : hdrVerdict;
        if (hdrModeOn) return "asked for HDR \u00b7 " + v;
        // 0.4.52: the request is always made now, so the only reasons it can be missing are the ones below
        if (player == null || videoFormat == null) return "not asked: nothing has been decoded yet";
        if (!VideoInfoText.isHdr(videoFormat)) return "not asked: this video is not HDR";
        if (!(screenPq || screenHlg)) return "not asked: this screen lists no HDR10/HLG";
        // 0.4.54: an HDR video deliberately shown as SDR is now an SDR request, with the same check behind it
        if (Boolean.TRUE.equals(decoderToneMapped)) return "asked for SDR: the decoder is tone-mapping to SDR \u00b7 " + v;
        if (vgl != null && vgl.plan.toneMap) return "asked for SDR: the app's own stage is tone-mapping to SDR \u00b7 " + v;
        ui.post(PlayerActivity.this::updateHdrWindow); // every condition passes and it was still not asked: ask now
        return "asking now (the request had been missed)";
    }

    /** " · app asked for HDR mode" and, once the check has run, what the panel answered. */
    private String hdrAskedLine() {
        String tail = hdrVerdict.isEmpty() ? " (checking\u2026)" : " \u00b7 " + hdrVerdict;
        if (hdrModeOn) return " \u00b7 app asked for HDR mode" + tail;
        if (hdrSdrAsked) return " \u00b7 app asked for SDR mode" + tail; // 0.4.54: the other half of the request
        return "";
    }

    private void onEnded() {
        endBy = "playback_completion";
        if (stream != null && stream.returnResult && current != null && current.equals(stream.uri)) { finish(); return; }
        if (player != null && player.getRepeatMode() != Player.REPEAT_MODE_OFF) return;
        if (prefs.autoNext() && folderItems != null && folderIndex >= 0 && folderIndex + 1 < folderItems.size()) showUpNext();
    }

    private String autoNextLabel() { return "Auto-next in folder: " + (prefs.autoNext() ? "On" : "Off"); }

    private String directFloatLabel() { return "Direct mode 24-bit (float): " + (prefs.directFloat() ? "On" : "Off"); }

    private void showUpNext() {
        if (upNext == null) return;
        upNextLeft = 6;
        updateUpNextText();
        upNext.setVisibility(View.VISIBLE);
        ui.removeCallbacks(upNextTick);
        ui.postDelayed(upNextTick, 1000);
    }

    private void updateUpNextText() {
        if (folderNames == null || folderIndex + 1 >= folderNames.size()) return;
        upNextText.setText("Up next in " + upNextLeft + " s\n" + folderNames.get(folderIndex + 1) + "\nTap to play now");
    }

    private void hideUpNext() {
        ui.removeCallbacks(upNextTick);
        if (upNext != null) upNext.setVisibility(View.GONE);
    }

    private void playFolderOffset(int d) {
        if (folderItems == null || folderIndex < 0) { Toast.makeText(this, "Open a video from \"Open folder…\" to play the folder in order", Toast.LENGTH_LONG).show(); return; }
        int n = folderIndex + d;
        if (n < 0 || n >= folderItems.size()) { Toast.makeText(this, d > 0 ? "This is the last video in the folder" : "This is the first video in the folder", Toast.LENGTH_SHORT).show(); return; }
        open(folderItems.get(n), true);
    }

    private void openFolder() {
        String t = prefs.str("videoTree");
        if (t == null) { pickTree(); return; }
        Uri tree = Uri.parse(t);
        boolean granted = false;
        for (android.content.UriPermission up : getContentResolver().getPersistedUriPermissions()) if (up.getUri().equals(tree) && up.isReadPermission()) granted = true;
        if (!granted) { pickTree(); return; }
        if (!tree.equals(browseTree)) browseStack = new ArrayList<>();
        browse(tree, null);
    }

    private void pickTree() {
        try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE); }
        catch (Exception e) { Toast.makeText(this, "No folder picker on this phone", Toast.LENGTH_LONG).show(); }
    }

    static boolean isVideoName(String n) {
        return n != null && n.matches("(?i).+\\.(mkv|mp4|m4v|mov|avi|webm|ts|m2ts|mts|wmv|flv|mpg|mpeg|vob|ogv|3gp|mk3d|divx)$");
    }

    /** Lists one folder of the granted tree (background thread), then shows it. enter = {docId, name} to go into, or null. */
    private void browse(Uri tree, String[] enter) {
        browseTree = tree;
        if (enter != null) browseStack.add(enter);
        if (browseStack.isEmpty()) {
            String rootId = DocumentsContract.getTreeDocumentId(tree);
            String rn = rootId.contains(":") ? rootId.substring(rootId.indexOf(':') + 1) : rootId;
            browseStack.add(new String[]{rootId, rn.isEmpty() ? "Storage" : rn.substring(rn.lastIndexOf('/') + 1)});
        }
        final String[] here = browseStack.get(browseStack.size() - 1);
        new Thread(() -> {
            java.util.Map<String, String[]> kids = BdFolder.children(getContentResolver(), tree, here[0]);
            final List<String> dirs = new ArrayList<>(), vids = new ArrayList<>();
            final java.util.Map<String, String> ids = new java.util.HashMap<>();
            String bdmv = null;
            boolean selfBd = here[1].equalsIgnoreCase("BDMV") && BdFolder.findIgnoreCase(kids, "PLAYLIST") != null && BdFolder.findIgnoreCase(kids, "STREAM") != null;
            for (java.util.Map.Entry<String, String[]> e : kids.entrySet()) {
                String n = e.getKey();
                if (n.startsWith(".")) continue;
                ids.put(n, e.getValue()[0]);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(e.getValue()[1])) { if (n.equalsIgnoreCase("BDMV")) bdmv = e.getValue()[0]; dirs.add(n); }
                else if (isVideoName(n)) vids.add(n);
            }
            dirs.sort(NaturalSort.INSTANCE);
            vids.sort(NaturalSort.INSTANCE);
            final String bdDoc = selfBd ? here[0] : bdmv;
            final String discName = selfBd ? (browseStack.size() > 1 ? browseStack.get(browseStack.size() - 2)[1] : "Blu-ray") : here[1];
            ui.post(() -> showBrowser(tree, here, dirs, vids, ids, bdDoc, discName));
        }, "browse").start();
    }

    private void showBrowser(Uri tree, String[] here, List<String> dirs, List<String> vids, java.util.Map<String, String> ids, String bdDoc, String discName) {
        if (isFinishing()) return;
        final List<Runnable> acts = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        if (bdDoc != null) { labels.add("▶ Blu-ray: " + discName + " (choose title)"); acts.add(() -> blurayTitles(tree, bdDoc, discName)); }
        if (browseStack.size() > 1) { labels.add("⬆ Up"); acts.add(() -> { browseStack.remove(browseStack.size() - 1); browse(tree, null); }); }
        for (String d : dirs) { labels.add("📁 " + d); acts.add(() -> browse(tree, new String[]{ids.get(d), d})); }
        final List<Uri> items = new ArrayList<>();
        for (String v : vids) items.add(DocumentsContract.buildDocumentUriUsingTree(tree, ids.get(v)));
        boolean inBdStream = browseStack.size() >= 2 && here[1].equalsIgnoreCase("STREAM") && browseStack.get(browseStack.size() - 2)[1].equalsIgnoreCase("BDMV");
        final String parentBd = inBdStream ? browseStack.get(browseStack.size() - 2)[0] : null;
        for (int i = 0; i < vids.size(); i++) {
            final int idx = i;
            long pos = prefs.position(items.get(i).toString());
            labels.add("🎬 " + vids.get(i) + (pos > 10000 ? "   · " + fmtTime(pos) : ""));
            acts.add(() -> {
                folderItems = items;
                folderNames = new ArrayList<>(vids);
                folderIndex = idx;
                clipBdTree = parentBd != null ? tree : null;
                clipBdDoc = parentBd;
                open(items.get(idx), true);
            });
        }
        if (labels.isEmpty()) labels.add("(no videos or folders here)");
        StringBuilder path = new StringBuilder();
        for (String[] s : browseStack) path.append(path.length() > 0 ? " / " : "").append(s[1]);
        new AlertDialog.Builder(this).setTitle(path.length() > 60 ? "…" + path.substring(path.length() - 59) : path.toString())
            .setItems(labels.toArray(new String[0]), (d, w) -> { if (w < acts.size()) acts.get(w).run(); })
            .setNeutralButton("Other folder…", (d, w) -> pickTree())
            .setPositiveButton(autoNextLabel(), (d, w) -> {
                prefs.put("autoNext", !prefs.autoNext());
                if (autoNextButton != null) autoNextButton.setText(autoNextLabel());
                Toast.makeText(this, autoNextLabel(), Toast.LENGTH_SHORT).show();
                browse(tree, null);
            })
            .setNegativeButton("Close", null).show();
    }

    /** Blu-ray folder: parse the playlists (background), offer the titles (main title = longest first). */
    private void blurayTitles(Uri tree, String bdmvDoc, String discName) {
        Toast.makeText(this, "Reading the Blu-ray playlists…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final BdFolder f = BdFolder.load(getContentResolver(), tree, bdmvDoc, discName);
            final List<Bluray.Playlist> titles = f == null ? new ArrayList<>() : f.titles();
            ui.post(() -> {
                if (isFinishing()) return;
                if (titles.isEmpty()) {
                    Toast.makeText(this, f == null ? "This BDMV folder has no PLAYLIST/STREAM folders" : "No playable playlist longer than 1 minute (encrypted or incomplete disc?)", Toast.LENGTH_LONG).show();
                    return;
                }
                String[] items = new String[titles.size()];
                for (int i = 0; i < items.length; i++) {
                    Bluray.Playlist p = titles.get(i);
                    int ch = p.chapters().size();
                    items[i] = (i == 0 ? "Main title — " : "") + p.name + " · " + Bluray.fmt(p.durationMs()) + " · " + p.items.size() + (p.items.size() == 1 ? " clip" : " clips")
                        + (ch > 0 ? " · " + ch + " chapters" : "");
                }
                new AlertDialog.Builder(this).setTitle(discName + " — titles").setItems(items, (d, w) -> playBluray(f, titles.get(w)))
                    .setNegativeButton("Close", null).show();
            });
        }, "bluray").start();
    }

    private void playBluray(BdFolder f, Bluray.Playlist p) {
        new Thread(() -> {
            final List<long[]> clip = new ArrayList<>();
            for (Bluray.PlayItem it : p.items) clip.add(Bluray.clipping(it, f.clipTimes(it.clip)));
            ui.post(() -> {
                folderItems = null; folderNames = null; folderIndex = -1;
                stream = null;
                bd = f;
                bdTitle = p;
                bdClipping = clip;
                bdUri = f.playlistUris.get(p.name);
                if (bdUri == null) { Toast.makeText(this, "Playlist file missing", Toast.LENGTH_LONG).show(); bd = null; bdTitle = null; return; }
                open(bdUri, true);
            });
        }, "bluray-clips").start();
    }

    private String netErrorText(PlaybackException e) {
        boolean local = current != null && StreamLink.isLocalServer(current.toString());
        Throwable c = e.getCause();
        switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
                return local ? "Can't reach Stremio's streaming server (127.0.0.1:11470). Is Stremio still running?" : "Can't connect to the server (no internet or link down)";
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                return local ? "The torrent is too slow right now (waiting for peers/pieces)" : "The server is not answering (timeout)";
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS: {
                int code = c instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException ? ((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) c).responseCode : 0;
                return "The server answered HTTP " + (code > 0 ? code : "error") + (code == 403 || code == 404 || code == 410 ? " (link expired? open it again from Stremio)" : "");
            }
            case PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED: return "Plain http blocked by Android";
            case PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE: return "The link is a web page, not a video";
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED: return "This stream's format is not supported";
            default: return "Stream error: " + e.getErrorCodeName();
        }
    }

    /** 0.4.7: " 23.976 fps" with where it came from (container / frame times / checked over 2 s), "" when unknown. */
    private static String fpsLabel(Format f) {
        VideoProbe.Result r = VideoProbe.current;
        float fps = f.frameRate > 0 ? f.frameRate : r.fpsEstimate;
        if (!(fps > 0)) return "";
        String src = f.frameRate > 0 && "container".equals(r.fpsSource) ? "" : r.fpsSource.isEmpty() ? " (from frame times)" : " (" + r.fpsSource + ")";
        if (!r.fpsCorrection.isEmpty()) src += " \u00b7 corrected " + r.fpsCorrection;
        return String.format(Locale.US, " %.3f fps", fps) + src;
    }

    /** 0.4.7: " (Dolby Vision decoder c2.qti.dv.decoder failed: ...)" when Media3 moved from it to another decoder. */
    private static String dvDecoderNote() {
        VideoPath.Counters k = VideoPath.c;
        if (k.decoderErrors.isEmpty()) return "";
        String e = k.decoderErrors;
        if (e.length() > 140) e = e.substring(0, 140) + "\u2026";
        return " (" + (k.dvDecoderFailed ? "Dolby Vision decoder " : "") + e + ")";
    }

    private String diagnostics() {
        StringBuilder s = new StringBuilder();
        s.append("Mode: ").append(prefs.autoMode() ? "Auto → " : "").append(Prefs.MODE_NAMES[mode]).append(mode == Prefs.MODE_DIRECT ? " (surround off)" : "").append('\n');
        // 0.4.52 (prompt parts 2 and 3): the overlay of a player is not a debug console. The video/codec line, the
        // colour signalling, the Dolby Vision profile block, the RPU/letterbox report, the frame pipeline, the decoder
        // lines and the AudioTrack line are gone from here — every one of them is in Details, where it belongs. What
        // stays is what a person can act on: the HDR10+ state, one word for Dolby Vision, the display, the request, the
        // audio, the surround state, one word for the frame-rate match, and the battery.
        if (videoFormat != null) {
            String sh = VideoInfoText.shortLines(videoFormat, VideoProbe.current, displayHdrTypes(), hdrShowingNow() + hdrAskedLine());
            if (!sh.isEmpty()) s.append(sh).append('\n');
            s.append("Dolby Vision: ").append(dvPlayingWord()).append('\n'); // playing / not playing, nothing else
            if (VideoInfoText.isHdr(videoFormat)) s.append("HDR mode request: ").append(hdrAskWhy()).append('\n'); // 0.4.47
        }
        if (isStream(current)) s.append(StreamLink.isLocalServer(current.toString()) ? "Source: Stremio streaming server (torrent)" : "Source: network stream")
            .append(player != null ? String.format(Locale.US, " · buffered %d s ahead", Math.max(0, (player.getBufferedPosition() - player.getCurrentPosition()) / 1000)) : "")
            .append(netRetries > 0 ? " · retry " + netRetries + "/3" : "").append('\n');
        if (isBd(current)) s.append("Blu-ray: ").append(bdTitle.name).append(" · ").append(bdTitle.items.size()).append(bdTitle.items.size() == 1 ? " clip" : " clips")
            .append(" (").append(bdTitle.clipList()).append(") · ").append(chapters.size()).append(" chapters\n");
        if (folderItems != null && folderIndex >= 0) s.append("Folder: ").append(folderIndex + 1).append('/').append(folderItems.size())
            .append(" · auto-next ").append(prefs.autoNext() ? "on" : "off").append('\n');
        if (assView != null && assView.feed.showing()) s.append(assView.infoLine()).append('\n'); // 0.2.8
        String fskip = in.roomstage.player.video.FrameSkip.status; // 0.4.5
        if (!fskip.isEmpty()) s.append("  Frame skip: ").append(fskip).append('\n');
        String mkv = MkvTolerant.status; // 0.4.5
        if (!mkv.isEmpty()) s.append("File: ").append(mkv).append('\n');
        if (audioFormat != null) {
            s.append("Audio: ").append(codecName(audioFormat.sampleMimeType)).append(' ').append(channelLabel(audioFormat.channelCount))
                .append(audioFormat.sampleRate > 0 ? " " + audioFormat.sampleRate + " Hz" : "").append('\n');
        }
        if (current != null && AppDataSource.isM2ts(current)) s.append("Container: Blu-ray/AVCHD .m2ts (192-byte packets) · BD audio readers")
            .append(BdTs.Guarded.failures > 0 ? " · streams dropped after reader errors: " + BdTs.Guarded.failures : "").append('\n');
        if (mode == Prefs.MODE_DIRECT && rf != null && rf.floatOutput) s.append("Direct output: float for 24-bit+ sources (not cut to 16 bit)\n");
        if (mode != Prefs.MODE_DIRECT && processor != null) {
            boolean noAudio = player != null && player.getPlaybackState() == Player.STATE_READY && !player.getCurrentTracks().containsType(C.TRACK_TYPE_AUDIO);
            s.append(noAudio ? "Surround: this video has no audio track" : processor.status).append('\n'); // 0.2.7
            if (!noAudio && !processor.foldStatus.isEmpty()) s.append(processor.foldStatus).append('\n'); // 0.5.0
            if (!noAudio && prefs.eveningMode() && !processor.loudnessLine.isEmpty()) s.append(processor.loudnessLine).append('\n'); // 0.5.0
            // 0.4.7: the DSP / Layout / Boost / "Top · LFE · Clarity · Leveler · Whisper Lift" lines left the overlay; the same values
            // are in Details > This video > Audio
            if (processor.processing && cpuHint != null) s.append("CPU hint: ").append(cpuHint.state).append('\n');
        }
        if (prefs.contours() || vgl != null || !swDecoderLine().isEmpty() || (current != null && current.equals(glFailedUri))) s.append(contourStatus()).append('\n');
        if (ext != null) s.append("External subtitle: ").append(ext.name).append(" · ").append(ext.charset).append(ext.guessed ? " (guessed)" : "")
            .append(" · delay ").append(ExternalSubtitles.delayLabel(ext.delayMs)).append(ext.auto ? " · auto-found" : "").append('\n');
        if (prefs.backgroundPlay()) s.append("Background playback: on").append(inBackground ? " (in background, video paused)" : "").append('\n');
        if (subDelayMs != 0 || prefs.audioDelayMs() != 0) s.append("Sync: subtitles ").append(ExternalSubtitles.delayLabel(subDelayMs))
            .append(" · audio ").append(ExternalSubtitles.delayLabel(prefs.audioDelayMs())).append(rf != null && (rf.wrapText || rf.wrapVideo) ? "" : " (applies after restart)").append('\n');
        if (geoPerFile) s.append("Aspect/zoom: this video's own setting\n");
        s.append(matchWord()).append('\n'); // 0.4.52 (prompt part 5): yes or no; the whole story is in Details
        if (sleepAtMs != 0) s.append("Sleep timer: ").append(fmtTime(Math.max(0, sleepAtMs - SystemClock.elapsedRealtime()))).append(" left\n");
        s.append(batteryLine()).append('\n');
        if (!lastError.isEmpty()) s.append("Error: ").append(lastError).append('\n');
        return s.toString().trim();
    }

    private String boostLine() {
        in.roomstage.cinema.MasterDynamics d = engine == null ? null : engine.dynamics();
        float b = prefs.boostDb(mode);
        if (d == null) return String.format(Locale.US, "Boost %+.1f dB", b);
        return String.format(Locale.US, "Boost %+.1f dB · limited %.2f %% of samples · limiter now %.1f dB", b,
            100.0 * d.limitedSamples / Math.max(1, d.processedFrames), engine.limiterReductionDb());
    }

    static String encodingName(int e) {
        switch (e) {
            case C.ENCODING_PCM_16BIT: return "PCM 16-bit";
            case C.ENCODING_PCM_FLOAT: return "PCM float";
            case C.ENCODING_PCM_24BIT: return "PCM 24-bit";
            case C.ENCODING_AC3: return "AC-3 passthrough";
            case C.ENCODING_E_AC3: return "E-AC-3 passthrough";
            case C.ENCODING_E_AC3_JOC: return "E-AC-3 JOC passthrough";
            case C.ENCODING_DOLBY_TRUEHD: return "TrueHD passthrough";
            case C.ENCODING_DTS: return "DTS passthrough";
            case C.ENCODING_DTS_HD: return "DTS-HD passthrough";
            default: return "encoding " + e;
        }
    }

    static String codecName(String mime) {
        if (mime == null) return "?";
        switch (mime) {
            case "video/av01": return "AV1";
            case "video/hevc": return "HEVC";
            case "video/avc": return "H.264";
            case "video/dolby-vision": return "Dolby Vision";
            case "video/x-vnd.on2.vp9": return "VP9";
            case "video/wvc1": return "VC-1";
            case "video/mpeg2": return "MPEG-2";
            case "audio/true-hd": return "Dolby TrueHD";
            case "audio/ac3": return "Dolby Digital";
            case "audio/eac3": return "Dolby Digital Plus";
            case "audio/eac3-joc": return "Dolby Digital Plus Atmos (JOC)";
            case "audio/vnd.dts": return "DTS";
            case "audio/vnd.dts.hd": return "DTS-HD";
            case "audio/mp4a-latm": return "AAC";
            case "audio/flac": return "FLAC";
            case "audio/opus": return "Opus";
            case "audio/raw": return "PCM";
            case "application/pgs": return "PGS";
            case "application/x-subrip": return "SRT";
            case "text/x-ssa": return "ASS/SSA";
            default: return mime;
        }
    }

    static String channelLabel(int c) {
        switch (c) {
            case 1: return "mono";
            case 2: return "stereo";
            case 6: return "5.1";
            case 8: return "7.1";
            default: return c + " ch";
        }
    }

    static String fmtTime(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /**
     * Optional Android 12+ PerformanceHintManager session for the playback thread that runs RoomStage. Reports the measured
     * DSP time per 256-frame block (averaged over 16 blocks, about 85 ms) against a 1.2 ms target, so the system can keep
     * that thread on a fast enough core/clock. No allocation on the playback thread after the first call.
     */
    static final class CpuHint implements RoomStageAudioProcessor.WorkListener {
        static final long TARGET_NS = 1_200_000;
        private final Context ctx;
        private final Handler main = new Handler(Looper.getMainLooper());
        private volatile android.os.PerformanceHintManager.Session session;
        private volatile boolean closed;
        private boolean requested;
        private long acc;
        private int blocks;
        volatile String state = "starting";

        CpuHint(Context c) { ctx = c.getApplicationContext(); }

        @Override public void onWork(long nanos, int b) {
            if (!requested) {
                requested = true;
                final int tid = android.os.Process.myTid();
                main.post(() -> create(tid));
                return;
            }
            android.os.PerformanceHintManager.Session s = session;
            if (s == null) return;
            acc += nanos;
            blocks += b;
            if (blocks >= 16) {
                try { s.reportActualWorkDuration(Math.max(1, acc / blocks)); } catch (RuntimeException ignored) { }
                acc = 0;
                blocks = 0;
            }
        }

        private void create(int tid) {
            if (closed) return;
            try {
                android.os.PerformanceHintManager m = ctx.getSystemService(android.os.PerformanceHintManager.class);
                android.os.PerformanceHintManager.Session s = m == null ? null : m.createHintSession(new int[]{tid}, TARGET_NS);
                if (s == null) { state = "not supported on this device"; return; }
                session = s;
                state = "active (playback thread " + tid + ", target 1.2 ms/block)";
            } catch (RuntimeException e) {
                state = "failed: " + e.getMessage();
            }
        }

        void close() {
            closed = true;
            android.os.PerformanceHintManager.Session s = session;
            session = null;
            if (s != null) try { s.close(); } catch (RuntimeException ignored) { }
        }
    }
}
