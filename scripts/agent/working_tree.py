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


def exact_component(parent,name):
    # An open alone may accept case or Unicode aliases of excluded entries.
    with os.scandir(parent) as entries:
        for i,entry in enumerate(entries):
            if i>=50000:
                break
            if entry.name==name:
                return
    raise ValueError("missing or aliased component")


def paths(root, limits, *, watch=None, scope="."):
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
            if watch is not None:
                watch(fd)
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

    if scope == ".":
        visit(None, root, "", 0)
    else:
        parts = scope.split("/")
        if (not relative(scope) or not scope.isprintable() or len(parts)>MAX_DEPTH
                or any(p.startswith(".") or p in EXCLUDED for p in parts)):
            raise ValueError("unsupported scope")
        fd = os.open(root, flags)
        try:
            for parent in parts[:-1]:
                exact_component(fd,parent)
                child = os.open(parent, flags, dir_fd=fd)
                os.close(fd)
                fd = child
            exact_component(fd,parts[-1])
            try:
                visit(fd, parts[-1], scope+"/", len(parts))
            except NotADirectoryError:
                # Candidate only. The reader must verify the opened leaf before reading.
                info = os.stat(parts[-1],dir_fd=fd,follow_symlinks=False)
                if stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
                    result.append(scope)
        finally:
            os.close(fd)
    return sorted(result)


def scan(root, name, *, examples=None, reasons=None):
    pattern = None if name is None else re.compile(r"(?<![\w$])"+re.escape(name)+r"(?![\w$])")
    limits, hashes, rows = set(), {}, []
    remaining = MAX_TOTAL
    def reject(path, limit, reason):
        limits.add(limit)
        if reasons is not None:
            reasons.add(reason)
        if examples is not None and len(examples)<4 and len(path.encode())<=200:
            examples.append(dict(path=path,reason=reason))

    for path in paths(root,limits):
        if not path.endswith(".java"):
            continue
        raw = bounded_file(root,path,min(MAX_FILE,remaining))
        if raw is None:
            reject(path,"inaccessible","inaccessible")
            continue
        remaining -= len(raw)
        if remaining < 0:
            limits.add("bytes")
            break
        if len(raw)>MAX_FILE or b"\0" in raw:
            reject(path,"unsupported_file","file_bytes" if len(raw)>MAX_FILE else "binary")
            continue
        try:
            text = raw.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")
        except UnicodeDecodeError:
            reject(path,"encoding","encoding")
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
        if not (relative(path) and path.isprintable() and path.endswith(".java")
                and isinstance(digest,str) and re.fullmatch("sha256:[0-9a-f]{64}",digest)):
            return dict(status="incomplete",limits=["inventory_scope"])
        for part in path.split("/"):
            if part.startswith(".") or part in EXCLUDED:
                return dict(status="incomplete",limits=["inventory_scope"],
                            excluded="hidden" if part.startswith(".") else "generated")
    examples, reasons = [], set()
    _,current,limits = scan(root,None,examples=examples,reasons=reasons)
    if limits:
        result = dict(status="incomplete",limits=limits)
        if reasons:
            result["reasons"] = sorted(reasons)
        for example in examples:
            trial = dict(result,examples=result.get("examples",[])+[example])
            if len(encode(trial).encode())<=720:
                result = trial
        return result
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
