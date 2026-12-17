#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

PKG_JSON="desktop-app/package.json"
TAURI_CONF="desktop-app/src-tauri/tauri.conf.json"
CARGO_TOML="desktop-app/src-tauri/Cargo.toml"
GRADLE_KTS="android-app/app/build.gradle.kts"

CURRENT_VERSION="$(python3 -c 'import json; print(json.load(open("desktop-app/package.json"))["version"])')"
IFS='.' read -r V_MAJOR V_MINOR V_PATCH <<< "$CURRENT_VERSION"

NEXT_PATCH="${V_MAJOR}.${V_MINOR}.$((V_PATCH + 1))"
NEXT_MINOR="${V_MAJOR}.$((V_MINOR + 1)).0"
NEXT_MAJOR="$((V_MAJOR + 1)).0.0"

echo "============================================================"
echo "  My Phone — Smart Release & Version Manager"
echo "============================================================"
echo "Current version : v${CURRENT_VERSION}"
echo ""

# Gather changed files & commits since prod (if prod exists)
UNCOMMITTED="$(git status --short)"
BASE_REF=""
if git show-ref --verify --quiet refs/heads/prod; then
  BASE_REF="prod"
elif git show-ref --verify --quiet refs/remotes/origin/prod; then
  BASE_REF="origin/prod"
fi

PENDING_COMMITS=""
CHANGED_FILES=""
if [[ -n "$BASE_REF" ]]; then
  PENDING_COMMITS="$(git log "${BASE_REF}..HEAD" --oneline 2>/dev/null || true)"
  CHANGED_FILES="$(git diff --name-only "${BASE_REF}..HEAD" 2>/dev/null || true)"
fi
DIRTY_FILES="$(git status --porcelain | awk '{print $2}' || true)"
ALL_CHANGED="$(printf "%s\n%s\n" "$CHANGED_FILES" "$DIRTY_FILES" | sed '/^$/d' | sort -u)"

if [[ -n "$PENDING_COMMITS" ]]; then
  echo "Commits ahead of ${BASE_REF}:"
  echo "$PENDING_COMMITS" | sed 's/^/  - /'
  echo ""
fi

if [[ -n "$UNCOMMITTED" ]]; then
  echo "Uncommitted changes:"
  echo "$UNCOMMITTED" | sed 's/^/  /'
  echo ""
fi

if [[ -z "$PENDING_COMMITS" && -z "$UNCOMMITTED" ]]; then
  echo "No new commits or uncommitted changes detected relative to ${BASE_REF:-HEAD}."
  echo ""
fi

# Heuristic suggestion
SUGGESTED_TYPE="patch"
SUGGESTED_VER="$NEXT_PATCH"
REASON="Bug fixes, small UI tweaks, or docs/CI updates"

if echo "$PENDING_COMMITS" | grep -qiE "BREAKING|major:|rewrite|v2"; then
  SUGGESTED_TYPE="major"
  SUGGESTED_VER="$NEXT_MAJOR"
  REASON="Breaking change or major architecture update detected in commits"
elif echo "$ALL_CHANGED" | grep -qE "^protocol/PROTOCOL\.md$"; then
  SUGGESTED_TYPE="major"
  SUGGESTED_VER="$NEXT_MAJOR"
  REASON="Protocol specification changed (possible breaking change)"
elif echo "$PENDING_COMMITS" | grep -qiE "feat(\(.+\))?:|add |new " || \
     echo "$ALL_CHANGED" | grep -qE "^(desktop-app/src/|desktop-app/src-tauri/src/|android-app/app/src/)"; then
  SUGGESTED_TYPE="minor"
  SUGGESTED_VER="$NEXT_MINOR"
  REASON="New feature or app source code changes detected (backwards-compatible)"
fi

echo "------------------------------------------------------------"
echo "Suggested next version : v${SUGGESTED_VER} (${SUGGESTED_TYPE})"
echo "Why                    : ${REASON}"
echo "------------------------------------------------------------"
echo "Choose release version:"
echo "  1) Approve suggested  -> v${SUGGESTED_VER} (${SUGGESTED_TYPE})"
echo "  2) Patch (bug fix)    -> v${NEXT_PATCH}"
echo "  3) Minor (feature)    -> v${NEXT_MINOR}"
echo "  4) Major (breaking)   -> v${NEXT_MAJOR}"
echo "  5) Keep current       -> v${CURRENT_VERSION}"
echo "  6) Custom version"
echo "  0) Cancel"
echo ""
read -rp "Enter choice [1]: " CHOICE
CHOICE="${CHOICE:-1}"

case "$CHOICE" in
  1) TARGET_VER="$SUGGESTED_VER" ;;
  2) TARGET_VER="$NEXT_PATCH" ;;
  3) TARGET_VER="$NEXT_MINOR" ;;
  4) TARGET_VER="$NEXT_MAJOR" ;;
  5) TARGET_VER="$CURRENT_VERSION" ;;
  6)
    read -rp "Enter custom version (e.g. 1.2.3): " TARGET_VER
    if [[ ! "$TARGET_VER" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
      echo "Invalid version format. Expected X.Y.Z"
      exit 1
    fi
    ;;
  0)
    echo "Cancelled. No files were changed."
    exit 0
    ;;
  *)
    echo "Invalid choice. Cancelled."
    exit 1
    ;;
esac

echo ""
echo "Ready to release: My Phone v${TARGET_VER}"
echo "This will:"
echo "  - Update version to ${TARGET_VER} in:"
echo "      * ${PKG_JSON}"
echo "      * ${TAURI_CONF}"
echo "      * ${CARGO_TOML}"
echo "      * ${GRADLE_KTS}"
echo "  - Commit all changes on current branch"
echo "  - Push to origin main, merge into prod, and push origin prod"
echo ""
read -rp "Confirm and proceed? [y/N]: " CONFIRM
if [[ ! "$CONFIRM" =~ ^[Yy]$ ]]; then
  echo "Aborted. No files were modified."
  exit 0
fi

python3 - "$TARGET_VER" "$PKG_JSON" "$TAURI_CONF" "$CARGO_TOML" "$GRADLE_KTS" << 'PYEOF'
import json
import re
import sys

ver, pkg_path, tauri_path, cargo_path, gradle_path = sys.argv[1:6]

# 1. desktop-app/package.json
with open(pkg_path, "r", encoding="utf-8") as f:
    pkg = json.load(f)
pkg["version"] = ver
with open(pkg_path, "w", encoding="utf-8") as f:
    json.dump(pkg, f, indent=2)
    f.write("\n")

# 2. desktop-app/src-tauri/tauri.conf.json
with open(tauri_path, "r", encoding="utf-8") as f:
    tauri = json.load(f)
tauri["version"] = ver
with open(tauri_path, "w", encoding="utf-8") as f:
    json.dump(tauri, f, indent=2)
    f.write("\n")

# 3. desktop-app/src-tauri/Cargo.toml (first version = "..." under [package])
with open(cargo_path, "r", encoding="utf-8") as f:
    cargo = f.read()
cargo_new = re.sub(r'(^version\s*=\s*")[^"]+(")', rf'\g<1>{ver}\g<2>', cargo, count=1, flags=re.MULTILINE)
with open(cargo_path, "w", encoding="utf-8") as f:
    f.write(cargo_new)

# 4. android-app/app/build.gradle.kts
with open(gradle_path, "r", encoding="utf-8") as f:
    gradle = f.read()
gradle_new = re.sub(
    r'(versionName\s*=\s*System\.getenv\("ANDROID_VERSION_NAME"\)\s*\?:\s*")[^"]+(")',
    rf'\g<1>{ver}\g<2>',
    gradle,
    count=1,
)
with open(gradle_path, "w", encoding="utf-8") as f:
    f.write(gradle_new)
PYEOF

DEFAULT_MSG="release: My Phone v${TARGET_VER}"
read -rp "Commit message [${DEFAULT_MSG}]: " COMMIT_MSG
COMMIT_MSG="${COMMIT_MSG:-$DEFAULT_MSG}"

CURRENT_BRANCH="$(git rev-parse --abbrev-ref HEAD)"
if [[ "$CURRENT_BRANCH" != "main" ]]; then
  echo "Switching to main..."
  git checkout main
fi

git add -A
if ! git diff --cached --quiet; then
  git commit -m "$COMMIT_MSG"
fi

echo "Pushing main..."
git push origin main

if git show-ref --verify --quiet refs/heads/prod; then
  git checkout prod
else
  git checkout -b prod
fi

git merge main --no-edit
echo "Pushing prod (triggers GitHub Actions release)..."
git push origin prod

git checkout main
echo ""
echo "Done! My Phone v${TARGET_VER} pushed to main and prod."
