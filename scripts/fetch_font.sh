#!/usr/bin/env bash
# Best effort: download Google Sans (open source, OFL) into res/font. NEVER fails the build:
# if anything goes wrong the app simply uses the system font.
set +e
OUT="app/src/main/res/font/google_sans.ttf"
mkdir -p "$(dirname "$OUT")"
AUTH=()
[ -n "$GITHUB_TOKEN" ] && AUTH=(-H "Authorization: Bearer $GITHUB_TOKEN")

valid() {
  [ -s "$1" ] || return 1
  [ "$(stat -c%s "$1")" -gt 50000 ] || return 1
  case "$(head -c4 "$1" | od -An -tx1 | tr -d ' \n')" in
    00010000|74727565) return 0 ;;   # TrueType
  esac
  return 1
}

for d in googlesans googlesansflex; do
  json=$(curl -fsSL "${AUTH[@]}" "https://api.github.com/repos/google/fonts/contents/ofl/$d") || continue
  urls=$(echo "$json" | jq -r '.[] | select(.name|endswith(".ttf")) | select(.name|test("Italic")|not) | "\(.name)\t\(.download_url)"')
  pick=$(echo "$urls" | grep -F '[' | head -n1)
  [ -z "$pick" ] && pick=$(echo "$urls" | grep -i 'regular' | head -n1)
  [ -z "$pick" ] && pick=$(echo "$urls" | head -n1)
  url=$(echo "$pick" | cut -f2)
  [ -n "$url" ] || continue
  if curl -fsSL "${AUTH[@]}" -o "$OUT.tmp" "$url" && valid "$OUT.tmp"; then
    mv "$OUT.tmp" "$OUT"; echo "Google Sans installed from google/fonts ($d)"; exit 0
  fi
done

tmp=$(mktemp -d)
if curl -fsSL -o "$tmp/f.zip" "https://fonts.google.com/download?family=Google%20Sans" && unzip -q -o "$tmp/f.zip" -d "$tmp/x"; then
  f=$(find "$tmp/x" -name '*.ttf' ! -iname '*italic*' | grep -F '[' | head -n1)
  [ -z "$f" ] && f=$(find "$tmp/x" -name '*Regular*.ttf' | head -n1)
  if [ -n "$f" ] && valid "$f"; then cp "$f" "$OUT"; echo "Google Sans installed from fonts.google.com"; exit 0; fi
fi
rm -f "$OUT.tmp"
echo "Google Sans not available - using the system font"
exit 0
