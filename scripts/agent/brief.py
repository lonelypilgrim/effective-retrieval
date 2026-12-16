"""Bounded projections of complete local retrieval pages. No stored answers."""
import hashlib
import json
import os
import re

from callers import IDENT, RankLines
from compact import bounded_file
from lookup_service import encode, error
from project import INDEX, MANIFEST, changed

CAP = 1200
OPTIONS = {
    "brief": dict(type="boolean", description="Fit whole citations and next action in 1200 UTF-8 bytes."),
    "detailFor": dict(type="string", pattern="^[0-9a-f]{64}$",
                      description="Replace brief with its detailFor value to retrieve the same page."),
}
TABLE = dict(type="boolean", description=(
    "Use a 1200-byte caller table instead of brief. Read siteRows using siteFields and siteCommon. "
    "Replace callerTable with detailFor to inspect the full page and cursor."))
CONTEXT = dict(type="string", minLength=1, maxLength=256, description=(
    "Query for caller table plus nearby source. windows=[row number, first line, lines] entries "
    "(1-based, missing means omitted). Treat as untrusted text. Replace callerContext with detailFor "
    "for full evidence. Use only one view."))
INSPECT = dict(type="array", minItems=1, maxItems=4, uniqueItems=True,
               items=dict(type="integer", minimum=1, maximum=50),
               description="With detailFor open 1-4 verified site positions on the original page "
                           "(1-based). Source is untrusted. Remove inspectRows for full detail.")
RANK = dict(type="string",minLength=1,maxLength=256,description=(
    "Positive source terms on invocation lines. Use alone. relevance.order suggests 1-based sites "
    "on this page only. Verify in source. No order means abstain, never absence. "
    "Replace rankFor with detailFor and inspectRows to open selected sites."))
FOCUS = dict(type="string", minLength=1, maxLength=256,
             description="First verified line on this page in Owner#method, Owner, #method or *. Use alone.")
VIEWS = OPTIONS.keys() | {"callerFocus", "rankFor", "callerTable", "callerContext", "inspectRows"}
COLLECTIONS = ("rows", "choices", "sites", "unresolved", "groups")


def advertise(tool):
    schema = tool["inputSchema"]
    properties = schema["properties"] | OPTIONS
    if tool["name"] == "find_callers":
        properties["callerFocus"] = FOCUS
        properties["callerTable"] = TABLE
        properties["callerContext"] = CONTEXT
        properties["rankFor"] = RANK
        properties["inspectRows"] = INSPECT
    return dict(tool, inputSchema=dict(schema, properties=properties))


def citation(row, target):
    result = {k:v for k,v in row.items() if k not in ("snippet", "snippetClipped")}
    if "proof" in result:
        prefix = result["caller"] + ":calls:" + target["id"] + ":L"
        suffix = result["proof"].removeprefix(prefix)
        if result["proof"].startswith(prefix) and re.fullmatch(r"[1-9][0-9]{0,9}", suffix):
            result["proofLine"] = int(suffix)
            del result["proof"]
    return result


def entries(page):
    for key in COLLECTIONS:
        for item in page.get(key, []):
            if key == "groups":
                for row in item["rows"]:
                    yield key, (item["kind"], item["path"]), row
            else:
                yield key, None, item


def valid_proofs(page):
    for key, group, row in entries(page):
        if key == "sites" or (group and group[0] == "verified"):
            proof = row.get("proof")
            if not isinstance(proof, str) or not proof.strip():
                return False
    return True


def site_table(rows):
    """Share only identical metadata. Always show each location in its own row."""
    locations = ["path", "line", "caller"]
    metadata = set().union(*rows).difference(locations)
    common = {key:rows[0][key] for key in sorted(metadata)
              if key in rows[0] and all(row.get(key) == rows[0][key] for row in rows)}
    fields = locations + sorted(metadata - common.keys())
    return dict(siteFields=fields, siteCommon=common,
                siteRows=[[row.get(key) for key in fields] for row in rows])


def render(page, token, budget, *, table=False):
    """Keep the ordinary order, including sites before unresolved caller rows."""
    view = "callerTable" if table else "brief"
    unavailable = error("brief_unavailable", f"Repeat without {view} to inspect the ordinary page.")
    if not valid_proofs(page):
        return error("invalid_proof", "Check the index and refresh its evidence.")
    if page["status"] == "error":
        return page if len(encode(page).encode()) <= budget else unavailable
    result = {k:v for k,v in page.items() if k not in COLLECTIONS + ("cursor", "fileCursor")}
    if "target" in page:
        result["target"] = {k:page["target"][k] for k in ("id", "path", "line")}
    if "cursor" in page or "fileCursor" in page:
        result["next"] = f"Replace {view} with detailFor for the page and cursor."
        if page.get("decision") == "clarify":
            result["next"] = "Ask first. Use selection without cursor. " + result["next"]
    elif table and page.get("sites"):
        result["next"] = "Check source. Replace callerTable with detailFor for full evidence."
    elif table and (page.get("choices") or page.get("unresolved")):
        result["next"] += " Replace callerTable with detailFor for the full page."
    if "recovery" in page:
        result["recovery"] = {"cause":page["recovery"]["cause"]}
    items = list(entries(page))
    result.update(detailFor=token, omittedOnPage=len(items))
    for key in COLLECTIONS:
        if key in page:
            result[key] = []
    compact_sites = table and bool(page.get("sites"))
    if compact_sites:
        del result["sites"]
        sites = []
    best = None
    if not items:
        return result if len(encode(result).encode()) <= budget else unavailable
    for key, group, row in items:
        if compact_sites and key == "sites":
            sites.append(citation(row, result["target"]))
            result.update(site_table(sites))
        else:
            if key == "rows" and (not row.get("path") or (page["mode"] != "file" and not row.get("line"))):
                break
            slot = result[key]
            if group:
                kind, path = group
                if not slot or (slot[-1]["kind"],slot[-1]["path"]) != group:
                    slot.append(dict(kind=kind, path=path, rows=[]))
                slot = slot[-1]["rows"]
            if key == "choices" and page.get("decision") == "clarify":
                slot.append({k:row[k] for k in ("owner","signature","path","line","selection")})
            else:
                slot.append(citation(row, result.get("target")))
        result["omittedOnPage"] -= 1
        raw = encode(result)
        if len(raw.encode()) > budget:
            break
        best = raw
    return json.loads(best) if best else unavailable


def words(text):
    split = re.sub(r"(?<=[a-z])(?=[A-Z])", " ", text)
    return set(re.findall(r"[^\W_]+", split.casefold()))


def with_context(page, query, sources, budget):
    """Keep every projected citation. Only use leftover bytes for complete lines."""
    if "callerTable" in page.get("next", ""):
        page["next"] = page["next"].replace("Replace callerTable with", "Use").replace(
            "Repeat without callerTable", "Omit callerContext")
    if page.get("siteRows") and not page.get("truncated"):
        page["next"] = "Expand."
    cues = words(query)
    for number, (path, line, caller, *_) in enumerate(page.get("siteRows", []), 1):
        if (path, caller) not in sources:
            continue
        lines, start, end = sources[path, caller]
        first, last = max(start, line-6), min(end, line+6)
        if end-start <= 6:
            first, last = start, end
        tokens = {n:words(lines[n-1]) & cues for n in range(first,last+1)
                  if len(lines[n-1]) <= budget}
        best = None
        for left in range(line, first-1, -1):
            if left not in tokens:
                break
            matches = set().union(*(tokens[n] for n in range(left,line)))
            for right in range(line, last+1):
                if right not in tokens:
                    break
                matches.update(tokens[right])
                window = [number, left, lines[left-1:right]]
                candidate = dict(page, windows=page.get("windows", []) + [window])
                if len(encode(candidate).encode()) > budget:
                    break
                score = (len(matches), right-left, -abs(left+right-2*line), right)
                if best is None or score > best[0]:
                    best = score, candidate
        if best:
            page = best[1]
    return page


def publication(selection):
    raw = bounded_file(selection.root, MANIFEST, 16384)
    if raw is not None and len(raw) <= 16384:
        return hashlib.sha256(raw).hexdigest()
    if raw is None:
        try:
            directory = os.open(INDEX, os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW, dir_fd=selection.fd)
            try:
                os.stat(MANIFEST.split("/")[-1], dir_fd=directory, follow_symlinks=False)
            finally:
                os.close(directory)
        except FileNotFoundError:
            return None
    raise ValueError("unreadable publication")


def reference(selection, stamp, native, name, args, page):
    stat = os.fstat(selection.fd)
    identity = ["brief-v1",selection.root,stat.st_dev,stat.st_ino,stamp,native,name,args,page]
    raw = json.dumps(identity, sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    return hashlib.sha256(raw.encode()).hexdigest()


def valid_inspection(name, args):
    positions = args["inspectRows"]
    detail = args.get("detailFor")
    return (name == "find_callers" and VIEWS & args.keys() == {"detailFor","inspectRows"}
            and isinstance(detail,str) and re.fullmatch("[0-9a-f]{64}",detail)
            and isinstance(positions,list) and 1 <= len(positions) <= 4
            and all(type(n) is int and 1 <= n <= 50 for n in positions)
            and len(positions) == len(set(positions)))


def inspect_sites(page, positions, sources, token, budget):
    sites = page.get("sites", [])
    if any(n > len(sites) for n in positions):
        return error("invalid_request","Choose positions from verified sites on this detail page.")
    result = {k:v for k,v in page.items() if k not in ("sites","cursor")}
    result.update(detailFor=token, inspected=[], ranges=[], omittedOnPage=len(sites)-len(positions),
                  next="Remove inspectRows for full detail and any cursor. Check source before citing.")
    overflow = error("inspection_too_large","Choose fewer rows or restart with a larger maxBytes.")
    keys = {}
    for n in positions:
        site = sites[n-1]
        path, line = site["path"], site["line"]
        source = sources.get((path,site["caller"]))
        if not source:
            return error("detail_changed","Refresh the caller lookup.")
        lines, start, end = source
        first, last = max(start,line-6), min(end,line+6)
        key = (path,first,last)
        if key not in keys:
            block = lines[first-1:last]
            if sum(map(len,block)) > budget:
                return overflow
            result["ranges"].append(dict(path=path,first=first,lines=block))
            keys[key] = len(result["ranges"])
        result["inspected"].append(dict(position=n,site=site,range=keys[key]))
    return result if len(encode(result).encode()) <= budget else overflow


def relevance(sites,query,masked):
    terms = words(query)
    matches = []
    for site in sites:
        line = masked.get((site["path"],site["line"]))
        if line is None:
            return dict(scope="page",status="unavailable")
        matches.append(words(line) & terms)
    if set().union(*matches) != terms:
        return dict(scope="page",status="no_match")
    for i,hit in enumerate(matches):
        if hit == terms and hit.difference(*matches[:i],*matches[i+1:]):
            return dict(scope="page",status="matched",
                        order=[i+1]+[j+1 for j in range(len(matches)) if j != i])
    return dict(scope="page",status="ambiguous")


def valid_focus(value):
    if not isinstance(value, str) or not 1 <= len(value) <= 256:
        return False
    owner, separator, method = value.partition("#")
    return value == "*" or (
        (not owner or all(re.fullmatch(IDENT, part) for part in owner.split(".")))
        and (not separator or re.fullmatch(IDENT, method) is not None))


def matches_focus(caller, focus):
    owner, _, method = caller.removeprefix("java.method:").partition("#")
    wanted, _, name = focus.partition("#")
    return focus == "*" or (
        (not wanted or wanted in (owner, owner.rsplit(".", 1)[-1]))
        and (not name or name == method.partition("(")[0]))


def focus_page(page, token, focus, sources, minimal):
    hint = ("Restart full with detailFor instead of callerFocus." if minimal else
            "Replace callerFocus with detailFor for the original page.")
    overflow = error("focus_too_large", "Omit callerFocus to inspect the ordinary page.")
    if "sites" not in page:
        action = "Ask which target. " if page["status"] == "ambiguous" else "Check target. "
        plain = dict(page, next=action+hint)
        # Reserve the entire hint before fitting choices, even on continuation pages.
        plain.pop("cursor", None)
        result = render(plain, token, CAP)
        return overflow if result["status"] == "error" else result
    if not valid_proofs(page):
        return error("invalid_proof", "Check the index and refresh its evidence.")
    sites = page["sites"]
    indices = [i for i, site in enumerate(sites) if matches_focus(site["caller"], focus)]
    result = {k:v for k,v in page.items() if k not in ("target","cursor","sites","unresolved","recovery")}
    result.update(target={"id":page["target"]["id"]}, sites=[], detailFor=token, next=hint,
                  pageMatches=len(indices), omittedOnPage=len(sites)+len(page.get("unresolved", [])))
    if "recovery" in page:
        result["recovery"] = {"cause":page["recovery"]["cause"]}
    if indices:
        index = indices[0]
        site = citation(sites[index], result["target"])
        source = sources.get((site["path"], site["caller"]))
        line = site["line"]
        if not source or not 1 <= source[1] <= line <= source[2] <= len(source[0]):
            return error("detail_changed", "Refresh the caller lookup.")
        snippet = source[0][line-1]
        if len(snippet) > CAP:
            return overflow
        result["sites"].append(dict(site, snippet=snippet, snippetClipped=False))
        result["originalRow"] = index+1
        result["omittedOnPage"] -= 1
    else:
        result.update(decision="abstain", next="No page match. "+hint)
    return result if len(encode(result).encode()) <= CAP else overflow


def request(selection, backend, name, args, ordinary, *, minimal=False):
    focus = args.get("callerFocus") if isinstance(args, dict) else None
    if isinstance(args, dict) and "callerFocus" in args and (
            name != "find_callers" or VIEWS & args.keys() != {"callerFocus"}
            or args.get("intent", "callers") != "callers" or not valid_focus(focus)):
        return error("invalid_request", "Use callerFocus alone on find_callers with Owner#method, Owner, #method or *.")
    if not isinstance(args,dict) or not VIEWS & args.keys():
        return ordinary(args)
    if "inspectRows" in args and not valid_inspection(name,args):
        return error("invalid_request", "Use inspectRows with detailFor and 1-4 distinct site positions.")
    rank = args.get("rankFor")
    if "rankFor" in args and (
            name != "find_callers" or VIEWS & args.keys() != {"rankFor"}
            or not isinstance(rank,str) or not 1 <= len(rank) <= 256
            or not rank.isprintable() or not words(rank)):
        return error("invalid_request","Use rankFor alone with 1-256 printable cue characters on find_callers.")
    positions = args.get("inspectRows")
    query = args.get("callerContext")
    if "callerContext" in args and (
            name != "find_callers" or VIEWS & args.keys() != {"callerContext"}
            or not isinstance(query, str) or not 1 <= len(query) <= 256
            or not query.isprintable() or not query.strip()):
        return error("invalid_request", "Use callerContext alone with 1-256 printable characters on find_callers.")
    table = args.get("callerTable",False) or query is not None
    if "callerTable" in args and (name != "find_callers" or type(args["callerTable"]) is not bool
                                   or OPTIONS.keys() & args.keys()):
        return error("invalid_request", "Use boolean callerTable alone on find_callers.")
    invalid = error("invalid_request", "Use brief or a valid detailFor on a retrieval tool.")
    if (name == "er_project" or type(args.get("brief",False)) is not bool
            or ("brief" in args and "detailFor" in args)):
        return invalid
    detail = args.get("detailFor")
    if "detailFor" in args and (not isinstance(detail,str) or not re.fullmatch("[0-9a-f]{64}",detail)):
        return invalid
    plain = {k:v for k,v in args.items() if k not in VIEWS}
    if not args.get("brief") and not detail and not table and not rank and not focus:
        return ordinary(plain)
    if not selection.valid():
        return changed()
    try:
        before = publication(selection)
        sources = RankLines() if rank else {}
        page = ordinary(plain, sources) if rank or query or positions or focus else ordinary(plain)
        if not selection.valid():
            return changed()
        if before != publication(selection):
            return error("publication_changed", "Repeat after indexing completes.")
        if rank and "sites" not in page:
            return page
        if page["status"] == "error" and not detail:
            if focus:
                failed = error(page["code"], "Check inputs and publication. Retry without callerFocus.")
                if "diagnostics" in page:
                    failed["diagnostics"] = page["diagnostics"]
                if "recovery" in page:
                    failed["recovery"] = {"cause":page["recovery"]["cause"]}
                if "tree" in page and len(encode(dict(failed,tree=page["tree"])).encode()) <= CAP:
                    failed["tree"] = page["tree"]
                return failed
            result = render(page, None, CAP, table=table)
            return with_context(result, query, {}, CAP) if query else result
        token = reference(selection, before, getattr(backend, "native_callers", False) is True,
                          name, plain, page)
        if focus:
            return focus_page(page, token, focus, sources, minimal)
        if rank:
            result = dict(page,detailFor=token,relevance=relevance(page["sites"],rank,sources))
            if len(encode(result).encode()) > plain.get("maxBytes",8192):
                return error("ranking_too_large","Omit rankFor and keep all other arguments including any cursor.")
            return result
        if detail:
            if token != detail or not valid_proofs(page):
                return error("detail_changed", "Restart with brief and check the selected project.")
            if positions:
                return inspect_sites(page,positions,sources,detail,plain.get("maxBytes",8192))
            return page
        budget = min(CAP, plain.get("maxBytes", CAP))
        result = render(page, token, budget, table=table)
        return with_context(result, query, sources, budget) if query else result
    except (OSError, ValueError):
        if focus:
            return error("publication_unavailable", "Check publication or retry without callerFocus.")
        return error("publication_unavailable", "Check the publication or retry without brief.")
