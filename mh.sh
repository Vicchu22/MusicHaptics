#!/data/data/com.termux/files/usr/bin/bash
# One command: newest MusicHaptics zip -> push -> wait for build -> download APK -> open installer.
Z=$(ls -t ~/storage/downloads/MusicHaptics*.zip 2>/dev/null | head -1)
[ -z "$Z" ] && { echo "No MusicHaptics zip in Downloads"; exit 1; }
echo "Using $Z"
unzip -oq "$Z" -d ~ || exit 1
cd ~/MusicHaptics || exit 1
[ -d .git ] || git init -q -b main
git config user.email >/dev/null || git config --global user.email "me@users.noreply.github.com"
git config user.name >/dev/null || git config --global user.name "me"
git config --global credential.helper store
if ! git remote get-url origin >/dev/null 2>&1; then
  read -p "Paste your new repo URL (https://github.com/you/MusicHaptics.git): " U
  git remote add origin "$U"
fi
git branch -M main
git add -A
git commit -qm "update $(date +%H:%M)" || echo "(no changes)"
git push -q -u origin main || { echo "Push failed (check repo URL / token)"; exit 1; }
REPO=$(git remote get-url origin | sed -E 's#.*github.com[:/]##; s#\.git$##')
SHA=$(git rev-parse HEAD)
echo "Building on GitHub (about 3-4 min)..."
while true; do
  sleep 10
  J=$(curl -s "https://api.github.com/repos/$REPO/actions/runs?head_sha=$SHA")
  S=$(echo "$J" | jq -r '.workflow_runs[0].status // "waiting"')
  C=$(echo "$J" | jq -r '.workflow_runs[0].conclusion // ""')
  echo "  status: $S"
  [ "$S" = completed ] && break
done
[ "$C" = success ] || { echo "BUILD FAILED ($C). Open the repo's Actions tab and send me the error."; exit 1; }
OUT=~/storage/downloads/MusicHaptics.apk
curl -sL "https://github.com/$REPO/releases/download/latest/app-debug.apk" -o "$OUT"
[ "$(stat -c %s "$OUT")" -gt 100000 ] || { echo "Download failed - is the repo public?"; exit 1; }
echo "Done - tap Install"
termux-open "$OUT"
