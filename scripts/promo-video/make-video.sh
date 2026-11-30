#!/usr/bin/env bash
# Builds the portrait promo video (build/promo/mobius-promo.mp4, git-ignored) from the original pixel-art video:
# the current start screen, the story with the app logo, Mobi landing on the phone, the end card, and
# the original soundtrack, with the "Bugs." and "New user" scenes cut out.
#
# Usage: scripts/promo-video/make-video.sh [out.mp4]
# Needs ImageMagick (`brew install imagemagick`) and the Xcode command line tools (swiftc). See README.md.
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$DIR/../.." && pwd)"
ASSETS="$DIR/assets"
OUT="${1:-$ROOT/build/promo/mobius-promo.mp4}"
ICON="$ROOT/iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/app-icon-1024.png"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

SKY='rgb(47,39,117)' # the story's sky colour around the landing
VIDEO_BITRATE=1200000 # bits per second; about 4 MB for the 28 s
CUT_FROM=21.5        # the "Bugs." and "New user" scenes, black frame to black frame
CUT_TO=33.0
# Flying up -> the ship: the flying sound has faded out by 7.85 s and the ship scene's sound starts at
# full volume at 7.9 s, before the picture changes (8.3 s). It fades in until the ship scene appears.
SHIP_FADE_FROM=7.85
SHIP_FADE_TO=8.3

echo "Compiling…"
mkdir -p "$TMP/bin"
for tool in frames promo cut; do
  swiftc -O -suppress-warnings "$DIR/$tool.swift" -o "$TMP/bin/$tool"
done

# Mobi and the background for each frame of the landing (36.4–36.9 s), with the story's desktop window
# and Mobi painted out of the background; Mobi is cut out of the 160x220 box at (560, 180).
echo "Preparing the landing…"
mkdir -p "$TMP/frames" "$TMP/landing"
"$TMP/bin/frames" "$ASSETS/Mobi.mp4" "$TMP/frames" 36.4 36.91 0.0333333
i=0
for frame in $(ls "$TMP/frames"/*.png | sort); do
  n=$(printf %02d "$i")
  # The window's top edge: the first dark row; it isn't on screen yet in the first frames.
  top=$(magick "$frame" -colorspace gray -threshold 12% -negate -morphology Erode Square:2 -format "%@" info: 2>/dev/null |
    sed -n 's/.*+[0-9]*+\([0-9]*\)$/\1/p')
  top=${top:-736}
  magick "$frame" -crop 160x220+560+180 +repage -fuzz 12% -transparent "$SKY" \
    -channel A -morphology Open Square:1 +channel "PNG32:$TMP/landing/sprite_$n.png"
  magick "$frame" -fill "$SKY" -draw "rectangle 560,180 719,399" -draw "rectangle 140,$((top - 18)) 1140,719" \
    "$TMP/landing/bg_$n.png"
  i=$((i + 1))
done
[ "$i" -eq 16 ] || { echo "Expected 16 landing frames, got $i" >&2; exit 1; }

# The end card split in two: its background (each row's colour from the left edge, captions kept) and the
# phone alone (its outline: x 119–960 from y 394, corner radius 78).
END="$ASSETS/end-card.png"
magick "$END" -crop 1x1920+30+0 +repage -scale 1080x1920! \( "$END" -crop 1080x385+0+0 +repage \) \
  -geometry +0+0 -composite "$TMP/landing/end-bg.png"
magick "$END" \( -size 1080x1920 xc:black -fill white -draw "roundrectangle 119,394 960,2100 78,78" \) \
  -alpha off -compose CopyOpacity -composite "$TMP/landing/phone.png"

echo "Rendering…"
"$TMP/bin/promo" "$ASSETS/Mobi.mp4" "$ASSETS/start-card.png" "$ICON" "$TMP/full.mov" "$TMP/landing"

echo "Cutting ${CUT_FROM}–${CUT_TO} s…"
mkdir -p "$(dirname "$OUT")"
"$TMP/bin/cut" "$TMP/full.mov" "$OUT" "$VIDEO_BITRATE" "$CUT_FROM" "$CUT_TO" "$SHIP_FADE_FROM" "$SHIP_FADE_TO"
echo "Done: $OUT"
