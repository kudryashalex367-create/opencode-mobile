# Glyph Interface lights (Nothing Phones)

Android-native, opt-in: when a push notification is shown, the back of a Nothing Phone lights a
pattern for the kind of push. The web UI, the server and iOS are untouched; the iOS app has no
Glyph Interface to drive.

Phone (3a) and (3a) Pro are verified on hardware. Other Nothing phones with Glyph strips (Phone
(1), Phone (2), Phone (2a), Phone (2a) Plus, Phone (4a), Phone (4b)) are supported as an
experiment: enable Settings › Experimental › **Glyph Interface on Other Nothing Phones** first.
Phone (3) and Phone (4a) Pro use the Glyph Matrix API and are not supported here.

## What lights up

Each profile in `feature/system/glyph/GlyphSupport.kt` follows the SDK's channel table for its
`DEVICE_*` code: `heartbeat` channels for Needs You, and an ordered `wave` strip (bottom to top)
plus `pulse` channels for Finished and Failed. Every frame sets all of the device's channels;
levels are the SDK's 0–4000 range.

| Device | SDK code | Channels | Heartbeat | Wave | Pulse |
| --- | --- | --- | --- | --- | --- |
| Phone (1) | `DEVICE_20111` | 15 | A1, B1 | D1 (8) | all 15 |
| Phone (2) | `DEVICE_22111` | 33 | A1, A2, B1 | C1 (16) | C1 + C2–C6 |
| Phone (2a) / (2a) Plus | `DEVICE_23111` / `DEVICE_23113` | 26 | A, B | C (24) | C (24) |
| Phone (3a) / (3a) Pro | `DEVICE_24111` | 36 | A (11) + B (5) | C (20) | C (20) |
| Phone (4a) | `DEVICE_25111` | 6 | all 6 | A (6, bottom up) | all 6 |
| Phone (4b) | `DEVICE_25131` | 4 | all 4 | A (4, bottom up) | all 4 |

| Push | Signal | Pattern |
| --- | --- | --- |
| Permission or question | `NeedsYou` | Two lub-dub heartbeats on the short channels |
| Session finished | `Finished` | The wave strip fills from the bottom, holds, then fades |
| Session failed | `Failed` | Two firm pulses of the pulse channels |
| — | `Test` | All three in a row |

Settings › Notifications › Glyph Interface has a Test row per pattern (Needs You, Finished, Failed)
plus Test All in a Row while Session Lights is on, so each pattern can be checked on its own.

## How it works

- `feature/system/glyph/GlyphProfiles` matches `Build.MODEL` to a device profile; `GlyphPatterns`
  is pure Kotlin and unit-tested (`GlyphPatternsTest`) for every profile's frames and timings.
- `feature/system/glyph/GlyphService` is a foreground service (`specialUse`). Nothing's Glyph SDK
  only lights Glyphs for an app in the foreground; a foreground service passes that check, which
  is also how the community GlyphKit and tinyGlyph apps keep lights on with the screen off. The
  service keeps a quiet, low-importance notification while the setting is on, with a Turn Off
  action.
- `PushNotifications.post` calls `GlyphLights.show(context, shown.kind)` for a push it has just
  shown, so pushes for the session on screen, blocked notifications and stale pushes light
  nothing. `GlyphService` is also started at process startup while the setting is on
  (`OpenCodeApplication`), so an FCM push in the background reaches a running service.
- `Settings › Notifications › Glyph Interface` appears on Phone (3a) / (3a) Pro (Android 14+),
  and on the other strip phones only while the experimental switch is on: a Session Lights
  switch (off by default, `SharedKeys.glyphLights`) and Test Lights while it's on. Turning the
  experimental switch off stops the service and clears Session Lights on those phones.
- Flip to Glyph: when the screen is off and `led_effect_gestures_flip_ebable=1`, Nothing OS
  lights its own notification glow for the sound and switches the matrix off about 0.3 s into a
  pattern. `GlyphService` waits 2 s in that case so the pattern runs after the system glow; screen
  on or Flip to Glyph off starts at once.
  This 2 s wait is tuned to the current Nothing OS and should be re-checked after system updates.
- The channel tables above match Nothing's Glyph-Developer-Kit README (checked 2026-01-02) for
  all seven devices. Nothing's README has no licence or terms of use, only SDK usage and API docs;
  the kit ships no licence file either.

## Enabling on the phone

1. Install the fork's release-style APK: the `glyph` build type runs R8 like a release build
   (`isDebuggable=false`) with the application id `ai.opencode.mobilecode.glyph` and the name
   "OpenCode Glyph", so it installs beside a Play build and updates earlier `.glyph` builds in
   place (the earlier `.debug` fork builds are a separate app).
2. Settings › Notifications › Glyph Interface › Session Lights, then Test Lights. On another
   Nothing strip phone, first enable Settings › Experimental › Glyph Interface on Other Nothing
   Phones; the patterns there follow the SDK channel table and are unverified on that model.
3. On Android 14/15, Nothing's SDK debug key is `test` in the manifest; enable its debug mode once:
   `adb shell settings put global nt_glyph_interface_debug_enable 1` (it turns itself off after
   48 hours). The Glyph Interface settings footer shows this warning on Android 14/15 only. No key
   is needed from Android 16 on (Nothing's README: the API key restriction was removed), and the
   manifest keeps the `NothingKey` meta-data the SDK recommends.

## Dependencies and licensing

The Glyph SDK (`com.nothing.ketchum`) is not on Maven; `feature/system/libs/glyph-sdk-2.0.aar` is
the AAR from Nothing's
[Glyph-Developer-Kit](https://github.com/Nothing-Developer-Programme/Glyph-Developer-Kit)
(`sdk/glyph-matrix-sdk-2.0.aar`; the same AAR carries the Glyph and Glyph Matrix SDKs). Nothing
ships no licence or terms document with it (README checked 2026-01-02), so all rights are reserved
by default: this stays a personal fork experiment behind a single file and a single dependency
line, and the AAR should not be redistributed or shipped to other users without asking Nothing.

## Updates

The fork publishes two kinds of GitHub Releases (no Play Store):

- per-commit pre-releases, tagged `glyph-lights-<short-sha>`, each with its APK and a
  `glyph-update.json` manifest (version code, version name, APK URL, SHA-256, commit, date);
- one stable release, marked Latest by hand after it has been checked on the Phone (3a).

Before building, CI checks the run number (the next `versionCode`) against every release's
`glyph-update.json`, including pre-releases: it must be above the highest published one, and the
step fails on any API or download error (releases before the manifest existed are skipped). A
re-run of the release's own commit may reuse its number; a recreated workflow restarting the
counter from 1 is refused, so updates keep working.

OpenCode Glyph reads
`https://github.com/kudryashalex367-create/opencode-mobile/releases/latest/download/glyph-update.json`
at launch and about once a week with WorkManager. GitHub's `releases/latest` skips pre-releases,
so only a release marked stable is offered. If its `versionCode` is newer than the installed
app's, a notification says an update is ready; Settings › Updates shows the installed version,
checks again, downloads the APK into the app's cache, verifies the published SHA-256 and opens
Android's package installer. The first install asks for Android's “Install unknown apps”
permission for OpenCode Glyph; Android still confirms every install. No install is silent or
rooted.

## Verified on a Phone (3a), Android 17 (API 37)

- Test rows: `Test Needs You` → `Glyph played signal=NeedsYou`, `Test Finished` → `Finished`,
  `Test Failed` → `Failed`, `Test All in a Row` → `Test`.
- Pushes: `Push type=turn` (finished) → `Glyph played signal=Finished`; a failed turn →
  `Glyph played signal=Failed`; `Push type=permission` → `Glyph played signal=NeedsYou`. With the
  screen on the first frame reaches the lights within milliseconds of the push; the SDK's
  `setLightFrame` shows the 36-channel frames on the system service.
- Screen off (Doze): the same push still shows and plays.
- Flip to Glyph (`led_effect_gestures_flip_ebable=1`, screen off): the system started its own
  glow (`play glyph url = content://settings/system/notification_sound`,
  `setLightExtensionState [102]`) and switched the matrix off
  (`setLightFrame[115] … [0,0,0,0,0]`) about 0.3 s into a pattern. With Flip to Glyph off the
  pattern played in full at once. With `806f3e0` the service waited 2 s and played all 14
  `Finished` frames (`20:43:59.835`–`20:44:00.759`) after the system glow ended (`20:43:58.978`);
  a permission-then-finished pair (`20:44:15`/`20:44:19`) played `NeedsYou` and `Finished` in
  full after each system glow.
- Process killed (`kill -9`): the FCM push starts the process, `GlyphService` comes back as a
  foreground service and plays the pattern.
- After a reboot the service isn't running until the first FCM push (or the app opening): the
  first push after unlocking starts the process, restarts the service and plays. No
  `BOOT_COMPLETED` receiver, so nothing runs between boot and that first push.
- `nt_glyph_interface_debug_enable` is not needed on Android 17 with targetSdk 37; the manifest
  keeps `NothingKey=test` for older systems.

## Not done yet

- No glow for "agent is working": the server only pushes finished, failed, permission and
  question events; a working indicator would need the app's session stream, which lives in
  `:feature:session`.
