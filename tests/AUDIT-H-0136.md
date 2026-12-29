# GOAL H rev 2 — audit (0.13.6): AGC cascade, route change under XTC, video decoder department

Date: 2026-12-27 · Protocol: gates written before code; every claim measured on the real chain;
frozen files byte-identical (suite line 2, `PASS UNCHANGED`); honesty labels on every open item.

## Shipped

| | |
|---|---|
| Version | 0.13.6 (versionCode 100), `bash tools/bump-version.sh 0.13.6 100` |
| Full suite | `tests/host-results-0136.txt` — `RESULT: PASSED (no compile errors, no failing checks)`, 0 `^FAIL`, 0 `error:` in 1613 lines |
| Android javac | 164 files, exit 0, build-identical invocation (`-bootclasspath android.jar:core-lambda-stubs.jar`, full m2 CP) — `tests/android-javac-0136.txt` |
| APK | `build-output/Phoenix-Player-0.13.6.apk` (20,825,885 B), apksigner v3 verified, zipalign OK, badging `versionCode='100' versionName='0.13.6'`, sha256 `b40b46b7211c58976e03c48e7c15865a62c218278b4c546442ee1cf5671e10db`, md5 `5bc81ef0cb8e19cc1f7563b460d605c9` |
| Drive | `Phoenix-Player-0.13.6.apk` uploaded to My Drive root, id `1-nOwTL_O_eUnTK3rzQRso9eceM5Fw1aC`; Drive md5Checksum `5bc81ef0cb8e19cc1f7563b460d605c9` == local md5, size 20,825,885 == local |

## G1 — XTC auto-level × Evening × Leveler cascade: verdict ALREADY SAFE, no code change

Gate written before measurement (`tests/V274Tests.java`, 11/0 PASS). The pre-registered prediction
("Evening + Leveler double-count the same energy → overshoot") was **falsified by measurement**:
`tests/pre-fix-g1.txt`. Mechanism found instead of the predicted one:
- Evening measures the SOURCE (pre-engine): a +12.8 dBTP source drives its true-peak headroom clause to
  force −12.00 dB *before* the Leveler ever sees the signal — no double count.
- MasterDynamics' protection pre-gain (chainGain 2.46) tames a hot input ahead of the Leveler's detector.
- Measured on a 36 dB bimodal program: output −18.3 → −19.9 → −20.2 LUFS against the −20 target;
  overshoot worst −0.66 dB; hunting 0 and 1 (gate ≤2); XTC non-chase 0.023 dB; hot-step transient peaks
  0.891 = exactly the −1 dBTP ceiling doing its job.

## G2 — route change while XTC runs

**H4 DEFECT FOUND AND FIXED** in `RoomStageAudioProcessor.rememberTail` (~line 358): the old
`shift = min(tailFrames, 9600 − keep)` froze the remembered tail at the first emitted block (512 frames ≈
5.3 ms), so the A1-5 crossfade faded out a repeating ~5 ms snippet instead of the retained 200 ms — the
H1-era claim "the tail carries the same cancellation state" was false in the worst way. Fix:
`shift = Math.max(0, tailFrames + keep − 9600)`.

Evidence after the fix (probes 4–14, this session):
- tailFrames reaches 9600 after 153,600 frames; `tail[0]` byte-exact vs the warm stream.
- Seam reproduction of the tail exact to 1.6e-6 (probe11); fade seam step 1.43e-3 vs the snap it replaces
  9.66e-2 (67× better — the documented A1-5 design trade is now what the code actually does).
- `tests/V275Tests.java` final form: 7/0 PASS. Its two invalid earlier gates were rewritten: the tail is
  2·FADE *samples* (my extraction bug), and the cross-processor stream-equality check was replaced by a
  self-contained block-by-block reflection invariant: during the fade, tail[0..9600−c) must still be the
  original warm tail shifted by what was already replayed, and every mixed block must be appended verbatim.

**G2b — OPEN (honesty label): post-fade engine divergence.** Two identically-fed processors (A: fade
replay, B: fade finished) produce identical engine-internal witnesses at every sampled block
(`inBlock`, `outBlock`, `filled`, Binaural `prev`) yet their output streams diverge post-fade (worst 0.0876
at f=10111; inside-fade output ratio drifts 0.58→1.37 from f≈1231). Eliminated this session: XTC (diff
persists with XTC off, probe12), Dataset sharing (probe7), determinism (two fresh processors: 0/345,600
diffs), MasterDynamics state (all witnesses identical), the FIFO replay (byte-exact), Binaural process
state. Remaining hypotheses: `RoomStageEngine.reset()` not clearing the `filled` partial-block accumulator;
the whisper-cap path (`levelHist` not reset in `onFlush`); or the divergence being ulp-scale (probe12
showed existence, not magnitude). **Not gated** — V275 gates what is proven; G2b is registered, not
claimed. Phase 5 (owner device, by ear) is where a real-audibility check belongs.

## G3 — video decoder audit (checklist from the brief, every item checked against the code)

| Item | Verdict | Evidence |
|---|---|---|
| `buildVideoRenderers` order | PASS | stock MediaCodec renderer replaced in place by `DvFirstVideoRenderer`; FfVideoRenderer roles: ALL at index 0 (explicit per-video choice), AV1 at index 0 (declines what the phone can do), FALLBACK appended after MediaCodec |
| MediaCodec ordering / diagnostics | PASS | `dvFirst` stable partition + 0.2.6.2 level override; `decoders()` AV1 sort hw → dav1d → rest; `decoderOrder`/`orderWhy` counters written for every video format |
| DV handling | PASS | `DvInput.decide` pure 7-reason table (off/L5/strip), profile-5 refusal on plain HEVC, letterbox guard `h ≤ 1200 \|\| w·100 > h·186`, events STRIPPED/UNFIXABLE, `dvDecoderFailed` recorded; DV pipeline parity pinned by DV81 (`dovi_tool` byte parity) |
| Tone-mapping request/answer pair | PASS | `getMediaFormat` sets `KEY_COLOR_TRANSFER_REQUEST` (API 31+, `PicturePlan.wantSdr(pref, transfer, screenPq, screenHlg)`); `onOutputFormatChanged` reports the decoder's actual answer to `toneMapListener`; the plan consumes the answer |
| Failure fallback | PASS | `trySoftwareDecoderAfter` (init/query/decode failure → per-video software decoder, once per video, toast, position kept); `onGlFailed` ladder (DV sharpen → direct; contours → off; else per-video direct); `setEnableDecoderFallback(true)` |
| FrameSkip gating | PASS | bwdif never on AV1 (`deinterlace && !av1`); HEVC SPS max-TID from init data and in-band; VPS/SPS/PPS and keyframes always kept; 47 fps floor; capability or >20%-in-1s activation |
| Thread plumbing | PASS | `autoThreads` (dav1d: viewer's count or clamp 2..8; else clamp 1..4), `threadsUsed` diagnostic, worker priority below audio |
| Diagnostics honesty | PASS | `DecodeSpeed` real-time factor verdicts that never claim an unmeasured number; `dropStats` decomposes decoder-behind vs pictures-waiting; `pictureFormat` says "(shown as 8-bit, dithered)"/"4:2:2 (shown as 4:2:0)" |

**C1 (finding → FIXED): the AV1 native knobs were not wired anywhere.** `rs_video.c` contained no
`apply_grain`/`max_frame_delay` and `FfVideo` no statics. Wiring delivered (gates first: `tests/V276Tests.java`,
15/0):
- `FfVideo.av1ApplyGrain` (−1 default = library behaviour, exactly 0.13.5's opens), `FfVideo.av1MaxFrameDelay`
  (0 default = auto), pure normalizer `FfVideo.dav1dOpenOptions` (domain clamp, host-tested).
- `FfVideoDecoder` passes the pair to `nOpen` for libdav1d only; every other codec opens with the default pair.
- `nOpen` JNI signature + `native/rs_video.c` build the options dictionary at open (guarded by codec id,
  always freed). The native diff (device-ship item — **no NDK in this workspace**, deps/sdk has only
  platforms + build-tools, so the arm64 .so cannot be rebuilt here):

```c
/* signature */ JNIEXPORT jlong JNICALL JF(nOpen)(JNIEnv *env, jclass cl, jstring jname, jbyteArray extra,
    jint w, jint h, jint threads, jint deint, jint applyGrain, jint maxFrameDelay) {
/* ... unchanged body until the open, which becomes: */
    AVDictionary *opts = NULL;
    if (x->c->codec->id == AV_CODEC_ID_AV1) {
        char v[8];
        if (applyGrain >= 0) { v[0] = (char) ('0' + (applyGrain ? 1 : 0)); v[1] = 0; av_dict_set(&opts, "filmgrain", v, 0); }
        if (maxFrameDelay > 0) { snprintf(v, sizeof v, "%d", (int) maxFrameDelay); av_dict_set(&opts, "max_frame_delay", v, 0); }
    }
    int opened = avcodec_open2(x->c, codec, opts ? &opts : NULL) >= 0;
    av_dict_free(&opts);
    if (!opened) goto fail;
    return (jlong) (intptr_t) x;
```

**C2 (evidence-critical, would have been a silent no-op): the option name on the pinned bundle is
`filmgrain`, not `apply_grain`.** The video lib pins FFmpeg 7.1.1 (`native/build-ffmpeg.sh`), whose
`libavcodec/libdav1d.c` option table is `{ tilethreads (deprecated), framethreads (deprecated),
max_frame_delay (default 0), filmgrain (AV_OPT_TYPE_BOOL, default −1, DEPRECATED alias of the apply_grain
field), oppoint, alllayers }` — fetched 2026-12-27 from raw.githubusercontent.com n7.1.1. An
`"apply_grain"` string would be left unconsumed by `av_opt_set_dict` and the knob would silently do
nothing. `libdav1d_init` maps apply_grain ≥ 0 → `Dav1dSettings.apply_grain` (0 = no grain synthesized,
grain parameters still exported as side data) and `s.max_frame_delay = (LOW_DELAY ? 1 : value)`. Bundled
dav1d: 1.5.1 (`native/build-dav1d.sh`). V276's `knob.optionNames`/`knob.noGhostName` pin the strings so
the diff cannot drift from the bundle.

**C3 (design fact recorded): AV1 decodes through FFmpeg's `libdav1d` wrapper** (`avcodec_find_decoder_by_name`),
not the native dav1d API — `FfVideo.av1Threads` → `c->thread_count` → `s.n_threads` is the existing
end-to-end thread path; the new knobs ride the same open.

**Device-ship items (Phase 5):**
1. Rebuild `libroomstageVideo.so` arm64 with the diff above (`bash native/build-ffmpeg.sh … arm64 <ndk>` +
   `bash native/build-native.sh arm64 …`) — requires the NDK; update its `.sha256`.
2. Optionally surface the two knobs from Details (the statics are the seam; values default to today's decode).
3. By-ear: an AV1 file with heavy grain before/after `av1ApplyGrain = 0` (the intended use: weak devices).
4. G2b: a route change mid-film with the virtualiser on, by ear.

## Honest limits

- No NDK → the arm64 `.so` was not rebuilt and the C diff is compile-checked by review + the V276 source
  gates only; device validation is Phase 5.
- `FfVideoTests`/`AssTests` SKIP as always on this host (need host `.so` + VSAMPLES/FFMPEG).
- G2b stays OPEN; nothing in the shipped build depends on it (V275 gates the proven contract only).
- H1b (DTS-HD MA losses) and H2 remain out of scope per the rev 2 brief; recorded in `tests/AUDIT-H-AB.md`.
