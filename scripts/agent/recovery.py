"""One optional next action. Recovery must never dispatch the suggested request."""
from lookup_service import encode, relative, route
from working_tree import EXCLUDED

STALE = {"retrieval.stale_generation","stale_index","source_changed","tree_changed"}
BAD = {"invalid_request","invalid_cursor","invalid_file_cursor"}
PARTIAL = {"tree_incomplete","declaration_limit","incomplete_response","snapshot_limit","source_unavailable",
           "increase_max_bytes","declaration_unconfirmed"}


def recipe(name,keys,**fixed):
    return dict(name=name,copy=keys,set=fixed)


def excluded(args,page):
    if page.get("mode")!="file" or not page.get("ignoreDotEntries"):
        return False
    query=args.get("query","")
    if page.get("fileMatch")!="exact" and not (page.get("fileMatch")=="glob" and "/" in query):
        return False
    parts = query.split("/")
    return any(part.startswith(".") for part in parts) or any(part in EXCLUDED for part in parts[:-1])


def cause(args,page):
    code=page.get("code")
    signals=set(page.get("diagnostics",[]))|{code,page.get("graph")}
    if code in BAD:
        return "invalid_arguments"
    if STALE & signals:
        return "stale_index"
    if signals & {"extraction.incomplete","incomplete_extraction"}:
        return "incomplete_extraction"
    if "publication_changed" in signals:
        return "stale_index"
    if (signals & {"lookup.score_filtered","source.scope_empty","source.excluded_by_rule",
                   "lookup.scope_mismatch"} or excluded(args,page)):
        return "wrong_scope"
    if (page.get("truncated") or page.get("limits") or page.get("unresolvedCount")
            or "resolve.candidate_scan_truncated" in signals or PARTIAL & signals or (page.get("status")=="incomplete" and "graph" not in page)):
        return "incomplete_search"
    if (page["status"]=="error" or page.get("graph") not in
            (None,"disabled","verified","no_verified_sites","no_target","ambiguous")):
        return "unavailable"
    return "no_match"


def advice(name,args,page,why):
    if page.get("code") in ("tree_changed","tree_incomplete"):
        return page["next"],dict(kind="text_lead",retry=recipe("find_usages",["name"],textOnly=True))
    if why=="invalid_arguments":
        return page.get("next","Check the tool arguments."),{}
    if why in ("unavailable","stale_index","incomplete_extraction"):
        return "Check project and publication status before retrying.",dict(
            kind="status",retry=recipe("er_project",[]))
    if page.get("code") in PARTIAL:
        return page.get("next","Inspect the reported limit."),{}
    if name=="find_callers":
        return "Inspect all Java name matches as unverified text leads.",dict(
            kind="text_lead",retry=recipe("find_usages",["name"],textOnly=True))
    if name=="find_usages":
        return "Try er_lookup in literal mode with the method name as a text lead.",{}
    mode=page.get("mode")
    if excluded(args,page):
        return "Inspect the excluded path directly.",{}
    if why=="incomplete_search":
        return "Check the reported limits and narrow the query.",{}
    if mode=="file" and (args.get("fileMatch") in ("exact","indexed") or page.get("fileMatch")=="glob"):
        return "Try a literal partial path in the working tree.",dict(
            kind="path_lead",retry=recipe("er_lookup",["query"],fileMatch="partial"))
    if mode in ("description","symbol"):
        query=args.get("query","")
        if mode=="symbol" and relative(query) and query.isprintable() and route(query,"auto")[0]=="file":
            return "Try an exact working-tree filename.",dict(
                kind="path_lead",retry=recipe("er_lookup",["query"],fileMatch="exact"))
        return "Try a literal lookup as an unverified lead.",dict(
            kind="text_lead",retry=recipe("er_lookup",["query"],mode="literal"))
    if mode=="file":
        return "Try a shorter fragment of the basename.",{}
    return "Retry with one distinctive literal token.",{}


def recover(name,args,page):
    if "decision" in page or page.get("code") == "invalid_selection":
        return page
    if (name=="er_project" or page.get("cursor") or page.get("fileCursor") or
            page.get("sites") or page.get("rows") or page.get("groups") or page.get("choices")
            or page["status"] not in ("no_candidates","incomplete","error","no_target","no_verified_sites","empty")):
        return page
    args=args if isinstance(args,dict) else {}
    why=cause(args,page)
    hint,extra=advice(name,args,page,why)
    budget=args.get("maxBytes",4096 if name=="er_lookup" else 8192)
    if type(budget) is not int or budget<1024:
        budget=1024
    for note,options in ((hint,extra),(hint,{}),("Check scope.",{})):
        result=dict(page,recovery=dict(cause=why,**options),next=note)
        if len(encode(result).encode())<=budget:
            return result
    return page
