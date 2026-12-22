import re
import subprocess
import sys

MIGRATIONS = "src/main/resources/db/migration/"
VERSIONED_SQL = re.compile(r"V([0-9]+(?:[._][0-9]+)*)__.+\.sql")


def git(*args):
    return subprocess.check_output(["git", *args], text=True, encoding="utf-8")


def migrations_at(revision):
    files = {}
    for entry in git("ls-tree", "-rz", revision, "--", MIGRATIONS).split("\0"):
        if not entry:
            continue
        metadata, path = entry.split("\t", 1)
        match = VERSIONED_SQL.fullmatch(path.rsplit("/", 1)[-1])
        if not match:
            continue
        version = [int(part) for part in re.split(r"[._]", match[1])]
        while len(version) > 1 and version[-1] == 0:
            version.pop()
        mode, _, blob = metadata.split()
        files[path] = (tuple(version), mode, blob)
    return files


def check(base, head):
    published = migrations_at(base)
    candidate = migrations_at(head)
    latest = max((record[0] for record in published.values()), default=())
    errors = []
    for path, record in published.items():
        if candidate.get(path) != record:
            errors.append(f"Published migration changed or deleted: {path}")

    versions = {}
    for path, (version, _, _) in candidate.items():
        if version in versions:
            errors.append(f"Duplicate Flyway version: {versions[version]} and {path}")
        versions[version] = path
        if path not in published and version <= latest:
            latest_version = ".".join(map(str, latest))
            errors.append(f"New migration must follow {latest_version}: {path}")
    return errors


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit("Usage: python3 scripts/check-flyway-migrations.py BASE_REF [HEAD_REF]")
    errors = check(sys.argv[1], sys.argv[2] if len(sys.argv) == 3 else "HEAD")
    if errors:
        sys.exit("\n".join(errors))
    print("Flyway migration history and version order are valid.")
