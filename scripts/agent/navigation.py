"""Scoped Java evidence for a displayed working-tree file or a verified JUnit identity."""
from collections import defaultdict
from copy import deepcopy
import re
import secrets
from time import monotonic

from caller_evidence import Evidence, publication, link_health
from change_tests import ChangeTests
from compact import require
from lookup_service import encode, error
import source_refs as sr

WORD = r"[a-zA-Z_$][a-zA-Z_$0-9]*"
TEST = rf"(?:test\.junit\.method:{WORD}(?:\.{WORD})*#)?{WORD}"
TOKEN = "[0-9a-f]{32}"
PROPS = dict(fileRef=dict(type="string",pattern="^"+TOKEN+"$"),
             test=dict(type="string",pattern="^"+TEST+"$",maxLength=1024),
             name=dict(type="string",pattern="^"+WORD+"$",maxLength=256))
TOOL = dict(name="navigate_java",description=(
    "Use fileRef from er_lookup with a method name for declarations and direct calls in that file. "
    "Or give test (simple JUnit method or full ID) and optionally name for calls inside it. "
    "Use open_source on returned references. Static evidence only."),
    inputSchema=dict(type="object",additionalProperties=False,properties=PROPS))


def valid(args):
    return (isinstance(args,dict) and ("test" in args or {"fileRef","name"}<=args.keys())
            and args.keys()<=PROPS.keys()
            and all(type(v) is str and len(v)<=PROPS[k].get("maxLength",32)
                    and re.fullmatch(PROPS[k]["pattern"],v) for k,v in args.items()))


def supported(row):
    owner = row["qualifiedName"].partition("#")[0].split(".")[-1]
    return row["name"] not in {"<init>",owner,owner.split("$")[-1]}


def bounded(status,gen,rows,limits):
    ambiguous = status=="ambiguous"
    key = "choices" if ambiguous else "rows"
    hint = ("Choose a file or full test ID." if ambiguous else
            "Check source with open_source. Use a direct read for omitted or unknown sites.")
    count = min(10 if ambiguous else 20,len(rows))
    while count or not rows:
        shown = [dict(row) for row in rows[:count]]
        if not ambiguous:
            for row in shown:
                row["sourceRef"] = "0"*16
        data = dict(status=status,generation=gen,execution="unknown",coverage="open",
                    limits=sorted(set(limits)),truncated=count<len(rows),next=hint,**{key:shown})
        if len(encode(data).encode())<=4096:
            return data
        if not count:
            break
        count -= 1
    return error("row_too_large","Read the file directly.")


def target(reader,identity):
    row,_,start,end = reader.method(identity)
    owner,signature = row["qualifiedName"].split("#")
    return reader.target(dict(id=identity,name=row["name"],path=row["sourceLocation"],
                              start=start,end=end,owner=owner,signature=signature))


def locate_test(reader,backend,selector,path):
    options = [a for a in reader.artifacts if a["kind"]=="test.junit.method"
               and a["producer"]=="tests-junit" and selector in (a["name"],a["id"])
               and (not path or a["sourceLocation"]==path)]
    if len(options)>1:
        choices = [dict(id=a["id"],path=a["sourceLocation"]) for a in options]
        return None,bounded("ambiguous",reader.generation,choices,[])
    absent = bounded("no_confirmed_test",reader.generation,[],["unsupported_or_missing_identity"])
    if not options:
        return None,absent
    a, = options
    tid,name,path = a["id"],a["name"],a["sourceLocation"]
    require(tid.startswith("test.junit.method:") and tid.endswith("#"+name))
    mid = "java.method:"+tid.partition(":")[2]+"()"
    method = reader.methods.get(mid)
    if not (method and supported(method) and method["sourceLocation"]==path
            and method["fields"].get("testScope") is True):
        return None,absent
    decl = target(reader,mid)
    line = decl["line"]
    gen = reader.generation
    binding,_ = backend.bind(reader.root)
    require(binding["state"]=="SUCCEEDED" and binding["freshness"]=="FRESH"
            and binding["projectRoot"]==reader.root
            and binding["artifactGenerationId"]==binding["graphGenerationId"]==gen)
    proof = ChangeTests(reader.root,backend).prove(gen,dict(testId=tid,method=name),
                  dict(path=path,caller=mid,line=line,startLine=line,endLine=line))
    if not proof:
        return None,absent
    return dict(role="test_declaration",id=mid,testId=tid,path=path,line=line,
                testStart=proof["start"],testEnd=proof["end"]),None


def collect(reader,backend,args,path):
    rows,limits = [],[]
    test = None
    if "test" in args:
        test,refusal = locate_test(reader,backend,args["test"],path)
        if refusal:
            return refusal
        rows.append(test)
        path = test["path"]
    if "name" not in args:
        return bounded("matches",reader.generation,rows,limits)
    edges = defaultdict(list)
    work = 0
    for edge in reader.links:
        if edge["type"]!="calls":
            continue
        caller = reader.methods.get(edge["sourceId"])
        callee = reader.methods.get(edge["targetId"])
        if not caller or caller["sourceLocation"]!=path or (test and caller["id"]!=test["id"]):
            continue
        if not callee or callee["name"]!=args["name"] or not supported(callee):
            continue
        work += max(1,len(edge["evidence"]))
        require(work<=4096)
        edges[callee["id"]].append(edge)
    declarations = set() if test else {k for k,v in reader.methods.items() if v["sourceLocation"]==path
                                        and v["name"]==args["name"] and supported(v)}
    keys = declarations | set(edges)
    require(len(keys)<=64)
    for identity in sorted(keys):
        selected = target(reader,identity)
        if identity in declarations:
            rows.append(dict(role="declaration",id=identity,path=path,line=selected["line"]))
        sites,unresolved = reader.sites(selected,"all",detailed=True,edges=edges[identity])
        if unresolved:
            limits.append("unsupported_or_indistinct_calls")
        # A wider proof can cover the same physical occurrence as a narrow one.
        locations = defaultdict(dict)
        for site in sites:
            require(site["path"]==path)
            if test and not (site["caller"]==test["id"] and
                             test["testStart"]<=site["startLine"]<=site["endLine"]<=test["testEnd"]):
                limits.append("outside_test_span")
                continue
            locations[site["caller"],path,site["line"]].setdefault(site.get("column"),site)
        for columns in locations.values():
            if len(columns)>1 and None in columns:
                limits.append("indistinct_column")
                columns.pop(None,None)
            for site in columns.values():
                info = {k:site[k] for k in ("caller","path","line","column","proof","evidenceIndex","confidence")
                        if k in site}
                rows.append(dict(role="invocation",id=identity,**info))
    rows.sort(key=lambda row:(row["line"],row["role"]=="invocation",row.get("column",0),row["id"]))
    return bounded("matches" if rows else "no_verified_sites",reader.generation,rows,limits)


def commit(entries,pending):
    entries.update(pending)
    while len(entries)>sr.CAPACITY:
        entries.pop(next(iter(entries)))


class Navigation:
    def __init__(self,refs,backend):
        self.refs,self.backend = refs,backend
        self.refs.graph = True
        self.selection = refs.selection
        self.handles = {}

    def files(self,args,page):
        if (page.get("mode")!="file" or page.get("status")!="matches"
                or page.get("scope")!="working tree, regular files only" or page.get("diagnostics")):
            return page
        pending = {}
        try:
            with sr.inventory(self.selection,graph=True) as (_,pin,sources):
                result = deepcopy(page)
                for row in result["rows"]:
                    if row["path"] not in sources:
                        continue
                    ref = secrets.token_hex(16)
                    require(ref not in self.handles and ref not in pending)
                    row["fileRef"] = ref
                    if len(encode(result).encode())>args.get("maxBytes",4096):
                        del row["fileRef"]
                        break
                    pending[ref] = (pin,row["path"],monotonic()+600)
            commit(self.handles,pending)
            return result
        except sr.FAILURES:
            return page

    def navigate(self,args):
        if not valid(args):
            return error("invalid_request","Supply test or fileRef and name. Use exact method names.")
        stale = error("stale_reference","Repeat file lookup in the current session.")
        entry = self.handles.get(args.get("fileRef"))
        if "fileRef" in args and (not entry or entry[-1]<=monotonic()):
            return stale
        pending = {}
        try:
            with sr.inventory(self.selection,graph=True) as (gen,pin,sources):
                if entry and entry[0]!=pin:
                    return stale
                root = str(self.selection.root)
                require(link_health(root,gen))
                reader = Evidence(root,gen,publication(root,gen),retain_artifacts=True)
                page = collect(reader,self.backend,args,entry[1] if entry else None)
                for row in page.get("rows",[]):
                    path,line = row["path"],row["line"]
                    require(1<=line<=sources[path].count("\n")+1)
                    token = secrets.token_hex(8)
                    require(token not in self.refs.entries and token not in pending)
                    row["sourceRef"] = token
                    pending[token] = (pin,path,line,monotonic()+600)
                require(len(encode(page).encode())<=4096)
            if entry and entry[-1]<=monotonic():
                return stale
            commit(self.refs.entries,pending)
            return page
        except sr.FAILURES:
            return error("navigation_unavailable","Check Java inventory, index and limits or read the source directly.")
