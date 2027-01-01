#!/usr/bin/env bash
# Runs the unit tests of the app that fit the change: those of the same package, those that name something the changed
# files declare, and changed tests. In doubt it runs all of them. GitHub runs every test before the merge.
#
#   bash scripts/test-changed.sh            compared with origin/main, uncommitted files included
#   bash scripts/test-changed.sh --list     only say what would run
set -euo pipefail
cd "$(dirname "$0")/.."
main=app/src/main/java/de/fgna/pocketdev
tests=app/src/test/java/de/fgna/pocketdev

list=
if [ "${1:-}" = --list ]; then list=1; fi

run() {
    echo "$1"; shift
    if [ -n "$list" ]; then exit 0; fi
    exec ./gradlew testDebugUnitTest "$@"
}
everything() { run "All unit tests: $1"; }

# Nightshift keeps the base branch in a ref of its own.
base=
for ref in refs/nightshift/base refs/remotes/origin/main; do
    if base=$(git merge-base HEAD "$ref" 2>/dev/null); then break; fi
done
[ -n "$base" ] || everything "origin/main is unknown."
files=$(git -c core.quotePath=false diff --name-only --no-renames "$base"
        git -c core.quotePath=false ls-files --others --exclude-standard)
[ -n "$files" ] || everything "nothing differs from the base branch."

declared='s/^(@[A-Za-z]+(\([^)]*\))? +)*((internal|public|data|sealed|abstract|open|enum|value|annotation|suspend|inline|operator|infix|fun|const) +)*(class|object|interface|fun|val|var|typealias) +(<[^>]*> *)?([A-Za-z<>?, ]+\.)?([A-Za-z0-9_]+).*/\8/p'
chosen=
app=
while IFS= read -r file; do
    found=
    case $file in
        *.md|docs/*|fastlane/*|LICENSE|.github/*|emulator-tests/*|scripts/emulator-test.sh|scripts/documentation.py|scripts/tests/*) continue ;;
        server/nightshift/*) found=$(grep -rlE 'nightshift' "$tests" --include='*Test.kt' -i || true) ;;
        "$main"/ssh/*) everything "$file is part of the SSH connection." ;;
        "$main"/*.kt)
            folder=$(dirname "$file")
            if [ "$folder" != "$main" ]; then
                found=$(find "$tests${folder#"$main"}" -name '*Test.kt' 2>/dev/null || true)
            fi
            # Before and after the change, so that something removed or renamed counts too.
            names=$({ git show "$base:$file" 2>/dev/null || true; cat "$file" 2>/dev/null || true; } |
                sed -nE "$declared" | grep -E '.{4}' | sort -u | paste -sd '|' - || true)
            if [ -n "$names" ]; then
                found="$found
$(grep -rlwE "$names" "$tests" --include='*Test.kt' || true)"
            fi ;;
        "$tests"/*Test.kt)
            app=1
            if [ -f "$file" ]; then found=$file; else continue; fi ;;
        *) everything "$file can affect all of them." ;;
    esac
    app=1
    [ -n "${found//[[:space:]]/}" ] || everything "no test belongs to $file."
    chosen="$chosen
$found"
done <<< "$files"

if [ -z "$app" ]; then
    echo "No unit test: nothing that the app consists of has changed."
    exit 0
fi
names=$(grep . <<< "$chosen" | sed 's|.*/||; s|\.kt$||' | sort -u || true)
[ -n "$names" ] || everything "only tests were removed."
options=()
while IFS= read -r name; do options+=(--tests "*.$name"); done <<< "$names"
total=$(find "$tests" -name '*Test.kt' | wc -l)
run "$((${#options[@]} / 2)) of $((total)) test classes fit the change: $(paste -sd ' ' - <<< "$names")" "${options[@]}"
