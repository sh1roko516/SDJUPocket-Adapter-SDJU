"""Package the committed SDJU source snapshot and its local Maven publications."""

import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import subprocess
import sys
from xml.etree import ElementTree
from zipfile import BadZipFile, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
GROUP = "com.sh1roko.sdjupocket.adapters"
REQUIRES = {
    "academic": ["json"], "card": ["epay"], "electricity": [], "epay": ["json"],
    "json": [], "map": ["json"], "notice": ["json"], "schedule": ["json"], "seats": [],
}
JSON_SOURCE = "json/src/main/kotlin/com/sh1roko/sdjupocket/core/common/BoundedJson.kt"
VERSION = r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}"


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def archive(entries):
    # Pin time, mode, platform and ordering. No dependence on local zlib versions.
    buf = BytesIO()
    with ZipFile(buf, "w") as package:
        for path, raw in sorted(entries.items()):
            info = ZipInfo(path, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            package.writestr(info, raw)
    return buf.getvalue()


def committed_files():
    def git(*args, data=None):
        return subprocess.check_output(["git", "--no-replace-objects", *args], cwd=ROOT, input=data)

    revision = git("rev-parse", "--verify", "HEAD^{commit}").decode().strip()
    required = {"gradle.properties", "LICENSE", JSON_SOURCE}
    required.update(f"{m}/contract.sha256" for m in REQUIRES if m not in ("json", "epay"))
    names = {}
    for record in git("ls-tree", "-rz", revision).split(b"\0"):
        if not record:
            continue
        meta, path = record.decode().split("\t", 1)
        if path not in required:
            module = path.split("/", 1)[0]
            if module not in REQUIRES or not path.startswith(module + "/src/"):
                continue
            if module == "json" and path.startswith("json/src/test/"):
                continue
            if module == "json" or not re.fullmatch(
                r"\w+/src/(main|test)/kotlin/(?:[A-Za-z0-9_]+/)+[A-Za-z0-9_]+\.kt", path
            ):
                raise ValueError(f"Review new adapter input {path}")
        mode, kind, oid = meta.split()
        if (mode, kind) != ("100644", "blob"):
            raise ValueError(f"Expected regular file {path}")
        names[path] = oid
    if not required <= names.keys():
        raise ValueError(f"Missing committed inputs {sorted(required - names.keys())}")
    # Read exact blobs in one process. Working tree edits and untracked files cannot enter a release.
    blobs = BytesIO(git("cat-file", "--batch", data="".join(o + "\n" for o in names.values()).encode()))
    files = {}
    for path, oid in names.items():
        actual, kind, size = blobs.readline().decode().split()
        files[path] = blobs.read(int(size))
        if actual != oid or kind != "blob" or blobs.read(1) != b"\n":
            raise ValueError(f"Invalid Git blob {path}")
    return revision, files


def manifest(revision, files):
    def prop(key, pattern=VERSION):
        values = re.findall(rf"^{key}=(.*)$", files["gradle.properties"].decode(), re.M)
        if len(values) != 1 or not re.fullmatch(pattern, values[0]):
            raise ValueError(f"Invalid or missing {key} in committed gradle.properties")
        return values[0]

    modules = {}
    for module, requires in REQUIRES.items():
        for kind in (["main"] if module == "json" else ["main", "test"]):
            if not any(path.startswith(f"{module}/src/{kind}/kotlin/") for path in files):
                raise ValueError(f"Missing {module} {kind} sources")
        modules[module] = {"version": prop(module + "Version"), "requires": requires}
    return {
        "schema": 1, "school": "sdju", "version": prop("adapterBundleVersion"), "revision": revision,
        "sdkRevision": prop("sdkRevision", r"[0-9a-f]{40}"), "adapterApi": prop("adapterApiVersion"),
        "modules": modules, "sha256": {path: digest(raw) for path, raw in files.items()},
    }


def source_archive(meta, files):
    encoded = (json.dumps(meta, indent=2, sort_keys=True) + "\n").encode()
    return archive({**files, "manifest.json": encoded})


def check_publication(name, modules, sources, parts):
    module = "sdju-" + name
    version = modules[name]["version"]
    metadata = json.loads(parts[".module"])
    pom = ElementTree.fromstring(parts[".pom"])
    for key, xml_key, expected in (("group", "groupId", GROUP), ("module", "artifactId", module),
                                   ("version", "version", version)):
        if metadata["component"][key] != expected or pom.findtext("{*}" + xml_key) != expected:
            raise ValueError(f"Unexpected {key} for {module}")

    # A public constructor exposes epay in sdju-card. Other internal dependencies
    # are implementation details. A correct compile graph cannot repair a broken runtime.
    deps = sorted(("sdju-" + m, modules[m]["version"]) for m in modules[name]["requires"])
    api = deps if name == "card" else []
    pom_deps = sorted((dep.findtext("{*}artifactId"), dep.findtext("{*}version"), dep.findtext("{*}scope"))
                      for dep in pom.findall("{*}dependencies/{*}dependency") if dep.findtext("{*}groupId") == GROUP)
    if pom_deps != [(m, v, "compile" if (m, v) in api else "runtime") for m, v in deps]:
        raise ValueError(f"Unexpected local dependencies for {module} in POM")

    variants = {item["name"]: item for item in metadata["variants"]}
    required = {"apiElements": api, "runtimeElements": deps, "sourcesElements": []}
    if variants.keys() != required.keys() or len(variants) != len(metadata["variants"]):
        raise ValueError(f"Unexpected variants for {module}")
    for key, expected in required.items():
        variant = variants[key]
        actual = sorted((d["module"], d["version"]["requires"]) for d in variant.get("dependencies", [])
                        if d["group"] == GROUP)
        if actual != expected:
            raise ValueError(f"Unexpected local dependencies for {module} in {key}")
        suffix = "-sources.jar" if key == "sourcesElements" else ".jar"
        jar = f"{module}-{version}{suffix}"
        artifacts = variant["files"]
        if (len(artifacts) != 1 or artifacts[0]["name"] != jar or artifacts[0]["url"] != jar
                or artifacts[0]["sha256"] != digest(parts[suffix])):
            raise ValueError(f"Stale JAR or metadata for {module} in {key}")

    prefix = name + "/src/main/kotlin/"
    expected = {p[len(prefix):]: data for p, data in sources.items() if p.startswith(prefix)}
    with ZipFile(BytesIO(parts["-sources.jar"])) as jar:
        # A Windows build can include checkout line endings in its sources JAR.
        contents = {p: jar.read(p).replace(b"\r\n", b"\n") for p in jar.namelist() if p.endswith(".kt")}
        if contents != expected:
            raise ValueError(f"Published sources differ from HEAD for {module}")


def maven_archive(repo, meta, files):
    entries = {}
    for name, module in meta["modules"].items():
        version = module["version"]
        base = f"{GROUP.replace('.', '/')}/sdju-{name}/{version}/sdju-{name}-{version}"
        parts = {}
        for suffix in (".jar", "-sources.jar", ".pom", ".module"):
            path = repo / (base + suffix)
            if path.resolve() != path or not path.is_file():
                raise ValueError(f"Missing or linked publication {path}")
            parts[suffix] = entries[base + suffix] = path.read_bytes()
        check_publication(name, meta["modules"], files, parts)
    return archive(entries)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expect-version", help="Require this exact bundle version")
    parser.add_argument("--verify-sources", type=Path, help="Reproduce a source ZIP from HEAD without Gradle")
    args = parser.parse_args()
    revision, files = committed_files()
    meta = manifest(revision, files)
    if args.expect_version is not None and args.expect_version != meta["version"]:
        parser.error("Requested version differs from adapterBundleVersion")
    source = source_archive(meta, files)
    if args.verify_sources:
        if args.verify_sources.read_bytes() != source:
            raise ValueError("Source bundle differs from committed inputs")
        print(f"Verified {revision}  {digest(source)}")
        return

    packages = {
        "sdju-maven.zip": maven_archive(ROOT / "build/repository", meta, files),
        "sdju-sources.zip": source,
    }
    out = ROOT / "build/release"
    out.mkdir(parents=True, exist_ok=True)
    checksums = "".join(f"{digest(data)}  {path}\n" for path, data in packages.items())
    for path, data in packages.items():
        (out / path).write_bytes(data)
    (out / "SHA256SUMS").write_bytes(checksums.encode())
    print(f"SDJU {meta['version']}  {revision}\n{checksums}", end="")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, KeyError, TypeError, BadZipFile, ElementTree.ParseError, subprocess.CalledProcessError) as error:
        sys.exit(f"Release packaging failed: {error}")
