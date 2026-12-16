"""Opt-in current Java literal pages for trusted, stable working trees."""
from collections import deque
from hashlib import sha256
import heapq
import io
import re
import unicodedata

import working_tree as tree
from compact import bounded_file
from lookup_service import encode, error, relative


FIELDS = {
    "sourceScope":dict(type="string",maxLength=1024,
                       description="With literal mode search Java under a relative file, directory or ."),
    "sourceCursor":dict(type="string",description="Continue the same scoped search."),
    "expandMatch":dict(type="string",description="Show one scoped match with two adjacent lines per side."),
}
TOKEN = re.compile(r"(0|[1-9][0-9]{0,4})\.[0-9a-f]{24}")
STALE = "Restart scoped search without a cursor or expansion."
RETRY = "Restart with larger maxBytes up to 32768, or inspect directly."


def advertise(tool):
    schema = tool["inputSchema"]
    fields = dict(schema["properties"], **FIELDS)
    fields.setdefault("limit",dict(type="integer",minimum=1,maximum=20))
    fields.setdefault("maxBytes",dict(type="integer",minimum=1024,maximum=32768))
    for key,hint in (("limit","Scoped default 20, ordinary default 5."),
                     ("maxBytes","Scoped default 1200, ordinary default 4096.")):
        fields[key]=dict(fields[key],description=hint)
        fields[key].pop("default",None)
    return dict(tool,inputSchema=dict(schema,properties=fields))


def valid(args):
    if args.keys()-FIELDS.keys()-{"query","mode","limit","maxBytes"} or args.get("mode")!="literal":
        return False
    q,scope = args.get("query"),args.get("sourceScope")
    count,size = args.get("limit",20),args.get("maxBytes",1200)
    if not (isinstance(q,str) and q.strip() and len(q)<=1024 and q.splitlines()==[q] and "\0" not in q
            and isinstance(scope,str) and len(scope)<=1024 and scope.isprintable()
            and type(count) is int and 1<=count<=20 and type(size) is int and 1024<=size<=32768):
        return False
    if scope!="." and (not relative(scope) or len(scope.split("/"))>tree.MAX_DEPTH
                       or any(p.startswith(".") or p in tree.EXCLUDED for p in scope.split("/"))):
        return False
    try:
        q.encode()
    except UnicodeError:
        return False
    keys=args.keys() & {"sourceCursor","expandMatch"}
    return len(keys)<=1 and all(isinstance(args[k],str) and TOKEN.fullmatch(args[k]) for k in keys)


def safe(text):
    if text.isascii():
        return not re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]",text)
    return all(c in "\t\r\n" or unicodedata.category(c)[0]!="C" and c not in "\u2028\u2029" for c in text)


def lines(text):
    return enumerate(io.StringIO(text,newline=None),1)


def observe(root,scope,query):
    warnings=set()
    paths=[p for p in tree.paths(root,warnings,scope=scope) if p.endswith(".java")]
    if not paths or "entries" in warnings:
        raise ValueError("scope")
    digests={}
    fingerprint=sha256(encode(paths).encode())
    def candidates():
        remaining=tree.MAX_TOTAL
        for pos,path in enumerate(paths):
            data=bounded_file(root,path,min(remaining,tree.MAX_FILE))
            if data is None:
                warnings.add("inaccessible")
                fingerprint.update(b"-")
                continue
            digest=sha256(data).digest()
            fingerprint.update(b"+"+digest)
            remaining-=len(data)
            if remaining<0:
                warnings.add("bytes")
                break
            if len(data)>tree.MAX_FILE or b"\0" in data:
                warnings.add("unsupported_file")
                continue
            try:
                text=data.decode()
            except UnicodeError:
                warnings.add("encoding")
                continue
            if not safe(text):
                warnings.add("unsafe_text")
                continue
            digests[path]=digest
            ordinal=0
            for number,line in lines(text):
                if query in line:
                    if ordinal>=100:
                        warnings.add("matches")
                        break
                    yield ordinal,pos,number
                    ordinal+=1

    chosen=heapq.nsmallest(tree.MAX_MATCHES+1,candidates())
    if len(chosen)>tree.MAX_MATCHES:
        warnings.add("matches")
        chosen.pop()
    return ([(paths[i],n) for _,i,n in chosen],digests,sorted(warnings),fingerprint.hexdigest())


def window(root,path,n,digest):
    data=bounded_file(root,path,tree.MAX_FILE)
    if data is None or sha256(data).digest()!=digest:
        raise ValueError("changed")
    context=deque(maxlen=5)
    for i,line in lines(data.decode()):
        if i>=n-2:
            context.append(line.removesuffix("\n"))
        if i>=n+2:
            break
    return max(n-2,1),list(context)


def render(root,params,observation):
    scope,q,limit,budget,cursor,expand=params
    hits,digests,warnings,stamp=observation
    total=len(hits)
    salt=sha256(encode([root,scope,q,limit,budget,stamp,warnings]).encode())

    def token(kind,index):
        key=salt.copy()
        key.update(f"{kind}/{index}".encode())
        return f"{index}."+key.hexdigest()[:24]

    offset=0
    if cursor or expand:
        offset=int((cursor or expand).split(".")[0])
        if (offset>=total or (cursor and not offset)
                or (cursor or expand)!=token("page" if cursor else "row",offset)):
            return error("stale_search",STALE)

    def page(rows,end,skipped=0):
        remaining=total-end if not expand else total-1
        result=dict(status="incomplete" if warnings or skipped else "matches" if total else "no_candidates",
                    scope="current Java text",confidence="text",observed=total,rows=rows,
                    remaining=remaining,skipped=skipped,diagnostics=warnings,
                    truncated=bool(warnings or remaining or skipped),next="Check scope. No proof of absence.")
        if remaining and not expand:
            result.update(sourceCursor=token("page",end),next="Repeat with sourceCursor.")
        if skipped:
            result["next"]=RETRY
        if len(encode(result).encode())<=budget:
            return result
        groups=[]
        for row in rows:
            if not groups or row["path"]!=groups[-1]["path"]:
                groups.append(dict(path=row["path"],rows=[]))
            groups[-1]["rows"].append({k:v for k,v in row.items() if k!="path"})
        if len(groups)<len(rows):
            del result["rows"]
            result["groups"]=groups
            if len(encode(result).encode())<=budget:
                return result
        return None

    oversized=error("increase_max_bytes",RETRY)
    if not hits:
        return page([],0) or oversized
    rows=[]
    accepted=None
    context=[] if not cursor and total<=limit else None
    for i in range(offset,min(total,offset+limit)):
        path,n=hits[i]
        start,block=window(root,path,n,digests[path])
        snippet=block[n-start]
        row=dict(path=path,line=n,snippet=snippet,expandMatch=token("row",i))
        if expand:
            if sum(map(len,block))>budget:
                return oversized
            return page([dict(row,start=start,lines=block)],i+1) or oversized
        trial=page(rows+[row],i+1) if len(snippet)<=budget else None
        if trial is None:
            if accepted is not None:
                return accepted
            return page([],i+1,1) or oversized
        rows.append(row)
        accepted=trial
        if context is not None:
            if sum(map(len,block))>budget:
                context=None
            else:
                context.append(dict(row,start=start,lines=block))
    if context is not None:
        return page(context,total) or accepted
    return accepted


def search(selection,args):
    if not isinstance(args,dict) or not valid(args):
        return error("invalid_request","Use literal mode, query, sourceScope and at most one page or expansion token.")
    if not selection.valid():
        return error("stale_search",STALE)
    root=selection.root
    params=(args["sourceScope"],args["query"],args.get("limit",20),args.get("maxBytes",1200),
            args.get("sourceCursor"),args.get("expandMatch"))
    try:
        observed=observe(root,*params[:2])
    except (OSError,ValueError):
        if params[-2] or params[-1]:
            return error("stale_search",STALE)
        return error("scope_unavailable","Check the relative Java scope or narrow the directory.")
    try:
        response=render(root,params,observed)
        if observed==observe(root,*params[:2]) and selection.valid():
            return response
    except (OSError,ValueError):
        pass
    return error("stale_search",STALE)
