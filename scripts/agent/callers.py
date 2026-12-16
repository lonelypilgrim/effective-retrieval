"""One agent request for direct Java callers using an ER publication."""
from pathlib import Path
import re
import zlib

import decisions
import symbols
from decisions import digest
from working_tree import compare_tree
from caller_evidence import link_health, published_hashes, Evidence, NativeEvidence, Unavailable, publication
from compact import IndexUnavailable, merge_flat_row, require
from lookup_service import StaleResponse, check_binding, codes, encode, error, relative

PROPERTIES = {
    **decisions.FIELDS,
    "name": dict(type="string", description="Case-sensitive Java method name"),
    "owner": dict(type="string", description="Simple or qualified owner"),
    "signature": dict(type="string", description="Include the method name, e.g. save(int). Omit signature if unknown."),
    "scope": dict(type="string", enum=["all","tests","production"], default="all"),
    "path": dict(type="string", description="Declaration path with line"),
    "line": dict(type="integer", minimum=1, description="Declaration name line with path"),
    "limit": dict(type="integer", minimum=1, maximum=50, default=10),
    "maxBytes": dict(type="integer", minimum=2048, maximum=65536, default=8192),
    "cursor": dict(type="string", description="Repeat unchanged request with this continuation"),
}
TOOL = dict(name="find_callers", description=(
    "Find direct Java method callers and test invocation lines. Pass name, optionally owner and signature. "
    "Use scope=tests for tests. Verified static locations only, coverage may be incomplete."),
    inputSchema=dict(type="object", required=["name"], properties=PROPERTIES, additionalProperties=False))
IDENT = r"[A-Za-z_$][\w$]*"


def validate(args):
    require(isinstance(args, dict) and args.keys() <= PROPERTIES.keys())
    for key, value in args.items():
        if PROPERTIES[key]["type"] == "string":
            require(isinstance(value,str) and 0 < len(value) <= 2048 and value.isprintable())
        else:
            require(type(value) is int and PROPERTIES[key]["minimum"] <= value <= PROPERTIES[key].get("maximum",2**31))
    require(re.fullmatch(IDENT,args["name"]))
    if "owner" in args:
        require(all(re.fullmatch(IDENT,part) for part in args["owner"].split(".")))
    if "signature" in args:
        require(re.fullmatch(re.escape(args["name"])+r"\([^()]*\)",args["signature"]))
    require(("path" in args) == ("line" in args))
    if "path" in args:
        require(relative(args["path"]))
    require(args.get("scope","all") in PROPERTIES["scope"]["enum"])
    decisions.validate(args)


def signature_repair(args):
    """Validate the proposed shape only. Never reflect values or dispatch a retry."""
    if not isinstance(args,dict) or {"selection","cursor"} & args.keys():
        return None
    name, suffix = args.get("name"), args.get("signature")
    if not isinstance(name,str) or not isinstance(suffix,str) or not suffix.startswith("("):
        return None
    try:
        validate(dict(args,signature=name+suffix))
    except (ValueError,KeyError,TypeError):
        return None
    page = error("invalid_request","Prepend name to signature, e.g. save(int). Keep other arguments and resubmit.")
    page["repair"] = dict(tool="find_callers",field="signature",prependFrom="name",preserveOtherArguments=True)
    return page


def candidate(row):
    target = row["callerTarget"]
    owner, signature = target["owner"], target["signature"]
    qualified = owner+"#"+signature
    require(qualified == row["qualifiedName"] and row["artifactId"] == "java.method:"+qualified)
    require(row["kind"] == "java.method" and row["confidence"] in ("EXACT","INFERRED"))
    require(signature.startswith(row["name"]+"(") and signature.endswith(")"))
    loc = row["location"]
    require(relative(loc["path"]) and type(loc["startLine"]) is int and type(loc["endLine"]) is int)
    require(0 < loc["startLine"] <= loc["endLine"])
    return dict(id=row["artifactId"], name=row["name"], owner=owner, signature=signature,
                path=loc["path"], start=loc["startLine"], end=loc["endLine"])


def inventory(backend, name, generation, exact=False):
    token, seen, rows, remaining = "first", set(), [], None
    for _ in range(16):
        require(isinstance(token,str) and token and token not in seen)
        seen.add(token)
        body, _, _ = backend.call_tool("resolve_symbol",dict(
            name=name, callerTargets=True, callerPage=token, limit=50))
        diagnostics = codes(body)
        require(body["generationId"] == generation and body["freshness"] == "CURRENT")
        if "resolve.candidate_scan_truncated" in diagnostics or body.get("truncation"):
            raise IndexUnavailable("resolve.candidate_scan_truncated")
        require(sum(k in body for k in ("unique","candidates","noExactMatch"))==1)
        if exact:
            require("unique" in body)
        if "candidates" not in body:
            require(not rows and not body.get("nextCallerPage") and not body.get("truncated")
                    and not body.get("omittedCount"))
            if "unique" in body:
                return [candidate(body["unique"])]
            require(body["noExactMatch"] is True)
            return []
        members, omitted = body["candidates"], body["omittedCount"]
        require(isinstance(members,list) and 1 <= len(members) <= 50)
        require(type(omitted) is int and omitted >= 0 and body["truncated"] is (omitted>0))
        require(remaining is None or remaining == len(members)+omitted)
        remaining = omitted
        for part in members:
            row = merge_flat_row(body.get("candidatesDefaults",{}),part)
            require(type(row["rank"]) is int and row["rank"] == len(rows)+1)
            rows.append(candidate(row))
        token = body.get("nextCallerPage")
        if not remaining:
            require(token is None and len({r["id"] for r in rows}) == len(rows))
            return rows
    raise Unavailable("declaration_limit")


def matches(row, args):
    return (row["name"] == args["name"]
            and args.get("owner",row["owner"]) in (row["owner"],row["owner"].split(".")[-1])
            and args.get("signature",row["signature"]) == row["signature"]
            and args.get("path",row["path"]) == row["path"])


def paginate(meta, rows, unresolved, key, token, identity, limit, budget, *, declarations=None):
    seed = digest([identity, meta, rows, unresolved])
    count = len(rows)+len(unresolved)

    def cursor(position):
        return str(position)+"."+digest([seed,position])

    offset = 0
    if token:
        prefix = token.split(".",1)[0]
        if len(prefix)>10 or not prefix.isascii() or not prefix.isdecimal():
            raise Unavailable("invalid_cursor")
        offset = int(prefix)
        if not 0 < offset < count or token != cursor(offset):
            raise Unavailable("invalid_cursor")
    if declarations:
        # A later oversized source line must not hide earlier complete choices.
        rows,limit = symbols.choice_window(rows,declarations,offset,limit,budget)
    for stop in range(min(count,offset+limit),offset-1,-1):
        page = dict(meta, **{key:rows[offset:stop]},
                    unresolved=unresolved[max(0,offset-len(rows)):max(0,stop-len(rows))],
                    truncated=stop<count)
        if stop<count:
            page["cursor"] = cursor(stop)
            page["next"] = "Repeat with cursor and unchanged arguments."
            if page["status"] == "ambiguous" and "intent" in page:
                page["next"] = "Ask which owner and signature. Use its selection without cursor, or cursor for more choices."
                if declarations:
                    page["next"] = "Confirm a choice. raw_type is a suggestion. Use selection alone or cursor for more."
        if stop == offset and count:
            break
        if "intent" in meta:
            decisions.decide(page)
        if len(encode(page).encode()) <= budget:
            return page
    raise Unavailable("increase_max_bytes")


class TreeWindow:
    """One ChangeTests.run, on a stable checkout. Never attach this to a session."""
    def __init__(self):
        self.binding = None
        self.closing = False

    def check(self, root, gen, info, published):
        if self.binding is not None:
            require(self.binding == (root,gen,info,published))
            if not self.closing:
                return dict(status="current",files=len(published))
        result = compare_tree(root,published)
        if result["status"]=="current" and not self.closing:
            self.binding = (root,gen,dict(info),dict(published))
        return result


class RankLines(dict):
    """Only unambiguous, masked, already validated invocation lines."""
    def collect(self, evidence, site, name):
        path, line = site["path"],site["line"]
        if line >= evidence.uncertain[path]:
            return
        text = evidence.masked[path][line-1]
        if len(text) <= 4096 and re.findall(r"(?<![\w$])"+re.escape(name)+r"(?![\w$])",text) == [name]:
            self[path,line] = text


class Callers:
    def __init__(self,root,backend,*,force_check=False):
        self.force_check = force_check
        self.root = root
        self.backend = backend
        self.snapshots = None

    def call(self, args, *, unpaged=False, window=None, sources=None, flexible=None):
        original = None
        hint = None
        try:
            if flexible:
                original = (flexible,args)
                args,hint = symbols.parse(args,flexible,validate)
            else:
                validate(args)
        except (ValueError,KeyError,TypeError):
            if flexible:
                return error("invalid_request","Check Java owner, method, parameter types, intent and filters.")
            repair = signature_repair(args)
            if repair:
                return repair
            if isinstance(args,dict) and args.keys() & {"intent","selection","callers"}:
                return error("invalid_request","Use intent=callers with optional scope=all, tests or production, "
                             "or intent=declaration without scope. Check name, selection and filters.")
            return error("invalid_request","Check method name, owner, signature, scope and bounds.")
        signal = None
        try:
            return self.run(args, unpaged=unpaged, window=window, sources=sources, original=original, hint=hint)
        except (IndexUnavailable, StaleResponse) as exc:
            code = "caller_evidence_unavailable"
            if str(exc) in ("retrieval.stale_generation", "extraction.incomplete", "resolve.candidate_scan_truncated"):
                signal = str(exc)
            hint = "Check publication freshness."
        except Unavailable as exc:
            code = str(exc)
            if code == "incomplete_extraction":
                code, signal = "publication_changed", "extraction.incomplete"
            hint = {"invalid_cursor":"Restart the walk with the original request.",
                    "invalid_selection":"Repeat without selection or cursor and choose again.",
                    "increase_max_bytes":("Increase maxBytes up to 32768." if flexible=="er_lookup"
                                          else "Increase maxBytes up to 65536."),
                    "declaration_limit":"Name inventory exceeds 16 pages before filtering. Inspect source with a literal search."}.get(
                        code,"Refresh the index and verify source coverage.")
        except (OSError, EOFError, zlib.error, ValueError, TypeError, KeyError, AttributeError,
                IndexError, RuntimeError, OverflowError, RecursionError):
            code, hint = "caller_evidence_unavailable", "Check the index publication and method identity."
        self.backend.stop()
        failure = error(code,hint)
        if signal:
            failure["diagnostics"] = [signal]
        return failure

    def run(self,args, *, unpaged=False, window=None, sources=None, original=None, hint=None):
        require(str(Path(self.root).resolve()) == self.root and self.root.strip() == self.root)
        binding,_ = self.backend.bind(self.root)
        check_binding(binding, self.root)
        gen = binding["artifactGenerationId"]
        require(gen and gen == binding["graphGenerationId"] and binding["projectRoot"] == self.root
                and binding["state"] == "SUCCEEDED" and binding["freshness"] == "FRESH")
        info = publication(self.root,gen)
        tree = None
        if self.force_check or getattr(self.backend, "check_tree", False) is True:
            try:
                if link_health(self.root,gen):
                    published = published_hashes(self.root,gen,info,self.backend,self.snapshots)
                    tree = (compare_tree(self.root,published) if window is None
                            else window.check(self.root,gen,info,published))
                else:
                    tree = dict(status="incomplete",limits=["failed_link_extraction"])
            except (OSError,EOFError,zlib.error,ValueError,TypeError,KeyError,AttributeError,
                    IndexError,RuntimeError,OverflowError,RecursionError):
                tree = dict(status="incomplete",limits=["inventory_unavailable"])
            require(publication(self.root,gen)==info)
            if tree["status"] != "current":
                code = "tree_changed" if tree["status"]=="changed" else "tree_incomplete"
                hint = "Inspect the affected Java scope with find_usages textOnly. Fix inputs and refresh before citing."
                if "failed_link_extraction" in tree.get("limits",[]):
                    hint = "Use current text leads. Fix extraction errors and refresh before citing callers."
                return dict(error(code,hint),tree=tree)
        rows = inventory(self.backend,args["name"],gen)
        eligible = [r for r in rows if matches(r,args)]
        if original:
            strengths = {r["id"]:symbols.match(r,hint) for r in eligible}
            eligible = [r for r in eligible if strengths[r["id"]]]
        scope = args.get("scope","all")
        meta = dict(generation=gen, scope=scope, coverage="open", status="no_target",
                    next="Check name, owner, exact signature and declaration line.")
        if tree:
            meta["tree"] = tree
        native = getattr(self.backend, "native_callers", False) is True
        intent = args.get("intent")
        if intent:
            meta["intent"] = intent
            if intent == "declaration":
                meta["scope"] = "indexed Java declarations"
        if native and eligible:
            evidence = NativeEvidence(self.root, gen, info, self.backend, eligible, eager=not intent)
        else:
            evidence = Evidence(self.root,gen,info,self.snapshots) if eligible else None
        options = [evidence.target(row) for row in eligible]
        options = [row for row in options if row["line"] == args.get("line",row["line"])]
        binding_args = args
        if original:
            operation,raw = original
            spelling = {k:v for k,v in raw.items() if k not in ("cursor","selection")}
            binding_args = dict(args, flexibleOrigin=[operation,spelling])
        if intent:
            force = bool(original and any(strengths[row["id"]]=="raw_type" for row in options))
            options = decisions.choose(options,binding_args,self.root,info,native,force=force)
        declarations = None
        key, output, unresolved = "choices", options, []
        if len(options) > 1 or (options and "selection" in options[0]):
            meta.update(status="ambiguous",next="Select an owner and exact signature from choices.")
            if intent:
                meta["next"] = "Ask which owner and signature. Keep filters and repeat with its selection and no cursor."
            if original:
                declarations = evidence
                output = [dict(row,number=i,match=strengths[row["id"]]) for i,row in enumerate(options,1)]
                meta.update(next="Confirm a choice. raw_type is a suggestion. Repeat with selection, no cursor.")
        elif options:
            selected = options[0]
            if intent == "declaration":
                output = []
                target = symbols.display(selected,evidence,args.get("maxBytes",8192)) if original else selected
                meta.update(status="declaration",target=target,
                            next="Check source for visibility and context. Calls were not inspected.")
            else:
                key = "sites"
                output,unresolved = evidence.sites(selected,scope,detailed=intent=="callers")
                meta.update(status="verified" if output else "no_verified_sites",target=selected,
                            verifiedCount=len(output),unresolvedCount=len(unresolved),
                            next="Confirm context in source. Static coverage may be incomplete.")
            again = inventory(self.backend,selected["owner"]+"#"+selected["signature"],gen,exact=True)
            require(again == [{k:v for k,v in selected.items() if k!="line"}])
        require(publication(self.root,gen)==info)
        if not unresolved and meta["status"] in ("no_target","no_verified_sites"):
            if binding.get("completeness",{}).get("partialWalk") is True:
                meta["diagnostics"]=["extraction.incomplete"]
            elif (not options and any(r["name"]==args["name"] for r in rows)) or (
                    options and evidence.outside_scope and not unresolved):
                meta["diagnostics"]=["lookup.scope_mismatch"]
        if unpaged:
            # Internal handoff only. Neither public schema accepts this option.
            hashes = {p:evidence.files[p][0] for p in evidence.sources} if evidence else {}
            return dict(meta, hashes=hashes, sites=output if key=="sites" else [])
        identity = [self.root, info, {k:v for k,v in binding_args.items() if k!="cursor"}]
        if original:
            identity.insert(0,"symbol-page-v1")
        if tree:
            identity.append("checked")
        if native:
            identity.append("native")
        page = paginate(meta,output,unresolved,key,args.get("cursor"),identity,
                        args.get("limit",10),args.get("maxBytes",8192),declarations=declarations)
        if sources is not None:
            for site in page.get("sites", []):
                row, lines, start, end = evidence.method(site["caller"])
                require(row["sourceLocation"] == site["path"] and start <= site["line"] <= end)
                if isinstance(sources,RankLines):
                    sources.collect(evidence,site,args["name"])
                else:
                    sources[site["path"],site["caller"]] = (lines,start,end)
        return page
