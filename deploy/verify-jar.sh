#!/bin/sh
set -eu

artifact=${1:-backend/target/zpdf-core.jar}
release_manifest=${2:-}
checkout=$(CDPATH= cd "$(dirname "$0")/.." && pwd)
entries=$(mktemp)
manifest_tmp=
trap 'rm -f "$entries"; if [ -n "$manifest_tmp" ]; then rm -f "$manifest_tmp"; fi' EXIT
jar tf "$artifact" > "$entries"

classes=BOOT-INF/classes
vendor=$classes/static/vendor/pdfjs/6.5.438
for entry in \
    "BOOT-INF/lib/postgresql-42.7.15.jar" \
    "BOOT-INF/lib/kernel-9.8.1.jar" \
    "BOOT-INF/lib/forms-9.8.1.jar" \
    "$classes/static/index.html" \
    "$vendor/LICENSE" \
    "$vendor/build/pdf.mjs" \
    "$vendor/build/pdf.worker.mjs" \
    "$vendor/build/pdf.renderer.mjs"
do
    if ! grep -Fxq "$entry" "$entries"; then
        echo "Missing JAR entry: $entry" >&2
        exit 1
    fi
done

for group in web/cmaps web/iccs web/standard_fonts web/wasm
do
    if ! awk -v prefix="$vendor/$group/" 'index($0, prefix) == 1 && $0 !~ /\/$/ { found = 1 } END { exit !found }' "$entries"; then
        echo "Missing PDF.js resource group: $group" >&2
        exit 1
    fi
done

migration_dir=$checkout/backend/src/main/resources/db/migration
expected_migrations=$(
    for source in "$migration_dir"/V*__*.sql; do
        if [ -f "$source" ]; then printf '%s\n' "${source##*/}"; fi
    done | LC_ALL=C sort
)
packaged_migrations=$(
    sed -n 's|^BOOT-INF/classes/db/migration/\(V[0-9][0-9._]*__[^/]*\.sql\)$|\1|p' "$entries" | LC_ALL=C sort
)
if [ -z "$expected_migrations" ] || [ "$packaged_migrations" != "$expected_migrations" ]; then
    echo "The packaged Flyway migrations differ from the checkout" >&2
    exit 1
fi

if grep -Eq '(^|/)(app\.env|application-local\.(yml|yaml|properties)|application-local\.[^/]*\.example|viewer\.html|pdf\.sandbox\.mjs)$' "$entries"; then
    echo "Unexpected environment, local config, or viewer resource in the JAR" >&2
    exit 1
fi

checksum=$(sha256sum "$artifact")
if [ -n "$release_manifest" ]; then
    jar_manifest=$(unzip -p "$artifact" META-INF/MANIFEST.MF | tr -d '\r')
    built_revision=$(printf '%s\n' "$jar_manifest" | sed -n 's/^Zpdf-Git-Revision: //p')
    version=$(printf '%s\n' "$jar_manifest" | sed -n 's/^Implementation-Version: //p')
    checkout_revision=$(git -C "$checkout" rev-parse HEAD)
    if [ "$built_revision" != "$checkout_revision" ] || [ -z "$version" ]; then
        echo "The JAR version or Git revision is missing or does not match the checkout" >&2
        exit 1
    fi
    tracked_changes=$(git -C "$checkout" status --porcelain --untracked-files=no)
    manifest_tmp=$(mktemp "${release_manifest}.XXXXXX")
    {
        printf 'artifact=%s\nversion=%s\ngit_revision=%s\nsha256=%s\n' \
            "${artifact##*/}" "$version" "$built_revision" "${checksum%% *}"
        if [ -n "$tracked_changes" ]; then
            printf 'checkout_has_tracked_changes=true\n'
        else
            printf 'checkout_has_tracked_changes=false\n'
        fi
        printf '\n[flyway_migrations]\n%s\n' "$packaged_migrations"
        printf '\n[packaged_runtime_dependencies]\n'
        sed -n 's|^BOOT-INF/lib/\([^/]*\.jar\)$|\1|p' "$entries" | LC_ALL=C sort
    } > "$manifest_tmp"
    mv -f "$manifest_tmp" "$release_manifest"
    manifest_tmp=
fi
printf '%s\n' "$checksum"
