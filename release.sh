#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

die() { printf 'PkGallery: %s\n' "$*" >&2; exit 1; }
[[ $# -le 1 ]] || die "Usage: ./release.sh [--dry-run|--bump-only|--build-only]"

version=$(cat VERSION)
pattern='^0\.1\.(0|[1-9][0-9]{0,2})$'
[[ $version =~ $pattern ]] || die "VERSION must be 0.1.PATCH"
patch=${BASH_REMATCH[1]}

case "${1:---build-only}" in
    --dry-run)
        printf 'PkGallery v%s (version code %s)\n' "$version" "$((1000 + patch))"
        exit 0 ;;
    --bump-only)
        [[ -z $(git status --porcelain -- VERSION) ]] || die "Commit VERSION before bumping it"
        for tag in $(git tag --list 'v0.1.*' '0.1.*'); do
            if [[ ${tag#v} =~ $pattern && ${BASH_REMATCH[1]} -gt $patch ]]; then
                patch=${BASH_REMATCH[1]}
            fi
        done
        (( patch < 999 )) || die "Patch version reached 999"
        version="0.1.$((patch + 1))"
        printf '%s\n' "$version" > VERSION
        printf 'Updated VERSION to %s\n' "$version"
        exit 0 ;;
    --build-only) ;;
    *) die "Usage: ./release.sh [--dry-run|--bump-only|--build-only]" ;;
esac

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
tools="$sdk/build-tools/35.0.0"
[[ -x $tools/apksigner && -x $tools/zipalign && -x $tools/aapt ]] || die "Set ANDROID_HOME to the SDK with Build Tools 35.0.0"
[[ -r ${PKGALLERY_KEYSTORE:-} && -r ${PKGALLERY_KEYSTORE_PASSWORD_FILE:-} ]] ||
    die "Set PKGALLERY_KEYSTORE and PKGALLERY_KEYSTORE_PASSWORD_FILE to the release key and password file"
signing=(--ks "$PKGALLERY_KEYSTORE" --ks-pass "file:$PKGALLERY_KEYSTORE_PASSWORD_FILE")
if [[ -n ${PKGALLERY_KEY_ALIAS:-} ]]; then signing+=(--ks-key-alias "$PKGALLERY_KEY_ALIAS"); fi
if [[ -n ${PKGALLERY_KEY_PASSWORD_FILE:-} ]]; then
    signing+=(--key-pass "file:$PKGALLERY_KEY_PASSWORD_FILE")
fi

./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
[[ $(cat VERSION) == "$version" ]] || die "VERSION changed during the build"
output="$PWD/build/release"
mkdir -p "$output"
temp=$(mktemp -d "$output/.sign.XXXXXX")
trap 'rm -r "$temp"' EXIT
filename="PkGallery-v$version.apk"
"$tools/zipalign" -P 16 -f 4 app/build/outputs/apk/release/app-release-unsigned.apk "$temp/aligned.apk"
"$tools/apksigner" sign "${signing[@]}" --v4-signing-enabled false --out "$temp/$filename" "$temp/aligned.apk"
"$tools/apksigner" verify "$temp/$filename"
"$tools/aapt" dump badging "$temp/$filename" |
    awk -v code="$((1000 + patch))" -v version="$version" '
        /^package:/ {
            if (index($0, "name=\047com.pixelkarma.pkgallery\047") &&
                index($0, "versionCode=\047" code "\047") &&
                index($0, "versionName=\047" version "\047")) valid = 1
        }
        END { exit !valid }
    ' || die "APK package or version differs from VERSION"
mv "$temp/$filename" "$output/$filename"
printf 'Signed %s\n' "$output/$filename"
