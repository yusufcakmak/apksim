#!/usr/bin/env bash
# Launch the same APK on a running, explicitly chosen Google Play AVD.
set -euo pipefail
mode=billing
if [[ "${1:-}" == --integrity ]]; then
  mode=integrity
  shift
  seconds="${APKSIM_PLAY_SECONDS:-45}"
  [[ "$seconds" =~ ^[1-9][0-9]{0,2}$ && "$seconds" -le 300 ]] || { echo "APKSIM_PLAY_SECONDS must be 1..300" >&2; exit 2; }
fi
if [[ $# != 2 || ! "$1" =~ ^emulator-[0-9]+$ || ! -f "$2" ]]; then
  echo "Usage: scripts/play-run.sh [--integrity] emulator-PORT app.apk" >&2
  exit 2
fi
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
adb="$sdk/platform-tools/adb"
aapt="$(find "$sdk/build-tools" -name aapt -type f | sort | tail -1)"
[[ -x "$adb" && -x "$aapt" ]] || { echo 'Set ANDROID_HOME to an SDK with platform-tools and build-tools.' >&2; exit 1; }
device() { "$adb" -s "$serial" "$@" </dev/null; }
serial="$1"
badging="$("$aapt" dump badging "$2")"
package="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$badging")"
activity="$(sed -n "s/^launchable-activity: name='\([^']*\)'.*/\1/p" <<<"$badging")"
[[ "$package" =~ ^[a-zA-Z0-9_.]+$ && "$activity" =~ ^[a-zA-Z0-9_.$]+$ ]] || { echo "Missing launcher activity" >&2; exit 1; }
for ((i=0; i<120; i++)); do
  [[ "$(device shell getprop sys.boot_completed 2>/dev/null || true)" == 1 ]] && break
  sleep 1
done
[[ "$i" -lt 120 ]] || { echo "Boot timeout on $serial" >&2; exit 1; }
for service in com.google.android.gms com.android.vending; do
  grep -Fxq "package:$service" <<<"$(device shell pm list packages -e "$service")" || {
    echo "Missing $service on $serial. Select a Google Play system image." >&2
    exit 1
  }
done
if [[ "$mode" == integrity ]]; then
  # Keep token generation and the entire app session on the same Android device.
  action=com.google.android.play.core.expressintegrityservice.BIND_EXPRESS_INTEGRITY_SERVICE
  if ! grep -q 'com.android.vending/' <<<"$(device shell cmd package query-services --brief -a "$action" -p com.android.vending)"; then
    echo "Standard Play Integrity service unavailable on $serial" >&2
    exit 1
  fi
  echo "Standard Play Integrity service found on $serial. Installing the APK on that AVD." >&2
  device install -r "$2" >&2
  start="$(device shell date +%s.%3N | tr -d '\r')"
  [[ "$start" =~ ^[0-9]+[.][0-9]+$ ]] || { echo "Invalid Android clock" >&2; exit 1; }
  device shell am start -S -W -n "'$package/$activity'" >&2
  pid="$(device shell pidof "$package" | tr -d '\r')"
  [[ "$pid" =~ ^[0-9]+$ ]] || { echo "Could not identify the app process" >&2; exit 1; }
  echo "Observing startup for ${seconds}s. Keep the app open." >&2
  sleep "$seconds"
  [[ "$(device shell pidof "$package" | tr -d '\r')" == "$pid" ]] || { echo "App exited or restarted" >&2; exit 1; }
  device logcat -d -T "$start" --pid="$pid" | python3 -I "$(dirname "$0")/device-report.py" --play-log
  exit
fi
echo "Google Play services and Play Store enabled on $serial"
if ! grep -q 'com.android.vending/' <<<"$(device shell cmd package query-services --brief -a com.android.vending.billing.InAppBillingService.BIND -p com.android.vending)"; then
  echo "The Play Store billing service is unavailable on $serial" >&2
  exit 1
fi
echo "Billing service found. Product lookup requires a signed-in Play account."
device install -r "$2"
device shell am start -W -n "'$package/$activity'"
