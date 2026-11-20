#!/bin/sh
# Publishes files as a release of a Gitea repository (used by CI).
#
#   API=https://host/api/v1/repos/owner/name TOKEN=… TAG=v1.2.3 NAME=v1.2.3 \
#   PRE=false NOTES="- …" scripts/publish-release.sh dist/*
#
# Re-running for the same tag replaces the old release. When the repository
# has no such tag (the download repository holds no source), Gitea creates it
# on the repository's default branch.
set -eu
: "${API:?}" "${TOKEN:?}" "${TAG:?}"
NAME="${NAME:-$TAG}"
PRE="${PRE:-false}"
NOTES="${NOTES:--}"
TOKEN=$(printf %s "$TOKEN" | tr -d ' \t\r\n') # a secret pasted with a newline
id_of() { python3 -I -c 'import json,sys; print(json.load(sys.stdin)["id"])'; }

body=$(python3 -I -c 'import json,sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[2], "body": sys.argv[3], "draft": False, "prerelease": sys.argv[4] == "true"}))' \
  "$TAG" "$NAME" "$NOTES" "$PRE")
old=$(curl -fsS -H "Authorization: token $TOKEN" "$API/releases/tags/$TAG" 2>/dev/null | id_of 2>/dev/null || true)
if [ -n "$old" ]; then curl -fsS -X DELETE -H "Authorization: token $TOKEN" "$API/releases/$old"; fi
res=$(curl -sS -X POST -H "Authorization: token $TOKEN" -H 'Content-Type: application/json' -d "$body" "$API/releases")
id=$(printf %s "$res" | id_of 2>/dev/null) || { echo "${API%/api/v1/repos/*} refused to create the release: $res" >&2; exit 1; }
for f in "$@"; do
  echo "upload $(basename "$f")"
  curl -fsS -X POST -H "Authorization: token $TOKEN" -F "attachment=@$f" "$API/releases/$id/assets?name=$(basename "$f")" > /dev/null
done
echo "released $TAG → ${API%/api/v1/repos/*} (prerelease=$PRE)"
