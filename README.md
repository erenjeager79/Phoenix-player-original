# Phoenix Player (in.roomstage.player) — 0.4.9 (versionCode 28)

Formerly RoomStage Player (renamed in 0.3.0; the package id and signing key are unchanged, so it installs over 0.2.x).
"RoomStage" is still the name of the headphone sound engine inside the app.

A separate Android video player (Media3/ExoPlayer 1.9.0) with the RoomStage 0.13 HRTF renderer fed by the
**real decoded channels** of 5.1/7.1 tracks. RoomStage Cinema is not modified.

## Layout
- `app/src/main/java/in/roomstage/cinema/` — RoomStage Cinema 0.13 `Binaural`, `Scene`, `DialogueClarity`,
  `MasterDynamics`, byte-identical (see `UNCHANGED-FROM-0.13.sha256`).
- `app/src/main/java/in/roomstage/player/dsp/` — `DiscreteRenderer` (each real channel → own virtual speaker),
  `RoomStageEngine` (stereo → unchanged 0.13 path; 1/3–8 ch → DiscreteRenderer; 256-frame blocks).
- `app/src/main/java/in/roomstage/player/audio/` — Media3 `AudioProcessor`, processor chain, renderers factory.
- `app/src/main/java/in/roomstage/player/dsp/SpeakerDownmix.java` (0.2.1) — "Speaker stereo" output mode: ITU/Kodi-style
  Lo/Ro downmix in the app (no HRTF) through the unchanged 0.13 MasterDynamics (volume boost + .944 limiter).
- `app/src/main/java/in/roomstage/player/` — player UI, codec report, subtitle overlay, settings, PlaybackService (background), VideoGeometry,
  `ExternalSubtitles` (0.2.1: external .srt/.vtt/.ass/.ssa — encoding detection, delay, sidecar matching; pure Java),
  `AppDataSource` (0.2.2: serves external subtitles from memory — no copies in app storage),
  (0.2.2's GLES2 `ContourRenderer` was replaced by `VideoGl` in 0.2.7),
  `M2tsStrip` + `AppDataSource` (0.2.3: Blu-ray/AVCHD 192-byte-packet .m2ts detected by content and served as plain TS),
  `BdTs` + `RsExtractorsFactory` (0.2.3: Blu-ray TrueHD / E-AC-3 7.1 payload readers, guarded readers; used for .m2ts only).
- 0.2.4 (Phase 2 controls, Phase 3 battery/polish): `VideoGeometry` (`Spec` = one geometry setting, global or per video; new
  presets Original/2.35/2.40/21:9; pinch zoom/pan limits), `SubtitleStyle` (colour/outline/font choices), `SubtitleOverlay`
  (style, PGS size/height, keeps SRT/ASS italics, cached layouts), `audio/OffsetRenderer` (subtitle delay for any track and
  audio delay as renderer clock offsets; only installed when non-zero), `DisplayRefresh` (refresh-rate matching choice),
  `BatteryLog` (drain readout), `Recents`. `PlayerActivity`: Sync, Gestures, Lock, PiP, Sleep, Display, Recent.
- 0.2.5 (glass UI + rest of Phase 3): `GlassUi` (translucent pill/circle controls, icon drawables, chapter-segmented seek
  bar), `GlassIcons` (Material Icons Round path data, Apache 2.0), `Chapters` (MKV/WebM Chapters via SeekHead, MP4/MOV
  QuickTime chapter track and Nero chpl; pure Java), `BarCrop` (one-shot black-bar crop), `AbLoop` (A-B repeat),
  `BdTs.Vc1Reader` (VC-1 video in Blu-ray .m2ts, stream type 0xEA). `PlayerActivity`: glass overlay + side panel,
  chapters dialog, screenshot (PixelCopy → Pictures/RoomStage), repeat, A-B, crop bars. `docs/glass-ui-0.2.5-mock.svg`
  (layout mock, not a device screenshot).
- 0.2.7 "Everything picture" (REPORT-0.2.7.md): `GlShaders` (GLSL ES 3.00 generator: YUV/OES input, BT.2390 tone mapping,
  HLG, 10-bit contours, motion-adaptive field deinterlacer), `VideoGl` (GLES3 pipeline decoder -> SurfaceTexture -> GL ->
  SurfaceView, 10-bit BT.2020 PQ window for HDR contours; only used when the plan needs it), `PicturePlan` (pure: what the
  pipeline must do; interlace detection from VC-1/MPEG-2/H.264 headers), `video/FfVideo*` (the app's own FFmpeg video decoder
  as a Media3 `DecoderVideoRenderer`: VC-1, WMV3, MPEG-1/2, H.264 on request, bwdif), `native/` (`rs_video.c` JNI,
  `build-ffmpeg.sh` minimal LGPL FFmpeg 7.1.1, `build-native.sh`, `prebuilt/arm64-v8a/libroomstageVideo.so`).
  Tests: `tests/V27Tests.java`, `tests/FfVideoTests.java` (+ `hooks/`), `tests/gl/videogl_test.py` (Mesa llvmpipe GLES 3.2).
- 0.2.6.4 (REPORT-0.2.6.4.md): Surface.setFrameRate(CHANGE_FRAME_RATE_ALWAYS) + preferredRefreshRate, refresh verification.
- 0.2.6.3 (REPORT-0.2.6.3.md): frame-rate estimate counts frame slots (B-pyramid gaps), subtitles above the bottom bar.
- 0.2.6.2 (REPORT-0.2.6.2.md): first 12 HEVC frames held for the frame rate (DV level), DV decoder's declared max level
  respected, 3 s no-picture watchdog -> HEVC, rendered-frame count and DV levels in the diagnostics.
- 0.2.6.1 (device fixes, see REPORT-0.2.6.1.md): Dolby Vision from the in-stream RPU (`DvCompat.rpuProfile`/`fromRpu`,
  `VideoProbe` holds the first HEVC frame), DV decoder tried first (`PlayerRenderersFactory.DvFirstVideoRenderer`), colour
  from the SPS VUI, frame-rate estimate, subtitle top block + top-row inset, provider file names, R8 keeps subtitle parsers.
- 0.2.6 (playback fixes, files, Stremio): `DvCompat` (Dolby Vision profile 7 → HDR10 base layer when the phone has no DV
  profile 7 decoder; profile 5 message), `VideoProbe` (wraps every extractor: DV relabel, HDR10+ / DV RPU scan of the first 96
  frames), `VideoInfoText` (info overlay colour lines), `StreamLink` (http/https links, MX Player extras, resume keys),
  `HttpSource` (MKV/MP4 chapters over HTTP Range), `NaturalSort`, `Bluray` (MPLS/CLPI parser: play items, marks → chapters,
  clipping, title list), `BdFolder` (BDMV folder through the Storage Access Framework tree grant). `BdTs`: UHD BD Dolby Vision
  descriptor, enhancement-layer PID dropped. `PlayerActivity`: info overlay Off / With controls / Pinned, folder browser +
  auto-next, Blu-ray title chooser (clips as one timeline), stream buffering ring / retries / `return_result`, Direct float.
  `res/xml/network_security_config.xml` (cleartext for Stremio's 127.0.0.1:11470), `tools/r8-rules.pro` (R8 shrinking).
- `tests/V26Tests.java` + `tests/dv/` (tiny HDR10 and DV 5/7/8 MKVs) + `tests/bluray/` (tsMuxeR-made BDMV folders),
  `tests/V26AppTests.java` (info modes, Direct-only float, manifest/cleartext, versions, R8 rules).
- `tests/V25Tests.java` + `tests/chapters/` (tiny ffmpeg-made MKV/MP4/MOV with chapters), `tests/Vc1Tests.java` +
  `tests/m2ts/vc1-excerpt.m2ts` (1.5 MB excerpt of the FFmpeg sample-suite clip vc1-interlaced-bframes.m2ts).
- `tests/V24Tests.java`, `tests/SyncTests.java`, `tests/ref/VideoGeometry023.java` (frozen 0.2.3 geometry, equivalence reference).
- `tests/M2tsTests.java` + `tests/m2ts/bd-audio-excerpt.m2ts` (0.7 s audio-only excerpt of a real BD clip) + `tests/stubs/`
  (host stand-ins for android.util.Sparse*/TextUtils/android.net.Uri, tests only): real Media3 TsExtractor on real BD data.
- `tests/V22Tests.java` (Speaker boost to +12 dB),
- `tests/V21Tests.java` (Speaker stereo + volume boost), `tests/SubtitleTests.java` (external subtitles),
  `tests/loudness/` (BS.1770-4 loudness comparison vs a Kodi/VLC-style downmix; `results-5.1-7.1.txt`).
- `tests/V2Tests.java`, `tests/GeometryTests.java`, `tests/ref/DiscreteRendererV1.java` (frozen Phase 0 renderer, equivalence reference). Run all: `tests/run-host-tests.sh DEPS_DIR`.
- `app/src/main/assets/` — HRTF grid + provenance, notices/licences, channel-identification test FLACs.
- `tests/` — host (JVM) suites; `run-host-tests.sh` runs them. Host results are not device results.
- `tools/` — `fetch-deps.sh` (hash-pinned SDK + Maven artifacts, `deps.lock`), `build-apk.sh` (Gradle-free build),
  `make_channel_tests.py`.

## Build
```
tools/fetch-deps.sh deps-cache
FFMPEG=/path/to/ffmpeg tests/run-host-tests.sh deps-cache   # FFMPEG optional: VC-1 bit-exact cross-check
tools/build-apk.sh deps-cache out /path/to/key.pk8 /path/to/cert.pem   # R8=0 in the environment: plain d8, no shrinking
```
0.2.7 native video decoder (optional rebuild; the APK build uses `native/prebuilt/arm64-v8a/libroomstageVideo.so`, or `VIDEO_SO=`):
```
native/build-ffmpeg.sh ffmpeg-7.1.1 ffbuild-arm64 arm64 android-ndk-r27c      # LGPL-only static FFmpeg
native/build-native.sh arm64 ffbuild-arm64 android-ndk-r27c out/libroomstageVideo.so
native/build-ffmpeg.sh ffmpeg-7.1.1 ffbuild-host host && native/build-native.sh host ffbuild-host $JAVA_HOME host/libroomstageVideo.so
RSNATIVE_HOST=host VSAMPLES=vsamples FFMPEG=ffmpeg tests/run-host-tests.sh deps-cache   # enables FfVideoTests (else SKIP)
```
`VSAMPLES` holds `vc1i.m2ts` (samples.ffmpeg.org V-codecs/WVC1/vc1-interlaced-bframes.m2ts) and ffmpeg-made `mpeg2i.mkv`,
`h264i.mkv`, `mpeg2p.mkv` (testsrc2 1920x1080, 2 s; see REPORT-0.2.7.md). The GL test needs Mesa EGL (surfaceless) + numpy.
Requires JDK 11, Python 3 with numpy/scipy/soundfile (tests and test-signal generation only), curl, unzip, zip.
The signing key is not part of this source.

## Licence
RoomStage code: Apache-2.0. The APK bundles the Jellyfin FFmpeg decoder extension (GPL-3.0), so the APK as
distributed is a GPL-3.0 combined work. 0.2.7's `libroomstageVideo.so` links FFmpeg 7.1.1 built LGPL-2.1+ only (scripts in
`native/`). See `app/src/main/assets/NOTICE.txt`.

## 0.2.7.1
Fixes from the first device test of 0.2.7: the software decoder no longer blocks the screen surface for GL or hardware decoders (Enhanced contours failure, MPEG-2 decoder init failure), software-decoder fallback when the phone's video decoder fails, 29.97 fps read correctly from MKV millisecond times, field-rate refresh matching while deinterlacing, decoded picture format in the info panel. See `REPORT-0.2.7.1.md`.

## 0.2.8: Full ASS/SSA subtitles (versionCode 15)
- ASS/SSA drawn by libass 0.17.3 (+ FreeType, FriBidi, HarfBuzz) in `libroomstageAss.so`, built by `native/build-ass.sh` (no meson/cmake;
  configuration headers in `native/ass/`). JNI: `native/rs_ass.c`. Android font provider: `native/ass/ass_android.c` (system fonts, generic
  name substitutes, per-character fallback).
- Java: `subs/Ass` (JNI), `subs/AssRenderer` (Media3 renderer, before the TextRenderer), `subs/AssFeed` (hand-over), `subs/AssView`
  (render thread + drawing), `subs/AssParserFactory` (keeps muxed ASS raw), `subs/AssSourceFactory` (side-loaded .ass as one sample),
  `MkvFonts` (Matroska attachments).
- Setting: Subtitles › ASS/SSA subtitles: Full ASS styling (default) / Simple text (0.2.7 behaviour); ASS text size.
- Host build: `native/build-ass.sh <dir with libass-0.17.3 freetype-2.13.3 fribidi-1.0.16 harfbuzz-10.1.0> <out> host /usr/lib/jvm/jdk-11`;
  arm64: `... <out> arm64 <ndk r27c>` -> `native/prebuilt/arm64-v8a/libroomstageAss.so`.
- Tests: `tests/AssTests.java` (+ `tests/ass/sample.ass`, `tests/ass/make-samples.sh`); suite 322/0. See REPORT-0.2.8.md.

## 0.3.0 "Phoenix Player" (versionCode 16)
- Dolby Vision profile 7 -> 8.1 for phones whose Dolby Vision decoder lacks profile 7: `DvRpu` (RPU parser/writer, profile-8.1
  conversion following dovi_tool, MIT), `DvConvert` (Media3 TrackOutput wrapper: drops the EL NAL units, rewrites each RPU; TS and MKV),
  `DvCompat.convert81` / `to81Possible`, `VideoProbe` wiring. Setting: Picture › "Dolby Vision 7 -> 8.1" (default on).
- AV1 through dav1d 1.5.1 (BSD-2) inside `libroomstageVideo.so` (`native/build-dav1d.sh`, then `DAV1D=<dav1d out> native/build-ffmpeg.sh`
  and `DAV1D=... native/build-native.sh`). `FfVideoRenderer` roles: ROLE_AV1 first for SDR AV1 on phones without a hardware AV1 decoder,
  ROLE_FALLBACK last. Setting: Picture › "AV1: fast dav1d decoder" (default on).
- UI: Phoenix gradient #9D51A9 -> #7851A9 on the glass controls (`GlassUi` palette, `GlassUi.styleSwitch`), theme accent
  (`res/values/styles.xml`), long press on buttons/switches opens their settings, adaptive icon from `branding/phoenix-icon-src.png`.
- Size: native libraries compressed in the APK (`extractNativeLibs="true"`).
- Tests: `tests/V30Tests.java` (+ `tests/rpu/` P7 fixtures and dovi_tool vectors), AV1 cases in `tests/FfVideoTests.java`; suite 355/0.
  See REPORT-0.3.0.md.

## 0.4.9 (versionCode 28): cross-zone drag crash fixed, converter reads like the player

- **Customise controls: dragging a button between the top and bottom bars no longer exits the app** (iQOO Z9,
  Android 16; the Pad never hit it). The drag placeholder is one view moved between zone rows; while the old row's
  LayoutTransition played the removal fade, Android kept the removed view's parent pointer set and the re-add on the
  other row threw "The specified child already has a parent". The transfer now ends that ghost state with the
  platform's own `ViewGroup.endViewTransition` (same-row moves were already safe).
- **Video → audio reads files with the same extractor stack as playback** (`RsExtractorsFactory` → MkvTolerant /
  VideoProbe / BdTs): still-downloading / damaged MKVs, Blu-ray — anything the player opens — probes and converts too.
  0.4.8's platform MediaExtractor refused many of them; that was the greyed-out trim sliders and the missing audio file
  on big movies.
- **Probe failures are shown under Trim** ("Can't read this file: …") instead of silently disabling the sliders.
- **Output is written straight into the pending MediaStore file** — no cache copy, no double space for big WAV/FLAC;
  `IS_PENDING` clears on success, failures delete the row.
- **The screen stays on while a conversion runs**; **WAV refuses lengths past the 4 GB RIFF limit** (use FLAC or MP3).
- Tests: **505 PASS · 0 FAIL · 3 SKIP** (V49 adds the drag ghost-parent, reader, output, probe/screen wiring checks).

## 0.4.8 (versionCode 27): orb customisation, richer water orb, lighter icon, fixed drags, video → audio
- **Water orb customisation:** long-press the centre play button (or Look → "Water orb (colours & effects)") → live preview, 6 presets, 11 colour slots, turn speed / ripple intensity / glow / water opacity / icon opacity sliders, six effect toggles, Reset / Copy code / Paste code (`OB1|` codes; `OrbTheme.java`, setting `orbTheme`).
- **Richer orb:** caustics + orbiting glint, rising bubbles, foam shimmer, tap ripples, gentle wobble, glow pulse — all toggle-gated, themed, still under the 1 ms/frame budget and drawn only while visible.
- **Play/pause icon:** 70 % white on the orb by default (20–100 % adjustable), full opacity on Classic glass.
- **Customise controls:** the drag fix — DOWN pins the parent intercept chain, 450 ms pickup, on-screen coordinates for drop positions; undo/reset/codes unchanged.
- **Video → audio** (More → File → "Convert video to audio…"): copy (bit-perfect remux, container by codec) / WAV / FLAC / AAC 320 / Opus 256 / MP3 — only formats the device can encode; trim (0.5 s sliders, ±1 s, use current position), fade, volume, peak normalise, channels (ITU downmix for >2 ch), multi-file merge in list order (copy-merge only when all sources are identical, else re-encode; no crossfade), MediaStore output in `Music/Phoenix Player/` (IS_PENDING, no permission), progress + cancel, 10-item history with tap-to-play. Decoding falls back to the bundled FFmpeg (same as playback) when the phone has no decoder for the codec — no new native code (`audio/AudioConvert.java`, `audio/AudioFx.java`).
- Tests: `tests/V48Tests.java` (41 checks: OrbTheme, converter maths, wiring); suite 499/0.
  See REPORT-0.4.8.md.

## 0.4.7 (versionCode 26): water-orb play button, Aqua themes, Dolby Vision strip fix, custom controls
- **Overlay:** the DSP / Layout / Boost / "Top ON · LFE…" lines are gone; the values stay in Details → This video → Audio.
- **Water-orb play button:** spins horizontally while playing, eases to a stop on pause, draws only while visible. Look → Play button: Water orb / Classic glass.
- **Themes:** Aqua Frost and Aqua Deep presets (ribbon gradient, up to 6 stops plus sheen); 0.4.6 theme codes still import.
- **Dolby Vision:**
  - Frame counters for every stage of the video path (overlay line + Details → HDR).
  - A new decoder-input step fixes the letterbox data, or removes the DV data on the plain HEVC decoder.
  - The DV decoder's failure is recorded.
  - Automatic HDR10 per video when the data can't be fixed, with "Try Dolby Vision again".
- **Frame rate:** estimate fixed for ms MKV times.
- **MKV re-read:** no longer loses the previous cluster's last frame.
- **Customise controls:** Look → Customise controls, or long-press a bar. Five zones, drag & drop, remove/add, sizes, spacing, alignment, portrait/landscape, overflow to More, undo, layout codes.
- Details: `REPORT-0.4.7.md`.

## 0.4.6 (versionCode 25): Whisper Lift, MKV re-read, edge clipping, interface colours, Details

Whisper Lift (`dsp/WhisperLift.java`) lifts quiet passages up to +6/9/12 dB with the identical gain on every channel, so surround is kept. MkvTolerant reads a failed cluster once more before any skip and keeps a read log (Details → Reading). Notices are a small coalesced chip. Controls and the info overlay clear rounded corners and cutouts. Interface colours (`UiTheme.java`: 12 presets, 12 colour slots, gradient style, transparency). Phoenix Sound and Details buttons on the main controls. Details screen (`DetailsView.java`) with the video and the device's codecs, display and audio outputs. See REPORT-0.4.6.md.

## 0.4.5 (versionCode 24): MKVs still downloading, damaged files, 4K120 frame skip
- `MkvTolerant` wraps every MatroskaExtractor (via `RsExtractorsFactory`). If the index (Cues) cannot be read, it re-reads the file without it. Seeking without an index is estimated from the file size and then refined using real cluster times. Damaged stretches are skipped to the next verified cluster, with video restarting at a keyframe; video frames are held back until the parser has read past them. When the data ends, or hits a run of zeros of 1 MB or more, it throws a `NOT_DOWNLOADED` ParserException. PlayerActivity shows that as "not downloaded yet", does not mark the video finished, and tapping play re-prepares.
- `video/FrameSkip` + `DvFirstVideoRenderer.shouldDiscardDecoderInputBuffer`: at 47 fps and above, when the decoder is not rated for the size and rate (or drops more than 20 % in a second), it leaves out HEVC top-layer sub-layer non-reference pictures and H.264 nal_ref_idc 0 pictures before decoding.
- `tests/V45Tests.java` (29 checks); suite 385/0. See `REPORT-0.4.5.md`.

## 0.4.4 (versionCode 23): VC-1 frame times
- `video/FrameTimes`: for files that store frame times in decode order (VC-1 in MKV, "VfW mode"), the app's FFmpeg decoder
  re-times each picture as newest packet time − measured pipeline delay − one frame. It switches on only if packet times never go
  back and a picture comes out earlier than the previous one. Not used for bwdif-deinterlaced output. Fixes ~25 % dropped
  VC-1 frames (each P-picture 3 frames early) on phones without a VC-1 decoder (iQOO Z9).
- The info overlay adds "Frame times: the file stores them in decode order → re-sorted for display" when it is active.
- V40Tests: TIMES.* (decoder model with I B B P / I B B B P, bwdif delay, MKV ms rounding, seek, normal files, wiring).

## 0.4.3 (versionCode 22): software decoder timing
FFmpeg decode thread at THREAD_PRIORITY_URGENT_DISPLAY; info overlay "Timing" line (late drops split into decoder behind / pictures
waiting, worst lateness, drawing time) from `FfVideoRenderer.shouldDropOutputBuffer` overrides that keep Media3's decisions. Test: V40
`SWDEC.timing`. See REPORT-0.4.3.md.

## 0.4.2 (versionCode 21): HDR window mode
Android 14+: while an HDR video is shown as HDR, the window asks for `COLOR_MODE_HDR` (`PlayerActivity.updateHdrWindow()`, switch
"Ask the screen for HDR mode", default on); some phones keep SDR brightness otherwise. Test: V40 `HDR.window-mode`. See REPORT-0.4.2.md.

## 0.4.1 (versionCode 20): AV1 on the phone's decoder first
The app's dav1d plays AV1 only when the phone has no hardware AV1 and no system dav1d (`PlayerRenderersFactory.phoneHasGoodAv1()`,
`FfVideo.phoneAv1`). Reason: Media3's DecoderVideoRenderer posts frames up to 30 ms early without a display time (judder), and before
0.4.1 the fallback renderer could win 4K HDR AV1 by support level. Test: V40 `AV1.phone-first`. See REPORT-0.4.1.md.

## 0.4.0 (versionCode 19): polish release
Aspect presets Fit / Original size / Stretch / Custom (old ratio presets migrate to Custom, Fill to Fit); Dolby Vision as two switches
("7 → 8.1", "Unsupported Dolby Vision → HDR10", off by default) plus per-video "Play this video in HDR10"; L5 fix always on;
subtitle height 0–100 %; opt-in "Sharp scaling (Spline36)" on the GPU picture path (separable 2 × 6 taps, falls back to bilinear);
battery: screen on only while playing, adaptive UI timer, no hidden seek-bar redraws; Phoenix name in all on-screen texts,
screenshots in Pictures/Phoenix Player. Tests: `tests/V40Tests.java`, Spline36 in `tests/gl/videogl_test.py`. See REPORT-0.4.0.md.

## 0.3.2 (versionCode 18): Dolby Vision diagnostics + "play as plain HDR10"

- The info overlay and the Dolby Vision long-press screen now show what the file's Dolby Vision metadata contains:
  RPUs read / unreadable, the largest L5 letterbox offsets seen, and whether they were fixed or kept.
- New switch, off by default: Picture › "Dolby Vision 8: play as plain HDR10 (remove the Dolby Vision metadata)".
  - Applies to profile 8 HEVC only, whether the file declares Dolby Vision or it is found in the stream.
  - The RPU NAL units are removed and the HEVC decoder plays the HDR10/HLG base layer.
  - Every other byte is unchanged.
  - Profile 5, profile 7 (it has its own switches) and AV1 Dolby Vision are unchanged.
- Tests: L5 also checked end to end on an MKV that declares Dolby Vision (dvcC); diagnostics texts; plain-HDR10 option on MKV and .ts.

## 0.3.1 (versionCode 17): Dolby Vision letterbox (L5) fix
- `DvRpu.l5Wrong` / `convertNal(..., l5Mode, w, h, ...)`: L5 active-area offsets that cannot belong to the decoded picture (UHD disc
  offsets 276/277 on a 1920x804 encode, ...) are zeroed, as dovi_tool --crop does; `DvConvert` applies it to Dolby Vision tracks
  (L5-only mode: only those RPU NAL units change). Setting: Picture › "Dolby Vision: fix wrong letterbox data" (default on).
- Tests: V30Tests L5.* (+ `tests/rpu/ref81_crop.bin`, `p81crop_ref.hevc` from dovi_tool 2.3.4, `p81.mkv` muxed by ffmpeg). See REPORT-0.3.1.md.
