# HANDOFF FOR GOOGLE AI STUDIO — Phoenix Player code review

> Paste this whole document into Google AI Studio, then attach / point it at the
> source zip (`Phoenix-Player-source-0.13.7.zip`) that accompanies it.
> Read every section before answering. Do not skip the constraints.

---

## 1. Who you are in this review

You are a senior Android / Media3 / FFmpeg code reviewer acting as a second opinion
for an ongoing project. Your job:

1. Review the current source (version **0.13.7**) for correctness defects, especially
   anything the problem list in §5 says is still open.
2. Check the fixes claimed in §4 actually match the code you can see. Flag any claim
   the code does not support.
3. Propose concrete, minimal fixes with file paths and, where relevant, the exact
   function to change. Prefer small diffs over rewrites.
4. For every proposed change, say how it can be **host-tested** (plain JVM unit test)
   or what **device test** would prove it. Never claim a device result you did not measure.

Output format for each finding:

```
- Severity: blocker | major | minor | question
  Location: path/to/File.java — method/line if visible
  Problem: one plain sentence
  Evidence: what in the code shows it
  Proposed fix: concrete change
  Proof: host test to write, or device test the owner must run
```

End with a short prioritised action list (max 10 items).

## 2. Project summary

**Phoenix Player** (`in.roomstage.player`) is a local-media Android video player built
on Media3/ExoPlayer (1.9.0), with heavy customisation:

- **Audio DSP chain** (the differentiating feature): crosstalk cancellation for
  headphones (`dsp/CrosstalkCancel.java`), a master dynamics / leveler stage
  (`cinema/MasterDynamics.java`), dialogue clarity, an "Evening" night mode, stereo
  fold and speaker virtualisation to a 5.1-style bed, and a discrete multichannel
  renderer (`dsp/DiscreteRenderer.java`).
- **Video**: platform MediaCodec decoders first; a Dolby Vision compatibility layer
  (`DvCompat.java`, `VideoPath.java`) that rewrites/strips DV metadata per profile;
  the app's own FFmpeg software video renderer (`video/FfVideoRenderer.java`,
  `video/FfVideoDecoder.java`) carrying VC-1/WMV/MPEG-2 and the app's bundled
  `libdav1d` for AV1 (`video/FfVideo.java`, native `native/rs_video.c`).
- **GL picture pipeline** (`VideoGl.java`, `PicturePlan.java`): tone mapping,
  contours, deinterlacing decisions made by a per-video Plan.
- **Diagnostics**: a large `PlayerActivity.java` (~8k lines) with a Details screen.
  A hard project rule is that every number shown must be a measurement, never a
  default dressed up as one — several past bugs were diagnostics lying (see 0.13.7).
- **Audio conversion/export** (`audio/AudioConvert.java`): decode via MediaCodec or
  Media3's FFmpeg decoder (`FfmpegExpose`) and write WAV/FLAC/MP3/AAC.

Key architecture facts an AI reviewer usually gets wrong — please note:

- The platform decoder list is treated as ground truth for routing decisions
  (`DvCompat.deviceSupports`, `video/Av1Caps`). Android's system AV1 decoder
  (`c2.android.av1-dav1d`) declares only **2048×2048** on the reference phone.
- The app's own dav1d outputs **8-bit SDR only** (YV12 CPU copy). Any HDR film routed
  to it loses 10-bit depth. Routing policy lives in `video/VideoDecodePolicy.java`
  (pure, host-tested) and must stay pure.
- Channel order is a recurring defect class in this project. Three different orders
  exist: FFmpeg's emitted order, Android's positional mask order, and this DSP's
  internal order. `androidx/media3/decoder/ffmpeg/FfmpegChannelOrder.java` documents
  the proven ground truth per codec with sources. Read it before touching audio routing.

## 3. Baseline and honesty rules (project law — do not break these)

1. **Gates before code.** Every fix ships with a host test written first (red), then
   the fix (green). Suites live in `tests/V*.java`, run by `tests/run-host-tests.sh`.
2. **Never claim device results not measured.** Host = JVM only. Device checks are
   listed for the owner to run; label findings HOST-VERIFIED or DEVICE-NOT-VERIFIED.
3. **Frozen files are byte-identical**, never edit:
   `cinema/Binaural.java`, `cinema/MasterDynamics.java`,
   `cinema/DialogueClarity.java`, `cinema/Scene.java`,
   `app/src/main/assets/sadie-d1-grid.bin`.
4. No `androidx.annotation` on compile classpaths; host compiles use `-encoding UTF-8`.
5. No blind fixes for the open G2b item (§5.3): it is host-undecidable by design.
6. One torture file (a 300 Mb/s HEVC "jellyfish") is **explicitly out of scope** by
   owner instruction. Do not tune anything for it.

## 4. Version history — problems found in the last 7 versions (0.13.1 → 0.13.7)

Baseline: **0.13.0 / code 94**. The workspace provided here is the current tree,
**0.13.7 / code 101** (no 0.13.0 snapshot or git history was retained).

### 0.13.1 — AV1 beyond-size films dropped frames silently
Films larger than the phone decoders' declared 2048×2048 played as a slideshow with
thousands of frames dropped after decoding, and nothing on screen explained why.
Controls also failed to say why they could not act. → Fixed by size-aware routing
policy (`VideoDecodePolicy.beyond`) and an honest "AV1 routing" diagnostic row.

### 0.13.2 — AV1 Picture controls appeared dead
The AV1 thread-count / "app's dav1d" controls only influenced the app's dav1d
renderer, which the phone's own decoder outranked for every film it declared it
could play — so toggling them changed nothing visible. → Viewer choice now wins
for SDR AV1 (`FfVideo.userAv1`, session-scoped, default off), with a toast naming
the decoder now in use. HDR never moves to dav1d (8-bit SDR limitation).

### 0.13.3 — Stereo fold / Speaker virtualisation switches appeared dead
The freeze-frame rebuild join swallowed toggles: a `rebuildQueued` flag stayed true
for seconds, so a toggle "joined" an already-run rebuild and scheduled nothing.
The fold switch (needs a rebuild: stereo → 6-channel bed) was silently lost; the
panel showed ON while the graph stayed stereo. → Join semantics fixed, a self-heal
status tick detects stale fold state within ~1 s, both switches now toast.

### 0.13.4 — 6.1 discrete channel order contradicted Android's mask
`DiscreteRenderer.roles(7)` was `{FL, FR, FC, LFE, BC, SL, SR}`, but Android's
6.1 positional mask order is `FL FR FC LFE BL BR BC`. Back-left was rendered from
directly behind, back-right from a side speaker, true back-centre from the right
side; the same error fed the speaker-stereo fold of 6.1 content. → Roles and
angles corrected, pinned by `DiscreteTests.ROUTE.roles` for 5.1/6.1/7.1 masks.

### 0.13.5 — FFmpeg decoder channel order mismatched the Android sink
Media3's FFmpeg audio renderer sets channel *count* only, so the sink derives the
Android mask from count (6→5.1, 7→6.1, 8→7.1-surround) while PCM stays in FFmpeg's
emission order. For DTS-ES 6.1 (emits `…BC SL SR`) and E-AC-3 7.1 (emits side pair
before back pair) channels landed on wrong speakers. → `FfmpegChannelOrder`
permutation applied in-place on the playback path. Same ship: XTC virtualiser
documentation defect fixed (javadoc said 2 s, constant is 400 ms); behaviour
verified, not changed.

### 0.13.6 — XTC cascade suspicion falsified; route-change tail defect real
- Suspected defect ("Evening + Leveler double-count energy → overshoot") was
  **falsified by measurement**: Evening measures the source and forces headroom
  before the leveler sees signal. No code change (gate V274).
- Real defect found and fixed: `RoomStageAudioProcessor.rememberTail` mishandled
  the tail on headphone route change while XTC runs (H4 fix). Probe engines were
  bit-identical across fades; the **post-fade stream still differs** — this is
  open item G2b (§5.3), deliberately not blind-fixed.
- AV1 native knobs (`filmgrain`, `max_frame_delay` FFmpeg libdav1d options, names
  pinned from FFmpeg n7.1.1 source) wired Java→JNI→native C diff, but **inert**:
  the shipped `.so` predates the C change because this workspace has no NDK.
  Defaults (−1 / 0) reproduce today's decode exactly.

### 0.13.7 — DV10 unplayable; diagnostics lying; export channel order
Three defect families, from an audit of four real device dumps:
1. **DV10 slideshow (root cause proven):** Dolby Vision profile 10 is single-layer
   10-bit AV1 (`dav1.10.*`) + DV metadata in T.35 OBUs, HDR10-compatible base layer.
   `FfVideo.codecFor()` had no `video/dolby-vision` case → null → every app path
   (front renderer, manual force, fallback) refused it, leaving the 2048-capped
   system dav1d at ~4 fps. → New pure policy `VideoDecodePolicy.appDav1dForDvAv1`
   + `FfVideo.codecForFormat` + `FfVideoRenderer.accepts` special case: undeclared
   DV10 now plays its HDR10 base layer on the app's dav1d, honestly labelled
   "Dolby Vision data is not shown". Declared DV10 and HEVC DV untouched.
   (Live DV10→DV8 conversion was considered and **rejected**: AV1→HEVC is a full
   transcode, not metadata surgery. Do not re-propose live transcode or relabelling.)
2. **Diagnostics defects D1–D12 (all fixed, DG-1…DG-7):** routing row printed
   policy instead of the active decoder and hid a silent HDR→8-bit downgrade;
   `decoderMimeLine()` claimed DV reaches the panel unconditionally; frame verdict
   was a lifetime average splicing counter epochs across player rebuilds; pacing
   counted a 28 s owner pause as the worst "block" (28214 ms); SixQuestions used a
   never-assigned panel figure (250) vs the real 420-nit panel and printed a 1000-nit
   planning default as a measured content peak; AV1 bit depth showed "unknown"
   while dav1d was decoding it; the Bitrate row vanished when unreported; HEVC-only
   DV counters printed alarming zeros for AV1 DV files; decode verdict ignored a
   ~30 ms/frame drawing cost. → Recent-rate ring slope, pause-proof pacing
   (>250 ms gaps excluded), measured-only peaks (`PicturePlan.peakNitsMeasured`),
   real display luminance (`getDesiredMaxLuminance`), decoder-hinted bit depth,
   drawing-aware verdict (`DecodeSpeed.verdict(ms, fps, drawingMs)`).
3. **Export channel order (H1b):** playback permuted FFmpeg→Android order since
   0.13.5, but WAV/FLAC export via `FfmpegExpose` wrote samples unpermuted.
   → `FfmpegChannelOrder.applyShorts` now applied in `AudioConvert` decode path.

Gate for 0.13.7: `tests/V277Tests.java` (40 checks, written red-first), full host
suite PASSED, Android javac gate exit 0 (164 files). Device verification (Phase 5)
is still pending with the owner.

## 5. CURRENT OPEN PROBLEMS — please review these first

### 5.1 DRAW — drawing cost dominates frames at 4K (deferred rewrite, your main task)
`FfVideoDecoder`'s CPU path locks the surface (`ANativeWindow_lock`, in
`native/rs_video.c`) and copies YV12 per frame: measured ~25–35 ms/frame at 4K on
the reference phone. Decode itself can be 4 ms/frame, yet a third of frames drop
late because drawing cannot keep up. The 0.13.7 verdict now reports this honestly,
but the copy itself is **not yet rewritten**.
Review questions:
- Design a GPU upload path (EGL/GL texture from decoder buffers) that coexists with
  the existing CPU-drawn-surface lifecycle (`FfVideo.CPU_DRAWN` bookkeeping: a
  CPU-drawn surface cannot be attached by EGL or hardware decoders until recreated),
  the GL picture pipeline (`VideoGl`), deinterlacing, and the screenshot/crop path.
- Where exactly is time spent (lock acquisition vs memcpy vs queue)? Is there a
  cheaper interim fix (e.g. triple-buffer sizing, avoiding full-frame YV12 planes
  copies, stride handling) with lower regression risk?
- `rs_video.c` is workspace-only C; there is **no NDK in this workspace**, so any
  native change must come with a clear rebuild recipe and host-side Java contracts.

### 5.2 C1 — native rebuild needed for AV1 knobs to be live
Java statics `FfVideo.av1ApplyGrain` (−1) / `av1MaxFrameDelay` (0) flow to
`nOpen` options, but the shipped `.so` predates the C diff. Tasks: verify the C
option names against FFmpeg n7.1.1 `libdav1d.c` (`filmgrain`, not the ghost name
`apply_grain`; `max_frame_delay` default 0 — pinned by `tests/V276Tests.java`),
confirm dav1d 1.5.1 bundled in the AAR honours them, and specify the exact NDK
rebuild + regression test (default = bit-identical decode) for when the owner
rebuilds. Flag any risk that non-default values change output silently.

### 5.3 G2b — post-fade stream divergence on route change (host-undecidable)
After the H4 tail fix, both engines in a route-change probe are bit-identical at
every fade, yet the post-fade output stream still differs (worst sample diff
≈0.0876). **Do not assert a cascade defect from open-loop arithmetic** — the
earlier G1 cascade suspicion was falsified exactly that way. This closes only with
a device by-ear test plus before/after stream dumps from the phone. Your job:
propose what instrumentation (which counters/taps, logged where) would make the
next device dump decisive, and review `rememberTail` and the crossfade code for
any remaining state that a fade does not reset (leveler detector, XTC history,
Evening ramp position) — as hypotheses to test, not conclusions.

### 5.4 DV10 device verification + one routing question (0.13.7 follow-up)
Host gates pass; the owner has not yet run Phase 5 on device. Review:
- `FfVideoRenderer.accepts` DV-AV1 special case and `PlayerRenderersFactory`:
  the front dav1d renderer is only inserted when the AV1 switch/user choice is on.
  With it off, undeclared DV10 falls back to the slow system dav1d (the routing
  row says so). Since `accepts()` gates plain AV1/HDR/declared-DV10 out anyway,
  would always inserting ROLE_AV1 be safe? Find any path it could break
  (queue order vs MediaCodec ranking, VC-1, manual modes) — or confirm safety.
- `DvCompat.profileOf` source order (customData Info → Info.profile → codecs
  parse): any DV10 file shapes (missing codecs string, `dvav`/`dva1` aliases)
  that would silently miss the route? What is the honest fallback then?

### 5.5 Standing review sweep (lower priority, still wanted)
- **Channel-order audit:** `FfmpegChannelOrder` documents accepted same-side errors
  it cannot fix (5.1 side layouts on a BL/BR mask; 8-channel wide-back AAC/ALAC/
  TrueHD). Confirm those really have no correct target, and check the export path
  (H1b) covers FLAC/WAV only where intended — MediaCodec-decode export must NOT be
  permuted. Verify no other decode boundary bypasses the permutation.
- **Silent downgrade sweep:** app dav1d is 8-bit SDR. Hunt for any other path where
  HDR/10-bit silently becomes 8-bit (or DV silently becomes HDR10) *without* a
  Details row saying so.
- **Counter lifetime audit:** `PlayerActivity` frame ring, `VideoPath` counters,
  pacing histogram: any remaining place where a lifetime total is compared against
  a recent rate, or a counter reset can splice epochs?
- **Pacing threshold:** `PacingStats.GAP_MS = 250` excludes pauses/seeks. Is 250 ms
  the right discontinuity bound for 256-frame blocks at 44.1–192 kHz, or should it
  scale with block duration / sample rate?
- **SixQuestions honesty:** Q1 now requires measured peaks on both sides. Check the
  other questions' facts for any remaining default-as-measurement.

## 6. File map (where to look first)

| Area | Files |
|---|---|
| DV10 / AV1 routing | `video/VideoDecodePolicy.java`, `video/FfVideo.java`, `video/FfVideoRenderer.java`, `audio/PlayerRenderersFactory.java`, `DvCompat.java` |
| Diagnostics | `PlayerActivity.java` (Details rows, `frameVerdict`, `sixFacts`), `video/DecodeSpeed.java`, `audio/PacingStats.java`, `PicturePlan.java`, `VideoInfoText.java`, `SixQuestions.java`, `CodecReport.java`, `VideoPath.java` |
| Channel order | `androidx/media3/decoder/ffmpeg/FfmpegChannelOrder.java`, `audio/AudioConvert.java`, `dsp/DiscreteRenderer.java` |
| Audio DSP / XTC | `dsp/CrosstalkCancel.java`, `audio/RoomStageAudioProcessor.java`, `cinema/*` (frozen — read only) |
| Native video | `native/rs_video.c`, `video/FfVideoDecoder.java`, `VideoGl.java` |
| Gates | `tests/V277Tests.java` (0.13.7), `tests/V276Tests.java` (AV1 knobs), `tests/V274Tests.java`/`V275Tests.java` (XTC), `tests/run-host-tests.sh` |
| Audits | `tests/AUDIT-I-0137.md`, `tests/AUDIT-H-0136.md`, `tests/AUDIT-H-AB.md`, `tests/AUDIT-G-51-71.md`, `tests/AUDIT-F-sound-switches.md`, `tests/AUDIT-E-av1.md`, `tests/AUDIT-PHASE5-device.md` |

## 7. Build & test commands (for your proposed fixes)

```bash
# Full host suite (JVM only — NOT device results). Needs a deps dir with m2 jars + SDK.
bash tests/run-host-tests.sh <DEPS_DIR>

# Android compile gate (mirrors the APK build's javac step)
javac -source 8 -target 8 -bootclasspath <android.jar>:<core-lambda-stubs.jar> \
  -cp "<all m2 jars>" -encoding UTF-8 -d /tmp/android-classes @<all app sources>

# Version bump (all places at once) and APK build
bash tools/bump-version.sh 0.13.8 102
bash tools/build-apk.sh <DEPS_DIR> <OUT_DIR_ABS> <KEY.pk8> <CERT.pem>
```

Environment limits in the original workspace: no NDK, no ffmpeg/dovi_tool binaries,
2-core / 1 GB sandbox. Judge builds by their verify/sha256 output lines, never by
piped exit codes.

## 8. What "done" looks like for your review

A prioritised findings list in the §1 format, covering at minimum: §5.1 drawing-cost
design options with regression risks, §5.4 factory-insertion safety verdict, §5.3
instrumentation proposal for G2b, and any §5.5 sweep hits. Explicitly state what you
could **not** verify from the zip alone. Do not edit frozen files. Do not propose
live DV transcoding. Do not chase the excluded 300 Mb/s torture file.
