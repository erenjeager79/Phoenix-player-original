# AUDIT — GOAL H, Phases A+B (one build): front speaker virtualiser + FFmpeg audio decoders

Ship: **0.13.5 / 99** — `build-output/Phoenix-Player-0.13.5.apk`, sha256
`803d5dc232482b46688a53f1807672e6ae86c809b22c4be8a7224351868437db`, Drive id `183pBgeyDEA53xgNkph_BjmYWFK8SWikv`
(md5 `8879f5f655aeea5e353fddf7fba8b830` verified against the local file). Brief: `tests/GOAL-H-xtc-decoders.md`.

## Phase B (H1) — what was wrong, with evidence

The FFmpeg audio path (Media3 FFmpeg extension, pinned as Jellyfin's fork
`org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1`, which embeds **FFmpeg 6.0** and carries no channel-mapping
patches — its release notes list only POM/minSdk changes, and its renderer bytecode matches upstream 1.9.0):

1. The stock renderer's `getOutputFormat` sets **channelCount only** (proven twice: `javap -c` on the shipped
   AAR's `FfmpegAudioRenderer` bytecode, and upstream 1.9.0 source line 132). The sink therefore derives the
   Android positional mask from the count (6→5.1, 7→6.1, 8→7.1-surround) while the PCM stays in the order the
   FFmpeg decoder emitted. Any decoder layout whose emission order ≠ Android's mask order misroutes channels:
   the same defect class as GOAL G's D1, at the decoder boundary.
2. Per-decoder emission orders, FFmpeg n6.0 sources (fetched to the sandbox, grepped, then deleted):
   - `dcadec.c ff_dca_set_channel_layout` + `dca2wav_norm`: DCA Ls/Rs → AV **side** bits 9/10, Cs → BC bit 8,
     Lsr/Rsr → back bits 4/5, WAV-order emission. ⇒ **DTS-ES 6.1 emits FL FR FC LFE BC SL SR** (Android expects
     BL BR BC: back-centre played from back-left, sides from back-right and back-centre) and **DTS 7.1 emits
     FL FR FC LFE SL SR BL BR** (back↔side swap). SOURCE-VERIFIED.
   - `ac3_channel_layout_tab.h`: acmod 7 → `AV_CH_LAYOUT_5POINT0` (side) ⇒ AC-3/E-AC-3 5.1 emit side order —
     a same-side angle difference at the sink's back pair, **no target position exists in the 5.1 mask**, so no
     permutation is possible; accepted and documented. SOURCE-VERIFIED.
   - E-AC-3 7.1: independent frame source-verified side-ordered; the dependent frame's 2 channels follow it in
     the buffer ⇒ same back↔side swap as DTS 7.1. The dependent pair's labelling is **INFERRED** (DD+ spec);
     applied, with the honest caveat recorded.
   - `aacdectab.h`: AAC 5.1 = 5POINT1_BACK (correct); 8 ch = 7POINT1_WIDE_BACK — buffer positions 4/5 already
     match BL/BR; 6/7 carry front wides where the mask says SL/SR — same-side error, no target, accepted.
   - `alac_data.c`: 5.1/6.1-back correct; 8 ch wide-back, same accepted case.
   - `mlp.c`: TrueHD ≤6 ch = 5POINT1_BACK correct; 8 ch wide-back, same accepted case.
   - `flac.c`: **FALSE POSITIVE CAUGHT DURING AUDIT** — FLAC emits the file's own order (identity mapping; no
     name-based scatter), which equals Android's at every count. The declared 7POINT1 label only mislabels
     channels inside FFmpeg; the sink never sees it. The bundled channel-test FLACs decode correctly through
     this path. No correction, and this retracted an earlier draft-row that would have *broken* FLAC 7.1.
3. **Fix**: app-side renderer `androidx.media3.decoder.ffmpeg.FfmpegOrderAudioRenderer` (upstream renderer
   verbatim + a wrapper decoder `FfmpegOrderDecoder` that permutes each decoded buffer via
   `FfmpegChannelOrder`) assembled by `PlayerRenderersFactory.buildAudioRenderers` — the stock renderer is
   replaced in place (same name, same sink, same list position; the stock class is then unreferenced and R8
   strips it). Corrections applied: `(dts,7)→{0,1,2,3,5,6,4}`, `(dts,8)→{0,1,2,3,6,7,4,5}`,
   `(eac3,8)→{0,1,2,3,6,7,4,5}`. In-place, interleaved, int16/float32, no allocation per frame, no latency.
   Applies identically in RoomStage and Direct modes (decoder-boundary truth).

### Self-audit trail (Phase B) — mistakes predicted, found, fixed

- Predicted: AAR surgery would break `tools/deps.lock` checksums → rejected; replacement-at-assembly chosen.
- Found: `androidx.annotation.Nullable` does not exist on any classpath here (`annotation-1.6.0.jar` ships zero
  classes; `android.annotation.Nullable` is package-private in the SDK stub) → annotations dropped, nullability
  in javadoc (both files note why).
- Found: a **private nested class cannot be the type argument of its own class's extends clause** — the clause
  is attributed before the class's members are entered → wrapper moved to its own top-level class.
- Found (my own test): the first `xtc.levelreaches` stimulus used an open-loop comb model; the recursion's true
  response is `1/(1+s(g0·z^-13+g1·z^-14))` → −3.6 dB at the comb null, not −6 → test corrected to the recursive
  model (measured +3.71 dB vs predicted +3.6) and a second run with a stability-limit tap now actually engages
  the −6 dB clamp (measured −6.00 exactly).
- Found (my own invocation): the "jar tool temp vanished" build failures were caused by passing a *relative*
  output dir — the jar step's target resolved to `classes/build-output/work/...` (missing parent). Reverted a
  premature build-script change; rebuilt with absolute paths. The script itself is unchanged from 0.13.4.

## Phase A — virtualiser audit result

`CrosstalkCancel` read line-by-line against the shipped contract; pipeline order in
`RoomStageAudioProcessor.queueInput` verified (engine → XTC when `active(headphones)` → route crossfade →
evening; `headphones = mode == MODE_ROOMSTAGE` in `applyRoomPrefs` — RoomStage mode is the app's "on
headphones" declaration, with auto-mode switching as the safeguard). Findings:

- **Doc defect (fixed)**: the class javadoc said the auto level has a "2 s time constant" while the shipped
  constant is `LEVEL_MS = 400` (window). Javadoc corrected; no behaviour change.
- **Verified deliberate (documented, not changed)**: `powOut` is measured *before* the LIMIT clamp — the
  leveller must compensate the canceller's energy change, not chase the limiter's own reduction (same principle
  as the input-side measurement comment already in the code).
- **Verified correct**: bypass bit-exact when disabled *and* at strength 0; `setParams` sum-clamp to 0.9 with
  ratio preserved; delay clamped to [1, RING/2−1]; NaN taps → defaults; recursion writes history after both
  channels are computed (no within-sample feedback); the auto-level fixed point is the scale-invariant
  `1/sqrt(A)`; the ±6 dB clamp and 0.5 dB/s slew law hold under the corrected recursive model.
- **Pinned (was un-pinned)**: new `V273Tests` checks — `xtc.levelcap` (≤ +6.05), `xtc.levelclamp` (−6.00
  engaged by a +20 dB stimulus at a stability-limit tap), `xtc.slew` (0.00133 dB per 128-frame block, at the
  cap), `xtc.levelfloor`, `xtc.leveltarget` (+3.71 vs +3.6 predicted), `xtc.zerostrength` (bit-identical
  buffer), `xtc.sumclamp`, `xtc.nan.g0/g1`, `xtc.delay.min/max`.
- Depth dialog labels (`xtcDepthMeasure`: −19.0/−22.6/−14.4 dB) remain consistent with `V81Tests xtc.leak`.

## Ship record (definition of done)

| Gate | Result |
|---|---|
| Focused suites | V273Tests **22/0** (new); V272, DiscreteTests 32, V2Tests 8, V81 — all green in the run |
| Full host suite | `RESULT: PASSED`, exit 0 → `tests/host-results-0135.txt` (run twice: pre-bump and at 0.13.5) |
| Android javac | exit 0, all 164 app sources incl. the 3 new files → `tests/android-javac-0135.txt` |
| Version | 0.13.5 / 99 — BuildInfo, manifest, build script, 20 version-asserting suites agree |
| APK | signed key 2, v3 scheme, `apksigner verify` OK, zipalign OK, 20,825,885 B, sha256 above; badging confirms 99/0.13.5 |
| Drive | id `183pBgeyDEA53xgNkph_BjmYWFK8SWikv`, md5 `8879f5f655aeea5e353fddf7fba8b830` == local |

## Not verified / honest limits

- **No real DTS/E-AC-3 6.1/7.1 file was decoded here** — the corrections are proven from FFmpeg 6.0 source +
  unit tests of the permutation and buffer rewrite; by-ear validation on the device is Phase F (owner).
- E-AC-3 7.1's dependent-pair labelling is inferred (documented above); if a real DD+ 7.1 file ever sounds
  side/back-swapped *with* this build, the inference is wrong and the row is removed.
- The rare DTS 7.1-wide (Lw/Rw) variant shares the (mime, count) pair and takes the 8-ch swap; its own order is
  already Android's, so that case acquires a same-side error (rare variant vs common case, accepted).
- The conversion path (`AudioConvert` via `FfmpegExpose`) still writes multichannel PCM in FFmpeg's order into
  exported WAV/FLAC — registered as **H1b**, next phase.
- Device listening (XTC depths on familiar material; a 6.1/7.1 DTS file if one exists) is the owner's check.
