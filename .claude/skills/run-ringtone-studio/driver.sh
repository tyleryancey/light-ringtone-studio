#!/bin/bash
# Driver for building, installing, and driving Ringtone Studio via adb.
# Usage: driver.sh <command> [args...]
# Requires ANDROID_SERIAL set.
set -euo pipefail

ORIG_PWD="$PWD"
cd "$(dirname "$0")/../../.."   # .claude/skills/run-ringtone-studio -> worktree root

PKG="dev.tyler.ringtonestudio"
ACTIVITY="$PKG/com.thelightphone.sdk.LightActivity"
TOML="tool/lighttool.toml"

# Single-quote a value for safe interpolation into a REMOTE (device) shell
# command line — `adb shell` joins all its argv into one string and re-parses
# it on-device, so local shell-quoting alone does not protect special
# characters (&, $, ', etc.) in free-form text like a ringtone name.
remote_quote() {
  printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"
}

require_serial() {
  if [ -z "${ANDROID_SERIAL:-}" ]; then
    echo "ANDROID_SERIAL is not set. List devices with: adb devices -l" >&2
    echo "Then: export ANDROID_SERIAL=<serial>" >&2
    exit 1
  fi
}

cmd_flip() {
  # flip <lp3|avd> — set tool/lighttool.toml's serverPackage for the target.
  case "${1:-}" in
    lp3) target="com.lightos" ;;
    avd) target="com.thelightphone.sdk.emulator" ;;
    *) echo "usage: driver.sh flip <lp3|avd>" >&2; exit 1 ;;
  esac
  sed -i '' -E "s/serverPackage = \"[^\"]*\"/serverPackage = \"$target\"/" "$TOML"
  grep serverPackage "$TOML"
}

cmd_build() {
  # build — installDebug on $ANDROID_SERIAL. Run `flip` first if targeting the LP3.
  require_serial
  ./gradlew :tool:installDebug --console=plain
}

cmd_launch() {
  # The SDK shows a generic "loading..." interstitial for ~3s after am start
  # while LightActivity connects to the LightService/RPC — wait it out so the
  # very next screenshot/tap lands on the tool's real UI, not the interstitial.
  require_serial
  adb shell am start -n "$ACTIVITY"
  sleep 4
}

cmd_killstart() {
  # Hard kill (not backgrounding) + relaunch — the real persistence test.
  require_serial
  adb shell am force-stop "$PKG"
  sleep 1
  adb shell am start -n "$ACTIVITY"
  sleep 4
}

cmd_screenshot() {
  # screenshot <path> — full PNG via exec-out (no on-device temp file).
  # A relative path is resolved against the caller's original directory, not
  # this script's (the script cd's to the worktree root on startup).
  require_serial
  local out="${1:?usage: driver.sh screenshot <output-path>}"
  case "$out" in
    /*) ;;
    *) out="$ORIG_PWD/$out" ;;
  esac
  sleep 1
  adb exec-out screencap -p > "$out"
  echo "saved: $out"
}

cmd_tap() {
  require_serial
  local x="${1:?x}" y="${2:?y}"
  adb shell "input tap $(remote_quote "$x") $(remote_quote "$y")"
}

cmd_type() {
  require_serial
  local text="${1:?text}"
  adb shell "input text $(remote_quote "$text")"
}

cmd_ringtones() {
  # List what's actually on disk in the app's private ringtones dir.
  require_serial
  adb shell run-as "$PKG" ls -la files/shared/ringtones/ 2>&1 || true
}

cmd_ringtone_uri() {
  require_serial
  adb shell settings get system ringtone
}

cmd_audio_log() {
  # Recent AudioTrack player lifecycle events (preview playback verification).
  # No stderr suppression here (a disconnected-device error should be visible,
  # not silently discarded), and `|| true` because zero matching lines (e.g.
  # before any preview has played) is a normal outcome, not a failure.
  require_serial
  adb shell dumpsys audio | grep -i "audiotrack\|piid" | tail -"${1:-20}" || true
}

cmd_uninstall() {
  require_serial
  adb uninstall "$PKG" || true
}

case "${1:-}" in
  flip) shift; cmd_flip "$@" ;;
  build) cmd_build ;;
  launch) cmd_launch ;;
  killstart) cmd_killstart ;;
  screenshot) shift; cmd_screenshot "$@" ;;
  tap) shift; cmd_tap "$@" ;;
  type) shift; cmd_type "$@" ;;
  ringtones) cmd_ringtones ;;
  ringtone-uri) cmd_ringtone_uri ;;
  audio-log) shift; cmd_audio_log "$@" ;;
  uninstall) cmd_uninstall ;;
  *)
    echo "usage: driver.sh <flip|build|launch|killstart|screenshot|tap|type|ringtones|ringtone-uri|audio-log|uninstall> [args...]" >&2
    exit 1
    ;;
esac
