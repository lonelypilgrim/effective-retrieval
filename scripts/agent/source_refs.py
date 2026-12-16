"""Short-lived static source reads over a checked Linux Java inventory."""
from contextlib import contextmanager
from copy import deepcopy
import os
from pathlib import Path
import re
import secrets
import time
import zlib

from caller_evidence import MAX_TOTAL, MAX_FILE, MAX_SNAPSHOT, parse, publication
from compact import require, plain
from embedding_providers import changes, digest, read, unpack
from lookup_service import encode, error
from working_tree import paths

CAPACITY = 256
WINDOW = dict(type="integer",minimum=0,maximum=12,default=3)
TOOL = dict(name="open_source",description=(
    "Open a sourceRef on a caller, target or test in this session. Static untrusted text only."),
    inputSchema=dict(type="object",additionalProperties=False,required=["ref"],
                     properties=dict(ref=dict(type="string",pattern="^[0-9a-f]{16}$"),
                                     before=WINDOW,after=WINDOW)))
FAILURES = (ValueError,TypeError,OSError,EOFError,RuntimeError,KeyError,AttributeError,IndexError,OverflowError,zlib.error)


@contextmanager
def inventory(selection, *, graph=False):
    root = Path(selection.root)
    require(selection.valid())
    with changes() as (watch,unchanged):
        pins = [str(root),os.fstat(selection.fd).st_ino]
        def take(path,limit):
            data,pin = read(root/path,limit,watch=watch)
            pins.append((path,pin))
            return data

        pub = parse(take(".effective-retrieval/index-publication.json",16384))
        gen = pub["targetGenerationId"]
        require(gen and publication(str(root),gen)==pub)
        manifest = parse(take(".effective-retrieval/index-manifest.json",16*1024*1024))
        require(manifest["generationId"]==gen and type(manifest["diagnostics"]) is list)
        require(not any(r["code"]=="index.extractor_failed" and r["severity"]=="ERROR"
                        for r in manifest["diagnostics"]))
        if graph:
            size = pub["graphBytes"]
            require(type(size) is int and 0<size<=MAX_SNAPSHOT)
            require(len(take(".effective-retrieval/graph-snapshot.json",size))==size)
        size = pub["cacheBytes"]
        require(type(size) is int and 0<size<=MAX_SNAPSHOT)
        raw = take(".effective-retrieval/fact-cache.json.gz",size)
        require(len(raw)==size)
        cache = unpack(raw)
        require(cache["header"]["ownerGenerationId"]==gen and cache["header"]["cacheSchemaVersion"]=="173.1")
        hashes = {k:v["contentHash"] for k,v in cache["entries"].items() if k.endswith(".java")}
        del cache,raw
        limits = set()
        current = [p for p in paths(str(root),limits,watch=watch) if p.endswith(".java")]
        require(not limits and set(current)==set(hashes))
        sources = {}
        remaining = MAX_TOTAL
        for path in current:
            data = take(path,min(MAX_FILE,remaining))
            remaining -= len(data)
            require(b"\0" not in data and hashes[path]=="sha256:"+pins[-1][1][-1])
            sources[path] = data.decode().replace("\r\n","\n").replace("\r","\n")
        yield gen,digest(encode(pins).encode()),sources
        # Inotify does not signal writes through an existing shared mapping.
        for path,pin in pins[2:]:
            require(read(root/path,pin[1][-1])[1]==pin)
        require(selection.valid() and publication(str(root),gen)==pub)
        unchanged()


def anchors(name,page):
    if name=="find_callers":
        if "target" in page:
            yield page["target"],"line"
        for row in page.get("sites",[]):
            yield row,"line"
    else:
        for group in page.get("groups",[]):
            yield group["test"],"start"
            for path in group["paths"]:
                for call in path["calls"]:
                    yield call,"line"
        for path in page.get("paths",[]):
            yield path["test"],"start"
            for call in path["calls"]:
                yield call,"line"


class References:
    graph = False
    width = 16

    def __init__(self,selection):
        self.selection = selection
        self.entries = {}

    def refuse(self):
        self.entries.clear()
        return error("tree_incomplete","Check ownership and Java files, refresh the index or use find_usages textOnly in full mode.")

    def issue(self,name,args,lookup):
        try:
            pending = {}
            with inventory(self.selection,graph=self.graph) as (gen,pin,sources):
                page = deepcopy(lookup())
                if page["status"]=="error":
                    return page
                require(page["generation"]==gen)
                budget = args.get("maxBytes",8192) if name=="find_callers" else 32768
                for row,field in anchors(name,page):
                    if "sourceRef" in row:  # One bridge can belong to several displayed paths.
                        continue
                    path,line = row["path"],row[field]
                    if path not in sources or not 1<=line<=sources[path].count("\n")+1:
                        continue
                    key = secrets.token_hex(8)
                    require(key not in self.entries and key not in pending)
                    row["sourceRef"] = key
                    if len(encode(page).encode())>budget:
                        del row["sourceRef"]
                        break
                    pending[key] = (pin,path,line,time.monotonic()+600)
                    if len(pending)==64:
                        break
            self.entries.update(pending)
            while len(self.entries)>CAPACITY:
                del self.entries[next(iter(self.entries))]
            return page
        except FAILURES:
            return self.refuse()

    def valid_open(self,args):
        return not (not isinstance(args,dict) or args.keys()-{"ref","before","after"}
                or not isinstance(args.get("ref"),str) or not re.fullmatch("[a-f0-9]{%d}" % self.width,args["ref"])
                or any(type(args[k]) is not int or not 0<=args[k]<=12 for k in args.keys()-{"ref"}))

    def open(self,args):
        if not self.valid_open(args):
            return error("invalid_request","Use ref and optional before/after counts from 0 to 12.")
        stale = error("stale_reference","Repeat the caller or test lookup in this session.")
        item = self.entries.get(args["ref"])
        if not item or item[-1]<=time.monotonic():
            return stale
        pin,path,line,*_,deadline = item
        try:
            with inventory(self.selection,graph=self.graph) as (_,current,sources):
                if pin!=current:
                    self.entries = {k:v for k,v in self.entries.items() if v[0]!=pin}
                    return stale
                source = sources[path]
                start = max(1,line-args.get("before",3))
                end = min(source.count("\n")+1,line+args.get("after",3))
                reply = dict(status="source",path=path,line=line,start=start,end=end,
                             coverage="open",execution="unknown",lines=[])
                large = error("response_limit","Reduce before/after or inspect this file directly.")
                pos = 0
                for _ in range(start-1):
                    pos = source.index("\n",pos)+1
                for _ in range(start,end+1):
                    stop = source.find("\n",pos)
                    if stop<0:
                        stop = len(source)
                    if stop-pos>4096:
                        return large
                    reply["lines"].append(plain(source[pos:stop]))
                    pos = stop+1
                    if len(encode(reply).encode())>4096:
                        return large
            return reply if time.monotonic()<deadline else stale
        except FAILURES:
            return self.refuse()
