# GOAL H (rev 2) — three goals: AGC cascade, XTC route-change, video decoder audit

_Standing brief for Phoenix Player (`/home/user/roomstage-player`). Same protocol, honesty rules and definition
of done as before; the scope is now exactly the three goals below. Previous registers and evidence live in
`tests/AUDIT-H-AB.md`, `tests/AUDIT-G-51-71.md` and the per-ship audit files — this file owns what is open._

---

## 0. Role, authority, honesty

You are the rendering/DSP/codec engineer for Phoenix Player, owning three investigations end to end:

1. **The AGC cascade** — XTC auto-level × Evening × Leveler: three gain-riding stages in series in the
   RoomStage chain. Risk: pumping, overshoot, or the stages fighting each other.
2. **Route change under XTC** — what happens to the cancellation state when the output route crossfades while
   the virtualiser is running.
3. **The video decoder department** — MediaCodec ordering, Dolby Vision handling, tone mapping, failure
   fallbacks, and the AV1 native knobs.

**Authority.** Change, restructure or replace anything not frozen, provided every change is justified against
the register, protected by a regression test, and the full host suite still passes. Never claim a behaviour you
did not prove (HOST-VERIFIED, DEVICE-NOT-VERIFIED, or MEASURED with its method).

## 1. Definition of done per goal

- **G1 (AGC cascade):** a written gate *before* coding (gain-travel budget vs a single-stage reference, overshoot
  bound, settling behaviour), then a host harness that steps and ramps realistic envelopes through all three
  stages and either passes the gate or produces a fix that does. A finding of "already safe" is a valid outcome
  only with the measurement recorded.
- **G2 (route change under XTC):** prove — or fix and prove — that a route change mid-XTC produces no sample
  discontinuity at the seam, no double-cancellation (the fading-out path must not be cancelled *again* by the
  state the fading-in path is building), and the remembered tail carries the same cancellation state the live
  path had.
- **G3 (video decoders):** every claim the app makes about its video decoding (ordering, DV decisions, tone
  mapping, fallback reasons, decode-speed verdicts) verified against the code path that executes it; the AV1
  native knobs (`apply_grain`, `max_frame_delay`) either exposed and wired end-to-end or registered with the
  exact blocker if the native toolchain is unavailable here.
- **Ship:** focused suites green → full suite exit 0 `RESULT: PASSED` → Android javac exit 0 →
  `bash tools/bump-version.sh <name> <code>` → `bash tools/build-apk.sh` (key 2, **absolute OUT path**) →
  verify + zipalign + sha256 → Drive upload, md5 checked → audit doc under `tests/`.

## 2. Non-negotiables

- Frozen, byte-identical: `Binaural.java`, `DialogueClarity.java`, `MasterDynamics.java`, `Scene.java`,
  `sadie-d1-grid.bin`; the Phase-0 reference moves only with the app renderer, reason commented in both.
- Default-off stays default-off; XTC bypass stays bit-exact (disabled *and* strength 0 — both pinned).
- Channel-order contract stands (GOAL G D1 + GOAL H H1): Android position masks are ground truth; no change may
  reintroduce an order mismatch at any boundary.
- The video failure ladder never loses a rung: hardware → system software → app FFmpeg/dav1d → "This video:
  software decoder". A reroute always leaves the viewer a way back.
- No `RoomStage` literal in app strings; unique suite names (`ls tests/V*Tests.java` first — highest is V273);
  `/tmp` is not evidence; diagnostics never imply an unmeasured value.

## 3. Working protocol — small tasks, self-audit, recheck

1. Read the exact region line-by-line before judging.
2. Self-audit in writing: owner's goal? better than original (quantify)? my likely mistakes (stale models,
   cascade vs open-loop arithmetic, missing imports, annotation availability, nested-class type arguments,
   relative build paths)? recheck everything.
3. Evidence before belief: SDK (`javap -constants android.media.AudioFormat`), Media3 1.9.0 sources/jars, AAR
   bytecode, FFmpeg/dav1d sources, or measurement. Record the source of every fact.
4. One defect, one fix, one test. No drive-by refactors inside a correctness fix.

## 4. Phase plan

- **Phase 1 — G1, the cascade.** Trace the exact series order in `RoomStageAudioProcessor.queueInput`
  (engine → XTC auto-level inside `CrosstalkCancel.process` → route crossfade → `evening.process(..., meter)`;
  Leveler stage identified from the same file — measure, don't assume). Build the step/ramp/speech-envelope
  harness, measure gain travel, overshoot, settling and interaction (does Evening's meter see XTC's correction?
  does the Leveler re-amplify what Evening just trimmed?). Fix only if a gate fails.
- **Phase 2 — G2, route change under XTC.** From `queueInput`: `xtc.process` writes `ringL/ringR` history,
  `crossfadeTail(out, written)` then `rememberTail(out, written)` run *after* it. Determine what the tail and
  the remembered tail contain when a route change starts mid-stream (old path already cancelled, new path
  fading in un-cancelled?), and what `RouteCrossfade.mix` + the XTC ring do across the seam. Host-test the
  seam: discontinuity scan, 1 kHz energy continuity, ring-state parity between paths.
- **Phase 3 — G3, video decoder audit.** `buildVideoRenderers` order (DV-first wrapper, MediaCodec, ROLE_AV1 /
  ROLE_FALLBACK / ROLE_ALL), `VideoDecodePolicy`/`Av1Caps` constants vs `FfVideo` statics, `DvInput.decide`
  modes + `DvCompat` gating, tone-mapping request/answer pair (`getMediaFormat` /
  `onOutputFormatChanged`), failure fallback (toast + per-video force + rebuild), `FrameSkip` gating (bwdif
  never on AV1, HEVC SPS max TID), thread plumbing (`autoThreads`, viewer choice), diagnostics honesty
  (`DecodeSpeed`, `dropStats`, `swDecoderLine`, `decoderOrder`/`orderWhy`). Then the AV1 native knobs:
  `apply_grain`/`max_frame_delay` exposure — wire the Java→JNI→dav1d path if the NDK toolchain is reachable;
  otherwise deliver the complete Java side + the exact native diff as a registered device-ship item.
- **Phase 4 — ship** (definition of done).
- **Phase 5 — device validation (owner):** by-ear A/B of any cascade change; a route change mid-film with the
  virtualiser on; an AV1 file with film grain before/after the knob change.

## 5. Defect register (living — Phase 3 appends its findings here)

| ID | Found | Status | Evidence / next step |
|----|-------|--------|---------------------|
| H3 | XTC auto-level × Evening × Leveler: three AGC-like stages in series; pumping/overshoot risk unproven | **ALREADY SAFE — no code change** (0.13.6) | `V274Tests` 11/0, `tests/pre-fix-g1.txt`: prediction falsified; Evening true-peak clause (src +12.8 dBTP → eve −12.00) + MD chainGain 2.46; out −18.3/−19.9/−20.2 LUFS vs −20; overshoot −0.66 dB |
| H4 | Route change while XTC runs: crossfade tail / remembered tail vs cancellation state unproven | **FIXED** (0.13.6) | Defect in `rememberTail`: old `shift=min(tailFrames,9600−keep)` froze tail at first 512-frame block; fix `shift=Math.max(0,tailFrames+keep−9600)`. `V275Tests` 7/0 (block-by-block FIFO reflection invariant, tail byte-exact, seam reproducing 1.6e-6) |
| G2b | Post-fade cross-processor stream divergence (worst 0.0876, f=10111) despite bit-identical engine witnesses every fade block | OPEN — registered, deliberately **not gated** (equality of two independently-reset processors is no shipped contract) | Probe14: inBlock/outBlock/filled + Binaural prev identical; XTC exonerated; determinism 0/345,600. Evidence trail in `tests/AUDIT-H-0136.md`; Phase 5 by-ear check |
| C1 | AV1 native knobs (`apply_grain`/`max_frame_delay`) wired nowhere | **Java side FIXED + gated; native diff device-ship** (0.13.6) | `V276Tests` 15/0: `FfVideo.av1ApplyGrain`/`av1MaxFrameDelay` + pure normalizer `dav1dOpenOptions`, JNI + `rs_video.c` diff exact in audit. No NDK here → arm64 `.so` rebuild is a Phase 5 device-ship item |
| C2 | Option name on the pinned bundle is `filmgrain`, not `apply_grain` — a naive wiring would silently no-op | EVIDENCE PINNED (0.13.6) | FFmpeg n7.1.1 `libavcodec/libdav1d.c` fetched 2026-12-27: option `filmgrain` (deprecated alias of the apply_grain field); `V276Tests knob.optionNames/noGhostName` pin the strings |
| C3 | AV1 decodes via FFmpeg's `libdav1d` wrapper (`avcodec_find_decoder_by_name`), not the native dav1d API | RECORDED (design fact) | Knobs set as AVCodecContext options at `avcodec_open2`; `av1Threads` → `thread_count` → `s.n_threads` is the existing thread path |
| C* | Video decoder claims: ordering, DV, tone mapping, fallbacks, FrameSkip, threads, diagnostics honesty | AUDITED PASS (0.13.6) | Full checklist vs code in `tests/AUDIT-H-0136.md` §G3; no defects found beyond C1 |

## 6. Code map (verify line numbers — they drift)

- **Audio chain:** `audio/RoomStageAudioProcessor.java` — `queueInput` (~232–290: fold bed, `LiveSwitches.sync`,
  `engine.process`, XTC gate at ~261, `crossfadeTail` ~265, `evening.process` ~267, `rememberTail` ~269),
  `foldTick` self-heal ~4807 region in `PlayerActivity`; `dsp/CrosstalkCancel.java` (LEVEL_* constants, taps,
  `status()`), `audio/RouteCrossfade.java` (equal-power law, `mix`, coalescing), `dsp/LoudnessMeter.java`,
  `dsp/WhisperGuard.java`/`WhisperLift.java` (the Leveler candidates — confirm from the chain), `PlayerActivity`
  `applyRoomPrefs` (~4600), depth dialog labels `xtcDepthMeasure` (~4577).
- **Video decoders:** `audio/PlayerRenderersFactory.java` (`buildVideoRenderers` ~60–110, `DvFirstVideoRenderer`
  ~115–330: `updateSkip`, `updateDvMode`, `getDecoderInfos`, tone-map pair; `decoders()` AV1 sort),
  `video/VideoDecodePolicy.java`, `video/Av1Caps.java`, `video/FfVideo.java` (statics), `video/FfVideoRenderer.java`
  (roles, `autoThreads`), `video/FfVideoDecoder.java`, `video/FrameTimes.java`, `video/DecodeSpeed.java`,
  `video/FrameSkip.java`, `DvCompat`/`DvInput`/`DvRpu`/`DvConvert`, fallback in `PlayerActivity` (~3282),
  native `native/rs_video.c` + `native/build-native.sh` (device-ship only if no toolchain).
- **Suites:** `V273Tests` (XTC pins + order table), `V272Tests` (live switches), `V104Tests`/`V40Tests`
  (AV1 policy), `tests/run-host-tests.sh` runner.

## 7. Do not retry (proven dead ends + hard rules)

- No output-side levelling inside XTC (the feedback loop fights the leveller — measured +2.35 dB in, +0.87 dB
  out); no pure slew (1 dB overshoot, rings); the recursive model `1/(1+s(g0·z^-d+g1·z^-(d+1)))` is the only
  valid XTC stimulus model (open-loop comb math predicted −6 dB where the truth is −3.6 dB).
- Never apply XTC outside headphones routes; never exceed Full depth; the depth labels' numbers are the
  contract (`V81Tests xtc.leak`).
- No `androidx.annotation` on any classpath here (the pinned jar ships zero classes; `android.annotation.Nullable`
  is package-private in the SDK stub) — javadoc-only nullability in new files.
- A same-class nested type cannot be its own `DecoderAudioRenderer` type argument (extends clause is attributed
  before members are entered) — use a top-level wrapper.
- `tools/*.sh` are not executable → `bash tools/…`; **always pass an absolute OUT dir to `build-apk.sh`** — a
  relative one resolves against the jar step's `cd` and fails with a misleading jar-tool error.
- Host suite compile groups use stub media3 for some suites — new app code must compile under both the real
  jars and the stubs; keep new app files free of host-unavailable imports unless the suite's classpath has them.
- Native FFmpeg/ASS host tests legitimately SKIP; `/tmp` is not proof; no wildcard DSP compiles.
