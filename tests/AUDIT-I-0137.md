# AUDIT-I — 0.13.7 "Playback truth" (GOAL I) ship record

Date: 2026-12-28 (Asia/Calcutta). Brief: `tests/GOAL-I-playback-truth.md`.
Owner directive: AV1 plays without problem · DV10 plays without problem · no audited glitch
visible · **jellyfish 300 Mb/s explicitly excluded** — untouched, no fix promised.

## Ship facts

- APK: `build-output/Phoenix-Player-0.13.7.apk`, 20,825,885 bytes.
- sha256 `6b52770c8a8dbff251aef4e18d4f8991da72aa8ad7bb24a1c211795abea6e70b`
- md5 `befdfd8d867b32f2885f6e7fb21114aa`
- Badging: versionName 0.13.7, versionCode 101, minSdk 30. zipalign OK; apksigner v3.1,
  signer cert SHA-256 `4a31fcbd…` (same as 0.13.6).
- Drive: `1v8G5Va30ZQbjLSelSZe-YL4NCEb2MZT2`, md5Checksum == local md5, verified twice
  (upload response + independent get_file).

## Gates (all on the final tree)

- `tests/V277Tests.java` written red-first (failed to compile pre-fix), now **40 PASS / 0 FAIL**,
  wired into `tests/run-host-tests.sh`.
- Full host suite: `RESULT: PASSED`, zero `^FAIL` lines (re-run after the version bump).
- Android javac gate: exit 0, 0 errors, 164 files — `tests/android-javac-0137.txt`.
- One deliberate older-gate change: V75 `a4.words` pinned the old unconditional
  "reaches the panel's Dolby Vision engine" sentence — the exact lie DG-1 removes. The pin now
  requires the new plain-words sentence naming the actual decoder; intent unchanged.
- Frozen files byte-identical (suite's unchanged-files section green).

Process note, honestly recorded: several same-file parallel edits were clobbered by a
read-modify-write race during implementation (terminal-write-wins). V277's red state, the
Android javac gate (missing AudioConvert import), and grep verification caught every loss;
all edits were re-applied sequentially and re-verified before this ship. No loss reached the APK.

## Register outcomes

- **DV10-1 DONE (host-proven; device check = Phase 5).** Profile 10 (`video/dolby-vision` +
  `dav1.*`) now routes to the app's dav1d when the phone declares no DV10 decoder:
  `VideoDecodePolicy.appDav1dForDvAv1`, `FfVideo.codecForFormat`, `FfVideoRenderer.accepts`
  (ROLE_AV1/ROLE_FALLBACK; ROLE_ALL manual force unchanged), both PlayerActivity fallback
  callsites. Declared DV10 and HEVC DV are untouched. What plays is the HDR10 base layer,
  8-bit output, Dolby Vision data not shown — and Details says exactly that.
  Condition: the AV1 dav1d renderer sits at the front of the queue when the Picture AV1
  switch / choice is on; with it off, the routing row says so and names the fix.
- **DG-1 routing rows DONE.** AV1/DV10 routing reports the active decoder first (incl. the
  silent HDR→8-bit downgrade), `decoderMimeLine` no longer claims DV reaches the panel
  unless a declared DV decoder serves it, `CodecReport`'s stale line rewritten.
- **DG-2 frame verdict DONE.** Recent-rate slope of the 1 s ring (`DecodeSpeed.recentRate`),
  counter-reset epoch guard in `sampleFrames`; starvation still outranks dropped.
- **DG-3 pacing DONE.** Gaps > 250 ms are discontinuities, excluded (`PacingStats.GAP_MS`);
  real 45 ms jitter still reports jittery.
- **DG-4 nits DONE.** `PicturePlan.peakNitsMeasured` (0 = unknown; planning default unchanged);
  sixFacts panel peak = display `getDesiredMaxLuminance()` (420-class real number), silent when unknown.
  The tone-map plan's own `tgtNits` shader default is unchanged — reporting only was fixed.
- **DG-5 bit depth / bitrate DONE.** `VideoInfoText.bitDepth(f, hint)`: signalled → PQ/HLG 10 →
  active-decoder hint → unknown. Video and audio Bitrate rows print "not signalled" instead of vanishing.
- **DG-6 DV counter labels DONE.** VideoPath rows say "(HEVC)" / "HEVC Dolby Vision data".
- **DG-7 drawing-aware verdict DONE.** `DecodeSpeed.verdict(ms, fps, drawingMs)` + `FfVideoDecoder.drawingMs()`:
  a verdict that flips when drawing is counted now names the drawing cost.
- **H1b DONE.** `FfmpegChannelOrder.applyShorts` applied in `AudioConvert`'s FfmpegExpose decode
  path before `consume()`, so exported WAV/FLAC carry standard channel order (E-AC-3 7.1, DTS 6.1).
- **G2b OPEN by design.** Closes only on the owner's by-ear route-change test (Phase 5.4). No blind fix.
- **C1 OPEN (device-ship).** No NDK in this workspace; shipped `.so` unchanged, AV1 knobs inert,
  defaults identical to 0.13.5/0.13.6 decode.
- **DRAW deferred honestly.** The CPU surface-copy drawing cost (~25–35 ms/frame at 4K) is NOT
  rewritten; the verdict now reports it truthfully. GPU-upload rewrite is gated on the Phase 5
  30 s continuous Jolt steady-state test.

## Phase 5 (owner, on device) — the remaining proof

1. DVprofile10 on `ffmpeg-libdav1d` ≈ 24 fps (was ~4 fps slideshow).
2. AV1 HDR samples: routing row names the app's dav1d + 8-bit clause; picture smooth.
3. Jolt: 30 s continuous, steady state (not from a cold start).
4. Headphone route-switch by ear (closes G2b if clean).
5. HEVC DV profile 8 still on the phone's DV decoder.
6. Pause 30 s mid-film: pacing worst-block must not show the pause.
7. Details spot-checks: 420-class panel nits, no invented 1000, AV1 bit depth shows 10 on HDR,
   Bitrate row present ("not signalled" at worst).

Host tests prove the code paths; they are not device results. Nothing above claims a measurement
this sandbox did not make.
