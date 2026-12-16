"""Explicit, private Linux embedding jobs over a trusted local ER publication."""
from contextlib import contextmanager
from dataclasses import dataclass, field
import ctypes
import select
import gzip
import hashlib
import io
import os
from pathlib import Path
import stat
import time

from caller_evidence import MAX_FILE, MAX_TOTAL, MAX_SNAPSHOT, parse, position
from compact import require
from working_tree import paths
import embedding_runtime as runtime


def digest(data):
    return hashlib.sha256(data).hexdigest()


def stamp(fd, *, grant=False, directory=False):
    info = os.fstat(fd)
    require(info.st_uid == os.getuid() and not info.st_mode & 0o022)
    if directory:
        require(stat.S_ISDIR(info.st_mode))
    else:
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1)
    if grant:
        require(stat.S_IMODE(info.st_mode) == (0o700 if directory else 0o600))
    return info.st_dev, info.st_ino, info.st_ctime_ns, info.st_mode, info.st_size


@contextmanager
def folder(path):
    require(path.anchor == "/" and ".." not in path.parts)
    flags = os.O_NOFOLLOW | os.O_DIRECTORY | os.O_RDONLY
    fd = os.open("/", flags)
    try:
        for part in path.parts[1:]:
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def read(path, maximum, *, grant=False, watch=None):
    with folder(path.parent) as parent:
        directory = stamp(parent, grant=grant, directory=True)
        fd = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
        with os.fdopen(fd, "rb") as source:
            state = stamp(fd, grant=grant)
            if watch is not None:
                watch(fd)
            require(state[-1] <= maximum)
            data = source.read(maximum + 1)
            require(len(data) == state[-1] and state == stamp(fd, grant=grant))
    return data, (directory[:2], state, digest(data))


@contextmanager
def changes():
    """Catch in-place writes even when digest and filesystem timestamp are identical."""
    libc = ctypes.CDLL(None)
    events = libc.inotify_init1(os.O_NONBLOCK | os.O_CLOEXEC)
    require(events >= 0)
    try:
        def watch(fd):
            # MODIFY, ATTRIB, CLOSE_WRITE, entry moves/creation/deletion, DELETE_SELF and MOVE_SELF.
            mask = 0x02 | 0x04 | 0x08 | 0x40 | 0x80 | 0x100 | 0x200 | 0x400 | 0x800
            require(libc.inotify_add_watch(events, f"/proc/self/fd/{fd}".encode(), mask) >= 0)

        def unchanged():
            # Any pending event, including overflow or watch removal, invalidates the run.
            require(not select.select([events], [], [], 0)[0])

        yield watch, unchanged
    finally:
        os.close(events)


def unpack(data):
    with gzip.GzipFile(fileobj=io.BytesIO(data)) as stream:
        raw = stream.read(MAX_SNAPSHOT + 1)
    require(len(raw) <= MAX_SNAPSHOT)
    return parse(raw)


@dataclass(frozen=True)
class Projection:
    owner: str
    kind: str
    revision: str
    prepare: object


def java(row, lines, start, end, generation):
    q = row["qualifiedName"]
    name = row["name"]
    require(row["generationId"] == "artifacts-1" and q.partition("#")[2].startswith(name+"("))
    owner = q.partition("#")[0].split(".")[-1]
    body = "\n".join(lines[start-1:end]).rstrip()
    require(owner and name and body.strip())
    return f"{row['sourceLocation']}:{owner}.{name}()\nclass {owner}:\n" + body


def endpoint(row, lines, start, end, generation):
    fields = row["fields"]
    owner, method = fields["handlerType"], fields["handlerMethod"]
    require(row["generationId"] == generation and not fields["inheritedFrom"])
    require(row["qualifiedName"].startswith(owner+"#"+method+"("))
    verbs, patterns = fields["httpMethods"], fields["urlPatterns"]
    for values in (verbs, patterns):
        require(isinstance(values, list) and values and all(isinstance(x,str) and x for x in values))
    return f"{' '.join(verbs)} {' '.join(patterns)} {owner}.{method}"


JAVA = Projection("java-source", "java.method", "source-v1", java)
ENDPOINT = Projection("jaxrs", "jaxrs.endpoint", "endpoint-v1", endpoint)


def registry(providers):
    index = {}
    for provider in providers:
        require(provider.kind not in index)
        index[provider.kind] = provider
    return index


@dataclass(frozen=True)
class Document:
    id: str
    name: str
    path: str
    start: int
    end: int
    source: str
    digest: str
    text: str = field(repr=False)


@dataclass(frozen=True)
class Snapshot:
    provider: Projection
    generation: str
    pin: tuple
    items: tuple
    excluded: tuple
    document_space: str
    query_space: str


@dataclass(frozen=True)
class Result:
    snapshot: Snapshot
    documents: tuple = field(repr=False)
    queries: tuple = field(repr=False)
    query_digests: tuple

    def __iter__(self):
        return iter((self.snapshot, self.documents, self.queries))

    @property
    def coverage(self):
        skipped = len(self.snapshot.excluded)
        count = len(self.documents)
        return {self.snapshot.provider.kind: dict(considered=count+skipped,
                                                  encoded=count, multiple_spans=skipped)}


def separate(root, grant):
    home = Path.home()
    require(not Path(__file__).resolve().is_relative_to(root))
    for path in (Path("/usr"),home/"models",home/".venvs",home/"llama.cpp/build/bin",
                 home/".venvs/er-coderank-3c4b608",home/"models/coderank-3c4b608",
                 home/"models/g0-488/Qwen3-Embedding-0.6B-Q8_0.gguf",
                 Path(runtime.__file__).with_name("embedding_worker.py")):
        mounted = path.resolve()
        require(not root.is_relative_to(mounted) and not mounted.is_relative_to(root))
        require(not grant.is_relative_to(mounted))


def project(provider, generation, artifacts, files):
    items, excluded, seen = [], [], set()
    budget = 64 * 1024 * 1024
    for row in artifacts:
        if row["kind"] != provider.kind:
            continue
        key = row["id"]
        path = row["sourceLocation"]
        require(path in files and key not in seen and len(seen) < 20000)
        seen.add(key)
        lines, source, ids = files[path]
        require(key in ids and key == provider.kind + ":" + row["qualifiedName"])
        require(row["producer"] == provider.owner)
        ranges = set()
        for evidence in row["evidence"]:
            require(evidence["sourcePath"] == path and evidence["producer"] == provider.owner)
            a, b = position(evidence,"lineStart"), position(evidence,"lineEnd")
            require(a <= b <= len(lines))
            ranges.add((a,b))
        require(ranges)
        start, end = min(ranges)
        text = provider.prepare(row, lines, start, end, generation)
        if len(ranges) != 1:
            excluded.append(key)
            continue
        data = text.encode()
        require(0 < len(data) <= min(262144, budget))
        budget -= len(data)
        items.append(Document(key, row["name"], path, start, end, source, digest(data), text))
    claimed = [key for _,_,ids in files.values() for key in ids if key.startswith(provider.kind+":")]
    require(len(claimed) == len(seen) and set(claimed) == seen)
    return tuple(sorted(items, key=lambda r:r.id)), tuple(sorted(excluded))


@dataclass(frozen=True, eq=False, repr=False)
class Job:
    scope = "indexed-java"
    root: Path
    grant: Path
    encoder: str
    kind: str
    cancelled: object = field(default=lambda:False, kw_only=True)
    seconds: float = field(default=7200, kw_only=True)

    def __post_init__(self):
        require(0 < self.seconds <= 7200)
        object.__setattr__(self, "deadline", time.monotonic() + self.seconds)
        object.__setattr__(self, "root", Path(self.root))
        object.__setattr__(self, "grant", Path(self.grant))
        require(self.root.is_absolute() and self.grant.is_absolute())
        require(not self.grant.is_relative_to(self.root) and not self.root.is_relative_to(self.grant.parent))
        separate(self.root, self.grant)
        object.__setattr__(self, "provider", registry((JAVA, ENDPOINT))[self.kind])
        object.__setattr__(self, "document_space", runtime.space(self.encoder,"document"))
        object.__setattr__(self, "query_space", runtime.space(self.encoder,"query"))
        raw, authorization = read(self.grant,4096,grant=True)
        object.__setattr__(self, "authorization", authorization)
        policy = parse(raw)
        object.__setattr__(self, "expires", policy["expires"])
        require(type(self.expires) is int and policy == dict(project=str(self.root),scope=type(self).scope,
                kind=self.kind,encoder=self.encoder,expires=self.expires))
        with folder(self.root) as fd:
            object.__setattr__(self, "identity", stamp(fd,directory=True)[:2])
        self.check()

    def check(self):
        if self.cancelled():
            raise InterruptedError()
        if time.monotonic() >= self.deadline:
            raise TimeoutError()
        require(read(self.grant,4096,grant=True)[1] == self.authorization)
        with folder(self.root) as fd:
            require(stamp(fd,directory=True)[:2] == self.identity)
        require(time.time() < self.expires)

    def snapshot(self, watch=None):
        self.check()
        pins = []
        def published(name, bound, compressed=False):
            require(type(bound) is int and 0 < bound <= MAX_SNAPSHOT)
            raw, pin = read(self.root/".effective-retrieval"/name, bound, watch=watch)
            pins.append(pin)
            if compressed:
                require(len(raw) == bound)
                return unpack(raw)
            return parse(raw)

        info = published("index-publication.json",16384)
        gen = info["targetGenerationId"]
        require(type(info["version"]) is int and isinstance(gen,str) and gen and info["version"] == 1 and info["phase"] == "COMPLETE"
                and info["attemptId"] and info["servingEpoch"] and info["degradedExtraction"] is False)
        manifest = published("index-manifest.json",16*1024*1024)
        require(manifest["generationId"] == gen and isinstance(manifest["diagnostics"],list))
        require(not any(row["code"]=="index.extractor_failed" and row["severity"]=="ERROR"
                        for row in manifest["diagnostics"]))
        cache = published("fact-cache.json.gz",info["cacheBytes"],True)
        header = cache["header"]
        require(header["ownerGenerationId"] == gen and header["cacheSchemaVersion"] == "173.1")
        require(type(cache["entries"]) is dict and all(type(v) is dict for v in cache["entries"].values()))
        entries = {k:v for k,v in cache["entries"].items() if k.endswith(".java")}
        limits = set()
        current = [path for path in paths(str(self.root),limits,watch=watch) if path.endswith(".java")]
        require(not limits and set(current) == set(entries))
        files, remaining = {}, MAX_TOTAL
        for path in current:
            raw, pin = read(self.root/path,min(remaining,MAX_FILE),watch=watch)
            pins.append((path,pin))
            remaining -= len(raw)
            entry = entries[path]
            require(entry["contentHash"] == "sha256:"+pin[-1] and b"\0" not in raw)
            lines = raw.decode().replace("\r\n","\n").replace("\r","\n").split("\n")
            files[path] = lines, entry["contentHash"], set(entry.get("artifactIds",[]))
        del cache, entries
        graph = published("graph-snapshot.json",info["graphBytes"],True)
        require(graph["schemaVersion"] == "graph-snapshot.v1"
                and graph["artifactGenerationId"] == graph["graphGenerationId"] == gen)
        items, excluded = project(self.provider, gen, graph["artifacts"], files)
        self.check()
        return Snapshot(self.provider, gen, tuple(pins), items, excluded, self.document_space, self.query_space)

    def run(self, queries):
        require(isinstance(queries,tuple) and len(queries) <= 128)
        require(all(isinstance(q,str) and q.strip() and len(q.encode()) <= 4096 for q in queries))
        with changes() as (watch, unchanged):
            require(read(self.grant,4096,grant=True,watch=watch)[1] == self.authorization)
            return self._run(queries, self.snapshot(watch), unchanged)

    def _run(self, queries, snapshot, unchanged):
        require(snapshot.items)

        separate(self.root,self.grant)

        def authorized():
            self.check()
            unchanged()
            require(read(self.root/".effective-retrieval/index-publication.json",16384)[1] == snapshot.pin[0])

        docs, responses = runtime.encode(authorized,self.encoder,tuple(r.text for r in snapshot.items),queries)
        require(len(docs)==len(snapshot.items) and len(responses)==len(queries))
        require(self.snapshot() == snapshot)
        result = Result(snapshot,docs,responses,tuple(digest(q.encode()) for q in queries))
        authorized()
        return result
