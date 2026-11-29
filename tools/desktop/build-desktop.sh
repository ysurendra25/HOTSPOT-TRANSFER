#!/usr/bin/env bash
# Builds PocketBridge Desktop for Windows x64 and arm64 from the helper
# package (desktop mode baked in with -X main.appMode=desktop):
#
#   PocketBridge-Desktop-<v>-win-x64-setup.exe     per-user NSIS installer
#   PocketBridge-Desktop-<v>-win-arm64-setup.exe
#   PocketBridge-Desktop-<v>-win-x64.zip           portable
#   PocketBridge-Desktop-<v>-win-arm64.zip
#
# Runs on Linux, macOS or Git Bash. Needs Go, go-winres
# (go install github.com/tc-hib/go-winres@latest), makensis 3.x and python3.
# Override tools with GO, GO_WINRES, MAKENSIS, PYTHON; output with OUT.
#   bash tools/desktop/build-desktop.sh            -> build/desktop/
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
PKG="$ROOT/tools/win-control/upstream-v0.1.0/web-remote-desktop-0.1.0"
OUT="${OUT:-$ROOT/build/desktop}"
GO="${GO:-go}"
GO_WINRES="${GO_WINRES:-go-winres}"
MAKENSIS="${MAKENSIS:-makensis}"
PYTHON="${PYTHON:-$(command -v python3 || command -v python)}"

VERSION="$(sed -n 's/^[[:space:]]*versionName = "\(.*\)".*/\1/p' "$ROOT/app/build.gradle.kts" | head -n 1)"
test -n "$VERSION" || { echo "build-desktop: versionName not found in app/build.gradle.kts" >&2; exit 1; }

# One version everywhere: Android app, helper, exe resources.
grep -q "const helperVersion = \"$VERSION\"" "$PKG/main.go" ||
  { echo "build-desktop: helperVersion in main.go is not $VERSION" >&2; exit 1; }
for field in '"version": "'"$VERSION"'"' '"file_version": "'"$VERSION"'"' '"product_version": "'"$VERSION"'"' '"ProductVersion": "'"$VERSION"'"'; do
  grep -qF "$field" "$HERE/winres.json" || { echo "build-desktop: winres.json lacks $field" >&2; exit 1; }
done

WV2_DIR="$(cd "$PKG" && "$GO" list -m -f '{{.Dir}}' github.com/jchv/go-webview2)/webviewloader/sdk"
test -f "$WV2_DIR/x64/WebView2Loader.dll" || { echo "build-desktop: WebView2Loader.dll not found in $WV2_DIR (run go mod download in $PKG)" >&2; exit 1; }

mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
WORK="$(mktemp -d)"
cleanup() { rm -f "$PKG"/rsrc_windows_*.syso; rm -rf "$WORK"; }
trap cleanup EXIT

for ARCH in x64 arm64; do
  case "$ARCH" in x64) GOARCH=amd64 ;; arm64) GOARCH=arm64 ;; esac
  NAME="PocketBridge-Desktop-$VERSION-win-$ARCH"
  STAGE="$WORK/$NAME"
  mkdir -p "$STAGE"
  echo "== $NAME"

  # Icon, version info and manifest (per-monitor DPI, common controls v6).
  rm -f "$PKG"/rsrc_windows_*.syso
  "$GO_WINRES" make --in "$HERE/winres.json" --arch "$GOARCH" --out "$PKG/rsrc"
  (cd "$PKG" && CGO_ENABLED=0 GOOS=windows GOARCH="$GOARCH" "$GO" build -trimpath \
      -ldflags "-s -w -H windowsgui -X main.appMode=desktop" -o "$STAGE/PocketBridge-Desktop.exe" .)
  rm -f "$PKG"/rsrc_windows_*.syso

  # go-webview2 loads WebView2Loader.dll from beside the exe first and only
  # falls back to loading its embedded copy from memory, which some security
  # tools block; ship the DLL with both builds.
  cp "$WV2_DIR/$ARCH/WebView2Loader.dll" "$STAGE/"
  sed -e "s/@VERSION@/$VERSION/g" -e "s/@ARCH@/$ARCH/g" "$HERE/README.txt" | sed 's/$/\r/' > "$STAGE/README.txt"
  cp "$ROOT/LICENSE" "$STAGE/LICENSE.txt"
  cp "$ROOT/THIRD_PARTY_NOTICES.md" "$STAGE/THIRD_PARTY_NOTICES.md"

  "$MAKENSIS" -V2 -DARCH="$ARCH" -DVERSION="$VERSION" -DSTAGE="$STAGE" \
      -DOUTFILE="$OUT/$NAME-setup.exe" "$HERE/installer.nsi"

  rm -f "$OUT/$NAME.zip"
  "$PYTHON" - "$WORK" "$NAME" "$OUT/$NAME.zip" <<'PY'
import os, sys, zipfile
base, name, out = sys.argv[1:4]
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    root = os.path.join(base, name)
    for f in sorted(os.listdir(root)):
        info = zipfile.ZipInfo(name + '/' + f, date_time=(2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o644 << 16
        with open(os.path.join(root, f), 'rb') as src:
            z.writestr(info, src.read(), compresslevel=9)
PY
done

cd "$OUT"
ls -l PocketBridge-Desktop-"$VERSION"-win-*
sha256sum PocketBridge-Desktop-"$VERSION"-win-* 2>/dev/null || shasum -a 256 PocketBridge-Desktop-"$VERSION"-win-*
