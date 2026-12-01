import json
import tarfile
from pathlib import Path
from tempfile import TemporaryDirectory

from packaging.version import Version


ROOT = Path(__file__).resolve().parent.parent


def main() -> None:
    typescript = ROOT / "sdk/typescript"
    npm_package = json.loads((typescript / "package.json").read_text(encoding="utf-8"))
    version = npm_package["version"]
    wheel_version = str(Version(version))
    npm_name = npm_package["name"].removeprefix("@").replace("/", "-")
    packages = {
        "java": ROOT / f"sdk/java/build/libs/cdm-openapi-sdk-{version}.jar",
        "python": ROOT / f"sdk/python/dist/cdm_openapi_sdk-{wheel_version}-py3-none-any.whl",
        "ts": typescript / f"{npm_name}-{version}.tgz",
    }
    missing = [str(path.relative_to(ROOT)) for path in packages.values() if not path.is_file()]
    if missing:
        raise SystemExit("Build the following SDK packages before creating release archives.\n" + "\n".join(missing))

    output = ROOT / "dist/release"
    output.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=output) as directory:
        staging = Path(directory)
        for language, package in packages.items():
            archive_path = staging / f"cdm_openapi_sdk-{version}-{language}.tar.gz"
            with tarfile.open(archive_path, mode="w:gz", dereference=True) as archive:
                archive.add(package, arcname=package.name, recursive=False)

        for archive_path in sorted(staging.iterdir()):
            destination = archive_path.replace(output / archive_path.name)
            print(destination.relative_to(ROOT))


if __name__ == "__main__":
    main()
