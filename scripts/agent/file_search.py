"""Deterministic file discovery over a bounded working tree."""
from fnmatch import fnmatchcase
import hashlib

from lookup_service import encode, error
import working_tree


def glob(parts, path):
    # Keep possible path offsets per pattern component, without recursive expansion.
    names = path.split("/")
    if len(parts)==1:
        return fnmatchcase(names[-1],parts[0])
    offsets={0}
    for part in parts:
        if part=="**":
            offsets=range(min(offsets),len(names)+1)
        else:
            offsets={i+1 for i in offsets if i<len(names) and fnmatchcase(names[i],part)}
        if not offsets:
            return False
    return len(names) in offsets


def matches(query, rule, inventory):
    pattern=query.replace("[","[[]").split("/")
    ranked=[]
    for path in inventory:
        exact = path==query or path.endswith("/"+query)
        if rule=="glob":
            if not glob(pattern,path):
                continue
        elif not exact and (rule=="exact" or query not in path):
            continue
        ranked.append((0 if path==query else 1 if exact else 2,path))
    return [p for _,p in sorted(ranked)]


def page(root,query,args,limit,budget):
    rule=args.get("fileMatch","auto")
    if rule=="auto":
        rule="glob" if "*" in query or "?" in query else "partial"
    limits=set()
    names=matches(query,rule,working_tree.paths(root,limits))
    meta=dict(mode="file",fileMatch=rule,scope="working tree, regular files only",
              excludedDirectories=sorted(working_tree.EXCLUDED),ignoreDotEntries=True,
              followsLinks=False,usesGitignore=False,diagnostics=sorted(limits),observed=len(names))
    seed=hashlib.sha256(encode([root,query,limit,budget,meta]).encode())
    for name in names:
        seed.update(b"\0"+name.encode())

    def token(position):
        value=seed.copy()
        value.update(b"\0"+str(position).encode())
        return str(position)+"."+value.hexdigest()

    start=0
    if "fileCursor" in args:
        cursor=args["fileCursor"]
        prefix=cursor.split(".",1)[0]
        if prefix.isascii() and prefix.isdecimal():
            start=int(prefix)
        if not 0<start<len(names) or cursor!=token(start):
            return error("invalid_file_cursor","Restart the same file search without fileCursor.")
    for end in range(min(len(names),start+limit),start if names else -1,-1):
        remaining=len(names)-end
        result=dict(meta,rows=[dict(path=p) for p in names[start:end]],remaining=remaining,
                    truncated=bool(remaining or limits),
                    status="incomplete" if limits else ("matches" if names else "no_candidates"),
                    next="Check scan diagnostics." if limits else "Open the selected file." if names else
                         "Try a partial basename and check the exclusions.")
        if remaining:
            result.update(fileCursor=token(end),next="Repeat the same request with fileCursor.")
        if len(encode(result).encode())<=budget:
            return result
    return error("increase_max_bytes","Restart without fileCursor and raise maxBytes up to 32768.")
