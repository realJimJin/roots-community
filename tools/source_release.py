"""Construct an offline review ZIP from the Git index. Never publish it."""
import argparse
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import subprocess
from zipfile import ZipFile, ZipInfo


# Every shipped path is an explicit choice. A directory or extension never opts in.
FILES = (
    ".gitignore",
    "LICENSE",
    "COPYING.md",
    "CONTRIBUTING.md",
    "AI_POLICY.md",
    "AGENTS.md",
    "SECURITY.md",
    "CODE_OF_CONDUCT.md",
    "README.md",
    "docs/lichess-engineering.md",
    "docs/operator.md",
    "docs/pilot.md",
    "docs/source-release.md",
    "docs/verification.md",
    "docs/triage.md",
    "roots/__init__.py",
    "roots/__main__.py",
    "roots/basemap.py",
    "roots/core.py",
    "roots/operator.py",
    "roots/samples.py",
    "roots/static/boston.svg",
    "roots/static/map.js",
    "roots/static/neighborhood.svg",
    "roots/static/roots.css",
    "roots/views.py",
    "scala/Domain.scala",
    "scala/Main.scala",
    "scala/PilotAccess.scala",
    "scala/PilotWeb.scala",
    "scala/Store.scala",
    "scala/Views.scala",
    "scala/project.scala",
    "tests/OwnerReview.test.scala",
    "tests/Phase1.test.scala",
    "tests/PilotAccess.test.scala",
    "tests/PilotWeb.test.scala",
    "tests/test_basemap.py",
    "tests/test_discovery.py",
    "tests/test_http.py",
    "tests/test_intake.py",
    "tests/test_intake_limits.py",
    "tests/test_operator.py",
    "tests/test_privacy.py",
    "tests/test_resources.py",
    "tests/test_roots.py",
    "tests/test_scala.py",
    "tests/test_source_release.py",
    "tools/browser_smoke.py",
    "tools/check.sh",
    "tools/source_release.py",
)


def git(root, *args):
    return subprocess.check_output(
        ["git", "--no-replace-objects", *args], cwd=root, stderr=subprocess.PIPE,
    )


def source_archive(root):
    """Pin the index entries by object ID so changes cannot alter the read mid-build."""
    entries = {}
    for record in git(root, "ls-files", "--stage", "-z", "--", *FILES).split(b"\0"):
        if not record:
            continue
        metadata, path = record.split(b"\t", 1)
        mode, oid, stage = metadata.decode("ascii").split()
        name = path.decode("utf-8", errors="surrogateescape")
        if name not in FILES:
            continue
        if stage != "0" or mode not in ("100644", "100755"):
            raise ValueError(f"Expected a regular, conflict-free file at {name}")
        entries[name] = (mode, oid)
    missing = sorted(set(FILES) - entries.keys())
    if missing:
        raise ValueError("Missing required tracked files: " + ", ".join(missing))
    if git(root, "diff-files", "--name-only", "-z", "--", *FILES):
        raise ValueError("Inspect unstaged changes to release files before packaging")

    buffer = BytesIO()
    with ZipFile(buffer, "w") as archive:
        for name in sorted(entries):
            mode, oid = entries[name]
            content = git(root, "cat-file", "blob", oid)
            if b"\0" in content or content.startswith(b"version https://git-lfs.github.com/spec/"):
                raise ValueError(f"Expected text source at {name}")
            content.decode("utf-8")
            # Stable time, Unix permissions and uncompressed bytes across machines.
            info = ZipInfo("ROOTs/" + name, date_time=(1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = int(mode, 8) << 16
            archive.writestr(info, content)
    return buffer.getvalue()


def save_archive(root, destination, content):
    if destination.suffix != ".zip" or destination.resolve().is_relative_to(root.resolve()):
        raise ValueError("Use a new .zip path outside the repository")
    with destination.open("xb") as output:
        output.write(content)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, nargs="?", help="new ZIP outside the repository")
    parser.add_argument("--check", action="store_true", help="validate and hash without writing")
    args = parser.parse_args()
    if args.check == bool(args.output):
        parser.error("Specify --check or an output path")
    root = Path(__file__).resolve().parents[1]
    try:
        content = source_archive(root)
        if args.output:
            save_archive(root, args.output, content)
    except subprocess.CalledProcessError:
        parser.error("Cannot read the local Git index or a required source object")
    except (ValueError, OSError) as error:
        parser.error(str(error))
    print(f"{len(FILES)} files · SHA-256 {sha256(content).hexdigest()}")


if __name__ == "__main__":
    main()
