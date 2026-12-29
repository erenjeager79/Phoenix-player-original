# Discrete headroom audit — final host evidence

Date: 2026-12-27  
Status: **HOST-VERIFIED / LISTENING-NOT-VERIFIED**

## Change retained

- `DiscreteRenderer.java`: added an **opt-in, default-off** content-aware headroom estimate for discrete routes. It compares the renderer's overlap-save FFT-frame energy with the previous plus current raw-input energy, uses a slow envelope, and bounds the measured gain by the existing linear worst-case estimate. Same-block time RMS is not used because the renderer has FFT/overlap latency.
- The existing power estimate remains the default. Linear/`Maximum headroom` mode remains unchanged and disables the content-aware measurement. Stereo and `SpeakerDownmix` are unchanged.
- `RoomStageEngine.java`, `Prefs.java`, and `PlayerActivity.java`: added `correctedDiscrete` forwarding, an opt-in multichannel switch, and Details diagnostics for the live estimate, bounded measured gain, mode, and correction state. Unavailable measurements are shown as not measured, not as zero gain.
- `tests/DiscreteTests.java`: added coherent/independent, protection, reset, exact random-chunking, and live-engine setting coverage. No existing test was weakened.

## Host results

- Focused `DiscreteTests`: **32 PASS, 0 FAIL** — `tests/prod-discrete-tests-final.txt`.
- Focused `V2Tests`: **8 PASS, 0 FAIL** — `tests/prod-v2-tests-final.txt`.
- Phase 0 equivalence: 20 cases, maximum difference `2.38e-07` (floating-point reordering only).
- Complete host suite: exit **0**, `RESULT: PASSED` — `tests/host-results-final.txt`.
- Android Java compilation (the APK build's javac step): exit **0** — `tests/android-javac.txt`.
- Existing steady-state allocation check: **0 B** allocated; host CPU results are in the focused report.
- Frozen 0.13 cinema sources and `sadie-d1-grid.bin`: byte-identical; the full suite's `UNCHANGED` check passed.

### Synthetic coherent/independent measurement

Long steady-state windows were used; these are host measurements, not perceptual verdicts.

| Layout / input | Raw rendered gain | Told to dynamics | Bounded measured gain | Power estimate | Linear estimate |
|---|---:|---:|---:|---:|---:|
| 5.1, coherent 30 Hz | 6.397 | 6.509 | 6.509 | 3.268 | 6.652 |
| 5.1, independent noise | 2.318 | 3.268 | 2.390 | 3.268 | 6.652 |
| 7.1, coherent 30 Hz | 8.548 | 8.643 | 8.643 | 4.227 | 9.262 |
| 7.1, independent noise | 2.782 | 4.227 | 2.795 | 4.227 | 9.262 |

Corrected coherent-bass protection peaks were `0.9440` for both 5.1 and 7.1. Reset equals a fresh current-bank processor. Random input chunk sizes produce bit-identical complete engine output over `96,077` frames, including EOS draining. The live engine test measured a coherent estimate of `6.464` versus power `3.268`.

## Not verified / blockers

- **Real-content rerun:** the private excerpt directories referenced by `HeadroomStudy` are absent in this workspace, so the new correction evidence above is synthetic host evidence; the existing `tests/headroom-study.txt` is retained.
- **Listening:** no blind, level-matched A/B/A protocol repeated three times was run. Combined 7.1 listening presentation is not proven. Use **HOST-VERIFIED / LISTENING-NOT-VERIFIED**.
- **Device UI:** switch/Details wiring was source-checked and Android javac passed, but no Android-device runtime UI verification was performed.
- **Native host tests:** `FfVideoTests` and `AssTests` were skipped because the host native libraries, VSAMPLES, and FFmpeg prerequisites are unavailable. The complete host report records these skips.

## APK artifact (signed 2026-12-27)

- Built with the user-supplied signing pair (`phoenix-signing-key2.zip`, md5 `df1d74e68bf1de5428ed3031bb0133d1`); certificate fingerprint matches the pair's README: `4A:31:FC:BD:FD:CB:F0:E0:C5:9C:DA:52:50:1E:59:D1:DE:B6:DE:79:3C:6A:12:16:9D:3F:28:01:98:07:EC:16`.
- **`build-output/Phoenix-Player-0.13.0.apk`** — `in.roomstage.player`, versionCode **94**, versionName **0.13.0**, targetSdk 34, arm64-v8a, 20,821,789 bytes.
- SHA-256: `99574ddda16e4fd0ceffdc7975bea2d752511998507b68bbcddd3e06dc572547`; apksigner verify: v3 scheme OK; zipalign OK. Build log: `tests/apk-build.txt`; R8 mapping kept at `build-output/r8-mapping.txt`.
- The signing key/cert stay in the workspace only (`signing/`, `/home/user/KEY.pk8`, `/home/user/CERT.pem`); they must never be uploaded or shared.
