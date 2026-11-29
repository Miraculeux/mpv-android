# mpv for Sony X90J

[![Build Status](https://github.com/mpv-android/mpv-android/actions/workflows/build.yml/badge.svg?branch=master)](https://github.com/mpv-android/mpv-android/actions/workflows/build.yml)

This local mpv-android fork targets Sony X90J with a 32-bit ARM Android TV system,
running Android TV 12 (API 31) or newer, based on [libmpv](https://github.com/mpv-player/mpv).
Phones, other application architectures and Android versions older than 12 are not supported.

## Source tracking

Use `origin` for the customized fork (`git@github.com:Miraculeux/mpv-android.git`) and
`upstream` for the official project (`git@github.com:mpv-android/mpv-android.git`).
Publish local changes with `git push -u origin master` after creating the GitHub fork.
Signing keys, passwords, APK outputs and locally extracted native libraries are not source files
and must not be committed.

## Features

* Hardware and software video decoding
* Remote-first, landscape TV interface with large controls and visible focus
* libass support for styled subtitles
* Secondary (or dual) subtitle support
* High-quality rendering with advanced settings (scalers, debanding, interpolation, ...)
* Play network streams with the "Open URL" function
* Background playback and keyboard input supported

## TV controls and builds

* Up/Down opens controls with Play focused. Direction keys move between buttons and the seek bar;
  Up at the seek bar stays there. Down from the button row or Back hides controls; Back again exits.
  Menu/Guide toggles the bottom toolbar instead of opening a menu. Every hidden-to-visible
  toolbar opening (including Menu/Info and return from subtitle adjustment) focuses Play/Pause;
  navigating an already visible toolbar does not reset focus.
* With controls hidden, Left/Right seeks 10 seconds and OK toggles playback. Focused seek-bar
  arrows also seek 10 seconds. Click the subtitle selector to list every subtitle track, including
  Off, and select one directly; primary/secondary subtitle selection remains available.
  Hold OK on audio, speed or decoder for their pickers.
* The bottom toolbar fades out after eight seconds without input, even when a button has focus,
  playback is paused or media is audio-only. Remote actions restart the timer. Holding a key or
  dragging the seek bar keeps controls visible; closing a dialog starts a fresh eight-second timer.
  Automatic hiding returns focus to the video so hidden controls do not consume remote keys.
* The home screen initially focuses local files. A separate subtitle-file button beside the
  subtitle selector opens external subtitles directly in the video's accessible folder.
  The top-right tools button and its playback/advanced menus have been removed. Their subtitle-delay
  function is now a clock button beside external subtitles, directly in the bottom toolbar.
  It adjusts primary and secondary subtitle timing and font size independently. Font size changes
  in ten-percentage-point steps (100%, 110%, 120%), with a minimum of 10%. Delay uses remote-friendly
  -0.1/+0.1-second buttons and read-only values instead of keyboard input. Holding remote OK/Enter
  on a timing button automatically repeats 0.1-second steps every 100 ms after the long-press
  threshold, even if the remote sends no repeat events. Release, focus loss or dialog dismissal
  stops repetition, without an extra step on release.
  Timing and font edits
  preview immediately while playback continues; already-paused playback stays paused.
  The non-dimming panel sits at the top-right to leave the bottom subtitles visible.
  The bottom toolbar stays hidden while this panel is open; closing it restores the toolbar
  with a fresh eight-second inactivity timer.
  OK keeps changes; Cancel or Back restores the original values. Subtitle delays are remembered
  per video; font size changes affect the current player session.
  An optional checkbox also applies soft styling to ASS subtitles on both tracks. It previews live,
  may override authored styles, and is remembered across sessions only on OK; Cancel/Back rolls it back.
  The button is disabled when both subtitles are Off.
  Local video browsing shows only video files and folders; subtitle browsing shows only supported
  subtitle files and folders (including SRT, ASS/SSA, VTT, PGS SUP and VobSub IDX/SUB).
  Both filesystem and document-tree browsers use these filters, independently of old filter preferences.
  It skips the file/URL choice screen and uses the built-in browser, not a system document picker.
  Grant all-files access once so the browser can read subtitle files as well as videos.
  If per-app permission settings are missing, it tries the general all-files settings screen;
  if both are unavailable, it explains how to grant access manually and returns to playback.
  Storage aliases such as `/sdcard` are resolved before selecting the directory.
* Gesture handling, touch lock, screen rotation, display-brightness memory and PiP have been
  removed from the TV UI. Media titles are shown by default; existing saved choices are respected.
* Leanback is required. The minimum SDK is 31; the target SDK remains 36. Only the `default`
  flavor remains, with all-files access. Legacy storage flags and separate read/write/media
  permission requests have been removed. This sideloaded TV build does not depend on a system
  file-picker app and no longer installs on Android TV 9/10/11.
* With matching ARM32 libraries installed, `:app:assembleDefaultDebug` produces
  `app/build/outputs/apk/default/debug/app-default-debug.apk` for `armeabi-v7a` only.
  Debug APKs use a development signature and cannot replace an official differently signed APK.
* `:app:assembleDefaultRelease` produces `app-default-release-unsigned.apk` under
  `app/build/outputs/apk/default/release/`, with code/resource shrinking enabled. Sign it with the
  existing dedicated Release key. Version codes now use a single increasing sequence above the
  previous universal APK's 8049, allowing upgrades without uninstalling or losing playback history.
  Both APKs and app bundles exclude ARM64/x86 libraries without removing playback codecs or features.
* Hardware decoding and rendering defaults are unchanged. Sony-specific HDR, audio passthrough
  and refresh-rate behavior require verification on the physical TV.

## Local playback customizations

* Unstyled text subtitles use opaque light gray (`#CCCCCC`) instead of pure white, with a black
  1.65-scaled-pixel outline and no shadow, to reduce glare while retaining contrast. The shared
  text style applies to both primary and secondary subtitles. ASS subtitles retain their authored
  colors, outlines and effects on either track; the existing size adjustment remains available.
  Explicit `mpv.conf` styling takes precedence. Bitmap subtitles (PGS/VobSub), video brightness,
  HDR mapping and TV local dimming are unchanged. This reduces text brightness, not a measured
  HDR luminance limit, and cannot eliminate local-dimming halos.
* Back exits playback even when background playback is enabled: the video surface is detached
  before native destruction even if Android has not delivered its surface callback,
  the native player is destroyed,
  media files are closed, the directory scan is cancelled, the media session/audio focus are released,
  and the foreground service and pending UI/service callbacks are stopped. File-browser directory
  watches stop whenever the browser is not visible and restart on return without accumulating.
  When Home makes the player invisible and background playback is not active, mpv closes
  the media and cancels its directory scan. Returning reopens the same playlist entry,
  restores the position for seekable media, and leaves playback paused. Allowed background
  playback continues normally.
  A cached Android app process or persisted storage permission is not an open media file.
  These cleanup checks do not prove USB hard-drive standby: USB power, TV media scanning and the
  enclosure's sleep policy must be checked on the actual TV; the app does not unmount or power off disks.
* New installs prefer English audio, then Chinese. Embedded subtitles are ranked as Simplified
  Chinese, Traditional Chinese, unspecified Chinese, then English, using both language tags and
  track titles. Full subtitles win over forced-only tracks within the same rank. Existing language
  settings and explicit `mpv.conf` track/language options are retained.
* Track selections, including subtitles Off and secondary subtitles, are remembered per file.
  External subtitles are restored by filename rather than transient track ID, avoiding selection
  of an embedded track when subtitle IDs change. Already-loaded external tracks are not duplicated.
  Both subtitle delays are restored too; another video starts with its own saved or configured delay.
  Playback history is saved and frozen before native stop so teardown cannot overwrite selections.
  Subtitles supplied in an opening intent
  take precedence over remembered subtitle selections.
* A fresh launcher session automatically reopens the last unfinished video. Disable this in
  General settings. Completed videos and audio-only media are not automatically reopened;
  returning to a paused player does not start it. Cold resume supplies the saved position as a
  file-loading option and requests an accurate seek, avoiding large backwards jumps with sparse
  container indexes. Unlike the customized Just Player, it does not deliberately display an earlier
  keyframe. The existing Save playback
  position option still controls mpv's independent watch-later behavior for explicitly opened files.
* Previous/next controls beside Play navigate chapters, crossing to the adjacent file at chapter
  boundaries. Previous always means the preceding chapter, not restarting the current chapter.
  An existing multi-entry playlist takes precedence; otherwise videos in the same folder are
  ordered by filename, case-insensitively. Navigation does not wrap and files opened through
  these controls start at zero. Remote media keys, media-session actions and notification
  actions use the same navigation rules.
* External-subtitle browsing starts in the video's folder when it is accessible. Normal file
  paths, granted document trees and MediaStore video listings are supported. Android grants for
  a single document do not grant access to its siblings; opaque document providers must expose
  a document path, and access cannot be manufactured from a video URI. If a folder is unavailable,
  use the file picker or open a document tree from the main screen to grant access.

The native libraries must still be built separately as described below; a successful Gradle APK
task alone does not produce a working player when `app/src/main/jniLibs` is empty.

### Testing these customizations

With the ARM32 native libraries present and a device/emulator supporting `armeabi-v7a` connected, run:

```sh
./gradlew :app:testDefaultDebugUnitTest :app:connectedDefaultDebugAndroidTest
```

The instrumentation tests use a small synthetic MKV with two audio tracks, four subtitle tracks
and three chapters. They select software decoding to avoid emulator hardware-codec limitations.
To regenerate the fixture, run `sh app/src/androidTest/generate-fixture.sh` with FFmpeg on `PATH`
or provide its executable through `FFMPEG`.

The TV changes are validated with 7 JVM tests and 35 integration tests on an Android TV/API 34 image.
The minimum SDK is checked in the packaged app. Earlier API-28 test results apply only to previous
builds, not this Android TV 12+ package.
The direct-filesystem subtitle-toolbar test runs with all-files access.
It checks the actual video directory, subtitle selection, cancellation and the
saved media-only filter.
The single-click subtitle-dialog test
checks all four embedded tracks and Off, selection persistence and cancellation. Subtitle-delay
tests check live 0.1-second timing and ten-percentage-point font steps for both tracks,
continued playback, paused-state preservation, cancellation rollback, read-only timing,
font limits and disabled-state behavior. Inactivity tests measure the real eight-second
toolbar timeout, remote-input resets, held-key protection and dialog suspension.
Permission tests check cancellation, fallback settings and devices without either settings activity;
none of those paths launch a system document picker.
Video/subtitle picker tests verify their separate file lists, keeping directories while excluding
audio, images and unrelated files. The public-folder test selects an external subtitle using the
real picker, adjusts its delay, closes playback and resumes with a new auto-discovered subtitle that
changes track numbering; the original external file and its delay must still be restored.
The held-key test injects a single key-down with no repeat events and checks repetition, release,
focus loss and dialog dismissal. Toolbar tests also check Play/Pause focus when using Menu/Info.
Run the public-folder subtitle and picker-filter tests with all-files access enabled, and the permission-denial
tests with it disabled. Set the state before instrumentation using
`adb shell appops set --uid is.xyz.mpv MANAGE_EXTERNAL_STORAGE allow` or `default`.
Android restarts the app when this permission changes, so do not change it during an instrumentation run.
The directory-watch lifecycle test also needs all-files access. It checks kernel inotify watches
across repeated stop/resume cycles and Back exit. Playback-exit tests check that actual media file
descriptors and the native event thread disappear, the background service stops even after background
playback, and media-session references and the keep-screen-on flag are cleared. ASS rendering tests
verify both authored colors and opt-in gray styling, live preview, cancellation and saved choice.
Emulator tests do not establish hardware-decoder, HDR or passthrough compatibility on a physical TV.

The previous universal builds reused native libraries from the official `2026-09-17` release after verifying
that `app/src/main/jni` and `MPVLib.kt` are unchanged relative to that tag. The upstream
`app-default-arm64-v8a-release.apk` SHA-256 is
`0b0e0a534dd6b8d2b117f06952e0600064ad97702e48bff02543e3e32107803d`.
The matching `app-default-armeabi-v7a-release.apk` SHA-256 is
`30c63f5528530f56cdece5d6466c749976f01bdcd8c8e67ae76e70a54b7243aa`.
Libraries extracted into `app/src/main/libs/` are local build dependencies, not committed binaries.
The current Sony X90J build retains those verified ARM32 libraries and excludes the ARM64 libraries
from the package. Earlier ARM64-emulator integration results above validate the shared playback/UI
code, not execution of this ARM32 package; installation and hardware playback still need a compatible TV.
Future native source builds also target API 31; their CI prefix cache is separate from earlier
low-API builds. The reused official native libraries remain unchanged and are compatible with the
new minimum SDK; changing the APK's minimum SDK does not rebuild those libraries.
Release 8050 is 30.11 MiB, down from the previous universal Release's 60.59 MiB (50.3% smaller).
Its APK and app bundle contain only the same ten verified ARM32 native libraries. The seven JVM tests,
debug/release lint checks, Release signature and APK alignment checks pass.

### Library?

mpv-android is **not** a library/module (AAR) you can import into your app.

If you'd like to use libmpv in your app you can use our code as inspiration.
The important parts are [`MPVLib`](app/src/main/java/is/xyz/mpv/MPVLib.kt), [`BaseMPVView`](app/src/main/java/is/xyz/mpv/BaseMPVView.kt) and the [native code](app/src/main/jni/).
Native code is built by [these scripts](buildscripts/).

## Downloads

These links are upstream distributions, not this customized TV fork. Build this fork locally
for the TV-only interface and playback customizations above.

You can download mpv-android from the [Releases section](https://github.com/mpv-android/mpv-android/releases) or

[<img src="https://play.google.com/intl/en_us/badges/images/generic/en-play-badge.png" alt="Get it on Google Play" height="80">](https://play.google.com/store/apps/details?id=is.xyz.mpv)

[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" alt="Get it on F-Droid" height="80">](https://f-droid.org/packages/is.xyz.mpv)

**Note**: Android TV is supported, but only available on F-Droid or by installing the APK manually.

## Building from source

Take a look at the [README](buildscripts/README.md) inside the `buildscripts` directory.

Some other documentation can be found at this [link](http://mpv-android.github.io/mpv-android/).
