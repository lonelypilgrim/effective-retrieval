"""Select one trusted companion root, independently of index readiness."""
import os
from pathlib import Path
import stat
import weakref

from caller_evidence import parse, publication
from compact import bounded_file
from lookup_service import error

INDEX = ".effective-retrieval"
MANIFEST = INDEX + "/index-publication.json"
FILES = (".git","pom.xml","retrieval-profile.yml","settings.gradle","settings.gradle.kts",
         "build.gradle","build.gradle.kts")
TOOL = dict(name="er_project",description="Show the pinned project root and current index publication freshness.",
            inputSchema=dict(type="object",properties={},additionalProperties=False))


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


class ProjectStatus:
    def __init__(self, selection, backend):
        self.selection,self.backend=selection,backend

    def call(self,args):
        if args!={}:
            return error("invalid_request","Call er_project without arguments.")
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
            binding,_=self.backend.bind(root)
            if binding["projectRoot"]!=root or publication(root,gen)!=info:
                return page
            if binding["freshness"]=="STALE":
                return dict(page,freshness="STALE")
            if (binding["state"]=="SUCCEEDED" and binding["freshness"]=="FRESH"
                    and binding["artifactGenerationId"]==binding["graphGenerationId"]==gen):
                return dict(page,freshness="FRESH",generation=gen)
        except (OSError,RuntimeError,ValueError,KeyError,TypeError,AttributeError,OverflowError):
            self.backend.stop()
        return page
