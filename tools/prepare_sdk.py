"""Build the pinned contract from committed SDK inputs in a temporary project."""

import argparse
import hashlib
from io import BytesIO
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]


def property_value(path, key, pattern):
    values = re.findall(rf"^{key}=(.*)$", path.read_text(encoding="utf-8"), re.MULTILINE)
    if len(values) != 1 or not re.fullmatch(pattern, values[0]):
        raise SystemExit(f"Missing or invalid {key} in {path}")
    return values[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, default=ROOT.parent / "SDJUPocket-SDK")
    parser.add_argument("--offline", action="store_true", help="Use existing Gradle dependency caches")
    args = parser.parse_args()
    settings = ROOT / "gradle.properties"
    revision = property_value(settings, "sdkRevision", r"[0-9a-f]{40}")
    version = property_value(settings, "adapterApiVersion", r"\d+\.\d+\.\d+")
    # Read a fixed commit even if HEAD has advanced or the SDK author has uncommitted edits.
    snapshot = subprocess.check_output([
        "git", "--no-replace-objects", "-C", str(args.sdk), "archive", "--format=zip",
        revision, "--", "gradle.properties", "settings.gradle.kts", "adapter-api",
    ])
    destination = ROOT / "build" / "sdk" / revision
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    with TemporaryDirectory(prefix="sdju-api-") as temp:
        project = Path(temp)
        with ZipFile(BytesIO(snapshot)) as archive:
            archive.extractall(project)
        actual = property_value(project / "gradle.properties", "adapterApiVersion", r"\d+\.\d+\.\d+")
        if actual != version:
            raise SystemExit(f"Expected adapter-api {version}, found {actual} at {revision}")
        sdk = project / "adapter-api/src/main/kotlin/com/sh1roko/sdjupocket"
        # Several contracts share data/model. Pin just the files used by each adapter.
        models = sdk / "data/model"
        contracts = {
            "academic": sorted((sdk / "contracts/academic").glob("*.kt")),
            "card": [
                sdk / "contracts/card/CardHistory.kt", models / "CardModels.kt",
                sdk / "data/remote/card/CardDataSource.kt",
            ],
            "electricity": [
                sdk / "contracts/electricity/ElectricityService.kt",
                models / "ElecReading.kt", models / "ElectricityHistory.kt",
            ],
            "map": [sdk / "contracts/map/CampusMapService.kt", sdk / "data/map/CampusGeometry.kt"],
            "seats": [sdk / "contracts/seats/SeatService.kt", sdk / "data/remote/seat/SeatModels.kt"],
            "notice": sorted((sdk / "contracts/notice").glob("*.kt")),
            "schedule": [models / f"{name}.kt" for name in (
                "ScheduleIndex", "ScheduleModels", "SchedulePayload", "SchoolCalendar", "SchoolSchedule"
            )],
        }
        for module, files in contracts.items():
            signature = "".join(f"{hashlib.sha256(f.read_bytes()).hexdigest()}  {f.name}\n" for f in files)
            lock = ROOT / module / "contract.sha256"
            if not signature or signature != lock.read_text(encoding="utf-8"):
                raise SystemExit(f"Review {module}/contract.sha256 against the pinned SDK before building")
        command = [str(wrapper), "--no-daemon", "--no-watch-fs", "--console=plain"]
        if args.offline:
            command.append("--offline")
        subprocess.run([*command, ":adapter-api:publish"], cwd=project, check=True)
        repository = project / "adapter-api" / "build" / "repository"
        artifact = repository / "com/sh1roko/sdjupocket/adapter-api" / version
        if not (artifact / f"adapter-api-{version}.jar").is_file():
            raise SystemExit("SDK build did not produce the expected contract")
        shutil.copytree(repository, destination, dirs_exist_ok=True)
    print(f"Prepared adapter-api {version} from {revision} in {destination}")


if __name__ == "__main__":
    main()
