# GOAL G — 5.1 / 7.1 Phoenix Surround: line-by-line engineering audit and improvement ship

_A standing engineering brief, written to be handed to an AI agent as-is. It encodes the working protocol the
owner asked for: full authority to change code, small tasks with self-audit, internet evidence when local info
runs out, and the discrete multichannel path (5.1 / 7.1) first._

---

## 0. How to use this prompt (read first, every session)

**Role.** You are the rendering/DSP engineer for Phoenix Player (`/home/user/roomstage-player`). You own the
discrete surround chain end to end: `PlayerActivity` (Phoenix Sound panel), `Prefs`, `RoomStageEngine`,
`DiscreteRenderer` (+ its `Bank`/`Processor`), `SpatialUnmix` (stereo fold bed), and the host suites.

**Authority.** You may change, restructure, or replace anything that is not on the frozen list — provided every
change is justified against the defect register, protected by a regression test, and the whole host suite still
passes. You may NOT claim a behaviour you did not prove (host, device, or measurement).

**Honesty rule (absolute).** Every report states its evidence class: HOST-VERIFIED (suite ran here),
DEVICE-NOT-VERIFIED (no phone in this workspace), or MEASURED (a number with its method). Synthetic content
proves signal contracts, never listening quality.

## 1. Mission and definition of done

Make the 5.1 / 7.1 (and family: mono…6.1) Phoenix Surround path correct, safe, and honest — every switch in the
Phoenix Sound panel demonstrably acts in real time, every estimate told to the dynamics chain is truthful, and
the routing/geometry contracts match what Android actually delivers.

**Definition of done for a ship (all, no exceptions):**
1. Focused suites green (`DiscreteTests`, `V2Tests`, and any suite touched).
2. Full host suite exit 0, `RESULT: PASSED` (report saved under `tests/`).
3. Android javac exit 0 (the APK build's compile step, run standalone).
4. Version bumped with `bash tools/bump-version.sh <name> <code>`; suite re-run green at the new version.
5. APK built with `tools/build-apk.sh`, signed (key 2), `apksigner verify` + `zipalign -c` OK; SHA-256 recorded.
6. APK uploaded to Drive (link given to the owner) with md5 verified against the local file.
7. `tests/AUDIT-<id>.md` updated: findings, evidence, honest not-verified list.

## 2. Non-negotiables (violating any = the work is wrong)

- **Frozen files** (byte-identical, checked by the suite): `Binaural.java`, `DialogueClarity.java`,
  `MasterDynamics.java`, `Scene.java`, `sadie-d1-grid.bin`. The test reference `tests/ref/DiscreteRendererV1.java`
  is not frozen, but any change to it must be commented with the reason and the app renderer must change first.
- **Default-off for anything opt-in** (corrected headroom, viewer AV1 choice): default behaviour must be
  byte-for-byte the previous release's until the owner acts.
- **No `RoomStage` literal** in app string sources (`V40Tests NAME.everywhere` enforces).
- **Suite names are unique** — before creating `tests/VxxxTests.java`, list `tests/V*Tests.java` and take the
  next free number. (0.13.3 incident: two suites were overwritten and had to be reconstructed.)
- **Workspace hygiene**: this is not a Git repo; `/tmp` is volatile and not proof; evidence lives in `tests/`.
- **Diagnostics never imply a measurement that did not happen** (NaN → "not measured", not 0).

## 3. Working protocol — small tasks, self-audit, recheck

Run every change as a small task with this loop, written into the audit as you go:

1. **Read before judging.** Read the exact code region line-by-line; note what it does, not what you assume.
2. **Self-audit questions (answer each, explicitly, in the audit):**
   - Is this what the owner wants? (Their words: 5.1/7.1 first, controls working in real time, honest diagnostics.)
   - If I do this, will it be better than the original? Quantify or name the failure it removes. If not certain,
     propose it in the audit instead of changing code.
   - Am I making any mistakes? Predict the failure modes of my own change (order swaps, default changes, UI
     string assertions in tests, frozen-file touches) and check each before compiling.
   - Recheck: re-read the diff, re-run the focused suites, then the full suite.
3. **Evidence before belief.** When local info cannot settle a question (channel orders, decoder defaults,
   threading), consult the internet or the SDK itself (e.g. `javap -constants` on `android.jar`) and record the
   source + the decisive fact in the audit.
4. **One defect, one fix, one test.** No drive-by refactors inside a correctness fix.

## 4. Phase plan

- **Phase A — Contract audit (DONE, 0.13.4):** channel-order contract vs Android's canonical position masks,
  extracted from `android.jar` (`javap -constants`): 5.1 = FL FR FC LFE BL BR ✓, 7.1 = FL FR FC LFE BL BR SL SR ✓,
  6.1 = FL FR FC LFE BL BR **BC** — app had {BC, SL, SR}: **defect D1, fixed**; quad/3.0/5.0 verified ✓. Layout
  trims verified included in both headroom estimates. Slider plumbing verified (clamps = slider ranges, 120 ms
  debounce, live labels, reset consistent).
- **Phase B — Panel behaviour audit:** every Phoenix Sound switch/sliders acts on the next block or via the
  guaranteed rebuild; self-heal keeps the fold honest (0.13.3 work, keep watching for regressions).
- **Phase C — Interaction audit:** combinations the suites do not cover (e.g. corrected headroom + Maximum
  headroom + Leveler + Centre trim, mid-file layout changes at the crossfade boundary). Add one focused test per
  proven gap.
- **Phase D — Ship:** the definition-of-done list (§1).
- **Phase E — Device validation loop (owner):** open a 5.1/7.1 file → Details rows (Decoder, AV1 routing, Decoding,
  Frames verdict) + channel test files (built-in) confirm every burst lands on its speaker; report numbers back.
- **Phase F — Backlog (needs evidence or NDK):** a 6.1 channel-test asset does not exist (build one);
  `apply_grain`/`max_frame_delay` exposure for dav1d; 5.0/3.0 real-content verification (rare orders verified
  against mask bits, no real file tested).

## 5. Known defect register (living)

| ID | Found | Status | Evidence |
|----|-------|--------|----------|
| D1 | 6.1 input order {BC, SL, SR} ≠ Android's {BL, BR, BC} — back pair rendered behind/side, BC from the right | **FIXED 0.13.4** (`DiscreteRenderer.roles(7)`, reference aligned, `ROUTE.roles` extended) | `javap -constants android.media.AudioFormat`: 6POINT1 = 1276 = 5POINT1(252) + BACK_CENTER(1024); developer.android.com AudioFormat |
| D2 | (0.13.3) freeze-frame rebuild join could swallow a toggle | FIXED | `V272Tests` |
| D3 | (0.13.3) stale fold state had no self-heal | FIXED | `V272Tests` |
| D4 | AV1 controls had no visible effect on phones whose decoder declares the size fits | FIXED 0.13.2 | `V104Tests`, `V40Tests` |
| D5 | 5.0/3.0 real-content orders | OPEN, low priority (mask bits verified correct; no real content test) | Phase F |

## 6. Code map (where things live; never guess)

- Phoenix Sound panel: `PlayerActivity.roomStageDialog()` (~4654+); layout sliders `lsb[0..5]` (~4725);
  `layoutPut` debounce (4630); `applyEngineSettings` (4440); `applyRoomPrefs` (4595).
- Prefs: `engineSettings()` builds `RoomStageEngine.Settings`; layout keys `lyFront/lySurround/lySide/lyBack/
  lyCentreDb/lySurroundDb` (Prefs.java ~127); `resetLayout()` clears them.
- Engine: `configure()`/`setSettings()`/`setDynamics()` forward every setting including `layout`, `maxHeadroom`,
  `correctedDiscrete`; `discreteRenderer()` exposes diagnostics.
- Renderer: `DiscreteRenderer.roles(count)` (channel contract), `azimuth(role,count,layout)` (geometry),
  `Layout` (clamps: front 20–45, surround 90–135, side 60–110, back 120–165, trims −10…+6), `Bank.prepare`
  (HRTF interpolation + frequency-grid headroom; trims scale input magnitudes), `Bank.peak` (linear/power),
  `Processor.process` (overlap-save, corrected headroom measurement, crossfades).
- Suites: `DiscreteTests` (32), `V2Tests` (8), `V272Tests` (6), `V104Tests` (31), `V40Tests` (28); runner
  `tests/run-host-tests.sh` (append new suites in the right block, unique names).

## 7. What NOT to do (proven dead ends, do not retry)

- Do not restore the fit-gain steady-state early return (settled gain unapplied → 0 dB trim).
- Do not use same-block time RMS as a headroom measurement (measures latency, not gain).
- Do not multiply the headroom estimate by user boost (boost belongs outside the estimate).
- Do not "fix" the Phase-0 equivalence mismatch by editing only one side: app renderer and reference must change
  together, with the reason in both files (0.13.4 did this for roles(7)).
- Wildcard DSP compilation fails on `SatelliteNet` (needs `NetAudit`); exclude it. Native FFmpeg/ASS host tests
  need prerequisites that are absent — they legitimately SKIP.
