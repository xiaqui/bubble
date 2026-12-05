#!/usr/bin/env bash
set -euo pipefail

release_dir=$1
: "${GITHUB_REPOSITORY:?}" "${SOURCE_SHA:?}" "${TAG:?}" "${APK_NAME:?}" "${VERSION_CODE:?}"
[[ "$SOURCE_SHA" =~ ^[0-9a-f]{40}$ && "$TAG" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
[[ "$APK_NAME" == "BubbleOverlay-$TAG.apk" && "$VERSION_CODE" =~ ^[1-9][0-9]*$ ]]
repo="repos/$GITHUB_REPOSITORY"

# Include unpublished drafts and fail on an API error before attempting any writes.
releases=$(gh api --paginate "$repo/releases?per_page=100")
jq -se --arg tag "$TAG" 'all(.[][]; .tag_name != $tag)' <<<"$releases" >/dev/null
refs=$(gh api "$repo/git/matching-refs/tags/$TAG")
jq -e --arg ref "refs/tags/$TAG" 'all(.[]; .ref != $ref)' <<<"$refs" >/dev/null

(cd "$release_dir" && sha256sum --check SHA256SUMS)
sha=$(cut -d' ' -f1 "$release_dir/SHA256SUMS")
notes=$(printf 'Source: %s\n\nPackage: com.xiaqui.bubble\nVersion code: %s\nAPK SHA-256: %s' \
  "$SOURCE_SHA" "$VERSION_CODE" "$sha")
gh release create "$TAG" "$release_dir/SHA256SUMS" "$release_dir/$APK_NAME" \
  --repo "$GITHUB_REPOSITORY" --target "$SOURCE_SHA" --title "Bubble Overlay $TAG" \
  --draft --notes "$notes"

# Check draft identity and bytes before making the normal Release visible to AppDate.
gh release view "$TAG" --repo "$GITHUB_REPOSITORY" \
  --json isDraft,isPrerelease,targetCommitish,assets \
  | jq -e --arg source "$SOURCE_SHA" --arg apk "$APK_NAME" \
    '.isDraft and (.isPrerelease | not) and .targetCommitish == $source and
      ([.assets[].name] | sort) == ([$apk, "SHA256SUMS"] | sort)' >/dev/null
download=$(mktemp -d "$RUNNER_TEMP/bubble-release.XXXXXXXX")
trap 'rm -rf -- "$download"' EXIT
gh release download "$TAG" --repo "$GITHUB_REPOSITORY" --dir "$download" \
  --pattern "$APK_NAME" --pattern SHA256SUMS
cmp "$release_dir/SHA256SUMS" "$download/SHA256SUMS"
(cd "$download" && sha256sum --check SHA256SUMS)
refs=$(gh api "$repo/git/matching-refs/tags/$TAG")
jq -e --arg ref "refs/tags/$TAG" --arg sha "$SOURCE_SHA" \
  'all(.[]; .ref != $ref or (.object.type == "commit" and .object.sha == $sha))' <<<"$refs" >/dev/null
gh release edit "$TAG" --repo "$GITHUB_REPOSITORY" --draft=false --prerelease=false
gh api "$repo/git/ref/tags/$TAG" \
  | jq -e --arg sha "$SOURCE_SHA" '.object.type == "commit" and .object.sha == $sha' >/dev/null
gh release view "$TAG" --repo "$GITHUB_REPOSITORY" --json isDraft,isPrerelease,assets,url \
  | jq -er --arg apk "$APK_NAME" \
    'select(.isDraft == false and .isPrerelease == false and
      ([.assets[].name] | sort) == ([$apk, "SHA256SUMS"] | sort)) | .url'
