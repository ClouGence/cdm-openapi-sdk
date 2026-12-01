#!/usr/bin/env bash
set -euo pipefail

repo_root=$(CDPATH= cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
generator_version=7.28.0
generator_sha256=5790e99b92fb0d3c423aebe524222fbb7b835e7088bafcc4f241f93f73845b00
artifact="openapi-generator-cli-${generator_version}.jar"
cache_dir="$repo_root/.cache/openapi-generator"
generator_jar="$cache_dir/$artifact"
spec="$repo_root/spec/openapi-v1.yaml"
languages=(java python typescript)

sha256() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum < "$1"
    else
        shasum -a 256 < "$1"
    fi | cut -d ' ' -f 1
}

mkdir -p "$cache_dir"
staging_dir=$(mktemp -d "$cache_dir/staging.XXXXXX")
lock_dir="$cache_dir/generate.lock"
if ! mkdir "$lock_dir"; then
    rm -rf -- "$staging_dir"
    printf 'Could not acquire the SDK generation lock at %s\n' "$lock_dir" >&2
    exit 1
fi
trap 'rm -rf -- "$staging_dir"; rmdir -- "$lock_dir"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if [[ ! -f "$generator_jar" || "$(sha256 "$generator_jar")" != "$generator_sha256" ]]; then
    curl --fail --silent --show-error --retry 2 --output "$staging_dir/$artifact" \
        "https://repo.maven.apache.org/maven2/org/openapitools/openapi-generator-cli/$generator_version/$artifact"
    if [[ "$(sha256 "$staging_dir/$artifact")" != "$generator_sha256" ]]; then
        printf 'SHA-256 verification failed for %s\n' "$artifact" >&2
        exit 1
    fi
    mv -- "$staging_dir/$artifact" "$generator_jar"
fi

java -jar "$generator_jar" validate --input-spec "$spec"
for language in "${languages[@]}"; do
    java -jar "$generator_jar" generate \
        --input-spec "$spec" \
        --config "$repo_root/sdk/$language/generator.yaml" \
        --output "$staging_dir/$language" \
        --git-user-id ClouGence --git-repo-id cdm-openapi-sdk \
        --global-property apiTests=false,modelTests=false
    cp -- "$repo_root/LICENSE" "$staging_dir/$language/LICENSE"
done

# Use the host Fetch types in the Node.js SDK declarations.
typescript_runtime="$staging_dir/typescript/src/runtime.ts"
sed -e "s/WindowOrWorkerGlobalScope\['fetch'\]/(url: string, init: RequestInit) => Promise<Response>/" \
    -e "s/RequestCredentials/NonNullable<RequestInit['credentials']>/g" \
    "$typescript_runtime" > "$typescript_runtime.node"
mv -- "$typescript_runtime.node" "$typescript_runtime"

for language in "${languages[@]}"; do
    output_dir="$repo_root/sdk/$language/generated"
    rm -rf -- "$output_dir"
    mv -- "$staging_dir/$language" "$output_dir"
    printf 'Generated %s SDK at %s\n' "$language" "$output_dir"
done
