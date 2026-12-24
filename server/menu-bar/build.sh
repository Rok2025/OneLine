#!/bin/sh
set -eu

menu_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
project_dir=$(CDPATH= cd -- "$menu_dir/../.." && pwd)
output_dir="$project_dir/server/menu-bar/build"
bundle="$output_dir/OneLineServer.app"
mkdir -p "$output_dir"
staging=$(mktemp -d "$output_dir/.menu-bar.XXXXXX")
trap '/usr/bin/find "$staging" -depth -delete' EXIT
staged_bundle="$staging/OneLineServer.app"
mkdir -p "$staged_bundle/Contents/MacOS"

MACOSX_DEPLOYMENT_TARGET=13.0 swiftc -O \
    "$menu_dir/Backend.swift" "$menu_dir/MenuApp.swift" \
    -o "$staged_bundle/Contents/MacOS/OneLineServerMenu"

plist="$staged_bundle/Contents/Info.plist"
plutil -create xml1 "$plist"
plutil -insert CFBundleIdentifier -string 'cn.rok.oneline.server.menu' "$plist"
plutil -insert CFBundleDisplayName -string 'OneLineServer' "$plist"
plutil -insert CFBundleName -string 'OneLineServer' "$plist"
plutil -insert CFBundleExecutable -string 'OneLineServerMenu' "$plist"
plutil -insert CFBundlePackageType -string 'APPL' "$plist"
plutil -insert CFBundleShortVersionString -string '0.1.0' "$plist"
plutil -insert CFBundleVersion -string '1' "$plist"
plutil -insert LSUIElement -bool true "$plist"
plutil -insert LSMinimumSystemVersion -string '13.0' "$plist"
plutil -insert NSLocalNetworkUsageDescription -string '检查 Mac 上的 OneLineServer 运行状态。' "$plist"
plutil -insert OneLineWorkerDirectory -string "$project_dir/server/worker" "$plist"
codesign --force --sign - "$staged_bundle"

if [ -d "$bundle" ]; then
    mv "$bundle" "$staging/Previous.app"
fi
if ! mv "$staged_bundle" "$bundle"; then
    if [ -d "$staging/Previous.app" ]; then
        mv "$staging/Previous.app" "$bundle"
    fi
    exit 1
fi
printf '%s\n' "$bundle"
