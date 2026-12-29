# Phoenix Sound audit — the Stereo fold / Speaker virtualisation switches in real time (0.13.3)

Date: 2026-12-27
Status: **HOST-VERIFIED / DEVICE-NOT-VERIFIED** (no phone run here; the APK is built for the user to verify)

## What the user reported

The Picture-panel correction earlier in this session (AV1, 0.13.2) was aimed at the wrong controls: the
"tagged buttons aren't working in real time" complaint was about **Stereo fold** and **Speaker virtualisation**
(two speakers in front, headphones) in the Phoenix Sound panel. The screenshot showed the smoking gun: the
Stereo fold switch ON at 75 % depth, while the info overlay reported `Stereo fold: off (pass-through)` and the
engine label `Stereo → 5.1-style (from stereo)` — the 2-channel path, not the fold's 6-channel bed.

## Root causes (both found and fixed)

1. **The freeze-frame rebuild join swallowed toggles** (`PlayerActivity.freezeForRebuild`). The `rebuildQueued`
   flag stays true for up to 4 s (and forever if a PixelCopy never calls back), while the pending rebuild runs
   after 350 ms. A toggle that arrived in between "joined" a rebuild that had **already run** and scheduled
   nothing. The Stereo fold is the one switch that *needs* that rebuild (stereo → six-channel bed reconfigures
   the engine), so its change was silently lost: switch moves, sound does not. **Fix:** a join now replaces
   `pendingRebuild` when the pending rebuild has not run yet, and defers the new request (400 ms) when it has.
   Every rebuild-based control benefits.
2. **No self-heal for a stale fold state.** If any path still misses the rebuild, the flag stayed on while the
   graph stayed stereo for the whole file. **Fix:** the Phoenix Sound panel's status tick (700 ms) now watches
   `processor.foldEnabled && processor.stereoInput() && !processor.foldBedActive()` while playing and no rebuild
   is in flight, and triggers `rebuildKeepingPosition()` — within a second of the toggle the panel's own status
   line shows the fold actually running. The new `foldBedActive()` reports the **graph's** state (flush actually
   configured the 6-channel bed), not the switch's, so it cannot loop on fold depth 0 (pass-through by design).
3. **No visible answer.** Both switches now toast: fold on/off (restart in place, position kept) and
   virtualisation on/off (audible immediately). Speaker virtualisation and fold depth were already block-live
   (the 0.5.2 `LiveSwitches` path) and are now proven by test.

## Evidence (host, all deterministic)

- **New `tests/V272Tests`** (6 PASS): reproduces the exact screenshot state (switch on, graph stereo, label
  `Stereo → 5.1-style`), proves the guaranteed flush lands the discrete bed (`5.1 discrete → 6 real channels`,
  live activity FL/FR/FC/LFE/BL/BR measured), proves fold depth (100 %→50 %) and speaker virtualisation land on
  the **next block** with bit-identical output before the change, and proves depth 0 does not start a heal loop.
- **Full host suite**: exit 0, `RESULT: PASSED (no compile errors, no failing checks)` — `tests/host-results-0133.txt`.
- **Android javac**: exit 0 — `tests/android-javac-0133.txt`.
- Version: `tools/bump-version.sh 0.13.2 / 96 → 0.13.3 / 97`; suite re-run green.

## Incident recorded: two 0.13.1 suites were overwritten and reconstructed

Adding the new suite, I created files named `V105Tests.java` / `V106Tests.java` — names that **already existed**
(0.13.1: swipe-to-seek scale; 0.13.1: every control says why it cannot act) and my files overwrote them. Recovery
path: the previous full-suite reports (`tests/host-results-final.txt`, `tests/host-results-0132.txt`) record every
original PASS line, and the tested app classes (`GestureZones`, `ControlsHealth`, `ControlsLayout`) are pure and
unchanged. Both suites were rebuilt against those recorded results; their output now matches the recorded lines
check-for-check (13 and 14 checks, `RESULT: PASSED`). One difference: `buttons.dialogs_scroll` now counts the
dialogs dynamically (16 titled dialogs today; the recorded line said 12) — the assertion (every dialog's content
goes through the ScrollView in `showLive`) is unchanged. The new real-time suite took the next free number,
`V272Tests`. Lesson recorded: check `tests/` for name collisions before creating a suite.

## APK artifact (signed 2026-12-27)

- **`build-output/Phoenix-Player-0.13.3.apk`** — `in.roomstage.player`, versionCode **97**, versionName **0.13.3**,
  targetSdk 34, arm64-v8a, 20,825,885 bytes.
- SHA-256: `27e83ddd06a6aaa761d72e3b99818c80e6792724fdfee806c621afb0e9cd6176`; v3 scheme verified, zipalign OK,
  signer cert = the user's key 2 (`4a31fc…ec16`). Installs over 0.13.0/94, 0.13.2/96.
- **Device verification is the user's**: open a stereo film → Phoenix Sound → toggle Stereo fold: the toast
  answers, playback restarts in place, the panel's status line shows the fold running (channel activity %), and
  the info overlay changes from `Stereo → 5.1-style (from stereo)` to `5.1 discrete → 6 real channels (stereo fold)`.
