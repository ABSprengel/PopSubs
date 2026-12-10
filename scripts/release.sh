#!/usr/bin/env bash
# Build the release APK and sign it, prompting for the keystore password.
#
# Usage: bash scripts/release.sh [--no-build]
#   --no-build  sign the existing unsigned APK instead of running assembleRelease first
#
# Reads from local.properties at the repo root, or from $RELEASE_PROPERTIES if set:
#   sdk.dir            Android SDK; apksigner/zipalign come from its newest build-tools
#   signing.storeFile  keystore path, absolute or relative to the repo root
#   signing.keyAlias   key alias in that keystore
# No password is read from anywhere: apksigner asks for it on the terminal.
#
# Writes app/build/outputs/apk/release/app-release.apk, only when signing succeeded.
# Exit status: 0 signed and verified, non-zero on any failure.
set -euo pipefail

cd "$(dirname "$0")/.."

build=1
case "${1:-}" in
    "") ;;
    --no-build) build=0 ;;
    *) echo "usage: bash scripts/release.sh [--no-build]" >&2; exit 2 ;;
esac

die() { echo "release.sh: $*" >&2; exit 1; }

props=${RELEASE_PROPERTIES:-local.properties}
[[ -f $props ]] || die "$props not found (cwd $(pwd))"

prop() {
    # Last assignment wins, as in java.util.Properties; surrounding whitespace trimmed.
    sed -n -E "s/^[[:space:]]*$1[[:space:]]*[=:][[:space:]]*(.*[^[:space:]])[[:space:]]*\$/\\1/p" \
        "$props" | tail -n 1
}

sdk_dir=$(prop 'sdk\.dir')
store=$(prop 'signing\.storeFile')
alias_name=$(prop 'signing\.keyAlias')

[[ -n $sdk_dir ]] || die "sdk.dir missing from $props"
[[ -n $store ]] || die "signing.storeFile missing from $props"
[[ -n $alias_name ]] || die "signing.keyAlias missing from $props"
[[ $store == /* ]] || store="$(pwd)/$store"
[[ -f $store ]] || die "keystore not found: $store"

build_tools=$(find "$sdk_dir/build-tools" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' 2>/dev/null \
    | sort -V | tail -n 1)
[[ -n $build_tools ]] || die "no build-tools under $sdk_dir/build-tools"
apksigner="$sdk_dir/build-tools/$build_tools/apksigner"
zipalign="$sdk_dir/build-tools/$build_tools/zipalign"
[[ -x $apksigner && -x $zipalign ]] || die "apksigner/zipalign missing in build-tools $build_tools"

out_dir=app/build/outputs/apk/release
unsigned="$out_dir/app-release-unsigned.apk"
signed="$out_dir/app-release.apk"
partial="$out_dir/app-release.apk.partial"

if (( build )); then
    sh gradlew assembleRelease
fi
[[ -f $unsigned ]] || die "unsigned APK not found: $unsigned"

rm -f -- "$signed" "$partial"

# apksigner requires the input to be aligned already; AGP's packager does that.
"$zipalign" -c 4 "$unsigned" || die "$unsigned is not 4-byte aligned"

echo "Signing with $store (alias $alias_name)"
if ! "$apksigner" sign --ks "$store" --ks-key-alias "$alias_name" --out "$partial" "$unsigned"; then
    rm -f -- "$partial" "$partial.idsig"
    die "signing failed"
fi
mv -- "$partial" "$signed"
rm -f -- "$partial.idsig"   # v4 signature sidecar; only needed for adb incremental installs

"$apksigner" verify --print-certs "$signed" | grep -E 'SHA-256|DN:' || die "verification failed"
echo "Signed: $signed"
