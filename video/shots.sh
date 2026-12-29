#!/usr/bin/env bash
# Takes the pictures of the app in a temporary checkout; the app and its tests stay as they are.
set -euo pipefail
video=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$video/.." && pwd)
tree=$(mktemp -d)/pocketdev
trap 'git -C "$repo" worktree remove --force "$tree"' EXIT
git -C "$repo" worktree add -q --detach "$tree"
[ ! -f "$repo/local.properties" ] || cp "$repo/local.properties" "$tree"
rm -rf "$video/build/shots"
mkdir -p "$video/build/shots"
cp "$video/VideoShots.kt" "$tree/app/src/test/java/de/fgna/pocketdev/overview/"
cd "$tree"
POCKETDEV_SCREENSHOTS="$video/build/shots" ./gradlew testDebugUnitTest --tests '*VideoShots*'
