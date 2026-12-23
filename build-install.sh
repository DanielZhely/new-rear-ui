#!/bin/sh
# Build, install and launch on the Xiaomi 17 Pro.
#
# Install method, deliberate: push to /data/local/tmp then `pm install` on the
# device, rather than `adb install`.
#
# HyperOS/MIUI blocks adb's *streamed* install with
#   INSTALL_FAILED_USER_RESTRICTED: Install canceled by user
# even with USB debugging authorised, ADB verification off and unknown sources
# allowed — and it does so intermittently, having worked for hours beforehand.
# A failed streamed replace can also leave the app *uninstalled*. Pushing the APK
# and invoking `pm install` device-side takes a different code path that MIUI
# permits. Verified working on 2026-08-14 immediately after `adb install -r`
# failed on the same device, same session, same APK.
set -e
ADB=${ADB:-adb}
command -v "$ADB" >/dev/null 2>&1 || { echo "adb is unavailable" >&2; exit 1; }
# Device selection. Was a hardcoded USB serial, which breaks the moment the phone is
# on wireless adb (the serial becomes an ip:port). Resolution order:
#   ANDROID_SERIAL if the caller set it, else the only attached device.
# Three devices have been attached to this machine at various times (this phone, the
# Rokid glasses, a OnePlus), so refuse to guess when more than one is present rather
# than installing onto whichever adb happens to list first.
resolve_device() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then echo "$ANDROID_SERIAL"; return; fi
  # Prefer a wireless (ip:port) transport. While the phone is both plugged in AND on
  # wireless adb, `adb devices` lists it TWICE — once per transport — so "exactly one
  # device" is the wrong test. The wireless entry is also the one that keeps working
  # when the cable comes out, which is the whole point of using it.
  w=$("$ADB" devices | awk 'NR>1 && $2=="device" && $1 ~ /:[0-9]+$/ {print $1}')
  if [ "$(echo "$w" | grep -c .)" = "1" ]; then echo "$w"; return; fi
  n=$("$ADB" devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
  if [ "$n" = "1" ]; then "$ADB" devices | awk 'NR>1 && $2=="device" {print $1}'; return; fi
  echo "" ; return
}
DEVICE=$(resolve_device)
if [ -z "$DEVICE" ]; then
  echo "✗ need exactly one attached device, or set ANDROID_SERIAL. Attached:" >&2
  "$ADB" devices | awk 'NR>1 && NF' >&2
  exit 1
fi
PKG=com.newrearui.launcher.dev
STAGE=/data/local/tmp/new-rear-ui.apk

# Use JAVA_HOME when provided, otherwise the system JDK on PATH.
if [ -n "${JAVA_HOME:-}" ]; then export JAVA_HOME; fi
command -v java >/dev/null 2>&1 || { echo "JDK 17 is required" >&2; exit 1; }

# Refuse anything that is not the phone.
#
# The glasses (Rokid RG-glasses) and a OnePlus have both been attached to this machine,
# and resolve_device picks "the only attached device" — so with the phone unplugged and
# the glasses plugged in, this script will cheerfully install the rear-panel app onto
# the glasses. That happened. The model check is the backstop; ANDROID_SERIAL still
# overrides for the rare case of deliberately targeting something else.
EXPECT_MODEL=25098PN5AC
if [ -z "${ANDROID_SERIAL:-}" ]; then
  GOT=$("$ADB" -s "$DEVICE" shell getprop ro.product.model 2>/dev/null | tr -d '\r')
  if [ "$GOT" != "$EXPECT_MODEL" ] && [ "$GOT" != "2509FPN0BC" ]; then
    echo "✗ $DEVICE is a '$GOT', not the phone ($EXPECT_MODEL)." >&2
    echo "  Plug in the Xiaomi, or set ANDROID_SERIAL to install elsewhere on purpose." >&2
    exit 1
  fi
fi

# Android removes a notification-access grant when its service class is renamed.
# Capture existing access before replacing the APK, and transfer only that grant.
HAD_NOTIFICATION_ACCESS=0
LISTENERS=$("$ADB" -s "$DEVICE" shell settings get secure enabled_notification_listeners | tr -d '\r')
OLD_IFS=$IFS
IFS=:
for COMPONENT in $LISTENERS; do
  case "$COMPONENT" in
    "$PKG/"*".NotificationRelay") HAD_NOTIFICATION_ACCESS=1 ;;
  esac
done
IFS=$OLD_IFS

./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
"$ADB" -s "$DEVICE" push app/build/outputs/apk/debug/app-debug.apk "$STAGE" >/dev/null
"$ADB" -s "$DEVICE" shell pm install -r "$STAGE"
"$ADB" -s "$DEVICE" shell rm -f "$STAGE"
if [ "$HAD_NOTIFICATION_ACCESS" = "1" ]; then
  "$ADB" -s "$DEVICE" shell cmd notification allow_listener "$PKG/com.newrearui.launcher.service.NotificationRelay"
  IFS=:
  for COMPONENT in $LISTENERS; do
    case "$COMPONENT" in
      "$PKG/"*".NotificationRelay")
        if [ "$COMPONENT" != "$PKG/com.newrearui.launcher.service.NotificationRelay" ]; then
          "$ADB" -s "$DEVICE" shell cmd notification disallow_listener "$COMPONENT"
        fi
        ;;
    esac
  done
  IFS=$OLD_IFS
fi

# Launching the front UI is OPT-IN, and that matters more than it looks.
#
# This used to run unconditionally, so every install threw MainActivity onto the
# phone's main screen. During a tuning session that is one interruption per build,
# and it is indistinguishable — from the far side of the phone — from the rear
# panel's "override" jumping to the front screen, which is a real bug this project
# has chased separately. At least one report of that bug was in fact this line.
#
# The panel does not need it: RearPanelService is already running and its watchdog
# re-places the rear activity on its own. Pass LAUNCH=1 when you actually want the
# front UI, e.g. to change panel settings.
# RearPanelService is started from MainActivity.onCreate, and `pm install -r` kills
# the app — so something MUST bring the app up again or the install leaves it dead:
# no service, no watchdog, no panel, and nothing to notice or recover. An earlier
# revision skipped the launch entirely to stop installs stealing the main screen, and
# that is exactly what it caused.
#
# The service is exported=false, so `am start-foreground-service` from the shell is
# refused ("Requires permission not exported"). Launching the activity is the only
# route in. So launch it, then immediately go HOME: the service is running and the
# screen is back where the user left it, about a second later.
"$ADB" -s "$DEVICE" shell am start -n "$PKG/com.newrearui.launcher.ui.MainActivity" >/dev/null
if [ "${LAUNCH:-0}" = "1" ]; then
  echo "✓ installed and left open on $DEVICE"
else
  sleep 1
  "$ADB" -s "$DEVICE" shell input keyevent KEYCODE_HOME >/dev/null
  echo "✓ installed on $DEVICE (service started, front UI dismissed)"
fi
