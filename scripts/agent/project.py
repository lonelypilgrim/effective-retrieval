"""Select one trusted companion root, independently of index readiness."""
import hashlib
import os
import re
import zlib
from pathlib import Path
import stat
import weakref

from caller_evidence import link_health, parse, publication, published_hashes, snapshot, Unavailable
from compact import bounded_file, require
from lookup_service import encode, error, relative
from working_tree import compare_tree, scan, paths, MAX_TOTAL, MAX_FILE

INDEX = ".effective-retrieval"
MANIFEST = INDEX + "/index-publication.json"
FILES = (".git","pom.xml","retrieval-profile.yml","settings.gradle","settings.gradle.kts",
         "build.gradle","build.gradle.kts")
TOOL = dict(name="er_project",description="Show the pinned project root and current index publication freshness.",
            inputSchema=dict(type="object",properties=dict(
                health=dict(type="boolean",enum=[True],description="Check Java drift and stored call counts. Advisory only."),
                baseline=dict(type="object",description="With health=true, compare a previously accepted observation.")),
                additionalProperties=False))


class Choice(ValueError):
    def __init__(self, code, candidates=()):
        self.detail = error(code,"Choose one existing local project with --root and restart.")
        if candidates:
            choices = [str(p) for p in candidates if str(p).isprintable()][:8]
            self.detail.update(choices=choices, omitted=len(candidates)-len(choices))
        super().__init__(code)


def marker(directory, name):
    try:
        mode = (directory/name).lstat().st_mode
    except FileNotFoundError:
        return False
    if stat.S_ISLNK(mode):
        raise Choice("linked_marker")
    return (name in (INDEX,".git") and stat.S_ISDIR(mode)) or (name in FILES and stat.S_ISREG(mode))


def infer(cwd):
    candidates=[]
    path=cwd.resolve(strict=True)
    for _ in range(64):
        if path.parent == path:
            break
        if any([marker(path,n) for n in (INDEX,*FILES)]):
            candidates.append(path)
        path=path.parent
    if path.parent != path:
        raise Choice("incomplete_scan",candidates)
    if len(candidates)!=1:
        raise Choice("ambiguous_project" if candidates else "no_project",candidates)
    return candidates[0]


class Selection:
    def __init__(self, path, source):
        self.root,self.source = str(path),source
        self.fd = os.open(path,os.O_DIRECTORY|os.O_RDONLY|os.O_NOFOLLOW)
        self.close = weakref.finalize(self,os.close,self.fd)

    def valid(self):
        if not self.close.alive:
            return False
        try:
            path=Path(self.root)
            if path.resolve(strict=True)==path and os.path.samestat(path.lstat(),os.fstat(self.fd)):
                for name in (INDEX,*FILES):
                    marker(path,name)
                return True
        except (OSError,RuntimeError,ValueError):
            pass
        self.close()
        return False


def select(explicit=None, environment=None, cwd=None):
    try:
        if explicit is None and environment is None:
            path,source = infer(cwd or Path.cwd()), "inferred"
        else:
            raw,source = ((explicit,"explicit") if explicit is not None else (environment,"environment"))
            if not raw or raw.strip()!=raw or not raw.isprintable():
                raise Choice("invalid_root")
            path=Path(raw)
            if source=="environment" and not path.is_absolute():
                raise Choice("invalid_root")
            path=path.resolve(strict=True)
        if path==path.parent or not str(path).isprintable() or str(path).strip()!=str(path):
            raise Choice("invalid_root")
        for name in (INDEX,*FILES):
            marker(path,name)
        return Selection(path,source)
    except (OSError,RuntimeError) as exc:
        raise Choice("project_unavailable") from exc


def changed():
    return error("project_changed","Project identity changed. Restart with --root.")


CATEGORIES = ("java","mapper","config")
FAILURES = (OSError,EOFError,zlib.error,RuntimeError,ValueError,KeyError,TypeError,
            IndexError,AttributeError,OverflowError)


def digest(value):
    return hashlib.sha256(encode(value).encode()).hexdigest()


def module(path):
    parts = path.split("/")[:-1]
    return "/".join(parts[:parts.index("src")] if "src" in parts else parts) or "."


def valid_baseline(data,root_id):
    try:
        return (isinstance(data,dict) and data.keys()=={"root","modules","version"}
                and data["root"]==root_id and data["version"]=="health-v1"
                and isinstance(data["modules"],dict) and len(data["modules"])<=64
                and len(encode(data).encode())<=32768
                and all((m=="." or (relative(m) and m.isprintable()))
                        and isinstance(row,dict) and row.keys()==set(CATEGORIES)|{"calls"}
                        and type(row["calls"]) is int and 0<=row["calls"]<=2**31-1
                        and all(re.fullmatch("[0-9a-f]{64}",row[key]) for key in CATEGORIES)
                        for m,row in data["modules"].items()))
    except FAILURES:
        return False


def inventories(root):
    _,java,issues = scan(root,None)
    limits = set(issues)
    files = {}
    for path,value in java.items():
        files.setdefault(module(path),{}).setdefault("java",[]).append((path,value))
    remaining = MAX_TOTAL
    for path in paths(root,limits):
        if not path.endswith((".xml",".yml",".yaml",".properties",".gradle",".gradle.kts")):
            continue
        category = "mapper" if path.endswith("Mapper.xml") else "config"
        raw = bounded_file(root,path,min(MAX_FILE,remaining))
        if raw is None or len(raw)>min(MAX_FILE,remaining):
            limits.add("config_unreadable" if raw is None else "config_bytes")
            break
        remaining -= len(raw)
        files.setdefault(module(path),{}).setdefault(category,[]).append((path,hashlib.sha256(raw).hexdigest()))
    by_module = {m:{k:digest(row.get(k,[])) for k in CATEGORIES} for m,row in files.items()}
    return by_module,java,limits


def outgoing(root,gen,info,published):
    graph = snapshot(root,"graph-snapshot.json",info["graphBytes"])
    require(graph["schemaVersion"]=="graph-snapshot.v1" and
            graph["artifactGenerationId"]==graph["graphGenerationId"]==gen and isinstance(graph["links"],list))
    counts = {}
    for edge in graph["links"]:
        if edge["type"]!="calls" or edge["producer"]!="java-source":
            continue
        path = edge["fields"]["sourcePath"]
        require(edge["generationId"]==gen and relative(path) and path in published)
        m = module(path)
        counts[m] = counts.get(m,0)+1
    return counts


def check_index(page,root,java,details):
    """Java inventory and graph readability have independent failure states."""
    gen = details.get("local_generation")
    if not gen:
        return None
    try:
        info = publication(root,gen)
        published = published_hashes(root,gen,info,None,None)
        page["java"] = compare_tree(root,published)
        if page["java"]["status"]=="current" and java!=published:
            page["java"] = dict(status="incomplete",limits=["scan_changed"])
        if page["freshness"]!="FRESH":
            page["java"]["against"]="unbound_cache"
            return None
        if details.get("partial"):
            page["links"]="partial"
        elif not link_health(root,gen):
            page["links"]="failed_extraction"
        elif page["java"]["status"]!="incomplete":
            counts = outgoing(root,gen,info,published)
            page["links"]="stored"
            return counts
    except FAILURES:
        page["links"]="unavailable"
    return None


def compare_modules(page,files,counts,baseline,root_id):
    previous = baseline["modules"] if baseline else {}
    if len(files)>64:
        page["limits"].append("modules")
        return
    rows = {}
    for name in sorted(files.keys()|previous.keys()):
        if name not in files:
            rows[name] = dict(state="removed")
            continue
        current = files[name]
        old = previous.get(name)
        row = rows[name] = {}
        if baseline:
            row["state"]="present" if old else "added"
        if old:
            row["changed"]=[k for k in CATEGORIES if old[k]!=current[k]]
        if counts is not None:
            row["calls"]=current["calls"]=counts.get(name,0)
            if old:
                row["delta"]=row["calls"]-old["calls"]
    page["modules"]=rows
    if counts is not None and page["java"]["status"]=="current":
        observation=dict(version="health-v1",root=root_id,modules=files)
        if valid_baseline(observation,root_id):
            page["observation"]=observation
        else:
            page["limits"].append("observation_bytes")


class ProjectStatus:
    def __init__(self, selection, backend):
        self.selection,self.backend=selection,backend

    def call(self,args):
        if args=={}:
            return self.status()
        if not isinstance(args,dict) or args.keys()-{"health","baseline"} or args.get("health") is not True:
            return error("invalid_request","Use er_project alone or health=true with optional baseline.")
        if not self.selection.valid():
            return changed()
        root = self.selection.root
        pin = os.fstat(self.selection.fd)
        root_id = digest([root,pin.st_dev,pin.st_ino])
        if "baseline" in args and not valid_baseline(args["baseline"],root_id):
            return error("invalid_baseline","Supply a prior observation from this project.")
        before = bounded_file(root,MANIFEST,16384)
        details = {}
        page = self.status(details)
        page.update(java=dict(status="unavailable"),coverage="open",
                    links=details.get("links","unavailable"),
                    lead=dict(name="find_usages",required=["name"],arguments=dict(textOnly=True)),
                    next="Check callers with --check-tree. Text leads are unverified. Compare config only to baseline.")
        try:
            files,java,limits = inventories(root)
            counts = check_index(page,root,java,details)
            page["limits"] = sorted(limits)
            if not limits and page['java']['status']!='incomplete':
                compare_modules(page,files,counts,args.get("baseline"),root_id)
        except FAILURES:
            page["limits"]=["inventory_unavailable"]
        if not self.selection.valid():
            return changed()
        if before!=bounded_file(root,MANIFEST,16384):
            return error("publication_changed","Repeat after indexing completes.")
        if len(encode(page).encode())>65536:
            return error("health_too_large","Inspect a smaller project.")
        return page

    def status(self,details=None):
        root=self.selection.root
        page=dict(status="selected",root=root,source=self.selection.source,freshness="UNKNOWN")
        try:
            try:
                (Path(root)/MANIFEST).lstat()
            except FileNotFoundError:
                return dict(page,freshness="MISSING")
            raw=bounded_file(root,MANIFEST,16384)
            if not raw or len(raw)>16384:
                return page
            info=parse(raw)
            gen=info["targetGenerationId"]
            if not isinstance(gen,str) or not gen or publication(root,gen)!=info:
                return page
            if details is not None:
                details["local_generation"]=gen
            binding,_=self.backend.bind(root)
            if details is not None:
                details["partial"]=binding.get("completeness",{}).get("partialWalk",False) is not False
            if binding["projectRoot"]!=root or publication(root,gen)!=info:
                return page
            if binding["freshness"]=="STALE":
                return dict(page,freshness="STALE")
            if (binding["state"]=="SUCCEEDED" and binding["freshness"]=="FRESH"
                    and binding["artifactGenerationId"]==binding["graphGenerationId"]==gen):
                return dict(page,freshness="FRESH",generation=gen)
        except Unavailable as exc:
            if details is not None and str(exc)=="incomplete_extraction":
                details["links"]="degraded"
            self.backend.stop()
        except FAILURES:
            self.backend.stop()
        return page
