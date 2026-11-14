# mpv for Android TV

[![Build Status](https://github.com/mpv-android/mpv-android/actions/workflows/build.yml/badge.svg?branch=master)](https://github.com/mpv-android/mpv-android/actions/workflows/build.yml)

This local mpv-android fork targets Android TV 9 (API 28) and newer, based on
[libmpv](https://github.com/mpv-player/mpv). Phones and Android versions older than 9 are not supported.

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

* Up/Down opens controls with Play focused. Direction keys move between buttons, the seek bar
  and the top-right menu. Down from the button row or Back hides controls; Back again exits.
* With controls hidden, Left/Right seeks 10 seconds and OK toggles playback. Focused seek-bar
  arrows also seek 10 seconds. Hold OK on audio, subtitles, speed or decoder for their pickers.
* Controls remain visible while focused; unfocused overlays fade after five seconds.
* The home screen initially focuses local files. The top-right playback menu opens external
  subtitles and the remaining playback options.
* Gesture handling, touch lock, screen rotation, display-brightness memory and PiP have been
  removed from the TV UI. Media titles are shown by default; existing saved choices are respected.
* Leanback is required. The minimum SDK is 28; the target SDK remains 36. Only the `default`
  flavor remains: the former Android-11-only `allstorage` variant cannot run on Android TV 9.
  Android 9 uses its ordinary runtime storage permissions.
* With both matching ARM libraries installed, `:app:assembleDefaultDebug` produces
  `app/build/outputs/apk/default/debug/app-default-universal-debug.apk` for ARM32 and ARM64.
  Debug APKs use a development signature and cannot replace an official differently signed APK.
* Hardware decoding and rendering defaults are unchanged. Sony-specific HDR, audio passthrough
  and refresh-rate behavior require verification on the physical TV.

## Local playback customizations

* New installs prefer English audio, then Chinese. Embedded subtitles are ranked as Simplified
  Chinese, Traditional Chinese, unspecified Chinese, then English, using both language tags and
  track titles. Full subtitles win over forced-only tracks within the same rank. Existing language
  settings and explicit `mpv.conf` track/language options are retained.
* Track selections, including subtitles Off and secondary subtitles, are remembered per file.
  External tracks are reattached when reopening that file. Subtitles supplied in an opening intent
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

With the native libraries present and an Android device/emulator connected, run:

```sh
./gradlew :app:testDefaultDebugUnitTest :app:connectedDefaultDebugAndroidTest
```

The instrumentation tests use a small synthetic MKV with two audio tracks, four subtitle tracks
and three chapters. They select software decoding to avoid emulator hardware-codec limitations.
To regenerate the fixture, run `sh app/src/androidTest/generate-fixture.sh` with FFmpeg on `PATH`
or provide its executable through `FFMPEG`.

The TV changes were validated with 7 JVM tests, 15 integration tests on Android 9/API 28,
and 16 integration tests on an Android TV/API 34 image. The API-28 AVD has a TV-sized display
but uses a default Android system image without Leanback; TV-specific system behavior was checked
separately on API 34. The MediaStore test requires API 29 and is excluded on API 28.
Emulator tests do not establish hardware-decoder, HDR or passthrough compatibility on a physical TV.

The local ARM32/ARM64 builds reuse native libraries from the official `2026-09-17` release after verifying
that `app/src/main/jni` and `MPVLib.kt` are unchanged relative to that tag. The upstream
`app-default-arm64-v8a-release.apk` SHA-256 is
`0b0e0a534dd6b8d2b117f06952e0600064ad97702e48bff02543e3e32107803d`.
The matching `app-default-armeabi-v7a-release.apk` SHA-256 is
`30c63f5528530f56cdece5d6466c749976f01bdcd8c8e67ae76e70a54b7243aa`.
Libraries extracted into `app/src/main/libs/` are local build dependencies, not committed binaries.
Other architectures require their own matching upstream libraries or a native source build.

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
