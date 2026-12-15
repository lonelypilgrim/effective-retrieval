"""Bounded projections of complete local retrieval pages. No stored answers."""
import hashlib
import json
import os
import re

from compact import bounded_file
from lookup_service import encode, error
from project import INDEX, MANIFEST, changed

CAP = 1200
OPTIONS = {
    "brief": dict(type="boolean", description="Fit whole citations and next action in 1200 UTF-8 bytes."),
    "detailFor": dict(type="string", pattern="^[0-9a-f]{64}$",
                      description="Replace brief with its detailFor value to retrieve the same page."),
}
COLLECTIONS = ("rows", "choices", "sites", "unresolved", "groups")


def advertise(tool):
    schema = tool["inputSchema"]
    return dict(tool, inputSchema=dict(schema, properties=schema["properties"] | OPTIONS))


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


def render(page, token, budget):
    """Keep the ordinary order, including sites before unresolved caller rows."""
    unavailable = error("brief_unavailable", "Repeat without brief to inspect the ordinary page.")
    if not valid_proofs(page):
        return error("invalid_proof", "Check the index and refresh its evidence.")
    if page["status"] == "error":
        return page if len(encode(page).encode()) <= budget else unavailable
    result = {k:v for k,v in page.items() if k not in COLLECTIONS + ("cursor", "fileCursor")}
    if "target" in page:
        result["target"] = {k:page["target"][k] for k in ("id", "path", "line")}
    if "cursor" in page or "fileCursor" in page:
        result["next"] = "Replace brief with detailFor for the page and cursor."
    if "recovery" in page:
        result["recovery"] = {"cause":page["recovery"]["cause"]}
    items = list(entries(page))
    result.update(detailFor=token, omittedOnPage=len(items))
    for key in COLLECTIONS:
        if key in page:
            result[key] = []
    best = None
    if not items:
        return result if len(encode(result).encode()) <= budget else unavailable
    for key, group, row in items:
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


def request(selection, backend, name, args, ordinary):
    if not isinstance(args,dict) or not OPTIONS.keys() & args.keys():
        return ordinary(args)
    invalid = error("invalid_request", "Use brief or a valid detailFor on a retrieval tool.")
    if (name == "er_project" or type(args.get("brief",False)) is not bool
            or ("brief" in args and "detailFor" in args)):
        return invalid
    detail = args.get("detailFor")
    if "detailFor" in args and (not isinstance(detail,str) or not re.fullmatch("[0-9a-f]{64}",detail)):
        return invalid
    plain = {k:v for k,v in args.items() if k not in OPTIONS}
    if not args.get("brief") and not detail:
        return ordinary(plain)
    if not selection.valid():
        return changed()
    try:
        before = publication(selection)
        page = ordinary(plain)
        if not selection.valid():
            return changed()
        if before != publication(selection):
            return error("publication_changed", "Repeat after indexing completes.")
        if page["status"] == "error" and not detail:
            return render(page, None, CAP)
        token = reference(selection, before, getattr(backend, "native_callers", False) is True,
                          name, plain, page)
        if detail:
            if token != detail or not valid_proofs(page):
                return error("detail_changed", "Restart with brief and check the selected project.")
            return page
        return render(page, token, min(CAP, plain.get("maxBytes", CAP)))
    except (OSError, ValueError):
        return error("publication_unavailable", "Check the publication or retry without brief.")
