#!/bin/sh
# Builds a sample project with a real Git history.
#   samples/build.sh by-feature <empty folder>
#
# main:              1-base ........ 4-main-later
# feature/checkout:    \ 2-branch-first, 3-branch-second, then uncommitted:
#                        5-staged, 6-unstaged (OrderService.java is in both), 7-untracked
set -eu
from="$(cd "$(dirname "$0")" && pwd)/$1"
to="$2"
if [ -e "$to" ] && [ -n "$(ls -A "$to")" ]; then echo "$to is not empty" >&2; exit 1; fi
mkdir -p "$to"
cd "$to"

export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null
export GIT_AUTHOR_NAME=Sample GIT_AUTHOR_EMAIL=sample@example.invalid GIT_AUTHOR_DATE='2026-01-01T12:00:00Z'
export GIT_COMMITTER_NAME=Sample GIT_COMMITTER_EMAIL=sample@example.invalid GIT_COMMITTER_DATE='2026-01-01T12:00:00Z'

step() { if [ -d "$from/$1" ]; then cp -R "$from/$1/." .; fi; }
save() { git add -A; git commit -q -m "$1"; }

git init -q -b main
step 1-base; save "Base"
if [ -d "$from/2-branch-first" ]; then
  git checkout -q -b feature/checkout
  step 2-branch-first; save "Check and reserve orders"
  step 3-branch-second; save "Tidy up order service"
  git checkout -q main
  step 4-main-later; save "Newer work by someone else"
  git checkout -q feature/checkout
  step 5-staged; git rm -q src/main/java/shop/order/LegacyExport.java; git add -A
fi
step 6-unstaged
step 7-untracked
