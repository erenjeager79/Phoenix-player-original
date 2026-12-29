# Phase 5 device audit (0.13.6, owner's phone) — four Details dumps

Device: Xiaomi 23043RP34I (pipa), Android 14, SD 8250 · Player 0.13.6.
Files: `Movie AV1 HDR10plus Sample.mkv` · `AV1 4K HDR 24fps Jolt clip.mkv` ·
`jellyfish-300-mbps-4k-uhd-hevc-10bit.mkv` · `DVprofile10.mkv`.
Method: every line below is either (a) read straight off the dump, (b) traced to the exact code that
produced it (file:line comments), or (c) labelled as inference. Nothing here was measured on a second device.

## 1. Headline: why DVprofile10.mkv does not play in Phoenix, and plays in VLC

**Routing chain for this file, step by step (all verified in code):**

1. The file is Dolby Vision profile 10, level 8 (`dav1.10.08`): a single-layer **10-bit AV1** picture with
   DV metadata carried in ITU-T T.35 metadata OBUs. Profile 10's base layer is HDR10-compatible
   (Dolby's profile table lists CCID 1/HDR10 for profile 10's base interpretation).
2. Phoenix's own decoder is never offered for it. `FfVideo.codecFor()` maps only
   `video/wvc1, video/x-ms-wmv, video/mpeg2, video/mpeg, video/avc, video/av01` — a
   `video/dolby-vision` sample MIME returns `null`, so `FfVideoRenderer` answers
   `FORMAT_UNSUPPORTED_SUBTYPE` for **every** role, including ROLE_ALL ("this video: software decoder").
   The manual software toggle therefore cannot rescue this file, and
   `trySoftwareDecoderAfter()` (auto-fallback on decoder failure) also refuses it
   (`codecFor(...) == null` guard). **There is no software fallback path for DV-AV1 in Phoenix at all.**
3. The only candidate left is the MediaCodec renderer (`DvFirstVideoRenderer`). This phone declares **no**
   DV profile-10 decoder (`deviceSupports(10)` is false — `dvDecoderLine` honestly prints
   "the phone's decoder list does NOT declare it"), so `dvFirst()` leaves Media3's order untouched:
   `c2.android.av1-dav1d.decoder → c2.android.av1.decoder → OMX.qcom…hevc → OMX.qcom…avc`.
   The last two are HEVC/AVC hardware decoders being offered an AV1 bitstream — theatre, not fallback.
4. Android hands the file to the system AV1 dav1d, which declares max **2048×2048** and is given
   **3840×1920**. Measured result over the dump window: ~9 frames/s fed to the codec, ~4 frames/s rendered,
   139 dropped at the renderer. Demux is *not* the bottleneck — steps 1–3 of the HDR counter block show
   the extractor reading 1,939 samples ahead into the sample queue while the codec consumed only 355.
   The codec is simply decoding 4K AV1 at roughly a sixth of realtime on this path, the renderer throws
   late frames away to stay in sync, and the picture is a slideshow.
5. Two counter lines that look alarming are proven harmless red herrings:
   - `3 · Dolby Vision fix: 1937 in · 0 checked · 1937 size mismatch (passed unchanged)` —
     `DvConvert`'s sample-layout accounting is HEVC/TS-shaped; for AV1-in-MKV every sample trips the
     mismatch branch (`DvConvert.java` ~131), which by design hands the sample over unchanged. It never
     engages for AV1 DV; it also never corrupts anything.
   - `4 · Decoder input: 355 frames · 0 with Dolby Vision data` — `decRpu` counts HEVC NAL unit 62
     (`DvInput.java:65`) and only inside the L5/STRIP modes. AV1 DV always decides `MODE_OFF`
     ("Dolby Vision on H.264/AV1 (not handled here)"), so the count is **structurally 0** for this file
     class. It does not mean the file lacks DV data (the probe found the RPU and profile).
6. `Reached the decoder as: video/dolby-vision — the file's own Dolby Vision signal reaches the panel's
   Dolby Vision engine` is **false for this playback**. `decoderMimeLine()` prints that sentence whenever
   the handed MIME is DV, without checking whether the selected decoder declares the profile. Here the
   serving decoder is a plain AV1 software decoder that does not declare DV10; the RPU metadata OBUs are
   ignored by it and never reach the panel. The honest line (`Dolby Vision decoder: …does NOT declare it ·
   served by c2.android.av1-dav1d.decoder`) contradicts it two rows later in the same dump.

**Why VLC plays it:** VLC for Android carries its **own** dav1d (via its bundled FFmpeg); it does not ask
Android's MediaCodec system to validate the format against a declared DV profile or a 2048×2048 size cap.
It feeds the AV1 elementary stream to its dav1d with multiple worker threads, ignores the DV metadata
OBUs, and displays the HDR10-compatible base layer (tone-converted for the surface). Phoenix's own bundled
dav1d is the same library at the same version (1.5.1) — the *Jolt clip dump proves this phone + this
library decode 4K AV1 at 33.9 ms/frame (19 Mb/s file)*. DVprofile10 is 11 Mb/s at slightly more pixels.
The library was never the problem; Phoenix simply never offers it this file.
Caveat for expectation-setting: VLC is also **not** playing Dolby Vision here — it plays the base layer,
which is still infinitely better than a 4 fps slideshow.

## 2. The two plain-AV1 HDR dumps (HDR10+ sample, Jolt clip)

**What actually happened:** both files decoded on `ffmpeg-libdav1d` (the app's dav1d, 8 threads) — while
both print `AV1 routing: the phone's own AV1 decoder — the app's dav1d would throw the HDR away`.
Code proof: `av1RoutingLine()` computes `VideoDecodePolicy.reason(..., hdr=true)`, which is that exact
string, and **never consults the active decoder or `preferForThis`**. And the only code path by which the
app's dav1d can take an HDR AV1 file at all is `ROLE_ALL` (`accepts()` returns `true` unconditionally;
every other role and `beyondPhoneAv1()` explicitly refuse HDR). `ROLE_ALL` is entered when
`swForced` contains the URI — set either manually ("This video: software decoder") or automatically by
`trySoftwareDecoderAfter()` when the phone decoder fails to start/query/decode (a 3840-wide stream against
2048-declared decoders is exactly a query failure). The dump cannot distinguish those two triggers (same
flag; the toast would have said which) — **inference**: automatic fallback is the likely trigger, since a
manual force is a deliberate act the owner would remember.

**Consequences that are real:**
- HDR10/HDR10+ dynamic metadata never reaches the panel on this path. `rs_video.c`'s `nReceive` meta is
  only `[pts, w, h, flags]`; mastering/CLL/HDR10+ side data attached by libdav1d is dropped. Frames reach
  the surface as 8-bit YV12 via `toYv12()`/`row8()` (Bayer-dithered >>2 — normalized PQ code values are
  preserved, with 8-bit PQ quantization), window dataspace set from the AVFrame. The Details HDR section
  ("HDR10+ metadata: yes (dynamic)", "Showing HDR now: yes · Dolby Vision") describes the *file* and the
  *panel mode*, not the samples actually presented. The 0.13.1 policy promise "HDR stays on the phone's
  decoder" is silently void at 4K on this phone: the phone decoder refuses/crawls, the failure fallback
  swaps in dav1d, and Details reports the policy instead of the swap.
- Performance is not the decode: HDR10+ sample decodes at 4.1 ms/frame (2.9 Mb/s sample encode) — trivial.
  Jolt (19 Mb/s) averages 33.9 ms/frame against a 41.7 ms budget — decode throughput is adequate.
  The real serial cost is **drawing**: `drawing avg 25.2 / 29.7 ms` per frame, because `nRender()` does
  `ANativeWindow_lock` + a full 4K plane copy/conversion on the playback thread. That is what produced
  Jolt's 63 dropped-late pictures and worst-372 ms lateness, and it mechanically explains the audio
  "Pacing: jittery" lines in the same dumps (audio blocks are fed from the same playback thread between
  renders). `DecodeSpeed.verdict` ("keeps up — 1.2×") only looks at decode ms/frame, so it prints green
  over a dump that simultaneously reports 63 late drops.

**What is artefact, not playback failure:** both `Frames, verdict` lines ("15 of 24", "12 of 24") divide
`renderedFrames()` by wall-clock age since `pathSinceMs` (set at `buildPlayer`, never adjusted for
pause). HDR10+ sample: 112 s age includes startup and the ~28 s pause implied by its own
`worst block 28214 ms` pacing line; its last-10-s samples step a clean +24 rendered/s. Jolt: snapshot
taken 7 s after counter restart, mid-ramp (last-10-s steps accelerate 3,3,4,3,7,11,13,23…) — a startup
transient averaged as a verdict. Steady state for Jolt is **not proven either way** by this dump; a clean
30 s run without pausing is needed.

**Counter impossibility (proven):** HDR10+ sample prints `decoded 661 · rendered 1667` in one line
labelled "(since the counters restarted, 112 s ago)". Rendered cannot exceed fed. Code: three different
sources — "decoded" is `FfVideoDecoder.inputs` (access units fed to the *current decoder instance*),
"pictures" in the Decoding row is `framesOut` (461 — a fourth number, differing from inputs by the
in-flight/reorder lag), "rendered" is the player renderer's `DecoderCounters` (survives decoder-instance
recreation mid-player). The single-window label is wrong; at least one epoch boundary (decoder recreated
without player rebuild — e.g. surface/HDR-mode-driven) sits inside the window, unmarked.

## 3. jellyfish-300-mbps-4k-uhd-hevc-10bit.mkv

This one is a genuine, steady-state failure — and mostly **not an app defect**:
- Correct path taken: hardware `OMX.qcom.video.decoder.hevc`, 10-bit Main10, no DV claim made
  ("plain HEVC: this file carries no Dolby Vision"), `Frame skip` correctly absent (by design it only
  engages ≥47 fps; this is 29.97).
- Rates are bad in steady state, not just startup: over 52 s, 1,474 fed / 843 rendered / 567 dropped;
  last-10-s steps average ~22 fed/s and ~7 rendered/s with dropped-bursts of +54/+50 in single seconds
  (sync-to-keyframe discards after falling behind). Feed itself is bursty and below realtime — suspects,
  in order: (1) the file is a 300 Mb/s torture encode (37.5 MB/s sustained) beyond the decoder's rated
  bitrate envelope for its level and beyond comfortable SAF/FUSE read throughput from
  `com.android.providers.media.documents`; (2) 10-bit 4K output path bandwidth. These cannot be separated
  from this dump alone (both fed-rate and rendered-rate are low; a copy on internal storage vs SAF test
  would separate source-read from decode). Phoenix has **no** software HEVC decoder to fall back to
  (`codecFor` has no HEVC entry — by design), so hardware-or-nothing is the only option here; the verdict
  line at least names the stage correctly ("dropped at the renderer").

## 4. Cross-cutting diagnostics defects (the "complete audit" list)

| # | Defect | Evidence | Severity |
|---|--------|----------|----------|
| D1 | `AV1 routing` row reports the *policy*, not the actual decoder; silent HDR→8-bit downgrade via failure-fallback is invisible | `av1RoutingLine()` never reads `videoDecoder`/`preferForThis`; both AV1 HDR dumps contradict their own Decoder row | **High** (misleads exactly the user it was built for) |
| D2 | `Reached the decoder as … DV signal reaches the panel` printed unconditionally on DV MIME | `decoderMimeLine()`; false on DV10 dump (decoder doesn't declare P10) | **High** |
| D3 | `Frames, verdict` uses lifetime average incl. pauses/startup; branch order hides starvation behind "dropped at the renderer"; sample ring splices counter epochs (DV10 ring shows rendered 77→0 unmarked) | `frameVerdict()` age from `pathSinceMs`; `sampleFrames()` never detects counter decrease | Medium |
| D4 | Frames line mixes ≥3 counter lifetimes under one "(since the counters restarted)" label; rendered > fed printed without detection | HDR10+ dump 661 vs 1667; `inputs` labelled "decoded" though it counts access units fed | Medium |
| D5 | Audio pacing counts pauses as block time: `lastBlockNanos` reset only in `onConfigure`, never on pause; first block after a 28 s pause sets `worstNanos=28214ms` forever | `RoomStageAudioProcessor:256`, `PacingStats.onBlock`; HDR10+ dump | Medium (also masks the real, smaller jitter cause: playback-thread drawing) |
| D6 | Six Questions "panel reports 250" is `pl.tgtNits`, a `VideoGl.Plan` field that is **never assigned anywhere** — constant 250 — while the same dump's device section reports panel peak 420. And `contentPeakNits` falls back to a hard-coded 1000 when no static metadata exists, printed as measured (jellyfish SDR: "title peaks at 1000 nits") | `VideoGl.java:46` (only assignment in tree); `PlayerActivity:6912`; `PicturePlan.peakNits()` default 1000 | Medium |
| D7 | `DecodeSpeed` verdict ("keeps up") considers decode throughput only, ignoring the serial render-copy cost in the row above it | Jolt: 33.9 ms decode + 29.7 ms drawing, 63 late drops, verdict green | Medium |
| D8 | DV step counters are HEVC-shaped: DvConvert "size mismatch" on every AV1 sample; `decRpu` structurally 0 for AV1 DV; both print as if they measured the file | `DvConvert.java:131`; `DvInput.java:65` + MODE_OFF for AV1 | Low (harmless pass-through, alarming text) |
| D9 | Bit depth "unknown" for plain AV1 MKV files although PQ/HDR (hence 10-bit) and although the active software decoder knows its frame depth | `VideoInfoText.bitDepth()` reads format only; MKV AV1 sets neither `lumaBitdepth` nor a codecs string | Low |
| D10 | Recent-problems noise: DV-mode switch failures logged against non-DV files, `display 0 changed ×14`, refresh-match re-asking 48 Hz at a 144 Hz panel — session-cumulative, but reads as per-file faults | All four dumps' logs | Low |

**Verified working (no action):** audio chain in every dump (DSP load 41–61 µs vs 5.33 ms block budget,
limiter 0.00 %, fold corrections applied, EAC3/DTS-HD decoded via FFmpeg as designed for RoomStage,
whisper-guard refusals reasoned correctly); HEVC hardware selection and FrameSkip gating behave as
designed; the bundled dav1d's raw 4K throughput (Jolt row); DV-first ordering for HEVC-based DV
(profiles 4/5/8 declared on this phone) untouched by any of the above.

## 5. Recommended fixes for 0.13.7 (in priority order; none applied yet)

1. **P0 — DV-AV1 base-layer path.** Teach `FfVideo.codecFor` that `video/dolby-vision` with `dav1.*`
   codecs (profiles 10/11) is AV1 base layer for libdav1d; offer the app's dav1d renderer for such files
   **only when the phone declares no DV decoder for that profile** (`!DvCompat.deviceSupports(p)`) — true
   DV keeps the MediaCodec path on phones that declare it. Label honestly: "Dolby Vision profile 10 — no
   DV decoder declared on this phone; playing the HDR10-compatible base layer through the app's dav1d
   (8-bit output; DV metadata not shown)". This also makes `trySoftwareDecoderAfter` work for DV-AV1.
   (Profile 11 is AVC-based DV; the bundled H.264 decoder could serve it the same way — out of scope here.)
2. **P0 — truthful routing rows.** `av1RoutingLine` must incorporate the active decoder and the reason
   (`swForced` manual/auto, `userAv1`, policy); when ROLE_ALL has taken an HDR file, print the 8-bit
   downgrade explicitly. `decoderMimeLine`'s DV sentence gated on `deviceSupports(profile)`.
3. **P1 — verdicts from rates, not lifetime totals.** `frameVerdict` from the ring slope over the last
   ~10 samples; accumulate *playing* time separately from wall time; starvation (fed-rate < fps) diagnosed
   before renderer-drop branch; `sampleFrames` marks an epoch break when any counter decreases.
4. **P1 — pacing discontinuities excluded.** Gap >250 ms is a pause/seek boundary, not a block: reset
   `lastBlockNanos` and don't feed it to `worstNanos`/histogram.
5. **P2 — Six Questions facts.** Panel nits from the display's actual peak (420 here), not `tgtNits`;
   no sentence (or an "unknown" sentence) when static metadata is absent instead of the 1000 default.
   Separately decide whether the tone-map shader target should be the panel peak rather than the
   never-assigned 250 — picture decision, not just text.
6. **P2 — counter hygiene.** One window per printed line: take fed/pictures/rendered from one source or
   print each with its own age; rename "decoded" (it's `inputs`) to "fed"; bit depth from the active
   decoder when the format doesn't carry it.
7. **P3 — DV counter labels.** Mark steps 3–4 as HEVC-only in their text, or count AV1 RPU OBUs in the
   probe (it already detects them) so "0 with Dolby Vision data" can never print for a DV file again.
8. **P3 — log hygiene.** DV-switch attempts only for DV files; refresh-match ask once per (fps, mode) pair.

**Retest protocol after the fix:** DVprofile10 should open on `ffmpeg-libdav1d` and play at full rate
(base layer — check dark-scene banding from 8-bit PQ quantization); both AV1 HDR samples should show the
downgrade row honestly and play as now; Jolt: 30 s continuous play before opening Details (and note the
pause, per D5); jellyfish: copy to internal storage and retest to split SAF-read vs decoder bitrate.

## 6. Honest limits of this audit

No device in the workspace: the swForced trigger (manual vs automatic) and the exact jellyfish bottleneck
split are labelled inferences. System dav1d's internal thread count was not measured — only its delivered
frame rates from the dump. G2b (post-fade audio divergence) is not addressed by these dumps; note the
audio sections were in *Speaker stereo (auto)* output here, XTC/route-fade inactive — the Phase 5 route
change test still needs a headphones/virtualiser run.

## 7. Addendum (owner challenge: "are these the final problems?") — supplementary list

No. The sections above audit **four dumps only**; they are not a final problem list for the app.
Confirmed-existing items outside that scope, plus minor dump items missed on the first pass:

**Already registered, still open in 0.13.6 (not exercised by these dumps):**
- **G2b** — post-fade cross-processor audio divergence (host-proven, device-unconfirmed). All four dumps
  are Speaker-stereo output with virtualisation off and XTC inactive, so they contain zero evidence about
  the route-change-under-XTC experience. The Phase 5 headphones test is still outstanding.
- **C1 (native half)** — the shipped APK contains the prebuilt `libroomstageVideo.so`, which predates the
  AV1-knob diff: `av1ApplyGrain`/`av1MaxFrameDelay` are wired in Java and C source but **inert in 0.13.6**
  until an NDK rebuild. (The 8-arg Java `nOpen` binding to the old 6-arg native works on arm64 — these
  dumps prove the decoder runs — but the knobs themselves do nothing yet.)
- **H1b** — export path channel order: `AudioConvert` via `FfmpegExpose` still writes multichannel PCM in
  FFmpeg's order into exported WAV/FLAC (`tests/AUDIT-H-AB.md:103`). Open since 0.13.5.

**Minor dump items missed on the first pass:**
- **D11** — Video-section `Bitrate` row silently suppressed in all four dumps: `DetailsView.row()` drops
  empty values and these formats carry `averageBitrate == 0`; the File section's overall bitrate (from the
  probe) exists, so the row vanishes instead of printing "unknown".
- **D12** — Device-section line `AV1 via dav1d when the device has no AV1 decoder` (`CodecReport.java:190`)
  is stale since 0.13.1/0.13.2 — these very dumps show dav1d used *with* a phone AV1 decoder present.

**Checked and deliberately not counted:** `Aspect breathing … rect 0,0-256,256` (fixed analysis window by
design), `Motion study: not used yet` (feature not engaged), Buttons "23 of 24" (the one is Subtitles —
no track in file; explained in its own row; jellyfish's 21/24 = audio-track + subtitles + sync, all explained).

**Untested unknowns (cannot be claimed either way from these dumps):** headphones route change and XTC by
ear; HEVC-based Dolby Vision (profiles 4/5/8 declared on this phone — no dump); true HDR via the phone's
decoder at ≤2048 (1080p HDR AV1 A/B against the software path); subtitles/ASS rendering (no subtitle track
in any test file); satellite surrounds; sustained playback/thermal (Film Budget never got its 3 minutes;
Jolt's 1.2× decode margin is a cold-start snapshot); jellyfish from internal storage (SAF-read vs decoder
bitrate split); PiP/screenshot/sync buttons (self-reported "ready" ≠ device-verified).
