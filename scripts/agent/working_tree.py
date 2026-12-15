"""Descriptor-relative working-tree scan shared by local companion tools."""
import hashlib
import os
import re
import stat

from compact import bounded_file
from lookup_service import relative, encode

EXCLUDED = frozenset({"build","target","node_modules","out"})
MAX_DEPTH = 32
MAX_ENTRIES = 50000
MAX_TOTAL = 64 * 1024 * 1024
MAX_FILE = 2 * 1024 * 1024
MAX_MATCHES = 10000


def paths(root, limits):
    """Return regular files only. Refuse an arbitrary directory prefix on overflow."""
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    result = []
    count = 0

    def visit(parent, name, prefix, depth):
        nonlocal count
        if depth > MAX_DEPTH:
            limits.add("depth")
            return
        fd = os.open(name, flags, dir_fd=parent)
        try:
            names = []
            with os.scandir(fd) as entries:
                for item in entries:
                    count += 1
                    if count > MAX_ENTRIES:
                        limits.add("entries")
                        return
                    if not item.name.startswith("."):
                        names.append(item.name)
            for child in sorted(names):
                if count > MAX_ENTRIES:
                    break
                path = prefix + child
                if not relative(path) or not path.isprintable():
                    limits.add("invalid_path")
                    continue
                try:
                    info = os.stat(child, dir_fd=fd, follow_symlinks=False)
                    if stat.S_ISDIR(info.st_mode):
                        if child not in EXCLUDED:
                            visit(fd, child, path+"/", depth+1)
                    elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
                        result.append(path)
                    else:
                        limits.add("linked_or_special")
                except OSError:
                    limits.add("inaccessible")
        finally:
            os.close(fd)

    visit(None, root, "", 0)
    return sorted(result)


def scan(root, name):
    pattern = None if name is None else re.compile(r"(?<![\w$])"+re.escape(name)+r"(?![\w$])")
    limits, hashes, rows = set(), {}, []
    remaining = MAX_TOTAL
    for path in paths(root,limits):
        if not path.endswith(".java"):
            continue
        raw = bounded_file(root,path,min(MAX_FILE,remaining))
        if raw is None:
            limits.add("inaccessible")
            continue
        remaining -= len(raw)
        if remaining < 0:
            limits.add("bytes")
            break
        if len(raw)>MAX_FILE or b"\0" in raw:
            limits.add("unsupported_file")
            continue
        try:
            text = raw.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")
        except UnicodeDecodeError:
            limits.add("encoding")
            continue
        hashes[path] = "sha256:"+hashlib.sha256(raw).hexdigest()
        if pattern is None:
            continue
        for number,line in enumerate(text.split("\n"),1):
            hit = pattern.search(line)
            if not hit:
                continue
            if len(rows) == MAX_MATCHES:
                limits.add("matches")
                return rows, hashes, sorted(limits)
            start = max(0, hit.start()-60)
            preview = line[start:start+240]
            rows.append(dict(path=path, line=number, snippet=preview.strip(),
                             snippetClipped=len(preview)<len(line)))
    return rows, hashes, sorted(limits)


def compare_tree(root, published):
    """Report differences only after two complete inventories. Never infer deletion on read failure."""
    if len(published)>MAX_ENTRIES:
        return dict(status="incomplete",limits=["inventory_entries"])
    for path,digest in published.items():
        parts = path.split("/")
        if not (relative(path) and path.isprintable() and path.endswith(".java")
                and not any(p.startswith(".") or p in EXCLUDED for p in parts)
                and isinstance(digest,str) and re.fullmatch("sha256:[0-9a-f]{64}",digest)):
            return dict(status="incomplete",limits=["inventory_scope"])
    _,current,limits = scan(root,None)
    if limits:
        return dict(status="incomplete",limits=limits)
    groups = dict(added=current.keys()-published.keys(), removed=published.keys()-current.keys(),
                  changed={p for p in current.keys() & published.keys() if current[p]!=published[p]})
    counts = {k:len(v) for k,v in groups.items()}
    if not any(counts.values()):
        return dict(status="current",files=len(current))
    result = dict(status="changed",counts=counts,omitted=sum(counts.values()),
                  added=[],removed=[],changed=[])
    # Reserve room for the failure and recovery advice even on a brief reply.
    for key,paths_changed in groups.items():
        for path in sorted(paths_changed):
            result[key].append(path)
            if len(encode(result).encode()) > 720:
                result[key].pop()
                break
            result["omitted"] -= 1
    return result
