#!/usr/bin/env bash
set -euo pipefail

usage() {
    echo "Usage: $0 --dir <merged-assets-dir> | --apk <file.apk>" >&2
    exit 2
}

[ "$#" -eq 2 ] || usage
mode="$1"
input="$2"
[ "${mode}" = "--dir" ] || [ "${mode}" = "--apk" ] || usage

required=(
    "manifest.json"
    "background.html"
    "assets/assets.json"
    "_locales/en/messages.json"
)

if [ "${mode}" = "--dir" ]; then
    [ -d "${input}" ] || { echo "ERROR: assets directory not found: ${input}" >&2; exit 1; }
    if [ -d "${input}/extensions/ublock0" ]; then
        root="${input}/extensions/ublock0"
    elif [ -d "${input}/assets/extensions/ublock0" ]; then
        root="${input}/assets/extensions/ublock0"
    else
        echo "ERROR: extensions/ublock0 not found under ${input}" >&2
        exit 1
    fi
    for path in "${required[@]}"; do
        [ -f "${root}/${path}" ] || { echo "ERROR: missing ${root}/${path}" >&2; exit 1; }
    done
    locale_count="$(find "${root}/_locales" -mindepth 2 -maxdepth 2 -type f -name messages.json | wc -l)"
else
    [ -f "${input}" ] || { echo "ERROR: APK not found: ${input}" >&2; exit 1; }
    command -v unzip > /dev/null || { echo "ERROR: unzip is required" >&2; exit 1; }
    listing="$(unzip -l "${input}")"
    for path in "${required[@]}"; do
        entry="assets/extensions/ublock0/${path}"
        printf '%s\n' "${listing}" | awk -v entry="${entry}" '$4 == entry { found = 1 } END { exit !found }' \
            || { echo "ERROR: missing ${entry} in ${input}" >&2; exit 1; }
    done
    locale_count="$(printf '%s\n' "${listing}" | awk '
        $4 ~ /^assets\/extensions\/ublock0\/_locales\/[^/]+\/messages\.json$/ { count++ }
        END { print count + 0 }
    ')"
fi

if [ "${locale_count}" -lt 50 ]; then
    echo "ERROR: expected at least 50 uBlock Origin locale files, found ${locale_count}" >&2
    exit 1
fi

echo "uBlock Origin assets OK: manifest, background, assets.json and ${locale_count} locales"
