#!/usr/bin/env bash
# Captures the workspace web screens for the store screenshots from a running Android emulator and
# iOS simulator, crops off the system bars, saves them as
# shared/src/androidHostTest/resources/store/<android|ios>_workspace_<shot>.png and regenerates the
# store images.
#
# Usage: WORKSPACE_HOST=<address> ./gradlew captureWebScreens [-Pplatform=android|ios]
#    or: WORKSPACE_HOST=<address> scripts/capture-web-screens.sh [android|ios|all]   (default: all)
#
# Before running: the app is installed and signed in on both devices, with a workspace that has only
# sample chats, among them "Habit tracker", and the pinned App Store. The menu capture shows every
# recent chat title as it is, and it goes into the store listings. Needs adb (Android SDK) and AXe
# (`brew install cameroncooke/axe/axe`).
#
# After running: the captures overwrite the images that were edited by hand. Check that
# android_workspace_menu.png and ios_workspace_menu.png show only sample chat titles, and replace any
# real one, and that every capture shows the new Möbius logo (android_workspace_store.png had the old
# one). For iOS, also remove the "App Store" title from the header of ios_workspace_store.png again,
# until the store is renamed in the workspace.
#
# Both platforms are switched off for now, see ANDROID_POSITIONS_CURRENT and IOS_POSITIONS_CURRENT.
#
# The taps are fixed positions for the devices below (Pixel-size emulator 1080x2400, iPhone 17). On
# another device, or when the side menu's order changes, update the positions: take a screenshot,
# find the item, and use pixels for Android, points (pixels / 3) for iOS.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/shared/src/androidHostTest/resources/store"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

ADB="${ADB:-$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")}"
APP_ID="you.mobius.app"
# The workspace's address as the native workspaces list shows it, to open it when the app starts there.
WORKSPACE_HOST="${WORKSPACE_HOST:?Set it to the workspace address shown in the app, e.g. alex.mobius.you}"
LOAD_WAIT="${LOAD_WAIT:-8}"  # seconds for the app and workspace to load after a launch
PAGE_WAIT="${PAGE_WAIT:-4}"  # seconds for a page to load after a tap
MENU_WAIT=2

# The Android and iOS positions and the iOS crop below are from before the side menu changed: they would
# open another chat and miss the App Store. Measure a platform's again in a workspace with only sample
# chats, then set its value to true.
ANDROID_POSITIONS_CURRENT=false
IOS_POSITIONS_CURRENT=false

# Android, in pixels.
ANDROID_LOGO="156 120"
ANDROID_HABIT_TRACKER="300 1564"
ANDROID_APP_STORE="318 702"
ANDROID_SPOTLIGHT_PAUSE="776 634"
ANDROID_SPOTLIGHT_FIRST="304 634"

# iOS, in points. The web view only reacts to a physical touch down and up.
IOS_UDID="${IOS_UDID:-$(xcrun simctl list devices booted | grep -m1 -o '[0-9A-F-]\{36\}' || true)}"
IOS_LOGO="46 93"
IOS_HABIT_TRACKER="82 642"
IOS_APP_STORE="107 314"
IOS_SPOTLIGHT_PAUSE="291 269"
IOS_SPOTLIGHT_FIRST="111 269"
# Pixels above the web content (status bar and the web view's top inset) and below it (home indicator).
IOS_CROP_TOP=208
IOS_CROP_BOTTOM=102

android_tap() { "$ADB" shell input tap $1; }
ios_tap() {
  set -- $1
  axe tap -x "$1" -y "$2" --tap-style physical --udid "$IOS_UDID" >/dev/null
}

# If the app starts on the native workspaces list (no workspace saved yet), opens the workspace.
android_open_workspace() {
  "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || return 0
  local bounds
  bounds=$("$ADB" shell cat /sdcard/ui.xml | tr '>' '\n' | grep "text=\"$WORKSPACE_HOST\"" |
    grep -o 'bounds="[^"]*"' | head -1 | tr -c '0-9\n' ' ') || true
  [ -n "$bounds" ] || return 0
  set -- $bounds
  "$ADB" shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
  sleep "$LOAD_WAIT"
}
ios_open_workspace() {
  axe tap --label "$WORKSPACE_HOST" --tap-style physical --udid "$IOS_UDID" >/dev/null 2>&1 || return 0
  sleep "$LOAD_WAIT"
}

# Crops [height width] from offset [y x] out of $1 into $2.
crop() { sips -c "$3" "$4" --cropOffset "$5" "$6" "$1" --out "$2" >/dev/null; }

android_capture() {
  local raw="$TMP/android_$1.png"
  "$ADB" exec-out screencap -p >"$raw"
  local size width height top bottom
  size=$("$ADB" shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1)
  width=${size%x*}
  height=${size#*x}
  # The status and navigation bar heights, from the window manager's insets.
  top=$("$ADB" shell dumpsys window | grep -m1 'type=statusBars frame' | sed 's/.*\]\[[0-9]*,\([0-9]*\)\].*/\1/')
  bottom=$("$ADB" shell dumpsys window | grep -m1 'type=navigationBars frame' | sed 's/.*frame=\[[0-9]*,\([0-9]*\)\].*/\1/')
  crop "$raw" "$OUT/android_workspace_$1.png" $((bottom - top)) "$width" "$top" 0
  echo "android_workspace_$1.png"
}

ios_capture() {
  local raw="$TMP/ios_$1.png"
  xcrun simctl io "$IOS_UDID" screenshot "$raw" >/dev/null 2>&1
  local width height
  width=$(sips -g pixelWidth "$raw" | awk '/pixelWidth/ {print $2}')
  height=$(sips -g pixelHeight "$raw" | awk '/pixelHeight/ {print $2}')
  crop "$raw" "$OUT/ios_workspace_$1.png" $((height - IOS_CROP_TOP - IOS_CROP_BOTTOM)) "$width" "$IOS_CROP_TOP" 0
  echo "ios_workspace_$1.png"
}

# Stops unless the variable named $1 is true.
check_positions() {
  if [ "${!1}" != true ]; then
    echo "The tap positions in $0 are out of date and could capture private chats." >&2
    echo "Nothing was captured. See the note at $1 in the script for what to measure again." >&2
    exit 1
  fi
}

# Relaunches the app so the workspace opens with the side menu closed, then: the chat, the menu,
# and the App Store, which is opened from the menu. Its spotlight carousel is paused on the first story.
capture_android() {
  "$ADB" get-state >/dev/null
  "$ADB" shell am force-stop "$APP_ID"
  "$ADB" shell am start -n "$APP_ID/.MainActivity" >/dev/null
  sleep "$LOAD_WAIT"
  android_open_workspace
  android_tap "$ANDROID_LOGO"; sleep "$MENU_WAIT"
  android_tap "$ANDROID_HABIT_TRACKER"; sleep "$PAGE_WAIT"
  android_capture chat
  android_tap "$ANDROID_LOGO"; sleep "$MENU_WAIT"
  android_capture menu
  android_tap "$ANDROID_APP_STORE"; sleep "$PAGE_WAIT"
  android_tap "$ANDROID_SPOTLIGHT_PAUSE"; sleep 1
  android_tap "$ANDROID_SPOTLIGHT_FIRST"; sleep "$MENU_WAIT"
  android_capture store
}

capture_ios() {
  [ -n "$IOS_UDID" ] || { echo "No booted iOS simulator" >&2; exit 1; }
  xcrun simctl terminate "$IOS_UDID" "$APP_ID" 2>/dev/null || true
  xcrun simctl launch "$IOS_UDID" "$APP_ID" >/dev/null
  sleep "$LOAD_WAIT"
  ios_open_workspace
  ios_tap "$IOS_LOGO"; sleep "$MENU_WAIT"
  ios_tap "$IOS_HABIT_TRACKER"; sleep "$PAGE_WAIT"
  ios_capture chat
  ios_tap "$IOS_LOGO"; sleep "$MENU_WAIT"
  ios_capture menu
  ios_tap "$IOS_APP_STORE"; sleep "$PAGE_WAIT"
  ios_tap "$IOS_SPOTLIGHT_PAUSE"; sleep 1
  ios_tap "$IOS_SPOTLIGHT_FIRST"; sleep "$MENU_WAIT"
  ios_capture store
}

case "${1:-all}" in
  android) check_positions ANDROID_POSITIONS_CURRENT; capture_android ;;
  ios) check_positions IOS_POSITIONS_CURRENT; capture_ios ;;
  all)
    check_positions ANDROID_POSITIONS_CURRENT
    check_positions IOS_POSITIONS_CURRENT
    capture_android
    capture_ios
    ;;
  *) echo "Usage: $0 [android|ios|all]" >&2; exit 1 ;;
esac

# Run from Gradle (`./gradlew captureWebScreens`), Gradle updates the store screenshots afterwards.
if [ "${STORE_SCREENSHOTS:-}" != "skip" ]; then
  "$ROOT/gradlew" -p "$ROOT" :shared:storeScreenshots -q
  echo "Store screenshots updated. Check the captures before committing."
fi
