---
name: run-ringtone-studio
description: Build, install, launch, and drive Ringtone Studio (the LightOS tool in this repo) on a connected AVD emulator or physical Light Phone 3. Use when asked to run, start, build, screenshot, or interact with Ringtone Studio, or to test something on the LP3/AVD.
---

This is an Android app for LightOS (Light Phone 3), built with the SDK's Gradle plugin and driven entirely through `adb` — there is no web/desktop equivalent. Drive it via `.claude/skills/run-ringtone-studio/driver.sh`, which wraps `adb`/`gradlew` for build, install, launch, tap/type input, screenshots, and the LightOS-specific checks (ringtone URI, on-device file listing, audio player lifecycle). All paths below are relative to the repo root (where `gradlew`/`settings.gradle.kts` live), not to this skill directory.

## Prerequisites

- macOS with Android Studio's SDK installed; `adb` on `PATH` (`~/Library/Android/sdk/platform-tools`).
- GitHub Packages credentials for Gradle: `gpr.user`/`gpr.key` in `local.properties`, or env vars `GH_PACKAGES_USER`/`GH_PACKAGES_TOKEN` (see root `CLAUDE.md` — the README's property names are wrong). Required for the SDK's dependencies to resolve at all; if `./gradlew` fails immediately with a 401/package-resolution error, this is why.
- A connected target: a running AVD (`~/Library/Android/sdk/emulator/emulator -avd <name>`) and/or a physical LP3 over USB with debugging enabled.

## Select a device

```bash
adb devices -l
```

If more than one device is listed (an AVD and a physical LP3 both showed up in practice), **pin one explicitly** — every command below silently targets the wrong device otherwise:

```bash
export ANDROID_SERIAL=<serial-from-above>   # e.g. LP3LHMA531900321 for a real LP3
adb shell getprop ro.product.model          # guard: confirm it's the device you expect
```

## Build

`tool/lighttool.toml`'s `serverPackage` must match the target — `com.thelightphone.sdk.emulator` for the AVD, `com.lightos` for a real LP3. **This is easy to forget and there's no error if you do** — the app will bind to the wrong server package. The committed value is `com.lightos` (the shippable state — CI fails any PR to main whose committed `serverPackage` is not `com.lightos`). The driver's `flip` command sets it locally for whichever target you're testing against:

```bash
.claude/skills/run-ringtone-studio/driver.sh flip lp3   # or: flip avd
.claude/skills/run-ringtone-studio/driver.sh build      # gradlew :tool:installDebug on $ANDROID_SERIAL
```

For AVD work, `flip avd` is a deliberately temporary, uncommitted local edit — restore it before committing with `git checkout -- tool/lighttool.toml` (this restores whatever the repo actually committed, not a hardcoded constant; `flip avd` itself only writes the emulator value and has no notion of the committed state, so it cannot be used to "restore"). Forgetting to restore breaks your next AVD session — immediate, local, and harmless — which is a much safer failure mode than shipping an APK whose committed `serverPackage` can't bind to LightOS on real hardware.

## Run (agent path)

```bash
.claude/skills/run-ringtone-studio/driver.sh launch
.claude/skills/run-ringtone-studio/driver.sh screenshot /tmp/home.png
```

| command | what it does |
|---|---|
| `flip <lp3\|avd>` | set `tool/lighttool.toml`'s `serverPackage` for the target |
| `build` | `gradlew :tool:installDebug` on `$ANDROID_SERIAL` |
| `launch` | `am start` the tool, then waits out the SDK's loading interstitial (see Gotchas) |
| `killstart` | hard `am force-stop` + relaunch — the real persistence test, not just backgrounding |
| `screenshot <path>` | `adb exec-out screencap -p > path` |
| `tap <x> <y>` | `adb shell input tap` |
| `type <text>` | `adb shell input text`, safely quoted for the remote shell (see Gotchas) |
| `ringtones` | lists the app's private `files/shared/ringtones/` dir via `run-as` |
| `ringtone-uri` | `adb shell settings get system ringtone` |
| `audio-log [n]` | last *n* AudioTrack player-lifecycle lines from `dumpsys audio` — confirms preview actually played (sample rate, duration) without needing to hear it |
| `uninstall` | `adb uninstall` the tool |

**Known-good tap coordinates** — both the AVD and the physical LP3 render at an identical 1080×1240, so these are stable across either target:

| target | coordinates |
|---|---|
| Home: NEW / Composer: EXPORT / Export: NEXT | `540 1160` |
| Composer/Export/Home top-bar: Back (label, top-left) | `100 60` |
| Composer top-bar: TRASH (only visible when editing a saved entry) | `1000 60` |
| Composer transport: PLAY/PAUSE | `90 775` |
| Grid cell (col 0-15, row 0-7, top-left origin) | `x = 52 + 61*(col+0.5)`, `y = 172 + 62.5*(row+0.5)` |

Worked example — compose, export, and check what happened:

```bash
D=.claude/skills/run-ringtone-studio/driver.sh
$D launch
$D tap 540 1160                          # NEW
$D tap 204 328                           # a grid cell
$D tap 540 1160                          # EXPORT
$D type "Test"
$D tap 540 1160                          # NEXT — kicks off an async render+save+write
sleep 2                                  # give it a moment — see Gotchas
$D ringtones                             # confirm the .wav landed on disk
$D screenshot /tmp/export_result.png     # look at this — it shows SET AS RINGTONE or an error state
```

## Test

```bash
./gradlew :tool:test        # pure-JVM engine/codec/data tests, no device needed
./gradlew :tool:assembleDebug   # compiles against the full SDK — catches API drift installDebug's UP-TO-DATE cache can hide
```

## Gotchas

- **`am start` returns before the UI is ready.** For ~3s after launch, LightActivity shows a generic SDK "loading…" interstitial (connecting to the LightService/RPC) before the tool's actual screen renders. A screenshot taken right after `am start` shows "loading…", not Home. The driver's `launch`/`killstart` already sleep 4s to cover this — don't shorten it, and don't skip it if you bypass the driver and call `adb shell am start` directly.
- **Multiple devices connected is the default state, not an edge case.** An AVD and a physical LP3 were both attached simultaneously in practice. Every `adb`/`gradlew` call needs `$ANDROID_SERIAL` pinned, or it either errors on ambiguity or silently targets the wrong one.
- **`NEXT`/export writes are async — checking `ringtones` or a screenshot immediately after the tap can race the write.** One run showed an empty `files/shared/ringtones/` right after tapping NEXT, then the `.wav` appeared a few seconds later once actually checked again. Give it ~2s before checking, as in the worked example above.
- **Back-navigation from Composer usually returns to Home, but was observed once landing on a completely different LightOS app (Tides) instead** — not reproduced on a careful retry (same taps, same timing), so treat this as unconfirmed/possibly-flaky rather than documented behavior. If you hit it, don't assume it's a Ringtone Studio bug without reproducing it first — screenshot before and after each Back tap to see exactly where it happened.
- **`SetRingtone` returns `NoPermission` on a real, non-vetted LP3 — this is expected, not a bug.** Production LightOS's default `ClientFilterLevel.AllowLightApprovedApks` (`sdk/server/.../LightSdkServer.kt`) requires a Light-signed certificate (`checkCert(...) == ClientCertType.LightSdkApproved`). There is no on-device or adb-reachable toggle for this on real hardware — it needs Light's actual Tool Library vetting. Everything up to that call (compose/export/render/write/persist/delete/preview) works and is worth verifying regardless.
- **On a fresh AVD only**, the equivalent gate *is* locally bypassable: Settings → Allowed Tools → "All Tools" (`ClientFilterLevel`, defaults to "Community Tools" i.e. `AllowLightApprovedApks`). One-time per AVD. This toggle is emulator-only debug tooling (`sdk/emulator/LightSdkPermissionActivity.kt`) and doesn't exist in production.
- **`adb shell` re-parses its argument on the device's own shell — local quoting alone doesn't protect it.** `driver.sh type`/`tap` route text through `remote_quote()` (single-quote escaping for the *remote* shell) specifically so names with spaces, apostrophes (`O'Brien`), `&`, or `$` type correctly instead of silently truncating, expanding, or aborting on-device. If you bypass the driver and call `adb shell input text ...` directly, you lose this — quote for the remote shell yourself.
