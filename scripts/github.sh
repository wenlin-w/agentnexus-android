#!/bin/sh
# Publishes a tag of this repository to GitHub. Development happens in a
# private repository; its CI runs this when a tag is pushed.
#
# Three kinds of release:
#   vX.Y.Z      stable: built on GitHub from the source
#   vX.Y.Z-rcN  release candidate: built on GitHub from the source, a
#               pre-release
#   vX.Y.Z-devN development build: built here, only the files published
#
#   scripts/github.sh source TAG        stable or rc: the source goes to
#                                       GitHub (stable: main; rc: the branch
#                                       "rc") and is tagged TAG there; GitHub
#                                       Actions builds and publishes it
#   scripts/github.sh dev TAG [FILE…]   a development build: the source stays
#                                       private. TAG points to a commit of the
#                                       branch "dev" that holds DEV.md (the
#                                       notes), LICENSE, .github/ and FILEs
#                                       (e.g. an unsigned APK, which GitHub
#                                       Actions signs and publishes)
#   scripts/github.sh release TAG FILE… publishes FILEs as the pre-release TAG
#                                       (after "dev"; nothing to sign)
#
# Environment:
#   GH_REPO   owner/name on GitHub, e.g. wenlin-w/agentnexus
#   GH_TOKEN  token with contents:write on it
#   SQUASH=1  "source": the release's tree becomes one commit on top of GitHub's
#             main; without it the history up to TAG is pushed as it is (the
#             commits keep their ids, which a submodule pointer needs)
set -eu
: "${GH_REPO:?}" "${GH_TOKEN:?}"
cmd="${1:?usage: scripts/github.sh source|dev|release TAG [FILE…]}"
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

# kind TAG: stable, rc or dev
kind() {
  case "$1" in
    *-rc[0-9]*) echo rc ;;
    *-*) echo dev ;;
    *) echo stable ;;
  esac
}

# notes: the commits since the previous release of the same kind or a more
# stable one (a dev build: since the previous tag of any kind)
notes() {
  case "$(kind "$TAG")" in
    dev) prev=$(git describe --tags --abbrev=0 --match 'v[0-9]*' "$TAG^" 2>/dev/null || true) ;;
    rc) prev=$(git describe --tags --abbrev=0 --match 'v[0-9]*' --exclude '*-dev*' "$TAG^" 2>/dev/null || true) ;;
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
  k=$(kind "$TAG")
  [ "$k" != dev ] || { echo "$TAG is a development build: use dev" >&2; exit 1; }
  branch=main
  [ "$k" = rc ] && branch=rc
  [ -z "$(remote_tag)" ] || { echo "GitHub already has $TAG" >&2; exit 1; }
  check_submodules
  if [ "${SQUASH:-}" = 1 ]; then
    as_owner
    # stable on top of main; a release candidate on top of the rc branch, or
    # of main for the first of them
    parent=$(gh_head "$branch")
    [ -n "$parent" ] || parent=$(gh_head main)
    commit=$(notes | { printf '%s\n\n' "$TAG"; cat; } | git commit-tree "$TAG^{tree}" ${parent:+-p "$parent"})
    head=$commit
  else
    commit=$(git rev-parse "$TAG^{commit}")
    head=$commit
    # the branch must only move forward (no force push): when GitHub's has
    # other history (the old files-only release candidates), the branch gets
    # a merge on top of it with TAG's tree; the tag is TAG's own commit
    old=$(gh_head "$branch")
    if [ -n "$old" ] && ! git merge-base --is-ancestor "$old" "$commit"; then
      as_owner
      head=$(printf '%s\n' "$TAG" | git commit-tree "$TAG^{tree}" -p "$old" -p "$commit")
    fi
  fi
  gh_git push -q "$URL" "$head:refs/heads/$branch" "$commit:refs/tags/$TAG"
  echo "pushed $TAG ($commit) to the $branch branch of github.com/$GH_REPO; GitHub Actions publishes the release"
  ;;
dev)
  [ "$(kind "$TAG")" = dev ] || { echo "$TAG is not a development build: use source" >&2; exit 1; }
  as_owner
  idx=$(mktemp) && trap 'rm -f "$idx"' EXIT
  export GIT_INDEX_FILE="$idx"
  git read-tree --empty
  for p in LICENSE .github; do
    git ls-tree -r "$TAG" -- "$p" | git update-index --index-info
  done
  { printf '# %s\n\n这是开发版（development build），这里只有发布用的文件；源码随候选版和稳定版公开。\n\nA development build: this branch holds only what is published; the source comes with the release candidates and releases.\n\n' "$TAG"; notes; } |
    git hash-object -w --stdin | xargs -I{} git update-index --add --cacheinfo 100644,{},DEV.md
  for f in "$@"; do
    git update-index --add --cacheinfo "100644,$(git hash-object -w "$f"),$(basename "$f")"
  done
  tree=$(git write-tree)
  unset GIT_INDEX_FILE
  # run again (after a failed "release"): GitHub has TAG already, fine if with the same files
  if [ -n "$(remote_tag)" ]; then
    gh_git fetch -q "$URL" "refs/tags/$TAG"
    [ "$(git rev-parse 'FETCH_HEAD^{tree}')" = "$tree" ] || { echo "GitHub already has $TAG, with other files" >&2; exit 1; }
    echo "github.com/$GH_REPO already has development build $TAG"
    exit 0
  fi
  parent=$(gh_head dev)
  commit=$(printf '%s\n' "$TAG" | git commit-tree "$tree" ${parent:+-p "$parent"})
  gh_git push -q "$URL" "$commit:refs/heads/dev" "$commit:refs/tags/$TAG"
  echo "pushed development build $TAG ($commit) to the dev branch of github.com/$GH_REPO"
  ;;
release)
  [ "$#" -gt 0 ] || { echo "no files to publish" >&2; exit 1; }
  # the draft a failed run left, if any: drafts are only found in the list
  id=$(api "$API/releases?per_page=100" | json "next((str(r['id']) + (' draft' if r['draft'] else ' published') for r in d if r['tag_name'] == '$TAG'), '')")
  case "$id" in
    *published) echo "$TAG is already published on github.com/$GH_REPO" >&2; exit 1 ;;
    *draft) id=${id% draft}; echo "continuing the draft release $TAG ($id)" ;;
    *)
      body=$(notes | python3 -I -c 'import json,sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[1], "body": sys.stdin.read(), "draft": True, "prerelease": True, "make_latest": "false"}))' "$TAG")
      id=$(api -X POST -d "$body" "$API/releases" | json 'd["id"]') ;;
  esac
  # asset NAME SIZE: "ok" when the release has NAME complete (SIZE bytes), else
  # the id of a broken leftover NAME, or "" when there is none
  asset() {
    api "$API/releases/$id/assets?per_page=100" | json "next(('ok' if a['state'] == 'uploaded' and a['size'] == $2 else str(a['id']) for a in d if a['name'] == '$1'), '')"
  }
  # a draft until every file is there: nobody sees a half-published release.
  # GitHub's upload server fails now and then (HTTP 500): each file is tried
  # three times, a broken leftover deleted first
  for f in "$@"; do
    name=$(basename "$f") size=$(wc -c <"$f" | tr -d ' ')
    for try in 1 2 3; do
      a=$(asset "$name" "$size")
      [ "$a" = ok ] && break
      [ -z "$a" ] || api -X DELETE "$API/releases/assets/$a" >/dev/null
      echo "upload $name"
      api -X POST -H 'Content-Type: application/octet-stream' --data-binary "@$f" \
        "https://uploads.github.com/repos/$GH_REPO/releases/$id/assets?name=$name" >/dev/null && break
      [ "$try" = 3 ] && { echo "upload $name failed" >&2; exit 1; }
      sleep $((try * 10))
    done
  done
  api -X PATCH -d '{"draft": false}' "$API/releases/$id" >/dev/null
  echo "published pre-release $TAG on github.com/$GH_REPO"
  ;;
*)
  echo "unknown command $cmd" >&2; exit 1 ;;
esac
