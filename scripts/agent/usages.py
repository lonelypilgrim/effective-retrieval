"""Opt-in Java usages. Keep validated graph proof separate from name matches."""
from pathlib import Path

from callers import Callers, PROPERTIES, validate
from compact import require
from lookup_service import encode, error
from working_tree import scan

FIELDS = {key:PROPERTIES[key] for key in ("name","signature","owner","path","line","maxBytes")}
FIELDS["limit"] = dict(PROPERTIES["limit"], default=20)
FIELDS["textOnly"] = dict(type="boolean", default=False)
TOOL = dict(name="find_usages", description=(
    "Show verified direct Java callers first, then current name matches across all Java files. "
    "Declaration filters affect verification only. Text leads can include other overloads or comments."),
    inputSchema=dict(type="object", required=["name"], properties=FIELDS, additionalProperties=False))


def groups(rows):
    result = []
    for kind,row in rows:
        path = row["path"]
        if not result or (kind,path) != (result[-1]["kind"],result[-1]["path"]):
            result.append(dict(kind=kind,path=path,rows=[]))
        result[-1]["rows"].append({k:v for k,v in row.items() if k!="path"})
    return result


def render(graph, leads, files, limits, limit, budget):
    outcome = graph.get("code",graph["status"])
    meta = dict(graph=outcome, scope="All Java name matches regardless of owner, overload or test scope",
                coverage="open", filesRead=files, limits=limits,
                next="Inspect text leads in source. Use find_callers to page verified calls.")
    if outcome == "ambiguous":
        meta["next"] = "Use find_callers to select a declaration. Only text leads are shown."
    elif graph["status"]=="error":
        meta["next"] = "Check index freshness. Only current text leads are shown."
    for field in ("tree","target","generation","unresolvedCount","diagnostics"):
        if field in graph and (field != "diagnostics" or not (leads or graph.get("sites"))):
            meta[field] = graph[field]

    seen, rows = set(), []
    for kind, lane in (("verified",graph.get("sites",[])),("text",leads)):
        for row in lane:
            coord = row["path"],row["line"]
            if coord not in seen:
                seen.add(coord)
                rows.append((kind,row))
    for count in range(min(limit,len(rows)),0 if rows else -1,-1):
        omitted = len(rows)-count
        incomplete = bool(limits or omitted or graph["status"]=="error")
        page = dict(meta, status="incomplete" if incomplete else ("matches" if rows else "empty"),
                    omitted=omitted, truncated=bool(omitted), groups=groups(rows[:count]))
        if len(encode(page).encode()) <= budget:
            return page
    return error("increase_max_bytes","Increase maxBytes up to 65536 or use find_callers.")


class Usages:
    def __init__(self, root, backend):
        self.root = root
        self.callers = Callers(root,backend)

    def call(self, args, *, observe=None):
        try:
            require(isinstance(args,dict) and args.keys() <= FIELDS.keys())
            require(type(args.get("textOnly",False)) is bool)
            request = {k:v for k,v in args.items() if k!="textOnly"}
            validate(request)
        except (ValueError,KeyError,TypeError):
            return error("invalid_request","Check method name, declaration filters and page bounds.")
        try:
            require(str(Path(self.root).resolve()) == self.root)
            leads,hashes,limits = scan(self.root,args["name"])
        except (OSError,ValueError,RuntimeError):
            return error("scan_failed","Check the local project directory.")
        graph = (dict(status="disabled") if args.get("textOnly")
                 else self.callers.call(request,unpaged=True))
        for path,digest in graph.get("hashes",{}).items():
            if path in hashes and hashes[path] != digest:
                return error("source_changed","Repeat after edits have finished.")
        if observe is not None:
            observe(graph)
        return render(graph,leads,len(hashes),limits,args.get("limit",20),args.get("maxBytes",8192))
