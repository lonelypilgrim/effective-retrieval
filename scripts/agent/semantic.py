"""Explicit local semantic leads with current, cited method lines."""
import math
import re
import struct
import subprocess
import zlib
from time import monotonic

from compact import plain
from embedding_index import fingerprint
from lookup_service import encode, error


STATEMENT_ENCODERS = ("coderank","qwen")


class Stale(ValueError):
    pass


def advertise(tool,encoder):
    schema = tool["inputSchema"]
    fields = dict(schema["properties"])
    fields["mode"] = dict(fields["mode"],enum=[*fields["mode"]["enum"],"semantic"])
    fields.setdefault("limit",dict(type="integer",minimum=1,maximum=5))
    fields.setdefault("maxBytes",dict(type="integer",minimum=1024,maximum=32768))
    fields.update(cutoff=dict(type="number",minimum=-1,maximum=1),
                  family=dict(type="string",pattern="^[0-9a-f]{32}$"),
                  semanticCursor=dict(type="string",pattern="^[0-9a-f]{32}$"))
    if encoder in STATEMENT_ENCODERS:
        fields["statementWindow"] = dict(type="boolean",enum=[True],
            description="Experimental semantic invocation window. Use alone. Verify in source.")
    if encoder=="coderank":
        fields["statement"] = dict(type="boolean",enum=[True],
                                  description="Optional semantic action and object line hint. Verify in source.")
    description = tool["description"]+" For behavior try mode=semantic, up to five Java method leads. Verify in source."
    return dict(tool,description=description,inputSchema=dict(schema,properties=fields))


def valid(args):
    if ("statement" in args and "statementWindow" in args
            or args.get("statement",True) is not True or args.get("statementWindow",True) is not True):
        return False
    if args.keys()-{"statementWindow","statement","query","mode","cutoff","limit","maxBytes","family","semanticCursor"}:
        return False
    q = args.get("query")
    if not (type(q) is str and 0<len(q)<=1024 and q.isprintable() and q.strip()==q):
        return False
    limit, size, cutoff = args.get("limit",5),args.get("maxBytes",4096),args.get("cutoff",0)
    if not (type(limit) is int and 1<=limit<=5 and type(size) is int and 1024<=size<=32768
            and type(cutoff) in (float,int) and -1<=cutoff<=1):
        return False
    return all(type(args[k]) is str and re.fullmatch("[0-9a-f]{32}",args[k])
               for k in ("family","semanticCursor") if k in args)


def ranked(page,index):
    vector = page.queries[index]
    shape = struct.Struct(f"<{len(vector)//4}f")
    query = shape.unpack(vector)
    pairs = [(math.fsum(map(float.__mul__,query,shape.unpack(row))),doc)
             for row,doc in zip(page.documents,page.snapshot.items,strict=True)]
    return sorted(pairs,key=lambda item:(-item[0],item[1].id))


def preview(doc):
    body = doc.text.split("\n",2)[2]
    line = body.partition("\n")[0]
    text = plain(line[:112])[:112]
    return dict(id=doc.id,path=doc.path,start=doc.start,end=doc.end,preview=text,
                clipped=doc.end>doc.start or text!=line)


def render(page,index,args,*,grouped=True,ordered=None):
    ordered = ranked(page,index) if ordered is None else ordered
    threshold = args.get("cutoff")
    eligible = [(score,d) for score,d in ordered if threshold is None or score>=threshold]
    best = eligible[:20]
    request = {k:v for k,v in args.items() if k not in ("semanticCursor","family")}
    key = fingerprint("methods-v1",request,page.binding,[(d.id,score) for score,d in best])
    groups = {}
    for score,d in best:
        name = d.id.partition("(")[0] if grouped else d.id
        groups.setdefault(name,[]).append((score,d))
    families = {fingerprint("family",key,k)[:32]:v for k,v in groups.items()}
    selected = args.get("family")
    if selected is not None:
        if len(families.get(selected,[]))<2:
            raise Stale()
        items = [(s,d,None,1) for s,d in families[selected]]
    else:
        items = [(group[0][0],group[0][1],handle,len(group)) for handle,group in families.items()]

    def cursor(n):
        return fingerprint("continuation",key,selected,n)[:32]

    start = 0
    if "semanticCursor" in args:
        start = next((i for i in range(1,len(items)) if cursor(i)==args["semanticCursor"]),None)
        if start is None:
            raise Stale()
    limit,size = args.get("limit",5),args.get("maxBytes",4096)
    result = dict(status="candidates" if items else "no_candidates",mode="semantic",
                  scope="indexed Java methods with unique spans",confidence="HEURISTIC",
                  order="dot_desc_id_asc",cutoffInclusive=threshold,candidateLimit=20,
                  candidateCapReached=len(eligible)>20,filtered=len(ordered)-len(eligible),
                  excluded=len(page.snapshot.excluded),rows=[],truncated=len(eligible)>20,
                  next="Verify in source. Empty results do not prove absence.")
    partial = getattr(page,"over_limit",None) is not None
    if partial:
        result.update(coverage=page.counts,next="Verify in source. Use mode=literal for omitted methods.")
    if not items:
        return result
    rows = []
    accepted = None
    for offset,(score,doc,handle,count) in enumerate(items[start:start+limit],start+1):
        row = dict(preview(doc),score=score)
        if count>1:
            row.update(family=handle,overloads=count)
        rows.append(row)
        trial = dict(result,rows=list(rows))
        if offset<len(items):
            trial.update(truncated=True,semanticCursor=cursor(offset))
        if len(encode(trial).encode())>size:
            break
        accepted = trial
    if accepted and (args.get("statement") or args.get("statementWindow")):
        from statement_hint import decorate
        return decorate(accepted,page.snapshot.items,args["query"],size,portable="statementWindow" in args)
    if not accepted and partial:
        return error("row_too_large","Increase maxBytes or use mode=literal.")
    return accepted or error("row_too_large","Increase maxBytes or narrow the request.")


def available(store,selection):
    deadline = monotonic()+15
    try:
        if str(store.root)!=str(selection.root) or not selection.valid():
            return False
        ready = store.query(("local semantic readiness",),cancelled=lambda:monotonic()>=deadline,
                            project=lambda page,check:bool(page.documents and page.queries))
        return ready is True and selection.valid() and monotonic()<deadline
    except Exception:
        # Optional local discovery must not prevent listing unrelated tools.
        return False


def suggest(store,selection,args,*,renderer=None):
    if renderer is None:
        renderer = render
    if (not valid(args) or ("statement" in args and store.encoder!="coderank")
            or ("statementWindow" in args and store.encoder not in STATEMENT_ENCODERS)):
        return error("invalid_request","Use a behavior query, limit 1–5 and valid semantic fields.")
    q = args["query"]
    if re.fullmatch(r"[\w$]+(?:[.#][\w$]+)*(?:\([^()]*\))?",q):
        return error("identifier","Use mode=symbol for an identifier or mode=literal for text.")
    if str(store.root)!=str(selection.root) or not selection.valid():
        return error("project_changed","Reopen the selected project.")
    try:
        result = store.query((q,),project=lambda page,check:renderer(page,0,args))
    except Stale:
        return error("stale_reference","Repeat the original semantic query without handles.")
    except (ValueError,OSError,KeyError,TypeError,IndexError,AttributeError,RuntimeError,OverflowError,EOFError,struct.error,zlib.error,subprocess.SubprocessError):
        return error("semantic_unavailable","Check the private index and grant or use mode=description.")
    if not selection.valid():
        return error("project_changed","Reopen the selected project.")
    return result
