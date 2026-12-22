#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

version=0.65.1
checksum=c1e429b0599cf1b516f369a2d9ec04eaf0e436f3c12b637df8851fa52ff694d0
if [[ "$(swiftlint version 2>/dev/null || true)" == "$version" ]]; then
    tool=swiftlint
else
    work=$(mktemp -d)
    trap 'rm -rf "$work"' EXIT
    curl -fsSL --retry 3 "https://github.com/realm/SwiftLint/releases/download/$version/portable_swiftlint.zip" -o "$work/swiftlint.zip"
    echo "$checksum  $work/swiftlint.zip" | shasum -a 256 -c -
    unzip -q "$work/swiftlint.zip" swiftlint -d "$work"
    tool="$work/swiftlint"
fi

"$tool" lint --strict --config .swiftlint.yml
