"""Source checks for conditional service paths over a bound full publication."""
from collections import defaultdict
import re

from caller_evidence import Evidence, declaration, strip_noise
from compact import require

WORD = r"[A-Za-z_][\w]*"
SCALARS = set("int long char float double short boolean byte".split())
BOXED = set("String Integer Long Boolean Short Byte Double Float Character".split())


MARKERS = {
    "Profile":"org.springframework.context.annotation.Profile",
    "Primary":"org.springframework.context.annotation.Primary",
    "Qualifier":"org.springframework.beans.factory.annotation.Qualifier",
    "ConditionalOnProperty":"org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
}


def wiring(lines,path,owner):
    """Read only a simple top-level class prefix on already masked source."""
    markers=[]
    unsupported=dict(status="unsupported_prefix",markers=[])
    stage="start"
    for n,line in enumerate(lines,1):
        text=line.strip()
        if not text:
            continue
        if len(text)>4096:
            return unsupported
        if stage=="start" and re.fullmatch(r"package\s+[\w.]+\s*;",text):
            stage="imports"
            continue
        if stage!="annotations" and re.fullmatch(r"import\s+(?:static\s+)?[\w.]+(?:\.\*)?\s*;",text):
            stage="imports"
            continue
        annotation=re.fullmatch(r"@([\w.]+)(?:\s*\([^()@]*\))?",text)
        if annotation:
            stage="annotations"
            spelling=annotation[1]
            name=spelling.split(".")[-1]
            if name in MARKERS and spelling in (name,MARKERS[name]) and len(markers)<9:
                markers.append(dict(name=name,kind="source_observation",path=path,line=n))
            continue
        head=re.match(r"(?:(?:public|final|abstract|strictfp)\s+)*class\s+([\w$]+)\b[^;{}]*\{",text)
        if not head or head[1]!=owner:
            return unsupported
        return dict(markers=markers[:8],status="truncated" if len(markers)>8 else
                    "observed" if markers else "none_observed")
    return unsupported


def resolve(code, name, nodes=()):
    """Resolve only the small subset where source spelling is unambiguous."""
    if name in SCALARS:
        return name
    if not re.fullmatch(WORD,name):
        return None
    # Imports can share lines with package declarations. Refuse unsupported
    # syntax rather than silently treating an imported type as package-local.
    if re.search(r"\b(?:class|interface|enum|record)\s+"+WORD+r"\s*<",code):
        return None
    imports=re.findall(r"\bimport\s+(?:static\s+)?([\w.]+(?:\.\*)?)\s*;",code)
    if len(imports)!=len(re.findall(r"\bimport\b",code)):
        return None
    explicit=[v for v in imports if v.endswith("."+name)]
    if len(explicit)==1:
        return explicit[0]
    package=re.findall(r"\bpackage\s+([\w.]+)\s*;",code)
    if explicit or len(package)!=1 or any(v.endswith(".*") for v in imports):
        return None
    local=package[0]+"."+name
    kinds=("java.interface","java.class","java.record","java.enum")
    count=sum(tag+":"+local in nodes for tag in kinds)
    if name in BOXED:
        return None if count else "java.lang."+name
    return local if count==1 else None


def isolated_body(lines,impl):
    """The receiver reader sees whole lines. Require exactly one bounded method."""
    start,n,end=impl["start"],impl["line"],impl["end"]
    if not 1<=start<=n<=end<=len(lines):
        return False
    prefix="\n".join(lines[start-1:n-1])
    header,brace,body="\n".join(lines[n-1:end]).partition("{")
    if (not brace or len(body)>65536 or re.search(r"[;{}]",prefix+header)
            or not re.search(r"(?<![\w$])"+re.escape(impl["name"])+r"\s*\(",header)):
        return False
    # Do not assign invocations in a nested anonymous class to the outer method.
    if re.search(r"\bnew\b[^;{}]*\)\s*\{",body):
        return False
    depth=1
    for i,c in enumerate(body):
        depth+=(c=="{")-(c=="}")
        if not depth:
            return not body[i+1:].strip()
    return False


def receiver(lines, field, index):
    """Every same-named token must be a bare field use. Reject local declarations and nested owners."""
    ident = r"(?<![\w$])"+re.escape(field)+r"(?![\w$])"
    code = "\n".join(lines)
    if len(code)>65536 or code.count(field)>64:
        return None
    for token in re.finditer(ident,code):
        if code[:token.start()].rstrip().endswith(".") or not code[token.end():].startswith("."):
            return None
    line = lines[index]
    names = re.findall(ident+r"\.("+WORD+r")\s*\(",line)
    if len(names)==1 and len(re.findall(r"\b"+re.escape(names[0])+r"\s*\(",line))==1:
        return names[0]
    return None


def type_hint(edge, interface):
    f=edge["fields"]
    return (edge["targetId"]==interface and edge["confidence"]=="HEURISTIC" and len(edge["evidence"])==1
            and f.get("targetPrecision")==f.get("resolutionStrategy")=="declaring-class-fallback"
            and f.get("candidateCount")==0 and f.get("candidateIds")==[] and f.get("targetResolution")=="may"
            and f.get("callKind")=="method" and f.get("invocationForm")=="direct")


def table_line(lines, start, end, name):
    masked=strip_noise("\n".join(lines)).split("\n")
    rows=[]
    for n in range(start,end+1):
        if re.match(r"^\s*@(?:javax\.persistence\.|jakarta\.persistence\.)?Table\s*\(",masked[n-1]):
            match=re.match(r'^\s*@(?:javax\.persistence\.|jakarta\.persistence\.)?Table\s*\(\s*name\s*=\s*"([A-Za-z_]\w*)"\s*[,)]',
                           lines[n-1])
            if not match or match[1].upper()!=name:
                return None
            rows.append(n)
    return rows[0] if len(rows)==1 else None


class Graph(Evidence):
    def __init__(self, root, gen, info):
        super().__init__(root,gen,info,retain_artifacts=True)
        require(len(self.artifacts)<=100000 and len(self.links)<=300000)
        self.nodes={a["id"]:a for a in self.artifacts}
        require(len(self.nodes)==len(self.artifacts))
        self.out=defaultdict(list)
        self.inc=defaultdict(list)
        self.remaining_edges=4096
        for edge in self.links:
            self.out[edge["sourceId"],edge["type"]].append(edge)
            self.inc[edge["targetId"],edge["type"]].append(edge)

    def edges(self,key,kind,reverse=False):
        found=(self.inc if reverse else self.out).get((key,kind),[])
        self.remaining_edges-=len(found)
        require(self.remaining_edges>=0)
        return found

    def witness(self,edge,path,producer,start,end):
        require(edge["generationId"] in ("graph-1",self.generation) and edge["id"])
        if edge["producer"]!=producer or edge["confidence"]!="EXACT":
            return None
        for item in edge["evidence"]:
            a,b=item["lineStart"],item["lineEnd"]
            if (item["sourcePath"]==path and item["producer"]==producer and item["confidence"]=="EXACT"
                    and item["precision"] in ("EXACT_RANGE","PARTIAL_LINE")
                    and type(a) is type(b) is int and start<=a<=b<=end):
                return a
        return None

    def unit(self,key):
        node=self.nodes[key]
        path=node["sourceLocation"]
        raw=self.source(path,key)
        require(self.uncertain[path]>len(raw))
        return path,self.masked[path]

    def member(self,key):
        row,_,a,b=self.method(key)
        path,lines=self.unit(key)
        require(row["fields"].get("testScope") is False)
        text="\n".join(lines[a-1:b])
        # A single-line interface can share its opening brace with its first method.
        text=re.sub(r"^[ \t]*(?:public\s+)?interface\s+\w+\s*\{[ \t]*","",text)
        number=a+declaration(text,row["name"])
        return dict(id=key,path=path,line=number,start=a,end=b,name=row["name"])

    def params(self,member):
        row=self.nodes[member["id"]]
        if row["fields"].get("typeParameters") or row["fields"].get("varargs"):
            return None
        code="\n".join(self.masked[member["path"]])
        if len(re.findall(r"\b(?:class|interface|enum|record)\s+"+WORD,code))!=1:
            return None
        names=row["fields"]["parameterTypes"]
        require(len(names)<=64)
        params=[resolve(code,s,self.nodes) for s in names]
        return params if all(params) else None

    def declared(self,member,kind):
        owner=kind+":"+self.nodes[member["id"]]["fields"]["containingType"]
        if owner not in self.nodes or self.nodes[owner]["sourceLocation"]!=member["path"]:
            return False
        return any(e["sourceId"]==owner and self.witness(e,member["path"],"java-source",member["start"],member["end"])
                   for e in self.edges(member["id"],"declares",True))

    def direct(self,edge,target):
        sites,_=self.sites(target,"production",edges=[edge])
        return [dict(caller=s["caller"],callee=target["id"],path=s["path"],line=s["line"],
                     confidence=s["confidence"],proof=s["proof"]) for s in sites]

    def receivers(self,impl):
        """Collect explicitly typed fields and their invocation spellings in the selected method."""
        key=impl["id"]
        owner=self.nodes[key]["fields"]["containingType"]
        path=impl["path"]
        lines=self.masked[path]
        code="\n".join(lines)
        method=lines[impl["start"]-1:impl["end"]]
        scoped=re.sub(r"\(\s*\)\s*->", "", "\n".join(method))
        if "->" in scoped or re.search(r"\b(class|interface|record|enum)\s+",scoped):
            return
        require(len(code)<=524288 and len(scoped)<=65536)
        for edge in self.edges("java.class:"+owner,"declares"):
            fid=edge["targetId"]
            if not fid.startswith("java.field:"+owner+"#"):
                continue
            field=self.nodes[fid]
            name=field["name"]
            if field["sourceLocation"]!=path or field["producer"]!="java-source" or not re.fullmatch(WORD,name):
                continue
            if not any(name+"." in line for line in method):
                continue
            number=self.witness(edge,path,"java-source",1,len(lines))
            require(len(name)<=256)
            simple=field["fields"]["fieldType"]
            fq=resolve(code,simple,self.nodes)
            if not number or not fq or not re.search(r"\b"+re.escape(simple)+r"\s+"+re.escape(name)+r"\s*[;=]",
                                                     lines[number-1]):
                continue
            interface="java.interface:"+fq
            if interface not in self.nodes:
                continue
            field_row=dict(id=fid,path=path,line=number,type=interface)
            for i,line in enumerate(method):
                if name+"." not in line:
                    continue
                op=receiver(method,name,i)
                if op:
                    yield field_row,op,impl["start"]+i

    def operation(self,impl,field,name,line):
        interface=field["type"]
        path=impl["path"]
        matches=[]
        for e in self.edges(impl["id"],"calls"):
            if not any(x.get("sourcePath")==path and x.get("lineStart")==line==x.get("lineEnd")
                       for x in e["evidence"]):
                continue
            target=e["targetId"]
            if target.startswith("java.method:") and "#"+name+"(" in target:
                if not target.startswith("java.method:"+interface.split(":",1)[1]+"#"):
                    return None
                member=self.member(target)
                if not self.declared(member,"java.interface"):
                    return None
                sites=[s for s in self.direct(e,member) if s["line"]==line]
                if len(sites)!=1:
                    return None
                matches.append(dict(kind="stored_call",methodResolution="must",target=target,
                                    proof=e["id"],confidence=sites[0]["confidence"]))
            elif target==interface:
                if not type_hint(e,interface):
                    return None
                item=e["evidence"][0]
                require(e["generationId"]==self.generation and e["producer"]==item["producer"]=="java-source"
                        and item["precision"]=="EXACT_RANGE" and item["confidence"]=="HEURISTIC")
                matches.append(dict(kind="source_observation",methodResolution="unresolved",hint="HEURISTIC"))
        if len(matches)==1:
            return dict(matches[0],caller=impl["id"],path=path,line=line,name=name)

    def mappings(self,interface):
        possible=[(interface,None)]
        for edge in self.edges(interface,"extends",True):
            child=edge["sourceId"]
            if not child.startswith("java.interface:"):
                continue
            path,lines=self.unit(child)
            n=self.witness(edge,path,"java-source",1,len(lines))
            if n:
                possible.append((child,dict(child=child,parent=interface,path=path,line=n)))
        for api,bridge in possible:
            fq=api.split(":",1)[1]
            repo="springdata.repository:"+fq
            if repo not in self.nodes:
                continue
            path,lines=self.unit(api)
            node=self.nodes[repo]
            if (node["sourceLocation"]!=path or node["producer"]!="spring-data-jpa"
                    or node["fields"].get("testScope") is not False):
                continue
            for edge in self.edges(repo,"repository_for_entity"):
                pos=self.witness(edge,path,"spring-data-jpa",1,len(lines))
                entity=edge["targetId"]
                if not pos or entity!="jpa.entity:"+node["fields"]["entityType"]:
                    continue
                model=self.nodes[entity]
                file=model["sourceLocation"]
                raw=self.source(file,entity)
                require(self.uncertain[file]>len(raw))
                declarations=[i for i,s in enumerate(self.masked[file],1)
                              if re.search(r"\bclass\s+"+re.escape(entity.split(".")[-1])+r"\b",s)]
                if len(declarations)!=1:
                    continue
                if sum(len(re.findall(r"\b(?:class|record|enum|interface)\s+"+WORD,s))
                       for s in self.masked[file])!=1:
                    continue
                decl=declarations[0]
                for link in self.edges(entity,"maps_to"):
                    n=self.witness(link,file,"jpa-hibernate",1,decl)
                    tid=link["targetId"]
                    if not n or not tid.startswith("db.table:") or ";table=u:" not in tid:
                        continue
                    name=tid.split(";table=u:")[-1]
                    t=table_line(raw,1,decl,name)
                    if t:
                        yield dict(repository=dict(id=repo,interface=api,path=path,line=pos,extension=bridge),
                                   entity=dict(id=entity,path=file,line=decl),
                                   table=dict(id=tid,path=file,line=t,mappingLine=n))
