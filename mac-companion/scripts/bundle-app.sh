#!/bin/bash
# Builds TrackpadCompanion in release and wraps it into build/MacTrackpadCompanion.app
# with a fixed bundle identifier so the Accessibility (TCC) grant sticks across rebuilds.
set -euo pipefail
cd "$(dirname "$0")/.."
swift build -c release --product TrackpadCompanion
APP=build/MacTrackpadCompanion.app
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp .build/release/TrackpadCompanion "$APP/Contents/MacOS/MacTrackpadCompanion"
cat > "$APP/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>dev.eikichi.mactrackpad.companion</string>
  <key>CFBundleName</key><string>MacTrackpadCompanion</string>
  <key>CFBundleExecutable</key><string>MacTrackpadCompanion</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>0.1.0</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>LSUIElement</key><true/>
  <key>NSPrincipalClass</key><string>NSApplication</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>NSLocalNetworkUsageDescription</key><string>Android 端末からの接続を受け付けるために使います。</string>
  <key>NSBluetoothAlwaysUsageDescription</key><string>Android 端末と Bluetooth で直接つなぐために使います。</string>
  <key>NSBonjourServices</key><array><string>_mactrackpad._tcp</string></array>
</dict></plist>
PLIST
SIGN_IDENTITY="${SIGN_IDENTITY:-MacTrackpad Dev}"
if security find-identity -v -p codesigning 2>/dev/null | grep -q "\"$SIGN_IDENTITY\""; then
  codesign --force --sign "$SIGN_IDENTITY" --identifier dev.eikichi.mactrackpad.companion --timestamp=none "$APP"
  echo "signing: $SIGN_IDENTITY"
else
  codesign --force --sign - --identifier dev.eikichi.mactrackpad.companion "$APP"
  echo "signing: ad-hoc (run scripts/make-signing-cert.sh to keep the Accessibility grant across rebuilds)"
fi
echo "built $APP"
