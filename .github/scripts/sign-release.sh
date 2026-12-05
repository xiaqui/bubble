#!/usr/bin/env bash
set -euo pipefail
umask 077

input=$1
output_dir=$2
tools="$ANDROID_HOME/build-tools/35.0.0"

badging=$("$tools/aapt" dump badging "$input")
package_line=$(grep '^package: ' <<<"$badging")
version_name=$(sed -n "s/^package: name='com\.xiaqui\.bubble' versionCode='[1-9][0-9]*' versionName='\([^']*\)'.*/\1/p" <<<"$package_line")
version_code=$(sed -n "s/^package: name='com\.xiaqui\.bubble' versionCode='\([1-9][0-9]*\)'.*/\1/p" <<<"$package_line")
[[ "$version_name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$version_code" =~ ^[1-9][0-9]*$ ]]
grep -Fxq "sdkVersion:'23'" <<<"$badging"
if "$tools/apksigner" verify --min-sdk-version 23 "$input" >/dev/null 2>&1; then
  echo "The handoff APK is already signed." >&2
  exit 1
fi
: "${KEYSTORE_BASE64:?Missing KEYSTORE_BASE64}" "${KEYSTORE_PASSWORD:?Missing KEYSTORE_PASSWORD}"
: "${KEY_ALIAS:?Missing KEY_ALIAS}" "${KEY_PASSWORD:?Missing KEY_PASSWORD}"

key_dir=$(mktemp -d "$RUNNER_TEMP/bubble-sign.XXXXXXXX")
trap 'rm -rf -- "$key_dir"' EXIT
printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$key_dir/signing.jks"
unset KEYSTORE_BASE64
certificate=$(keytool -exportcert -keystore "$key_dir/signing.jks" \
  -storepass:env KEYSTORE_PASSWORD -alias "$KEY_ALIAS" | sha256sum | cut -d' ' -f1)

mkdir -p "$output_dir"
apk_name="BubbleOverlay-v$version_name.apk"
output="$output_dir/$apk_name"
test ! -e "$output"
"$tools/zipalign" -f 4 "$input" "$key_dir/aligned.apk"
"$tools/apksigner" sign --ks "$key_dir/signing.jks" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD \
  --min-sdk-version 23 --v1-signing-enabled true --v2-signing-enabled true \
  --v4-signing-enabled false --out "$output" "$key_dir/aligned.apk"
report=$("$tools/apksigner" verify --verbose --print-certs --min-sdk-version 23 "$output")
grep -Fxq 'Number of signers: 1' <<<"$report"
grep -Fxq 'Verified using v1 scheme (JAR signing): true' <<<"$report"
grep -Fxq 'Verified using v2 scheme (APK Signature Scheme v2): true' <<<"$report"
grep -Fxq "Signer #1 certificate SHA-256 digest: $certificate" <<<"$report"
test "$("$tools/aapt" dump badging "$output")" = "$badging"
test "$(stat -c %s "$output")" -le $((128 * 1024 * 1024))
(cd "$output_dir" && sha256sum "$apk_name" > SHA256SUMS)
printf 'tag=v%s\nversion_code=%s\napk_name=%s\n' "$version_name" "$version_code" "$apk_name" >> "$GITHUB_OUTPUT"
