# GOAL E — AV1 plays smoothly, and the Picture controls visibly work

_Refined prompt (0.13.2), following the same pattern as the headroom work: default behaviour unchanged, the viewer's explicit choice wins, diagnostics stay honest._

## The goal

The phone plays AV1 films a little behind (better than before, still not smooth). The Picture panel's AV1 controls —
**AV1 decode threads**, **AV1: app's dav1d decoder**, **This video: software decoder** — only affect the film when it
already lands on the app's dav1d, so on the reference phone (iQOO Z9: no hardware AV1, system `c2.android.av1-dav1d`,
declared limit 2048×2048) they look dead while a film plays. In the next ship:

1. **Every AV1 control answers immediately and visibly.** Picking a thread count, or toggling the app's dav1d switch,
   reroutes the *current* SDR AV1 film in place (position kept), and the panel/Details/Toast say which decoder the
   film is on and why. HDR films stay on the phone's decoder, and the app says that instead of pretending.
2. **The film plays on the decoder that can actually keep up.** The app's dav1d gets the whole CPU (the phone's own
   system dav1d deliberately uses half the cores); the thread count the viewer picks is the one the decoder gets.
3. **Nothing changes until the viewer asks.** Auto + switch as-is keeps the exact 0.4.1 / 0.13.1 routing.

## Success criteria (this ship)

- Host suites all green, including new routing/thread regression tests.
- Android javac green; APK built, signed, verified.
- Honest limit list: no device run happened here, so smoothness itself is **DEVICE-NOT-VERIFIED** until the user plays a film.

## The next-ship native list (needs the NDK; documented, not built here)

- Expose dav1d's `apply_grain` (film-grain synthesis is CPU work, default ON through FFmpeg's wrapper) and
  `max_frame_delay` to the viewer; consider key-only decode (`decode_frame_type`) for the slideshow case.
- Consider direct dav1d integration if the FFmpeg wrapper limits anything else; dav1d 1.5.1 is already current.
- Device measurement protocol: Details rows (ms/frame, drops split decoder-behind vs waiting, RTF verdict) drive the
  thread decision per film; no guesswork.
