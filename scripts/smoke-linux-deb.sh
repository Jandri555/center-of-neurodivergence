#!/usr/bin/env bash
# End-to-end Linux packaging check: install an older .deb, upgrade it,
# verify the bundled JRE/desktop launcher and preserve user data.
# Run only on a disposable Ubuntu CI runner with sudo/dpkg available.
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "$0")/.." && pwd)"
command -v dpkg-deb >/dev/null
command -v fakeroot >/dev/null
command -v sudo >/dev/null

DEB="$(find "$PROJECT_DIR/target/installer" -type f -name '*.deb' -print -quit)"
[ -n "$DEB" ] || { echo "No Linux .deb artifact was generated" >&2; exit 1; }
DEB="$(realpath "$DEB")"
PACKAGE="$(dpkg-deb -f "$DEB" Package)"
VERSION="$(dpkg-deb -f "$DEB" Version)"
CURRENT="$(printf '%s' "$VERSION" | cut -d- -f1)"
IFS='.' read -r MAJOR MINOR PATCH <<< "$CURRENT"
if ! [[ "$MAJOR" =~ ^[0-9]+$ && "$MINOR" =~ ^[0-9]+$ && "$PATCH" =~ ^[0-9]+$ ]]; then
    echo "Unexpected package version $VERSION" >&2; exit 1
fi
if (( PATCH > 0 )); then
    PREVIOUS="$MAJOR.$MINOR.$((PATCH - 1))"
elif (( MINOR > 0 )); then
    PREVIOUS="$MAJOR.$((MINOR - 1)).0"
else
    PREVIOUS="$((MAJOR > 0 ? MAJOR - 1 : 0)).0.0"
fi
[ "$PREVIOUS" != "$CURRENT" ] || { echo "Cannot derive older package version" >&2; exit 1; }

TMPDIR="$(mktemp -d)"
MARKER="$HOME/.local/share/CenterOfNeurodivergence/.ci-deb-upgrade-preserved"
cleanup() {
    # Never remove the user's data directory: uninstall must leave it intact.
    sudo dpkg --remove "$PACKAGE" >/dev/null 2>&1 || true
    rm -f "$MARKER"
    rm -rf "$TMPDIR"
}
trap cleanup EXIT

echo "Building older package $PREVIOUS to exercise a REAL upgrade to $CURRENT"
bash "$PROJECT_DIR/scripts/build-linux-deb.sh" \
    --project-dir "$PROJECT_DIR" --java-home "$JAVA_HOME" \
    --version "$PREVIOUS" --output-dir "$TMPDIR/old"

OLD_DEB="$(find "$TMPDIR/old" -type f -name '*.deb' -print -quit)"
[ -n "$OLD_DEB" ] || { echo "Missing older .deb" >&2; exit 1; }

mkdir -p "$(dirname "$MARKER")"
printf 'preserve-user-data-on-upgrade\n' > "$MARKER"

echo "Installing $PREVIOUS"
sudo apt-get install -y --no-install-recommends "$OLD_DEB"
test "$(dpkg-query -W -f='${Version}' "$PACKAGE")" = "$PREVIOUS-1"

echo "Upgrading in place to $VERSION"
sudo apt-get install -y --no-install-recommends "$DEB"
test "$(dpkg-query -W -f='${Version}' "$PACKAGE")" = "$VERSION"

# The package itself, not the developer's JDK, must provide the runtime.
PKG_FILES="$(dpkg -L "$PACKAGE")"
grep -q '^/opt/center-of-neurodivergence/lib/runtime/lib/server/libjvm.so$' <<< "$PKG_FILES"
grep -q '^/opt/center-of-neurodivergence/lib/runtime/release$' <<< "$PKG_FILES"
grep -q '^/opt/center-of-neurodivergence/lib/app/center-of-neurodivergence.jar$' <<< "$PKG_FILES"
# The maintainer hook installs this launcher at configuration time.
# It is not listed by dpkg -L because it is generated from the packaged entry.
test -s /usr/share/applications/center-of-neurodivergence.desktop
grep -q '^Exec=' /usr/share/applications/center-of-neurodivergence.desktop
grep -q '^JAVA_VERSION="21[.]' /opt/center-of-neurodivergence/lib/runtime/release
test "$(cat "$MARKER")" = 'preserve-user-data-on-upgrade'

echo "Uninstalling and verifying user data survives"
sudo dpkg --remove "$PACKAGE"
test "$(cat "$MARKER")" = 'preserve-user-data-on-upgrade'
test ! -e /usr/share/applications/center-of-neurodivergence.desktop
echo "Linux .deb clean install, upgrade, runtime, launcher, uninstall and data persistence: OK"
