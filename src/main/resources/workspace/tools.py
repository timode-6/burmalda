"""Runs inside the PLAT-01 session mount. Arguments are decoded as data."""
import base64
import hashlib
import itertools
import json
import os
from pathlib import Path
import re
import sys
import tempfile

LIMIT = 8192
ROOT = Path.cwd()


def checked(relative):
    if not isinstance(relative, str) or not relative or len(relative) > 1024:
        raise ValueError("Expected a relative workspace path")
    path = Path(relative)
    if path.is_absolute() or ".." in path.parts:
        raise ValueError("Path leaves workspace")
    current = ROOT
    for part in path.parts:
        current /= part
        if current.is_symlink():
            raise ValueError("Symlinks are unsupported")
    return current


def read(path):
    if not path.is_file():
        raise ValueError("Expected a regular file")
    with path.open("rb") as stream:
        data = stream.read(LIMIT + 1)
    if len(data) > LIMIT:
        raise ValueError("File exceeds 8192 bytes")
    return data


def write(path, content, expected):
    data = content.encode()
    if len(data) > LIMIT:
        raise ValueError("File exceeds 8192 bytes")
    if expected != "new" and hashlib.sha256(read(path)).hexdigest() != expected:
        raise ValueError("File changed; read it again")
    fd, name = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
        if expected == "new":
            os.link(name, path)
        else:
            os.chmod(name, path.stat().st_mode & 0o777)
            os.replace(name, path)
    finally:
        Path(name).unlink(missing_ok=True)
    return "Saved"


def tree(path):
    rows = []
    def visit(directory, depth):
        with os.scandir(directory) as entries:
            for entry in entries:
                if len(rows) >= 128:
                    return
                rows.append("  " * depth + ascii(entry.name))
                if depth < 3 and entry.is_dir(follow_symlinks=False):
                    visit(entry.path, depth + 1)
    visit(path, 0)
    return "\n".join(rows) or "(empty directory)"


def run(op, args):
    if op in ("list_skills", "load_skill"):
        folder = checked(".agents/skills")
        if op == "load_skill":
            name = args["name"]
            if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", name):
                raise ValueError("Invalid skill name")
            return read(checked(f".agents/skills/{name}/SKILL.md")).decode()
        if not folder.exists():
            return "(no skills)"
        with os.scandir(folder) as entries:
            names = [e.name for e in itertools.islice(entries, 256)
                     if e.is_dir(follow_symlinks=False) and re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", e.name)
                     and checked(f".agents/skills/{e.name}/SKILL.md").is_file()]
        return "\n".join(sorted(names)) or "(no skills)"
    path = checked(args["path"])
    if op == "list_files":
        return tree(path)
    if op == "read_file":
        data = read(path)
        return json.dumps({"sha256": hashlib.sha256(data).hexdigest(), "text": data.decode()}, ensure_ascii=False)
    if op == "edit_file":
        return write(path, args["text"], args["expected"])
    if op == "instructions":
        scope = path if path.is_dir() else path.parent
        parts = []
        for directory in [ROOT, *(ROOT.joinpath(*scope.relative_to(ROOT).parts[:i])
                                  for i in range(1, len(scope.relative_to(ROOT).parts) + 1))]:
            file = checked(str((directory / "AGENTS.md").relative_to(ROOT)))
            if file.exists():
                parts.append(str(file.relative_to(ROOT)) + "\n" + read(file).decode())
                if sum(map(len, parts)) > 16000:
                    raise ValueError("Scoped instructions exceed limit")
        return "\n\n".join(parts) or "(no scoped instructions)"
    raise ValueError("Unknown operation")


if __name__ == "__main__":
    try:
        print(run(sys.argv[1], json.loads(base64.b64decode(sys.argv[2]))))
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        sys.exit(str(error))
