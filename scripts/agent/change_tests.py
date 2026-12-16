"""Bounded static paths to JUnit methods for a selected Java change."""
import re

from caller_evidence import CONFIDENCE, link_health, publication
from callers import Callers, PROPERTIES, TreeWindow, validate
from compact import require
from decisions import digest
from lookup_service import encode, error, relative

FIELDS = {key:PROPERTIES[key] for key in ("name","owner","signature","path","line")}
GROUPING = dict(groupedTests=dict(type="boolean",description="Share verified JUnit declarations and page through proved paths."),
                siteCursor=dict(type="string",pattern="^[0-9a-f]{64}$",
                                description="With groupedTests repeat the same request for more proved paths."))
PAGE_PATHS = 8
TOOL = dict(name="find_change_tests", description=(
    "Choose tests to inspect for a proposed Java method edit. Supply name and optional owner and signature. "
    "Reports direct calls or calls via one production method, suggestions and limits. Never executes tests."),
    inputSchema=dict(type="object", required=["name"], properties=FIELDS | GROUPING, additionalProperties=False))
CAP = 32768
WRITE_GENERATION = re.compile(r"generation-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")


def rows(data, key):
    defaults = data.get(key+"Defaults", {})
    return [{**defaults, **item} for item in data.get(key, [])]


def invocation(site, callee):
    return dict({k:v for k,v in site.items() if k not in ("snippet","snippetClipped")}, callee=callee)


def identity(proof, tid, site, start, end):
    """Only a one-edge exact identity with its own referenced test declaration can close a path."""
    if (proof["from"],proof["to"]) != (tid,site["caller"]) or proof.get("truncated") is not False:
        return False
    packet = rows(proof,"evidencePacket")
    evidence = {e["id"]:e for e in packet}
    require(len(evidence)==len(packet) and all(isinstance(k,str) and k for k in evidence))
    for path in proof.get("paths",[]):
        hops = path["hops"]
        if len(hops)!=1:
            continue
        hop = hops[0]
        refs = hop["evidenceRefs"]
        if ((hop["sourceId"],hop["targetId"],hop["linkType"])!=(tid,site["caller"],"same_method_as")
                or hop.get("reversed",False) is not False or hop["confidence"]!="EXACT"
                or not isinstance(refs,list) or not all(k in evidence for k in refs)):
            continue
        for key in refs:
            e = evidence[key]
            if (e["artifactId"]==tid and e["sourcePath"]==site["path"] and e["producer"]=="tests-junit"
                    and e["confidence"]=="EXACT" and e["precision"]=="EXACT_RANGE"
                    and type(e["lineStart"]) is type(e["lineEnd"]) is int
                    and (e["lineStart"],e["lineEnd"])==(start,end)):
                return True
    return False


def same_test(row, site, target):
    owner, method = row.get("testClass"),row.get("method")
    return (bool(owner and method) and row["testId"]==f"test.junit.method:{owner}#{method}"
            and site["caller"]==f"java.method:{owner}#{method}()" and row.get("sourcePath")==site["path"]
            and row.get("confidence") in CONFIDENCE and row.get("tier")=="call-evidence"
            and any(c.get("artifactId")==target and c.get("tier")=="call-evidence"
                    for c in row.get("coversArtifacts",[])))


def bounded(result):
    for key in ("suggestions","callers","paths","choices"):
        while result.get(key) and len(encode(result).encode())>CAP:
            if len(result[key])==1 and key in ("paths","choices"):
                break
            result[key].pop()
            if "response_bytes" not in result["limits"]:
                result["limits"].append("response_bytes")
    if len(encode(result).encode())>CAP:
        return error("response_limit","Narrow the selection or use find_callers to page through sites.")
    return result


def grouped(result, binding, cursor):
    """One identity per group. Spend display slots on distinct identities first."""
    buckets = {}
    for path in result["paths"]:
        key = digest(path["test"])
        buckets.setdefault(key,[]).append(path)
    ordered = [bucket[i] for i in range(max(map(len,buckets.values()),default=0))
               for bucket in buckets.values() if i < len(bucket)]
    seed = digest(["change-sites-v1",binding,result])
    meta = {k:v for k,v in result.items() if k != "paths"}
    meta.update(distinctTests=len(buckets), pathCount=len(ordered))
    start = 0
    while True:
        # Recreate each cut so a resume can only land at an actual boundary.
        stop = min(start+PAGE_PATHS,len(ordered))
        while True:
            data = dict(meta,groups=[])
            for field in ("limits","callers","suggestions","choices"):
                if field in data:
                    data[field] = list(data[field])
            for path in ordered[start:stop]:
                group = next((g for g in data["groups"] if g["test"] == path["test"]),None)
                if group is None:
                    group = dict(test=path["test"],paths=[])
                    data["groups"].append(group)
                group["paths"].append({k:v for k,v in path.items() if k != "test"})
            if stop < len(ordered):
                data.update(siteCursor=digest([seed,stop]),
                            next="Repeat with siteCursor for more static paths. Verify source before use.")
            page = bounded(data)
            if page["status"] != "error" or stop <= start+1:
                break
            stop -= 1
        if cursor is None:
            return page
        if "siteCursor" not in page:
            return error("invalid_cursor","Restart the grouped test lookup.")
        if page["siteCursor"] == cursor:
            cursor = None
        start = stop


class ChangeTests:
    def __init__(self, root, backend):
        self.root, self.backend = root, backend
        self.callers = Callers(root,backend,force_check=True)

    def call(self,args):
        try:
            require(isinstance(args,dict) and args.keys() <= (FIELDS.keys() | GROUPING.keys()))
            mode = args.get("groupedTests",False)
            cursor = args.get("siteCursor")
            require(type(mode) is bool)
            if "siteCursor" in args:
                require(mode and isinstance(cursor,str) and re.fullmatch("[0-9a-f]{64}",cursor))
            args = {k:v for k,v in args.items() if k in FIELDS}
            validate(args)
        except (ValueError,KeyError,TypeError):
            return error("invalid_request","Supply a method name with optional owner, signature or path and line.")
        try:
            return self.run(args,mode,cursor)
        except (ValueError,KeyError,IndexError,TypeError,AttributeError,RuntimeError,OSError,OverflowError):
            self.backend.stop()
            return error("change_evidence_unavailable","Check the current publication and retry on a stable tree.")

    def run(self,args,mode=False,cursor=None):
        request = dict(args,intent="callers",limit=10,maxBytes=CAP)
        window = TreeWindow()
        first = self.callers.call(request,window=window)
        if first["status"]=="error":
            return first
        gen = first["generation"]
        require(first["tree"]["status"]=="current")
        stamp = publication(self.root,gen)
        result = dict(generation=gen,execution="unknown",coverage="open",tree=first["tree"],limits=[],
                      paths=[],callers=[],suggestions=[],status=first["status"],next=first.get("next",""))
        if mode:
            result["identityChecks"] = 0
        if first["status"]=="ambiguous":
            result["choices"] = [{k:v for k,v in c.items() if k!="selection"} for c in first["choices"]]
            result["next"] = "Choose an owner and signature or declaration path and line."
            if first["truncated"]:
                result["limits"].append("choices")
        elif first["status"]!="no_target":
            self.compose(result,first,window)
            # Recheck the full Java inventory after all dependent reads.
            window.closing = True
            again = self.callers.call(request,window=window)
            if again["status"]=="error":
                return again
            require(again==first)
        require(publication(self.root,gen)==stamp)
        if mode:
            native = getattr(self.backend,"native_callers",False) is True
            return grouped(result,[self.root,native,stamp,args],cursor)
        return bounded(result)

    def read(self, name, **args):
        data,_,_ = self.backend.call_tool(name,args)
        return data

    def document_generation(self, gen, document):
        if document in (gen,"artifacts-1"):
            return True
        # Lucene applyIncremental retains the last write ID on untouched documents.
        # Only the current commit envelope and exact identity evidence establish currency.
        prior = publication(self.root,gen).get("priorGenerationId")
        return (isinstance(prior,str) and WRITE_GENERATION.fullmatch(prior) and prior!=gen
                and isinstance(document,str) and WRITE_GENERATION.fullmatch(document)
                and link_health(self.root,gen,require_incremental=True))

    def prove(self, gen, row, site):
        tid = row["testId"]
        data = self.read("get_artifact",artifactId=tid)
        envelope = data["generation"]
        require(gen==envelope["artifactGenerationId"]==envelope["graphGenerationId"]
                and envelope["freshness"]=="FRESH")
        artifact = data["result"]
        loc = artifact["location"]
        start,end = loc["startLine"],loc["endLine"]
        if (data.get("truncated") is not False or artifact["id"]!=tid or artifact["kind"]!="test.junit.method"
                or artifact["producer"]!="tests-junit" or artifact["name"]!=row["method"]
                or not self.document_generation(gen,artifact["generationId"]) or loc["path"]!=site["path"]
                or type(start) is not int or type(end) is not int
                or not 0<start<=site["startLine"]<=site["line"]<=site["endLine"]<=end):
            return None
        proof = self.read("explain_related",maxDepth=1,allowedLinkTypes=["same_method_as"],
                          **{"from":tid,"to":site["caller"],"direction":"forward"})
        require(proof["generationId"]==gen and proof["freshness"]=="FRESH")
        if identity(proof,tid,site,start,end):
            return dict(id=tid,method=site["caller"],path=site["path"],start=start,end=end,
                        confidence="EXACT",producer="tests-junit",linkType="same_method_as")
        return None

    def tests(self, result, page, bridge=None):
        target = page["target"]["id"]
        gen = result["generation"]
        if page["truncated"] or page.get("unresolvedCount"):
            result["limits"].append("caller_window_or_unresolved")
        rec = self.read("recommend_tests",artifactIds=[target],deliveryPolicy="direct")
        require(rec["artifactGenerationId"]==rec["graphGenerationId"]==gen
                and rec["changeSet"]==[target] and rec["status"]=="ok")
        if rec.get("truncated") or rec.get("radiusTruncated"):
            result["limits"].append("recommendations")
        items = rows(rec,"directEvidenceTests")+rows(rec,"extendedTests")
        remaining = 3
        reuse = "identityChecks" in result
        verified = {}
        for row in items:
            proved = False
            for site in page["sites"]:
                if not site["test"] or not same_test(row,site,target):
                    continue
                key = (gen,row["testId"],site["caller"],site["path"])
                test = verified.get(key)
                if test is not None:
                    if not test["start"] <= site["startLine"] <= site["line"] <= site["endLine"] <= test["end"]:
                        result["limits"].append("identity_unconfirmed")
                        continue
                else:
                    if not remaining:
                        result["limits"].append("identity_budget")
                        break
                    remaining -= 1
                    test = self.prove(gen,row,site)
                    if reuse:
                        result["identityChecks"] += 1
                        if test:
                            verified[key] = test
                if not test:
                    result["limits"].append("identity_unconfirmed")
                    continue
                path = dict(test=test,kind="direct",calls=[invocation(site,target)])
                if bridge:
                    path.update(kind="via",intermediate=page["target"])
                    path["calls"].append(bridge)
                if path not in result["paths"]:
                    result["paths"].append(path)
                proved = True
            if not proved and relative(row.get("sourcePath")):
                if len(result["suggestions"])>=32:
                    result["limits"].append("suggestions")
                    continue
                result["suggestions"].append(dict(id=row["testId"],path=row["sourcePath"],
                                                  forMethod=target,kind="recommendation_only"))

    def compose(self, result, first, window):
        origin = first["target"]
        result["origin"] = origin
        impact = self.read("impact",artifactId=origin["id"],deliveryPolicy="direct")
        require(impact["originArtifactId"]==origin["id"] and impact["freshnessState"]=="CURRENT"
                and impact["originLocation"]["path"]==origin["path"])
        for field in ("generationId","artifactGenerationId","graphGenerationId"):
            require(impact.get(field,result["generation"])==result["generation"])
        if impact["pageInfo"]["hasMore"]:
            result["limits"].append("impact")
        priority = {r["id"] for r in rows(impact,"impacted")}
        self.tests(result,first)
        callers = [invocation(s,origin["id"]) for s in first["sites"]]
        result["callers"] = callers
        seen = {origin["id"]}
        for site in sorted(callers,key=lambda s:s["caller"] not in priority):
            key = site["caller"]
            if site["test"] or key in seen:
                continue
            if len(seen)>=4:
                result["limits"].append("intermediates")
                break
            seen.add(key)
            owner,signature = key.removeprefix("java.method:").split("#",1)
            request = dict(name=signature.split("(",1)[0],owner=owner,signature=signature,
                           intent="callers",scope="tests",limit=10,maxBytes=CAP)
            page = self.callers.call(request,window=window)
            require(page["status"]!="error" and page["generation"]==result["generation"]
                    and page["tree"]["status"]=="current")
            target = page.get("target",{})
            if (target.get("id")!=key or target["path"]!=site["path"]
                    or not target["start"]<=site["startLine"]<=site["endLine"]<=target["end"]):
                result["limits"].append("unresolved_intermediate")
                continue
            self.tests(result,page,site)
        result["limits"] = sorted(set(result["limits"]))
        if result["paths"]:
            result.update(status="paths",next="Inspect the cited source and run relevant tests separately.")
        else:
            result.update(status="no_verified_path",next="Inspect source and use find_callers for additional sites.")
