"""One private, operator-dedicated cache directory. No default activation."""
from contextlib import contextmanager
from dataclasses import dataclass, field, replace
import fcntl
import hashlib
import json
import time
import os
from pathlib import Path
import struct

from compact import require
import embedding_providers as p
import embedding_runtime as rt

ACTIVE = "er-v1.active"
PENDING = "er-v1.pending"
MAX_BYTES = 96*1024*1024
MAGIC = b"ERV1"


class CleanupError(OSError):
    """No read is allowed until the operator can finish cleanup."""


@dataclass(frozen=True, eq=False, repr=False)
class StorageJob(p.Job):
    scope = "indexed-java-cache"


class PartialJob(StorageJob):
    scope = "indexed-java-cache-partial"


def fingerprint(*values):
    return p.digest(json.dumps(values,sort_keys=True,separators=(",",":")).encode())


@contextmanager
def locked(area):
    with p.folder(area) as fd:
        p.stamp(fd,directory=True,grant=True)
        fcntl.flock(fd,fcntl.LOCK_EX | fcntl.LOCK_NB)
        with os.scandir(fd) as entries:
            require(all(e.name in {"grant.json",ACTIVE,PENDING} for e in entries))
        yield fd


def remove(fd,*names):
    try:
        for name in names:
            require(name in (ACTIVE,PENDING))
            try:
                child = os.open(name,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=fd)
            except FileNotFoundError:
                continue
            try:
                p.stamp(child,grant=True)
                os.unlink(name,dir_fd=fd)
            finally:
                os.close(child)
            os.fsync(fd)
    except (ValueError,OSError) as error:
        raise CleanupError("incomplete private cache purge") from error


def valid(row,width):
    require(type(row) is bytes and len(row)==width*4)
    values = struct.unpack(f"<{width}f",row)
    require(abs(sum(x*x for x in values)-1)<.001)


def frame(owner,space,publication,keys,width,rows):
    require(len(rows)==len(keys)<=20000 and width in (768,1024))
    require(len(rows)*(32+4*width)+140<=MAX_BYTES)
    head = bytes.fromhex(owner+space+publication)+struct.pack("<II",width,len(keys))
    body = head+b"".join(bytes.fromhex(k)+row for k,row in zip(keys,rows))
    return MAGIC+hashlib.sha256(body).digest()+body


def load(fd,watch=None):
    try:
        child = os.open(ACTIVE,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=fd)
    except FileNotFoundError:
        return None
    with os.fdopen(child,"rb") as stream:
        if watch is not None:
            watch(child)
        pin = p.stamp(child,grant=True)
        require(140<=pin[-1]<=MAX_BYTES)
        data = stream.read(pin[-1]+1)
        require(len(data)==pin[-1] and p.stamp(child,grant=True)==pin)
    require(data[:4]==MAGIC and hashlib.sha256(memoryview(data)[36:]).digest()==data[4:36])
    width,count = struct.unpack_from("<II",data,132)
    step = 32+4*width
    require(width in (768,1024) and count<=20000 and len(data)==140+count*step)
    rows = {}
    for i in range(140,len(data),step):
        key = data[i:i+32].hex()
        require(key not in rows)
        rows[key] = data[i+32:i+step]
        valid(rows[key],width)
    return data[36:68].hex(),data[68:100].hex(),data[100:132].hex(),rows,data[4:36].hex()


def install(fd,data,check):
    child = os.open(PENDING,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600,dir_fd=fd)
    try:
        with os.fdopen(child,"wb") as stream:
            require(stream.write(data)==len(data))
            stream.flush()
            os.fsync(child)
            state = p.stamp(child,grant=True)
        check()
        entry = os.stat(PENDING,dir_fd=fd,follow_symlinks=False)
        require((entry.st_dev,entry.st_ino,entry.st_ctime_ns)==state[:3])
        os.replace(PENDING,ACTIVE,src_dir_fd=fd,dst_dir_fd=fd)
        os.fsync(fd)
    finally:
        remove(fd,PENDING)


@dataclass(frozen=True)
class Page:
    snapshot: p.Snapshot
    documents: tuple = field(repr=False)
    queries: tuple = field(repr=False)
    encoded: int
    binding: str
    over_limit: int | None = None

    @property
    def reused(self):
        return len(self.documents)-self.encoded

    @property
    def counts(self):
        skipped = len(self.snapshot.excluded)
        over = self.over_limit or 0
        return dict(considered=len(self.documents)+skipped+over,
                    multiple_spans=skipped,over_limit=over,eligible=len(self.documents))

    @property
    def coverage(self):
        if self.over_limit is not None:
            return dict(self.counts,encoded=self.encoded,reused=self.reused)
        skipped = len(self.snapshot.excluded)
        return dict(considered=len(self.documents)+skipped, multiple_spans=skipped,
                    encoded=self.encoded,reused=self.reused)


@dataclass(frozen=True)
class Index:
    root: Path
    area: Path
    encoder: str
    kind: str = "java.method"
    partial: bool = False

    def __post_init__(self):
        require(type(self.partial) is bool and (not self.partial or self.kind==p.JAVA.kind))
        require(self.root.is_absolute() and self.area.is_absolute())
        require(not self.area.is_relative_to(self.root) and not self.root.is_relative_to(self.area))
        p.separate(self.root,self.area)
        require(self.encoder in rt.ENCODERS and self.kind in (p.JAVA.kind,p.ENDPOINT.kind))

    def purge(self):
        with locked(self.area) as fd:
            remove(fd,PENDING,ACTIVE)

    def preflight(self,*,cancelled=lambda:False):
        return self._access(None,cancelled,False,audit=True)

    def refresh(self,*,single=False,cancelled=lambda:False):
        return self._access(None,cancelled,single)

    def query(self,queries,*,cancelled=lambda:False,project=None):
        require(type(queries) is tuple and 0<len(queries)<=128)
        require(all(type(t) is str and t.strip() and len(t.encode())<=4096 for t in queries))
        return self._access(queries,cancelled,False,project)

    def _access(self,queries,cancelled,single,project=None,*,audit=False):
        profile = PartialJob if self.partial else StorageJob
        grant = self.area/"grant.json"
        with locked(self.area) as fd:
            remove(fd,PENDING)
            try:
                raw, authorization = p.read(grant,4096,grant=True)
                policy = p.parse(raw)
                require(type(policy) is dict and set(policy)=={"scope","project","encoder","kind","expires"})
                require(policy["scope"] in (StorageJob.scope,PartialJob.scope)
                        and (policy["scope"]!=PartialJob.scope or policy["kind"]==p.JAVA.kind)
                        and type(policy["expires"]) is int
                        and policy["expires"]>time.time() and policy["encoder"] in rt.ENCODERS
                        and policy["kind"] in (p.JAVA.kind,p.ENDPOINT.kind)
                        and type(policy["project"]) is str and Path(policy["project"]).is_absolute())
            except (ValueError,OSError,KeyError,TypeError):
                remove(fd,ACTIVE)
                raise
            if (policy["scope"]!=profile.scope or
                    (policy["project"],policy["encoder"],policy["kind"]) != (str(self.root),self.encoder,self.kind)):
                old = load(fd)
                if old and old[0]!=fingerprint(authorization):
                    remove(fd,ACTIVE)
                raise ValueError("cache selection unavailable")
            try:
                job = profile(self.root,grant,self.encoder,self.kind,cancelled=cancelled)
                identity = p.stamp(fd,directory=True,grant=True)[:2]
                require(identity==job.authorization[0] and authorization==job.authorization)
            except InterruptedError:
                raise
            except (ValueError,OSError,KeyError,TypeError):
                remove(fd,ACTIVE)
                raise
            with p.changes() as (watch_grant,grant_ok), p.changes() as (watch,source_ok):
                try:
                    require(p.read(grant,4096,grant=True,watch=watch_grant)[1]==job.authorization)
                    def check():
                        job.check()
                        grant_ok()
                        source_ok()
                        with p.folder(self.area) as current:
                            require(p.stamp(current,directory=True,grant=True)[:2]==identity)

                    return operate(fd,job,watch,check,queries,single,project,audit)
                finally:
                    try:
                        grant_ok()
                        require(p.read(grant,4096,grant=True)[1]==job.authorization)
                        require(time.time()<job.expires)
                    except (ValueError,OSError):
                        remove(fd,ACTIVE)
                        raise


def operate(fd,job,watch,check,queries,single,project,audit):
    owner = fingerprint(job.authorization)
    old = load(fd)
    if old and old[0]!=owner:
        remove(fd,ACTIVE)
        old = None
    snap = job.snapshot(watch)
    def validate():
        check()
        require(job.snapshot()==snap)
        check()

    partial = isinstance(job,PartialJob)
    if audit or (partial and queries is None):
        lengths = rt.measure(check,job.encoder,tuple(d.text for d in snap.items))
        require(len(lengths)==len(snap.items))
        if audit:
            over = sum(n>rt.LIMIT for n in lengths)
            skipped = len(snap.excluded)
            validate()
            return dict(considered=len(lengths)+skipped,multiple_spans=skipped,over_limit=over,
                        eligible=len(lengths)-over,limit=rt.LIMIT,maximum=max(lengths,default=0))

    width = rt.ENCODERS[job.encoder][0]
    space = fingerprint(str(job.root),job.identity,snap.provider.owner,snap.provider.kind,snap.provider.revision,snap.document_space,width)
    keys = [fingerprint(d.id,d.digest) for d in snap.items]
    require(len(keys)==len(set(keys)))
    publication = fingerprint(snap.generation,snap.pin,snap.excluded,
                              [(d.id,d.path,d.start,d.end,d.source) for d in snap.items])
    if partial:
        space = fingerprint(space,"exact-window-v1",rt.LIMIT)
    known = old[3] if old and old[1]==space else {}
    view = snap
    over = None
    if partial:
        # Query only serves the ordered subset committed at refresh.
        if queries is None:
            selected = [n<=rt.LIMIT for n in lengths]
        else:
            selected = [k in known for k in keys]
        retained = [k for k,keep in zip(keys,selected) if keep]
        require(retained)
        publication = fingerprint(space,publication,keys,retained)
        over = len(keys)-len(retained)
        keys = retained
        view = replace(snap,items=tuple(d for d,keep in zip(snap.items,selected) if keep))
    current = bool(old and old[1:3]==(space,publication) and list(known)==keys)
    check()
    if queries is not None:
        require(current and keys)
    missing = [d.text for k,d in zip(keys,view.items) if k not in known]
    query_rows = ()
    new = ()
    if missing or queries:
        new, query_rows = rt.encode(check,job.encoder,tuple(missing),queries or (),batch=not single)
    require(len(new)==len(missing) and len(query_rows)==len(queries or ()))
    fresh = iter(new)
    rows = tuple(known[k] if k in known else next(fresh) for k in keys)
    for row in rows+query_rows:
        valid(row,width)

    if not current:
        data = frame(owner,space,publication,keys,width,rows)
        install(fd,data,validate)
        checksum = data[4:36].hex()
    else:
        checksum = old[4]
    validate()
    result = load(fd,watch=watch)
    require(result and result[4]==checksum)
    page = Page(view,rows,query_rows,len(new),fingerprint(checksum,snap.query_space),over)
    check()
    if project is None:
        return page
    response = project(page,check)
    validate()
    return response
