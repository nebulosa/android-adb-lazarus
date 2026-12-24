#!/bin/sh
# Prints the commit this folder is at, for build.sh and release.sh, which say what it is for.
set -eu
cd "$(dirname "$0")"
# In a container the repo belongs to another user, which git takes for a danger unless told.
git_() { git --no-optional-locks -c safe.directory='*' "$@"; }
if commit=$(git_ rev-parse --short=7 HEAD); then
  changed=$(git_ status --porcelain --untracked-files=no)
  echo "$commit${changed:+-dirty}"
else
  echo "commit.sh: git does not say the commit (above): it is called unknown" >&2
  echo unknown
fi
