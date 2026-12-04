#!/bin/sh
set -eu

artifact=${1:-backend/target/zpdf-core.jar}
entries=$(mktemp)
trap 'rm -f "$entries"' EXIT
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

if ! grep -Eq '^BOOT-INF/classes/db/migration/V[0-9]+__.*\.sql$' "$entries"; then
    echo "Missing Flyway migrations" >&2
    exit 1
fi

if grep -Eq '(^|/)(app\.env|viewer\.html|pdf\.sandbox\.mjs)$' "$entries"; then
    echo "Unexpected environment or viewer resource in the JAR" >&2
    exit 1
fi

sha256sum "$artifact"
