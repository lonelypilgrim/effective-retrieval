"""Use pre-existing directed evidence to distinguish repeated source locations."""
import hashlib
import re


def content_hash(text):
    if isinstance(text,str) and len(text)<=256:
        raw=text.encode()
        if len(raw)<=256:
            return "sha256:"+hashlib.sha256(raw).hexdigest()
    return None


def reference(item,path,line,confidence):
    return (item.get("producer")=="java-source" and item.get("precision")=="EXACT_RANGE"
            and item.get("sourcePath")==path and item.get("confidence")==confidence
            and type(item.get("lineStart")) is int and item["lineStart"]==line
            and type(item.get("lineEnd")) is int and item["lineEnd"]==line)


def pair(items,source,masked,path,line,name,token_starts,native):
    """Index by exact expression digest. Never use the incoming order as source order."""
    if (len(items)!=len(token_starts) or not 2<=len(items)<=64 or len(source)>16384
            or "\\u" in source):
        return {}
    expressions={}
    for start in token_starts:
        # Require an ASCII simple receiver, immediate dot and empty argument list.
        if start<2 or masked[start-1]!="." or not masked.startswith(name+"()",start):
            return {}
        pos=start-1
        while pos and (masked[pos-1].isalnum() or masked[pos-1] in "_$"):
            pos-=1
        receiver=masked[pos:start-1]
        if (not re.fullmatch(r"[A-Za-z_$][\w$]*",receiver,re.ASCII)
                or masked[:pos].rstrip().endswith(".") or receiver in ("this","super")):
            return {}
        token=source[pos:start+len(name)+2]
        if token!=receiver+"."+name+"()":
            return {}
        key=content_hash(token)
        if not key or key in expressions:
            return {}
        expressions[key]=start+1
    result={}
    for index,item in items:
        if not reference(item,path,line,"INFERRED"):
            return {}
        key=item.get("contentHash") if native else content_hash(item.get("snippet"))
        if not isinstance(key,str) or key not in expressions:
            return {}
        result[index]=expressions.pop(key)
    return result


def group(edge,target,path,lines,masked,start,end,pattern,native):
    fields=edge["fields"]
    if (fields.get("targetPrecision")!="exact-member" or fields.get("resolutionStrategy")!="exact-member"
            or edge.get("confidence")!="INFERRED" or target["signature"]!=target["name"]+"()"):
        return {}
    by_line={}
    for index,item in enumerate(edge["evidence"]):
        line=item.get("lineStart")
        if type(line) is int and start<=line<=end:
            by_line.setdefault(line,[]).append((index,item))
    result={}
    for line,items in by_line.items():
        if len(items)<2 or (edge["sourceId"]==target["id"] and line==target["line"]):
            continue
        text=masked[line-1]
        if len(text)>16384 or len(items)>64:
            continue
        tokens=[m.start() for m in pattern.finditer(text)]
        if len(tokens)>1:
            result[line]=pair(items,lines[line-1],text,path,line,target["name"],tokens,native)
    return result


def chain(reader,edge,target,pattern):
    """Annotate a lead only. No admission into the call site list."""
    f=edge["fields"]
    if (edge.get("confidence")!="HEURISTIC" or edge.get("producer")!="java-source"
            or not isinstance(edge.get("id"),str) or not edge["id"].strip()
            or f.get("resolutionStrategy")!="method-chain-receiver"
            or f.get("targetPrecision")!="method-chain-receiver" or f.get("targetResolution")!="must"
            or f.get("invocationForm")!="direct" or f.get("callKind")!="method"
            or type(f.get("candidateCount")) is not int or f["candidateCount"]!=1
            or f.get("candidateIds")!=[target["id"]] or len(edge.get("evidence",[]))!=1):
        return {}
    item=edge["evidence"][0]
    line=item.get("lineStart")
    path=f.get("sourcePath")
    if not path or not reference(item,path,line,"HEURISTIC"):
        return {}
    row,_,start,end=reader.method(edge["sourceId"])
    if (row["sourceLocation"]!=path or line>=reader.uncertain[path] or not start<=line<=end or
            (edge["sourceId"]==target["id"] and line==target["line"])):
        return {}
    text=reader.masked[path][line-1]
    matches=list(pattern.finditer(text))
    if len(matches)!=1 or not re.search(r"\)\s*\.\s*$",text[:matches[0].start()]):
        return {}
    return dict(reason="method_chain_receiver",path=path,line=line,confidence="HEURISTIC")
