#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export SDKROOT="$(xcrun --sdk macosx --show-sdk-path)"
version=${1:-1.0.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
out="${OUT_DIR:-$PWD/build}"
app="$out/Comfyroid.app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$out/AppIcon.iconset"
arch=${ARCH:-$(uname -m)}
case "$arch" in
    arm64|x86_64) ;;
    *) echo "Unsupported architecture: $arch" >&2; exit 2 ;;
esac
args=(-c release --triple "$arch-apple-macosx14.0")
swift build "${args[@]}"
bin="$(swift build "${args[@]}" --show-bin-path)"
cp "$bin/Comfyroid" "$app/Contents/MacOS/Comfyroid"
swift Resources/Icon.swift "$out/AppIcon.iconset"
iconutil -c icns "$out/AppIcon.iconset" -o "$app/Contents/Resources/Comfyroid.icns"
cp Resources/Info.plist "$app/Contents/Info.plist"
for key in CFBundleVersion CFBundleShortVersionString; do
    plutil -replace "$key" -string "$version" "$app/Contents/Info.plist"
done
codesign --force --options runtime --sign "${MAC_SIGN_IDENTITY:--}" "$app"
codesign --verify --strict "$app"
lipo "$app/Contents/MacOS/Comfyroid" -verify_arch "$arch"
dmg="Comfyroid-v$version-macOS-$arch.dmg"
hdiutil create -fs HFS+ -ov -volname Comfyroid -srcfolder "$app" -format UDZO "$out/$dmg"
(cd "$out" && shasum -a 256 "$dmg" > "$dmg.sha256")
