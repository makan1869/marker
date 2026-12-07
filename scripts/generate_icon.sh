#!/usr/bin/env bash
# Regenerates the app icon from scripts/generate_icon.java:
#   composeApp/icons/Marker.icns                        macOS app bundle icon (needs macOS: sips, iconutil)
#   composeApp/src/desktopMain/resources/marker-icon.png window / Dock icon at runtime (512px)
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

java "$root/scripts/generate_icon.java" "$work/icon-1024.png"

iconset="$work/Marker.iconset"
mkdir -p "$iconset"
for size in 16 32 128 256 512; do
    sips -z "$size" "$size" "$work/icon-1024.png" --out "$iconset/icon_${size}x${size}.png" >/dev/null
    double=$((size * 2))
    sips -z "$double" "$double" "$work/icon-1024.png" --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done

mkdir -p "$root/composeApp/icons" "$root/composeApp/src/desktopMain/resources"
iconutil -c icns "$iconset" -o "$root/composeApp/icons/Marker.icns"
cp "$iconset/icon_512x512.png" "$root/composeApp/src/desktopMain/resources/marker-icon.png"
echo "Wrote composeApp/icons/Marker.icns and composeApp/src/desktopMain/resources/marker-icon.png"
