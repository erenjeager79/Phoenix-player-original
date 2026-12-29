# AV1 audit — research, engineering, and what shipped (0.13.2)

Date: 2026-12-27
Status: **HOST-VERIFIED / DEVICE-NOT-VERIFIED** (no phone run in this workspace; APK built for the user to measure)

## What the user asked

AV1 films lag "a little, improved from before" on the reference phone, and the Picture panel's AV1 controls do not
show any effect while a film plays ("the tagged buttons aren't working in real time"). Ship the next version with
smooth AV1 as the target and the controls working, visibly.

## Code findings (why the buttons looked dead)

- The AV1 controls (`AV1 decode threads`, `AV1: app's dav1d decoder`, `This video: software decoder`) all call
  `rebuildKeepingPosition()` — they **do** re-apply mid-playback (freeze-frame rebuild → `buildPlayer` → re-route →
  seek back). Nothing was broken in the wiring.
- What was missing: the controls only influence the **app's dav1d renderer** (`FfVideoRenderer` ROLE_AV1). Per the
  0.4.1 rule, a phone with a good AV1 decoder keeps every film it *declares* it can do. The reference phone (iQOO Z9,
  the test's own example) has no hardware AV1; its "own" decoder is the system software `c2.android.av1-dav1d`, which
  **declares 2048×2048**. So for every film that fits the declaration, the controls changed nothing the viewer could
  see — the phone's decoder played the film regardless of the thread count or the switch.
- The threads setting does reach the decoder verbatim: `FfVideo.nOpen(codec, extra, w, h, threads, deint)` →
  `AVCodecContext.thread_count` → FFmpeg 7.1.1's `libdav1d` wrapper → dav1d ≥ 6.0 API `n_threads` (verified against
  the FFmpeg n7.1.1 source; the old frame×tile explosion no longer exists — dav1d 1.x takes **one** thread number and
  auto-schedules frames/tiles/rows, `max_frame_delay` default `ceil(sqrt(n_threads))`).

## Research findings (internet, with the facts that decided the design)

- **Android's system dav1d uses half the cores**: `C2SoftDav1dDec.initDecoder()` sets
  `lib_settings.n_threads = max(cpu_count / 2, 1)` (override only via the `debug.dav1d.numthreads` system property),
  with a small `max_frame_delay` (frameworks/av source diff, Android Googlesource). So the app's dav1d with all cores
  is the honest "more power" path the controls should be able to summon.
- **dav1d 1.x threading**: `Dav1dSettings` is one `n_threads` (0 = logical cores), `max_frame_delay` (0 =
  `ceil(sqrt(n_threads))`, 1 = low latency), `apply_grain` (default 1 — film grain is synthesized on the CPU),
  `DAV1D_MAX_THREADS 256`, and `dav1d_get_frame_delay()` reports the pipeline depth (dav1d doxygen + GitHub header).
- **Real-time capability**: the SPIE 2022 benchmark of dav1d on Android (VLC integration) found real-time 720p30 on
  low-end devices with **4 threads** and 1080p30 on mid/high devices with **4 threads**; dav1d's task pool keeps
  2–16 threads efficiently occupied (SPIE 12226, DOI 10.1117/12.2633692). Implication: for ≤2048 films, 4–6 threads
  are usually enough; 8 buys little on big.LITTLE and can hurt (small cores finish late) — matching the app's own
  0.13.1 note that four often beats eight on a 4K film.
- **Historical tuning wisdom** (pre-1.0, Mozilla bug 1536783): tile threads over frame threads for latency/memory;
  today dav1d 1.x makes that call internally from the single `n_threads`, so the viewer-facing knob is the right one.
- **FFmpeg 7.1.1 `libdav1d` wrapper** (fetched, n7.1.1 tag): `s.n_threads = FFMIN(c->thread_count, DAV1D_MAX_THREADS)`
  when the private AVOptions are not set; `apply_grain` defaults to ON unless `export_mvs`/film-grain export is
  requested; `max_frame_delay` AVOption default 0 (auto). The app cannot change AVOptions from Java — native work,
  listed as next-ship.

## What shipped in 0.13.2 (this ship)

- **Viewer choice wins**: `FfVideo.userAv1` (volatile, session-scoped, default **off**). Picking a thread count
  (2/4/6/8) or toggling **AV1: app's dav1d decoder** sets it; picking Auto or toggling off clears it. When set, the
  ROLE_AV1 renderer takes the **current SDR AV1 film** even on a phone that has its own decoder
  (`FfVideoRenderer.accepts` ROLE_AV1 gains `|| FfVideo.userAv1`; the factory offers the renderer when
  `FfVideo.av1 || FfVideo.userAv1`). HDR never moves (`VideoDecodePolicy.appDav1dByChoice(hdr, asked)` — asked && !hdr).
- **Visible feedback**: every choice raises a Toast that says which decoder the film is on now, that playback restarts
  in place with position kept — or the honest reason nothing changed (HDR). Details' "AV1 routing" row gains
  "you chose this" when the override is active. The Picture hint explains the new behaviour.
- **Threads reach the decoder**: `FfVideoRenderer.autoThreads(cpus, av1, chosen)` (host-tested): viewer's count wins;
  Auto stays cores-capped-at-8 for dav1d, `min(4, cpus-1)` for the rest — unchanged semantics, now asserted.
- **Default-off preserved**: with no choice made, routing is byte-for-byte 0.4.1/0.13.1 (V40Tests.AV1.phone-first
  still passes unmodified, plus the new AV1.viewer-choice check).
- Reports: `tests/prod-*`-style host runs, `tests/android-javac.txt`, `tests/apk-build.txt`, APK signed.

## Test results (host, this ship)

- `V104Tests`: **31 PASS, 0 FAIL** — includes new `policy.viewer_choice` (choice takes SDR film, HDR kept, Auto hands back).
- `V40Tests`: **28 PASS, 0 FAIL** — includes new `AV1.viewer-choice` (accepts() honours the choice, HDR still never
  moves, `autoThreads` mapping asserted).
- `V27Tests`: **38 PASS, 0 FAIL** — the renderer-wiring assertion now reads the 0.13.2 condition.
- Full host suite: exit **0**, `RESULT: PASSED (no compile errors, no failing checks)` — `tests/host-results-0132.txt`.
- Android javac: exit **0** — `tests/android-javac-0132.txt`.
- Version bumped with `tools/bump-version.sh`: **0.13.0 / 94 → 0.13.2 / 96** (BuildInfo, manifest, build script; suite re-run green).

## APK artifact (signed 2026-12-27)

- **`build-output/Phoenix-Player-0.13.2.apk`** — `in.roomstage.player`, versionCode **96**, versionName **0.13.2**,
  targetSdk 34, arm64-v8a, 20,825,885 bytes.
- SHA-256: `66b70c2023e8c503ee0c491f4c56e93641c7d86c54e619ff528a3a55db3db87e`; apksigner verify: v3 scheme OK;
  zipalign OK; signer cert digest `4a31fc…ec16` = the user's key 2. Build log: `tests/apk-build-0132.txt`; R8 mapping
  kept at `build-output/r8-mapping.txt`. Installs as an update over 0.13.0/94 (same key).

## Not verified / next-ship list

- **Device smoothness**: not verified here — no phone in this workspace. The user's measurement loop: play the film,
  open Details → "Decoding" (ms/frame · threads · drops split decoder-behind vs waiting) and "Decoding, verdict"
  (real-time factor). If RTF < 1 at 8 threads, try 6 then 4; the split tells whether the decoder or the screen is late.
- **Native (needs NDK, next ship)**: expose `apply_grain`/`max_frame_delay` (and key-only decode for the
  slideshow case) through `rs_video.c` via `avcodec_open2` options; both are dav1d 1.x settings the FFmpeg wrapper
  already knows but the app cannot reach from Java. Film-grain synthesis on the CPU is the known remaining cost for
  grainy AV1.
- **10-bit SDR output** from the app's dav1d path (currently 8-bit YV12 + dither) — larger native change, keep behind
  the phone's decoder for anything HDR (unchanged rule).
- No APK-side AV1 sample exists in the workspace to measure against; no listening or device UI run happened.

## Sources

- FFmpeg n7.1.1 `libavcodec/libdav1d.c` (raw.githubusercontent.com/FFmpeg/FFmpeg/n7.1.1) — thread mapping, apply_grain
  default, max_frame_delay handling, `dav1d_get_frame_delay` → `c->delay`.
- dav1d doxygen `Dav1dSettings` + dav1d.h (videolan.videolan.me/dav1d; github.com/videolan/dav1d) — n_threads,
  max_frame_delay semantics, apply_grain default, DAV1D_MAX_THREADS.
- Android frameworks/av C2SoftDav1dDec diff (android.googlesource.com) — system decoder uses cpu/2 threads;
  `debug.dav1d.numthreads` override.
- Android 15 developer page (developer.android.com) — dav1d as the AV1 software decoder, ~3× faster than libgav1.
- SPIE 12226 (2022) dav1d-on-Android benchmark — real-time 720p30/1080p30 at 4 threads.
- Mozilla bug 1536783 — historical tile/frame thread guidance (pre-1.0 era).
