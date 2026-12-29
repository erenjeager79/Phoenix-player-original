# AUDIT G — 5.1 / 7.1 discrete chain, line-by-line (Phase A, shipped 0.13.4)

Date: 2026-12-28
Status: **HOST-VERIFIED (all suites) / DEVICE-NOT-VERIFIED (owner's phone validates by ear)**

## Scope and method

Line-by-line read of the 5.1/7.1 discrete path as configured from the Phoenix Sound panel: the panel code
(`roomStageDialog`, layout sliders), `Prefs.engineSettings` layout keys, `RoomStageEngine` forwarding, and
`DiscreteRenderer` (`roles`, `azimuth`, `Layout`, `Bank.prepare`, `Bank.peak`). Where local reasoning could not
settle a contract, the answer came from the SDK itself and from official documentation, both recorded here.

## Findings

### D1 (fixed): 6.1 input order contradicted Android's channel mask

- `DiscreteRenderer.roles(7)` was `{FL, FR, FC, LFE, BC, SL, SR}`. Android's canonical position masks
  (`AudioFormat` docs: "7 channels · CHANNEL_OUT_5POINT1 | CHANNEL_OUT_BACK_CENTER"; "Same as 5.1 with the
  addition of the back center channel") make a 7-channel frame **FL FR FC LFE BL BR BC**.
- Ground truth from the installed SDK (`javap -constants android.media.AudioFormat`): 5POINT1 = 252
  (FL4 FR8 FC16 LFE32 BL64 BR128), 6POINT1 = 1276 = 252 + BACK_CENTER(1024), 7POINT1_SURROUND = 6396 =
  252 + SL(2048) + SR(4096). Ascending bit order = sample order (documented).
- Consequence of the old order: in a real 6.1 file, back-left was rendered from directly behind (180°),
  back-right from a side speaker at −sideAz, and the true back-centre from the right side. The same wrong
  mapping reached the Speaker-stereo fold of 6.1 content (`roles(count)` drives its downmix matrix).
- Fix: `roles(7) = {FL, FR, FC, LFE, BL, BR, BC}`; for count 7 the back pair sits at ±surroundAz (110°, the
  5.1 convention, exactly as Android composes 6.1 from 5.1) and BC at 180°. The Phase-0 reference
  (`tests/ref/DiscreteRendererV1.java`) was aligned in the same change, with the reason recorded there, so
  `EQUIV.phase0` compares the same layout again (restored to max|diff| 2.38e-07, float rounding only).
- Regression: `DiscreteTests.ROUTE.roles` now pins all three masks (5.1, 6.1, 7.1) plus the 6.1 angles.

### Verified correct (no change)

- **5.1 and 7.1 input orders** match the masks exactly; both are additionally validated end-to-end on the host
  by the bundled channel-test FLACs (`CHANNELTEST.5.1/7.1`: every burst on the expected side, ILD within 1 dB of
  the SADIE HRIR at that azimuth).
- **3.0 / quad / 5.0 orders** match the mask bit order (STEREO|FC = 28 → FL FR FC; QUAD = 204 → FL FR BL BR;
  QUAD|FC = 220 → FL FR FC BL BR).
- **Mono** rides Android's FRONT_LEFT position bit (MONO = 4 = FL), but the app renders it as the virtual
  Centre — deliberate and perceptually correct for mono content (mono is centred by convention).
- **Layout trims are inside the headroom estimates**: `Bank` scales each input's magnitude by `gain[i]`
  (`m = hypot(...) * gain[i]`) before both the linear worst-case and power sums — the owner's Centre +2.0 dB
  therefore raises the estimate and cannot push the output past the 0.944 protection ceiling unnoticed.
- **Slider plumbing**: ranges equal the `Layout` clamps exactly (front 20–45, surround 90–135, side 60–110,
  back 120–165, trims −10…+6 dB); labels update live; changes persist immediately and are applied through a
  120 ms debounce (`layoutPut` → `applyEngineSettings`), which prepares the new bank off the audio thread and
  crossfades 8 blocks; Reset clears the `ly*` keys and re-seats all six sliders from `Layout.DEFAULT`.
- **Corrected headroom during layout changes**: the measurement pauses while a crossfade is in flight
  (`previousInputValid = current.enabled && target == null`), reports "not measured" honestly for those blocks,
  and resumes one block after the fade completes — no stale-gain carryover across a geometry change.

### Self-audit trail (per §3 of GOAL G)

- Owner want? Yes — discrete family first; D1 is in that family and broke real imaging.
- Better than original? Yes, quantified: wrong→correct directions for all three surround channels of 6.1
  content; zero behavioural change for 5.1/7.1 (masks pinned by test before and after).
- Mistake prediction made in advance: (a) the equivalence test would fail until the reference was aligned —
  it did, and was aligned with cause documented; (b) a suite asserting the old 6.1 numbers — checked first
  (`INFO` line only, no assertion); (c) Speaker-stereo tests using `roles` with synthetic symmetric content —
  order-agnostic, still green.
- Recheck: focused suites re-run, full suite re-run at the new version (below).

## Ship record (0.13.4 / 98)

- Focused: `DiscreteTests` 32/0, `V2Tests` 8/0 — `tests/prod-discrete-tests-0134.txt`, `tests/prod-v2-tests-0134.txt`.
- Full host suite: see `tests/host-results-0134.txt` (exit 0, `RESULT: PASSED`).
- Android javac: `tests/android-javac-0134.txt` (exit 0).
- APK: `build-output/Phoenix-Player-0.13.4.apk`, versionCode 98, signed with key 2, verified; SHA-256 recorded
  in the build log `tests/apk-build-0134.txt`; uploaded to Drive for the owner.

## Not verified / backlog

- No 6.1 file or channel-test asset exists here; the 6.1 fix is proven by the mask contract + equivalence +
  unit contract, not by a real 6.1 decode (Phase F: build a 6.1 channel-test asset).
- Device listening validation is the owner's (Phase E script in GOAL G).
- 5.0/3.0 real-content verification remains open (orders verified against mask bits only).
