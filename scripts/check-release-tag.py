import argparse
import json
import re
import subprocess
import tomllib
from pathlib import Path

from packaging.version import InvalidVersion, Version
from yaml import safe_load


ROOT = Path(__file__).resolve().parent.parent
VERSION_NUMBER = r"(?:0|[1-9][0-9]*)"
TAG_PATTERN = re.compile(
    rf"(?:tag-|v)({VERSION_NUMBER}\.{VERSION_NUMBER}\.{VERSION_NUMBER}(?:-rc\.{VERSION_NUMBER})?)"
)


def java_version() -> str:
    properties = subprocess.check_output(
        ["./gradlew", "--no-daemon", "-q", "properties"], cwd=ROOT / "sdk/java", text=True
    )
    for line in properties.splitlines():
        if line.startswith("version: "):
            return line.removeprefix("version: ").strip()
    raise SystemExit("Gradle did not report the Java SDK version.")


def normalize_python_version(version: object) -> object:
    if not isinstance(version, str):
        return version
    try:
        return str(Version(version))
    except InvalidVersion:
        return version


def check_sdk_versions(version: str) -> None:
    with (ROOT / "sdk/python/pyproject.toml").open("rb") as manifest:
        python_version = tomllib.load(manifest)["project"]["version"]
    npm_manifest = json.loads((ROOT / "sdk/typescript/package.json").read_text(encoding="utf-8"))
    npm_lock = json.loads((ROOT / "sdk/typescript/package-lock.json").read_text(encoding="utf-8"))
    versions = {
        "sdk/java/build.gradle": java_version(),
        "sdk/python/pyproject.toml": python_version,
        "sdk/typescript/package.json": npm_manifest["version"],
        "sdk/typescript/package-lock.json (version)": npm_lock["version"],
        "sdk/typescript/package-lock.json (root package version)": npm_lock["packages"][""]["version"],
    }
    for sdk, key in (("java", "artifactVersion"), ("python", "packageVersion"), ("typescript", "npmVersion")):
        path = f"sdk/{sdk}/generator.yaml"
        with (ROOT / path).open(encoding="utf-8") as config:
            versions[path] = safe_load(config)["additionalProperties"][key]

    expected_python = normalize_python_version(version)
    mismatches = []
    for source, declared in versions.items():
        actual, expected = declared, version
        if source.startswith("sdk/python/"):
            actual, expected = normalize_python_version(declared), expected_python
        if actual != expected:
            mismatches.append(f"  {source} declares {declared!r}, expected {expected!r}.")
    if mismatches:
        raise SystemExit(f"Expected SDK package version {version}.\n" + "\n".join(mismatches))


def main() -> None:
    parser = argparse.ArgumentParser(description="Check the SDK package versions for a release tag.")
    parser.add_argument("tag")
    tag = parser.parse_args().tag
    match = TAG_PATTERN.fullmatch(tag)
    if match is None:
        raise SystemExit(f"Expected an SDK tag such as tag-0.1.0, tag-0.1.0-rc.1, or v0.1.0. Got {tag!r}.")

    release_versions = json.loads((ROOT / ".github/release-versions.json").read_text(encoding="utf-8"))
    sdk_version = release_versions.get(tag, match[1])
    if not isinstance(sdk_version, str) or not sdk_version:
        raise SystemExit(f"Expected a package version string for {tag} in .github/release-versions.json.")

    check_sdk_versions(sdk_version)
    print(f"Verified SDK package version {sdk_version} for all three SDKs on tag {tag}.")


if __name__ == "__main__":
    main()
