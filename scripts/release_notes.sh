#!/usr/bin/env bash
# Works out what changed since the previous release: the lines of release-notes/{ar,en}.txt that the previous
# release did not have. Writes dist/notes.md (release page) and dist/update.json (in-app update window).
# Needs: GH_TOKEN, GITHUB_REPOSITORY, VERSION_CODE, VERSION_NAME, TAG.
set -euo pipefail

mkdir -p dist
tmp=$(mktemp -d)

# the newest published release, not counting this one (matters when a run is repeated)
prev=$(gh release list --repo "$GITHUB_REPOSITORY" --limit 50 --json tagName,publishedAt,isDraft \
  --jq "[.[] | select(.isDraft | not) | select(.tagName != \"$TAG\")] | sort_by(.publishedAt) | last | .tagName // empty")
if [ -n "$prev" ]; then
  git fetch --quiet --depth=1 origin "refs/tags/$prev"
  echo "Changes since release: $prev"
fi

for lang in ar en; do
  : > "$tmp/old"
  if [ -n "$prev" ]; then
    git show "FETCH_HEAD:release-notes/$lang.txt" 2>/dev/null | tr -d '\r' > "$tmp/old" || true
  fi
  tr -d '\r' < "release-notes/$lang.txt" | { grep -v '^[[:space:]]*$' || true; } \
    | { grep -vxF -f "$tmp/old" || true; } > "$tmp/$lang"
done
[ -s "$tmp/ar" ] || echo "تحسينات وإصلاحات." > "$tmp/ar"
[ -s "$tmp/en" ] || echo "Improvements and fixes." > "$tmp/en"

{
  echo "## الجديد في الإصدار $VERSION_NAME"
  echo
  sed 's/^/- /' "$tmp/ar"
  echo
  echo "## What's new in $VERSION_NAME"
  echo
  sed 's/^/- /' "$tmp/en"
} > dist/notes.md

jq -n --arg c "$VERSION_CODE" --arg n "$VERSION_NAME" --rawfile en "$tmp/en" --rawfile ar "$tmp/ar" \
  '{versionCode:($c|tonumber),versionName:$n,notes_en:$en,notes_ar:$ar}' > dist/update.json
rm -rf "$tmp"
