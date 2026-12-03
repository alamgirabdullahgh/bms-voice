#!/usr/bin/env bash
# নতুন চ্যাটে এক কমান্ডে কাজ ধরা:  GH_TOKEN=<টোকেন> bash <(curl -s ...) অথবা ক্লোনের পর  tools/handoff/start.sh
# হালকা ক্লোন (শুধু দরকারি ফোল্ডার, ইতিহাস ছাড়া) + অসমাপ্ত কাজ (wip) + ছবি + ছোট সারাংশ।
set -euo pipefail
REPO=${REPO:-alamgirabdullahgh/bms-voice}; D=${D:-/home/claude/bms-voice}
: "${GH_TOKEN:?GH_TOKEN দরকার}"
U="https://x-access-token:${GH_TOKEN}@github.com/${REPO}.git"
if [ ! -d "$D/.git" ]; then
  git clone -q --depth 1 "$U" "$D" 2>&1 | sed 's/github_pat_[A-Za-z0-9_]*/***/g'
  git -C "$D" remote set-url origin "https://github.com/${REPO}.git"
fi
cd "$D"; git config user.name Claude; git config user.email noreply@anthropic.com
# অসমাপ্ত কাজ থাকলে তুলে নাও
if git ls-remote --exit-code --heads "$U" wip >/dev/null 2>&1; then
  git fetch -q --depth 1 "$U" wip 2>&1 | sed 's/github_pat_[A-Za-z0-9_]*/***/g'
  git diff --quiet HEAD FETCH_HEAD -- 2>/dev/null || { git checkout -q FETCH_HEAD -- . && echo "▶ অসমাপ্ত কাজ (wip) তোলা হয়েছে: $(git log -1 --format=%s FETCH_HEAD)"; }
fi
tools/handoff/handoff.sh fetch 2>/dev/null | sed 's/^/ছবি: /' || true
echo "── কাজের খাতা (সর্বশেষ) ──"; tools/handoff/log.sh --show 2>/dev/null | head -n 25 || true
echo "── অবস্থা ──"; tail -n 6 tools/treat-marking/PROGRESS.md 2>/dev/null || true
[ -f tools/handoff/STATE.md ] && { echo "── শেষ থামার জায়গা ──"; cat tools/handoff/STATE.md; }
exit 0
