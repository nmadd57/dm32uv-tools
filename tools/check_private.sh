#!/usr/bin/env bash
# Scan everything git would publish (tracked files, staged files and untracked-but-not-ignored files),
# plus commit authorship and messages, for private terms. The terms live in a local, git-ignored
# ".private-terms" file, one per line: callsigns, names, DMR IDs, e-mail addresses, host paths, ...
# Exit status: 0 clean, 1 found something, 2 no terms file.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -s .private-terms ] || { echo "no .private-terms file; list the names, IDs and addresses to keep out of the repo" >&2; exit 2; }
bad=0
files=$(git ls-files -c -o --exclude-standard)
if hits=$(printf '%s\n' "$files" | xargs -r grep -I -n -i -F -f .private-terms 2>/dev/null); then
  echo "private terms found in files:" >&2; echo "$hits" | cut -c1-200 >&2; bad=1
fi
# binary files (the fictional image) are checked too
if bin=$(printf '%s\n' "$files" | xargs -r grep -l -a -i -F -f .private-terms 2>/dev/null); then
  echo "private terms found in (binary) files:" >&2; echo "$bin" >&2; bad=1
fi
if git rev-parse --verify -q HEAD >/dev/null; then
  # messages must not contain private terms; author/committer must be GitHub no-reply addresses
  if git log --all --format='%B' | grep -i -F -f .private-terms >/dev/null; then
    echo "private terms found in commit messages" >&2; bad=1
  fi
  if git log --all --format='%ae%n%ce' | grep -v -E '@users\.noreply\.github\.com$' | grep -q .; then
    echo "commit author/committer e-mail is not a GitHub no-reply address" >&2; bad=1
  fi
fi
# mentions of the tooling that wrote the code must not be published either
if printf '%s\n' "$files" | xargs -r grep -I -l -i -E 'claude|anthropic' 2>/dev/null | grep -v '^tools/check_private.sh$'; then
  echo "found references that must not be published (see above)" >&2; bad=1
fi
[ "$bad" = 0 ] && echo "clean: $(printf '%s\n' "$files" | wc -l) files checked"
exit "$bad"
