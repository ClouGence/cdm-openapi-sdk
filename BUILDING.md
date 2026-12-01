# Build and release the SDKs

## Generate the source code

Run the generator with JDK 17 or later, Bash, `curl`, and either `sha256sum` or `shasum`.

```sh
./scripts/generate.sh
```

The command validates `spec/openapi-v1.yaml` and generates all three SDKs with OpenAPI Generator 7.28.0. Each SDK's `generator.yaml` defines its generation settings. Regeneration replaces the three `generated/` directories after generation succeeds.

## Build the packages

After generation, build each SDK with its own toolchain.

| SDK | Build command | Package output |
| --- | --- | --- |
| Java (Gradle Wrapper, JDK 17+) | `(cd sdk/java && ./gradlew build)` | `sdk/java/build/libs/` |
| Python (Python 3.11+ with `build` installed) | `python3 -m build --wheel sdk/python` | `sdk/python/dist/*.whl` |
| TypeScript (Node.js 22+ and npm) | `(cd sdk/typescript && npm ci && npm pack)` | `sdk/typescript/*.tgz` |

After building the SDKs, run the following command in the Python build environment.

```sh
python3 scripts/package-sdks.py
```

This creates three release archives in `dist/release/`. Each archive contains the installable package for its language.

GitHub Actions runs generation, builds, and release packaging on pull requests, pushes to `main`, tag pushes, and manual dispatch. The successful run stores the three release archives in the `cdm-openapi-sdks` workflow artifact. [Build SDKs workflow](.github/workflows/build-sdks.yml)

## Publish a GitHub Release

When a CloudDM release changes the OpenAPI, update the contract and the SDKs. Use the same Git tag as open-cdm. [open-cdm tags](https://github.com/ClouGence/open-cdm/tags)

The package version defaults to the tag without its leading `v`. Set an explicit mapping when the SDK package version differs. For `v4.9.0`, the mapped SDK package version is `0.1.0`. Record each release's compatibility in the README. [Release version map](.github/release-versions.json) · [README](README.md#download)

Set the SDK package version in the following files.

| SDK | Package version | Generator version |
| --- | --- | --- |
| Java | `sdk/java/build.gradle` | `artifactVersion` in `sdk/java/generator.yaml` |
| Python | `sdk/python/pyproject.toml` | `packageVersion` in `sdk/python/generator.yaml` |
| TypeScript | `sdk/typescript/package.json` and `sdk/typescript/package-lock.json` | `npmVersion` in `sdk/typescript/generator.yaml` |

For an SDK package version of `4.3.0-rc.1`, use that version in Java and TypeScript and the equivalent PEP 440 version `4.3.0rc1` in Python. [Python version specifiers](https://packaging.python.org/en/latest/specifications/version-specifiers/)

Once the upstream tag exists, use JDK 17 and Python 3.11 or later to run the checks before creating the SDK tag. Replace `v4.9.0` with the release you are preparing.

```sh
python3 -m pip install packaging PyYAML
python3 scripts/check-release-tag.py v4.9.0
```

1. Commit the changes and create and push the matching SDK tag. The tag build checks that the upstream tag exists and all package and generator versions match the expected SDK version before building.
2. Open the successful **Build SDKs** run for that tag. Download and extract `cdm-openapi-sdks` from the run's **Artifacts** section.
3. Draft a GitHub Release using the existing tag. Attach the `-java.tar.gz`, `-python.tar.gz`, and `-ts.tar.gz` archives as individual assets. Mark RCs as pre-releases. Publish the release so users can download the archives from **Assets**. [GitHub Releases](https://github.com/ClouGence/cdm-openapi-sdk/releases)
