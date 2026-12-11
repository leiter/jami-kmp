#!/bin/bash
# Signs a Release Jami.app for the Mac App Store and builds the signed installer package that
# TestFlight / App Store Connect accept. Called by `./gradlew :macos-app:packageAppStore`.
#
#   package-appstore.sh <Jami.app> <out.pkg> <entitlements> <bundle id> <team id>
#                       <sign identity> <installer identity> [<provisioning profile>]
#
# - The profile is embedded as Contents/embedded.provisionprofile; TestFlight rejects a Mac build
#   without one. It must be a Mac App Store profile for <bundle id>.
# - The entitlements are the sandbox set the app always runs with (Jami.entitlements) plus the
#   application and team identifiers the profile grants; App Store validation requires them.
# - Identities are matched by codesign/productbuild as name prefixes, so "Apple Distribution" works
#   when the keychain holds one such certificate.
set -euo pipefail

APP="$1"; PKG="$2"; ENTITLEMENTS="$3"; BUNDLE_ID="$4"; TEAM_ID="$5"
SIGN_ID="$6"; INSTALLER_ID="$7"; PROFILE="${8:-}"

[ -d "$APP" ] || { echo "No app at $APP"; exit 1; }

if [ -n "$PROFILE" ]; then
    [ -f "$PROFILE" ] || { echo "Provisioning profile not found: $PROFILE"; exit 1; }
    cp "$PROFILE" "$APP/Contents/embedded.provisionprofile"
else
    echo "WARNING: no provisioning profile given (-Pmacos.profile); TestFlight will reject the upload."
fi

SIGNING_ENTITLEMENTS="$(mktemp -t jami-entitlements).plist"
cp "$ENTITLEMENTS" "$SIGNING_ENTITLEMENTS"
/usr/libexec/PlistBuddy -c "Add :com.apple.application-identifier string $TEAM_ID.$BUNDLE_ID" "$SIGNING_ENTITLEMENTS"
/usr/libexec/PlistBuddy -c "Add :com.apple.developer.team-identifier string $TEAM_ID" "$SIGNING_ENTITLEMENTS"

echo "Signing $APP as '$SIGN_ID'"
codesign --force --timestamp --options runtime \
    --sign "$SIGN_ID" --entitlements "$SIGNING_ENTITLEMENTS" "$APP"
codesign --verify --strict --verbose=2 "$APP"
rm -f "$SIGNING_ENTITLEMENTS"

echo "Building $PKG, signed as '$INSTALLER_ID'"
rm -f "$PKG"
productbuild --component "$APP" /Applications --sign "$INSTALLER_ID" "$PKG"
echo "Done: $PKG"
