#!/data/data/com.termux/files/usr/bin/bash
# Folio: unpack newest zip -> commit -> create repo (first time) -> push -> watch the GitHub build -> fetch the APK.
# Usage: bash folio-push.sh "optional commit message"
set -euo pipefail

GH_USER="twooooooh-boop"
GH_EMAIL="twooooooh@gmail.com"
REPO="folio"
DIR="$HOME/folio"
DL="$HOME/storage/downloads"
SLUG="$GH_USER/$REPO"

command -v git >/dev/null || pkg install -y git
command -v gh >/dev/null || pkg install -y gh
command -v unzip >/dev/null || pkg install -y unzip

# 1. Unpack the newest folio-vN.zip from Downloads (skipped if it was already unpacked)
VER=""
ZIP=$(ls -v "$DL"/folio-v*.zip 2>/dev/null | tail -n1 || true)
if [ -n "$ZIP" ]; then
  SIG="$(basename "$ZIP") $(stat -c %s "$ZIP")"
  if [ ! -f "$DIR/.zip-sig" ] || [ "$(cat "$DIR/.zip-sig")" != "$SIG" ]; then
    TMP=$(mktemp -d)
    trap 'rm -rf "$TMP"' EXIT
    unzip -q "$ZIP" -d "$TMP"
    [ -f "$TMP/folio/app/build.gradle.kts" ] || { echo "Unexpected zip layout"; exit 1; }
    mkdir -p "$DIR"
    rm -rf "$DIR/app/src" "$DIR/docs"
    cp -r "$TMP/folio/." "$DIR/"
    echo "$SIG" > "$DIR/.zip-sig"
    VER=$(basename "$ZIP" .zip)
  fi
fi
[ -d "$DIR/app" ] || { echo "No project in $DIR and no folio-v*.zip in $DL"; exit 1; }

# 2. Git identity and GitHub sign-in
cd "$DIR"
[ -d .git ] || git init -q -b main
git config user.name "$GH_USER"
git config user.email "$GH_EMAIL"
if ! gh auth status >/dev/null 2>&1; then
  gh auth login -h github.com -p https -w -s workflow
fi
gh auth setup-git >/dev/null 2>&1 || true

# 3. Commit
git add -A
if git rev-parse HEAD >/dev/null 2>&1 && git diff --cached --quiet; then
  echo "Nothing new to commit."
else
  git commit -q -m "${VER:-update}: ${1:-changes}"
fi

# 4. Create the private repo on the first run
if ! git remote get-url origin >/dev/null 2>&1; then
  if gh repo view "$SLUG" >/dev/null 2>&1; then
    git remote add origin "https://github.com/$SLUG.git"
  else
    gh repo create "$SLUG" --private --source=. --remote=origin
  fi
fi

# 5. Push
git push -u origin main
SHA=$(git rev-parse HEAD)

# 6. Wait for the build that this push started
echo "Waiting for the GitHub Actions build..."
RID=""
for _ in $(seq 1 40); do
  RID=$(gh run list -R "$SLUG" --commit "$SHA" --limit 1 --json databaseId -q '.[0].databaseId' 2>/dev/null || true)
  [ -n "$RID" ] && break
  sleep 3
done
[ -n "$RID" ] || { echo "No build started. Check https://github.com/$SLUG/actions"; exit 1; }

if gh run watch "$RID" -R "$SLUG" --exit-status; then
  N=$(gh run view "$RID" -R "$SLUG" --json number -q .number)
  gh release download "v$N" -R "$SLUG" -p "*.apk" -D "$DL" --clobber
  APK="$DL/Folio-v$N.apk"
  echo "Build done. APK saved: $APK"
  termux-open "$APK" 2>/dev/null || true
else
  LOG="$DL/folio-build-log.txt"
  gh run view "$RID" -R "$SLUG" --log-failed > "$LOG" 2>&1 || true
  tail -n 40 "$LOG" || true
  echo "Build failed. Full log saved: $LOG (send it to me)"
  exit 1
fi
