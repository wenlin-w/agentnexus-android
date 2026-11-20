#!/bin/sh
# Publishes a tag of this repository to GitHub. Development happens in a
# private repository; its CI runs this when a tag is pushed.
#
#   scripts/github.sh source TAG        a release (vX.Y.Z): its source goes to
#                                       GitHub's main and is tagged TAG there;
#                                       GitHub Actions builds and publishes it
#   scripts/github.sh rc TAG [FILE…]    a release candidate (vX.Y.Z-rcN): the
#                                       source stays private. TAG points to a
#                                       commit of the branch "rc" that holds
#                                       RC.md (the notes), LICENSE, .github/ and
#                                       FILEs (e.g. an unsigned APK, which
#                                       GitHub Actions signs and publishes)
#   scripts/github.sh release TAG FILE… publishes FILEs as the pre-release TAG
#                                       (after "rc"; nothing to sign)
#
# Environment:
#   GH_REPO   owner/name on GitHub, e.g. wenlin-w/agentnexus
#   GH_TOKEN  token with contents:write on it
#   SQUASH=1  "source": the release's tree becomes one commit on top of GitHub's
#             main; without it the history up to TAG is pushed as it is (the
#             commits keep their ids, which a submodule pointer needs)
set -eu
: "${GH_REPO:?}" "${GH_TOKEN:?}"
cmd="${1:?usage: scripts/github.sh source|rc|release TAG [FILE…]}"
TAG="${2:?tag}"
shift 2
GH_TOKEN=$(printf %s "$GH_TOKEN" | tr -d ' \t\r\n')
API="https://api.github.com/repos/$GH_REPO"
URL="${GH_GIT_URL:-https://github.com/$GH_REPO.git}" # GH_GIT_URL: tests only
# the token goes in a header, never in a URL that could end up in a log
auth="Authorization: Basic $(printf 'x-access-token:%s' "$GH_TOKEN" | base64 | tr -d '\n')"
gh_git() { git -c http.extraHeader="$auth" "$@"; }
api() { curl -fsS -H "Authorization: Bearer $GH_TOKEN" -H 'Accept: application/vnd.github+json' "$@"; }
json() { python3 -I -c "import json,sys; d=json.load(sys.stdin); print($1)"; }

git rev-parse -q --verify "refs/tags/$TAG" >/dev/null || { echo "no tag $TAG" >&2; exit 1; }

# notes: the commits since the previous release (a release candidate: since
# the previous tag of any kind)
notes() {
  case "$TAG" in
    *-*) prev=$(git describe --tags --abbrev=0 --match 'v[0-9]*' "$TAG^" 2>/dev/null || true) ;;
    *) prev=$(git describe --tags --abbrev=0 --match 'v[0-9]*' --exclude '*-*' "$TAG^" 2>/dev/null || true) ;;
  esac
  n=$(git log --no-merges --format='- %s' "${prev:+$prev..}$TAG")
  printf '%s\n' "${n:--}"
}

# commits on GitHub are made as the token's owner, with GitHub's no-reply address
as_owner() {
  u=$(api https://api.github.com/user)
  GIT_AUTHOR_NAME=$(printf %s "$u" | json 'd["login"]')
  GIT_AUTHOR_EMAIL="$(printf %s "$u" | json 'd["id"]')+$GIT_AUTHOR_NAME@users.noreply.github.com"
  GIT_COMMITTER_NAME=$GIT_AUTHOR_NAME GIT_COMMITTER_EMAIL=$GIT_AUTHOR_EMAIL
  export GIT_AUTHOR_NAME GIT_AUTHOR_EMAIL GIT_COMMITTER_NAME GIT_COMMITTER_EMAIL
}

# gh_head BRANCH: the commit of GitHub's BRANCH, fetched ("" if there is none yet)
gh_head() {
  if gh_git ls-remote --exit-code "$URL" "refs/heads/$1" >/dev/null 2>&1; then
    gh_git fetch -q "$URL" "refs/heads/$1" && git rev-parse FETCH_HEAD
  fi
}

remote_tag() { gh_git ls-remote "$URL" "refs/tags/$TAG" | cut -f1; }

# every submodule must point at a commit GitHub has, or a clone from there breaks
check_submodules() {
  git ls-tree -r "$TAG" | awk '$2 == "commit" {print $3, $4}' | while read -r sha path; do
    url=$(git config -f .gitmodules "submodule.$path.url" 2>/dev/null || true)
    case "$url" in
      ../*) repo="${GH_REPO%/*}/$(basename "$url" .git)" ;;
      *) echo "submodule $path: only relative URLs (../name.git) are checked" >&2; continue ;;
    esac
    api -o /dev/null "https://api.github.com/repos/$repo/commits/$sha" 2>/dev/null ||
      { echo "submodule $path points at $sha, which github.com/$repo doesn't have: release that first" >&2; exit 1; }
  done
}

case "$cmd" in
source)
  case "$TAG" in *-*) echo "$TAG is a release candidate: use rc" >&2; exit 1 ;; esac
  [ -z "$(remote_tag)" ] || { echo "GitHub already has $TAG" >&2; exit 1; }
  check_submodules
  if [ "${SQUASH:-}" = 1 ]; then
    as_owner
    parent=$(gh_head main)
    commit=$(notes | { printf '%s\n\n' "$TAG"; cat; } | git commit-tree "$TAG^{tree}" ${parent:+-p "$parent"})
  else
    commit=$(git rev-parse "$TAG^{commit}")
  fi
  gh_git push -q "$URL" "$commit:refs/heads/main" "$commit:refs/tags/$TAG"
  echo "pushed $TAG ($commit) to github.com/$GH_REPO; GitHub Actions publishes the release"
  ;;
rc)
  case "$TAG" in *-*) ;; *) echo "$TAG is not a release candidate: use source" >&2; exit 1 ;; esac
  [ -z "$(remote_tag)" ] || { echo "GitHub already has $TAG" >&2; exit 1; }
  as_owner
  idx=$(mktemp) && trap 'rm -f "$idx"' EXIT
  export GIT_INDEX_FILE="$idx"
  git read-tree --empty
  for p in LICENSE .github; do
    git ls-tree -r "$TAG" -- "$p" | git update-index --index-info
  done
  { printf '# %s\n\n这是预发布版本（release candidate），这里只有发布用的文件；源码随正式版公开。\n\nA release candidate: this branch holds only what is published; the source comes with the release.\n\n' "$TAG"; notes; } |
    git hash-object -w --stdin | xargs -I{} git update-index --add --cacheinfo 100644,{},RC.md
  for f in "$@"; do
    git update-index --add --cacheinfo "100644,$(git hash-object -w "$f"),$(basename "$f")"
  done
  parent=$(gh_head rc)
  commit=$(printf '%s\n' "$TAG" | git commit-tree "$(git write-tree)" ${parent:+-p "$parent"})
  unset GIT_INDEX_FILE
  gh_git push -q "$URL" "$commit:refs/heads/rc" "$commit:refs/tags/$TAG"
  echo "pushed release candidate $TAG ($commit) to the rc branch of github.com/$GH_REPO"
  ;;
release)
  [ "$#" -gt 0 ] || { echo "no files to publish" >&2; exit 1; }
  body=$(notes | python3 -I -c 'import json,sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[1], "body": sys.stdin.read(), "draft": True, "prerelease": True, "make_latest": "false"}))' "$TAG")
  id=$(api -X POST -d "$body" "$API/releases" | json 'd["id"]')
  # a draft until every file is there: nobody sees a half-published release
  for f in "$@"; do
    echo "upload $(basename "$f")"
    api -X POST -H 'Content-Type: application/octet-stream' --data-binary "@$f" \
      "https://uploads.github.com/repos/$GH_REPO/releases/$id/assets?name=$(basename "$f")" >/dev/null
  done
  api -X PATCH -d '{"draft": false}' "$API/releases/$id" >/dev/null
  echo "published pre-release $TAG on github.com/$GH_REPO"
  ;;
*)
  echo "unknown command $cmd" >&2; exit 1 ;;
esac
