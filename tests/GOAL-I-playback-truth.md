# GOAL I — "Playback truth" (0.13.7): AV1 and DV10 play without problems; Details stops lying

Written 2026-12-28 from the Phase 5 device audit (`tests/AUDIT-PHASE5-device.md`, incl. §7 addendum).
Executor instruction: execute the phases below in order, gates first (write the failing host test before
the fix), never claim a device result you did not measure, keep frozen files byte-identical.

## 0. Goal in the owner's words, converted to acceptance criteria

After this ship, on the owner's phone (Xiaomi pipa, SM8250, Android 14):
1. Plain AV1 files (SDR and HDR, up to 4K) play smoothly — no slideshow, no silent wrong-decoder surprise.
2. `DVprofile10.mkv` (DV profile 10, AV1-based) plays smoothly at full frame rate as its HDR10-compatible
   base layer through the app's dav1d — the VLC behaviour — honestly labelled. (True DV10 decode stays
   with a phone decoder *only* on phones that declare profile 10.)
3. No glitch from the Phase 5 audit list is visible any more: no lying routing/DV rows, no lifetime-average
   frame verdicts, no pause-poisoned pacing, no invented nits/bit-depth/bitrate numbers, no alarming
   HEVC-only DV counters on AV1 files, no stale device text.
4. Exported multichannel WAV/FLAC (H1b) carry channels in the correct order.

**Explicit exclusion:** `jellyfish-300-mbps-4k-uhd-hevc-10bit.mkv` (300 Mb/s torture file). No work on it;
no fix is promised for it. Its only allowed touch is nothing at all.

**Honesty clauses (binding):**
- Live DV10→DV8.1 conversion in the player is **rejected** (AV1→HEVC transcode: latency, loss, heat —
  see audit ask). Offline file conversion is out of scope for the app.
- The CPU surface-copy drawing cost (~25–35 ms/frame at 4K) is **not** rewritten this ship. Phase 2 makes
  the verdict honest about it; a GPU-upload rewrite is a separate future goal gated on a steady-state
  device measurement (30 s continuous Jolt playback, no pause).
- The arm64 `.so` cannot be rebuilt here (no NDK): the AV1 knobs remain a registered device-ship item,
  defaults unchanged, no UI added for them.
- G2b (post-fade audio divergence) gets **no blind code change**. It closes only on the owner's by-ear
  route-change test (Phase 5 below); a clean listen closes it as inaudible.

## Phase 1 — DV10 routing (the only playback-behaviour change)

1. `FfVideo.codecFor`: `video/dolby-vision` with AV1 codecs (`dav1.*`, from codecs string or init data)
   maps to `libdav1d` (respecting the `av1` switch / `allowH264` force parameter exactly as `video/av01`).
2. Pure policy in `VideoDecodePolicy`: `appDav1dForDvAv1(sampleMime, dvProfile, deviceDeclares)` —
   true only for DV mime + profile 10 (AV1-based) + decoder **not** declared. Host-tested.
3. `FfVideoRenderer.accepts`: DV-AV1 special case — taken by ROLE_AV1/FALLBACK only when the phone does
   not declare that DV profile; ROLE_ALL (manual per-video force) may take it anyway. `createDecoder`
   must reach `libdav1d` for DV mime. Factory order unchanged (ROLE_AV1 already inserted at index 0 when
   the AV1 switch/choice is on); a phone that *does* declare DV10 keeps MediaCodec DV-first behaviour.
4. `trySoftwareDecoderAfter` then works for DV-AV1 automatically (codecFor non-null) — verify, no edit
   expected beyond step 1.
5. Gate: new `tests/V277Tests.java` — codecFor DV/dav1 cases (incl. negative: dvhe codecs → null,
   dav1 with av1 switch off and no force → null), policy table, accepts() table for DV10 formats with
   `DvCompat.deviceSupports` stubbed via its static flags. Written **before** the fix, red first.

## Phase 2 — Diagnostics truth (no picture/sound behaviour change)

1. **Routing rows report reality.** `av1RoutingLine`: state the *active* decoder; append the true reason
   (preferForThis/swForced, userAv1, oversize vs declared caps, no phone AV1); when app dav1d is serving
   an HDR film, append the 8-bit downgrade warning. `decoderMimeLine`: the "DV reaches the panel"
   sentence only when the phone declares the profile AND the serving decoder is not the app's; DV10 on
   app dav1d prints the base-layer sentence; DV10 on an undeclared system decoder prints the warning.
   `dvDecoderLine`: append the app-dav1d base-layer note when `appDecoderActive()`.
2. **Frame verdict from recent rate.** Pure helper (in `DecodeSpeed` or policy class): slope of the
   1 s ring over its span, restarting the window at any counter decrease. `frameVerdict` uses recent
   rate when ≥3 samples span ≥2 s (lifetime rate only as fallback); starvation branch (fed-rate ≪ fps)
   outranks the generic dropped branch for non-app decoders. `sampleFrames` resets the ring on counter
   decrease (epoch break) instead of splicing epochs.
3. **Pacing pauses excluded.** `PacingStats.onBlock`: gaps >250 ms are discontinuities — not counted in
   histogram or worst-block. Host test: normal blocks + one 28 s gap → worst stays small, verdict stable.
4. **Six Questions facts.** `PicturePlan.peakNitsMeasured(f)` (0 = unknown, no 1000 default) used by
   `sixFacts`; panel nits from the same display-peak source the device section uses (was `tgtNits`,
   a never-assigned constant 250). `SixQuestions.ask` dark-answer requires both numbers > 0.
5. **Bit depth / bitrate rows.** `VideoInfoText.bitDepth(f, hint)` overload: format → active-decoder hint
   → PQ/HLG AV1/DV ⇒ 10. Video Bitrate row prints "unknown" instead of vanishing (`DetailsView.row`
   drops empty strings — pass text, don't change the view).
6. **Stale text.** `CodecReport` AV1 line rewritten to the real 0.13.1+ rules. DV counter step labels in
   `VideoPath.rows()` clarified as HEVC-only steps (step 3 header, step 4 RPU count) so AV1 DV files
   don't print "0 with Dolby Vision data" as if measured.
7. **Decode verdict honesty.** `DecodeSpeed` overload including drawing ms/frame: tight-budget warning
   when drawing alone approaches the frame budget. `FfVideoDecoder` gains a render-ms getter;
   `decodeLoadLine` passes it. No renderer behaviour change.

## Phase 3 — H1b export channel order

Locate the export write path (`AudioConvert`/`FfmpegExpose`); apply the existing FFmpeg→standard
permutation (0.13.5, `FfmpegChannelOrder`) to multichannel WAV/FLAC samples before writing. Pure
permutation host test (7.1 frame: distinct value per channel in, standard order out) written first.
Playback path untouched.

## Phase 4 — Ship

Full host suite (`tests/run-host-tests.sh`, new V277 section; judge by `RESULT:` line + zero `^FAIL`,
never by piped exit codes) → Android javac gate on final tree (build-apk step-2 mirror, 164+ files,
exit 0, logged) → `bash tools/bump-version.sh 0.13.7 101` →
`bash tools/build-apk.sh /home/user/.cache/deps /home/user/roomstage-player/build-output /home/user/KEY.pk8 /home/user/CERT.pem`
(ABSOLUTE out dir, hard rule) → apksigner verify/zipalign/badging/sha256 → Drive upload with md5 check →
`tests/AUDIT-I-0137.md`. Frozen files must stay byte-identical (suite UNCHANGED line).

## Phase 5 — Owner device matrix (pass criteria; jellyfish excluded)

1. DVprofile10.mkv → Decoder row `ffmpeg-libdav1d`, plays ~24 fps (last-10-s rendered steps ≈24/s),
   DV row says base layer/HDR10, no misleading DV panel claim.
2. Both plain AV1 HDR samples → if app dav1d serves them, routing row says so + 8-bit note; smooth.
3. Jolt clip played 30 s continuously (no pause) → steady-state last-10-s ≈24/s after ramp acceptable;
   report drawing avg + any late drops. (Feeds the deferred GPU-upload decision.)
4. Headphones, virtualiser on, mid-film route switch → no click/dip/swallow (closes or reopens G2b).
5. One HEVC Dolby Vision clip (P8) → still on phone DV decoder, DV rows claim DV only there.
6. Pause 30 s during playback → resume: pacing worst-block must **not** show the pause.
7. Details spot-checks: panel nits = 420-class number, no invented 1000-nit peak on SDR files,
   AV1 bit depth shows 10 on HDR files, Bitrate row present ("unknown" acceptable).

## Register (living)

| ID | Problem | Status |
|----|---------|--------|
| DV10-1 | DV10 routed to slow system dav1d; app dav1d never offered; no fallback | OPEN → Phase 1 |
| DG-1 | Routing/DV rows report policy, not reality; silent HDR downgrade | OPEN → Phase 2.1 |
| DG-2 | Frame verdict lifetime-average; epoch splicing; starvation mislabelled | OPEN → Phase 2.2 |
| DG-3 | Pacing worst-block counts pauses | OPEN → Phase 2.3 |
| DG-4 | Six Questions: fake panel nits (250 const) + fake 1000-nit peak | OPEN → Phase 2.4 |
| DG-5 | Bit depth unknown / Bitrate row vanishing / stale CodecReport text | OPEN → Phase 2.5–2.6 |
| DG-6 | HEVC-only DV counters printed as measurements on AV1 DV | OPEN → Phase 2.6 |
| DG-7 | Decode verdict ignores drawing cost | OPEN → Phase 2.7 |
| H1b | Export WAV/FLAC channel order = FFmpeg order | OPEN → Phase 3 |
| G2b | Post-fade audio divergence (host) | OPEN — Phase 5.4 by-ear gate, no blind fix |
| C1 | AV1 knobs inert until NDK rebuild of `.so` | OPEN — device-ship, unchanged this ship |
| DRAW | CPU surface-copy drawing cost at 4K | OPEN — deferred GPU-upload goal, Phase 5.3 gate |

## Code map (verify — lines drift)

`video/FfVideo.java` codecFor/isHdr/dav1dOpenOptions · `video/FfVideoRenderer.java` accepts/
beyondPhoneAv1/supportsFormat/createDecoder · `video/VideoDecodePolicy.java` reason/appDav1dForAv1 ·
`audio/PlayerRenderersFactory.java` buildVideoRenderers/DvFirstVideoRenderer.getDecoderInfos/decoders() ·
`DvCompat.java` profileOf/deviceSupports/parse/hevcCompatible · `DvConvert.java` mismatch ·
`DvInput.java` decide/decRpu · `PlayerActivity.java` av1RoutingLine ~359, decodeLoadLine, frameVerdict
~422, sampleFrames ~338, decoderMimeLine/dvDecoderLine ~459, trySoftwareDecoderAfter ~3300,
sixFacts ~6910, details Video section ~6820 · `audio/PacingStats.java` onBlock ·
`audio/RoomStageAudioProcessor.java` pacing call ~256 · `SixQuestions.java` Facts/ask ·
`PicturePlan.java` peakNits · `VideoInfoText.java` bitDepth · `VideoPath.java` rows() ·
`CodecReport.java:190` · `DetailsView.java` Section.row · export: `AudioConvert`/`FfmpegExpose` ·
`video/DecodeSpeed.java` verdict · `video/FfVideoDecoder.java` dropStats/render counters ·
suites: V276 (knobs) pattern for V277; runner `tests/run-host-tests.sh`.

## Do not retry / hard rules

- No live AV1→HEVC transcode for DV8 in the player (rejected above); no relabel-only "conversion".
- No output-side levelling in XTC; frozen files (`cinema/*`, grid) byte-identical; no
  `androidx.annotation` on any classpath; host compile always `-encoding UTF-8` (stale-class trap);
  judge builds by verify/sha256 lines, never piped `$?`; absolute out-dir for build-apk.sh;
  `bash tools/…` prefix; gates written before code, red first; honesty labels on every open item.
- Jellyfish 300 Mb/s: **excluded by the owner** — do not touch, do not tune for it.

## Definition of done

Phases 1–4 complete with V277 green inside a full-suite `RESULT: PASSED`, javac exit 0 on the final
tree, 0.13.7 APK verified + Drive-uploaded (md5-checked), audit written with Phase 5 matrix handed to
the owner. "No problem" claims are limited to what the host gates prove; device claims await Phase 5.
