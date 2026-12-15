"""Shared lookup behavior for the CLI and the local MCP companion."""
import json
import math
from pathlib import Path
import re

from agent_transport import ERService as Backend
from compact import IndexUnavailable, decode, require, source_lines

MODES = ("auto", "file", "symbol", "literal", "description")
FILE_MATCH = ("auto","exact","partial","glob","indexed")
SCHEMA = {"type": "object", "required": ["query"], "additionalProperties": False,
          "properties": {
              "query": {"type": "string", "minLength": 1, "maxLength": 1024},
              "mode": {"type": "string", "enum": list(MODES), "default": "auto"},
              "fileMatch": dict(type="string",enum=list(FILE_MATCH),
                                description="Current files by default. indexed uses the old first page."),
              "fileCursor": dict(type="string",maxLength=96,description="Repeat file query with this cursor."),
              "limit": {"type": "integer", "minimum": 1, "maximum": 20, "default": 5},
              "maxBytes": {"type": "integer", "minimum": 1024, "maximum": 32768, "default": 4096},
              "minScore": {"type": "number", "minimum": 0, "maximum": 1,
                           "description": "Description leads only. Filter this page."}}}
SUFFIXES = (".java", ".kt", ".scala", ".gradle", ".xml", ".sql", ".yml", ".yaml", ".properties",
            ".json", ".toml", ".md", ".js", ".ts", ".jsp", ".py", ".txt")
HINTS = {
    "symbol": "Qualify the owner or try mode=literal to see usages.",
    "description": "Check candidate source or try a distinctive literal.",
    "file": "Use a more specific relative path or inspect the project file list.",
    "literal": "Narrow the literal or inspect the file at the reported line.",
}


def encode(value):
    return json.dumps(value, separators=(",", ":"), ensure_ascii=False, allow_nan=False)


def error(code, hint):
    return {"status": "error", "code": code, "next": hint}


def relative(path):
    return (isinstance(path, str) and "\\" not in path and ":" not in path
            and all(ord(c) >= 32 for c in path)
            and all(part not in ("", ".", "..") for part in path.split("/")))


def route(query, mode):
    if mode != "auto":
        return mode, query
    if len(query) >= 2 and query.startswith('"') and query.endswith('"'):
        return "literal", query[1:-1]
    if query.lower().endswith(SUFFIXES) or ("/" in query and not re.search(r"\s", query)):
        return "file", query
    if re.fullmatch(r"[A-Za-z_$][\w$]*(?:[.#][A-Za-z_$][\w$]*)*", query):
        return "symbol", query
    return ("literal" if re.search(r"[(){};=<>]", query) else "description"), query


def request(args):
    require(isinstance(args, dict) and args.keys() <= SCHEMA["properties"].keys())
    query, mode = args["query"], args.get("mode", "auto")
    require(isinstance(query, str) and len(query) <= 1024 and mode in MODES)
    require(query.splitlines() == [query] and "\0" not in query)
    query.encode("utf-8")
    if "fileMatch" in args or "fileCursor" in args:
        require(mode in ("auto","file") and args.get("fileMatch","auto") in FILE_MATCH)
        if "fileCursor" in args:
            token = args["fileCursor"]
            require(isinstance(token,str) and 0<len(token)<=96 and args.get("fileMatch")!="indexed")
        mode = "file"
    mode, query = route(query, mode)
    if mode=="file":
        require(query.isprintable())
        match = args.get("fileMatch","auto")
        if match=="glob" or (match=="auto" and ("*" in query or "?" in query)):
            require(query.count("/") < 64)
        directory = (query.endswith("/") and args.get("fileMatch","auto") in ("auto","partial")
                     and "*" not in query and "?" not in query)
        require(relative(query[:-1] if directory else query))
    require(query.strip())
    limit, budget = args.get("limit", 5), args.get("maxBytes", 4096)
    require(type(limit) is int and 1 <= limit <= 20)
    require(type(budget) is int and 1024 <= budget <= 32768)
    if "minScore" in args:
        score = args["minScore"]
        require(mode == "description" and type(score) in (float, int) and 0 <= score <= 1)
    return mode, query, limit, budget


class StaleResponse(ValueError):
    pass


def check_binding(binding, root):
    if binding.get("projectRoot") != root:
        return
    if binding.get("freshness") == "STALE":
        raise IndexUnavailable("retrieval.stale_generation")
    if binding.get("state") == "FAILED" and binding.get("freshness") == "PARTIAL":
        from caller_evidence import publication, Unavailable
        generation = binding.get("artifactGenerationId")
        if generation and generation == binding.get("graphGenerationId"):
            try:
                publication(root, generation)
            except Unavailable as exc:
                if str(exc) == "incomplete_extraction":
                    raise IndexUnavailable("extraction.incomplete") from exc
            except (OSError, ValueError, KeyError, AttributeError, TypeError, RecursionError):
                pass


def codes(data):
    raw = data.get("diagnostics", [])
    require(isinstance(raw, list))
    values = [item["code"] if isinstance(item, dict) else item for item in raw]
    require(all(isinstance(v, str) and re.fullmatch(r"[\w.-]+", v) for v in values))
    if "retrieval.stale_generation" in values:
        raise IndexUnavailable("retrieval.stale_generation")
    if {"retrieval.not_indexed", "resolve.index_unavailable"}.intersection(values):
        raise IndexUnavailable()
    if data.get("freshness") == "STALE":
        raise StaleResponse("retrieval.stale_generation")
    return values


def confidence_summary(summary):
    keys = {"highest", "lowest", "countsByBand", "excludedGraphRows"}
    require(isinstance(summary, dict) and summary.keys() <= keys)
    if "excludedGraphRows" in summary:
        excluded = summary["excludedGraphRows"]
        require(type(excluded) is int and excluded > 0)
    counts = summary.get("countsByBand", {})
    require(isinstance(counts, dict) and counts.keys() <= {"EXACT", "MANUAL", "INFERRED", "HEURISTIC"})
    require(all(type(count) is int and count > 0 for count in counts.values()))
    for key in ("highest", "lowest"):
        require(summary.get(key) in counts if counts else summary.get(key) is None)
    return summary


def project(row):
    identity = row.get("artifactId", row.get("id"))
    require(isinstance(identity, str) and identity)
    result = {"id": identity}
    for key in ("name", "kind", "confidence"):
        if key in row:
            require(isinstance(row[key], str))
            result[key] = row[key]
    if "rank" in row:
        require(type(row["rank"]) is int and row["rank"] > 0)
        result["rank"] = row["rank"]
    if "score" in row:
        require(type(row["score"]) in (float, int) and math.isfinite(row["score"]))
        result["score"] = row["score"]
    loc = row.get("location", {})
    require(isinstance(loc, dict))
    if "path" in loc:
        require(relative(loc["path"]))
        result["path"] = loc["path"]
        if "startLine" in loc:
            start, end = loc["startLine"], loc.get("endLine", loc["startLine"])
            require(type(start) is int and type(end) is int and end >= start > 0)
            result.update(line=start, endLine=end)
    return result


def finish(result, limit, budget):
    rows = result["rows"]
    if len(rows) > limit:
        del rows[limit:]
        result["truncated"] = True
    while True:
        if not rows:
            result["status"] = "incomplete" if result["truncated"] else "no_candidates"
        if len(encode(result).encode()) <= budget:
            return result
        if not rows:
            return error("incomplete_response", "Increase maxBytes or narrow the search.")
        rows.pop()
        result["truncated"] = True
        result["next"] = "Increase maxBytes or narrow the search."


class Lookup:
    def __init__(self, root, backend):
        self.root = root
        self.backend = backend

    def call(self, args):
        try:
            mode, query, limit, budget = request(args)
        except (KeyError, TypeError, ValueError):
            return error("invalid_request", "Check query, mode, limit, maxBytes and optional description minScore.")
        try:
            root = Path(self.root)
            if (not root.is_dir() or str(root.resolve()) != self.root or self.root.strip() != self.root
                    or any(ord(c) < 32 for c in self.root)):
                return error("project_unavailable", "Select an existing accessible local project directory.")
            if mode=="file" and args.get("fileMatch")!="indexed":
                from file_search import page
                return page(self.root,query,args,limit,budget)
            result = dict(mode=mode, rows=[], truncated=False, diagnostics=[], next=HINTS[mode])
            if mode == "literal":
                self.source(query, limit, result)
            else:
                binding, _ = self.backend.bind(self.root)
                gen = binding.get("artifactGenerationId")
                check_binding(binding, self.root)
                if not (binding.get("projectRoot") == self.root and binding.get("state") == "SUCCEEDED"
                        and binding.get("freshness") == "FRESH" and isinstance(gen, str) and gen
                        and gen == binding.get("graphGenerationId")):
                    raise IndexUnavailable()
                result.update(generation=gen, freshness="FRESH")
                if mode == "symbol":
                    self.symbol(query, limit, result)
                else:
                    self.candidates(query, args.get("minScore"), result)
                if (not result["rows"] and (binding.get("degradedExtraction") is True or
                        binding.get("completeness",{}).get("partialWalk") is True)):
                    result["diagnostics"].append("extraction.incomplete")
            return finish(result, limit, budget)
        except IndexUnavailable as exc:
            failure = error("index_unavailable", "Check the project root and refresh its index.")
            if str(exc) in ("retrieval.stale_generation", "extraction.incomplete"):
                failure["diagnostics"]=[str(exc)]
        except StaleResponse:
            failure = error("incomplete_response", "Check publication freshness.")
            failure["diagnostics"]=["retrieval.stale_generation"]
        except (TypeError, ValueError, AttributeError, KeyError, IndexError, OverflowError, RecursionError):
            failure = error("incomplete_response", "Check the local server and retry with a narrower query.")
        except (OSError, RuntimeError, TimeoutError):
            failure = error("backend_unavailable", "Check Java, the ER JAR and project access.")
        self.backend.stop()
        return failure

    def symbol(self, query, limit, out):
        body, _, _ = self.backend.call_tool("resolve_symbol", dict(name=query, limit=limit, deliveryPolicy="direct"))
        out.update(scope="indexed symbols", diagnostics=codes(body))
        require(body["generationId"] == out["generation"] and body.get("freshness", "CURRENT") == "CURRENT")
        require(sum(k in body for k in ("unique", "candidates", "noExactMatch")) == 1)
        omitted = body.get("omittedCount", 0)
        require(type(omitted) is int and omitted >= 0 and type(body.get("truncated", False)) is bool)
        out["truncated"] = bool(omitted or body.get("truncated"))
        if "unique" in body:
            require(not out["truncated"])
            out.update(status="resolved", rows=[project(body["unique"])])
        elif "candidates" in body:
            defaults = body.get("candidatesDefaults", {})
            require(isinstance(body["candidates"], list) and (body["candidates"] or out["truncated"]))
            out.update(status="ambiguous", rows=[project({**defaults, **row}) for row in body["candidates"]])
        else:
            require(body["noExactMatch"] is True)
            out["noExactMatch"] = True
        if "resolve.candidate_scan_truncated" in out["diagnostics"]:
            out.pop("noExactMatch", None)
            out.update(status="incomplete", truncated=True)

    def candidates(self, query, floor, out):
        file_mode = out["mode"] == "file"
        term = query.split("/")[-1] if file_mode else query
        body, _, _ = self.backend.search(term, max_results=20, subject_anchor=None, group_by="file")
        rows, diagnostics, cursor, clipped, negative, skipped = decode(body, out["generation"])
        page = body.get("result", body)
        signals = codes(page)
        require(page.get("freshness", "CURRENT") == "CURRENT")
        out.update(status="matches" if file_mode else "leads", diagnostics=signals,
                   scope="indexed paths on first candidate page" if file_mode else "indexed description leads",
                   truncated=bool(cursor or clipped or skipped or any(
                       c.startswith("query_bound.") or c == "retrieval.bm25_suppressed" for c in diagnostics)))
        if negative:
            out["noExactMatch"] = True
        if "responseConfidence" in page:
            out["responseConfidence"] = confidence_summary(page["responseConfidence"])
        seen = set()
        for candidate in rows:
            row = project(candidate)
            if file_mode:
                path = row.get("path")
                if path and path not in seen and (path == query or path.endswith("/" + query)):
                    out["rows"].append({"path": path})
                    seen.add(path)
            elif floor is not None and ("score" not in row or row["score"] < floor):
                if "lookup.score_filtered" not in out["diagnostics"]:
                    out["diagnostics"].append("lookup.score_filtered")
            else:
                out["rows"].append(row)

    def source(self, query, limit, out):
        if self.backend.proc is None:
            self.backend.start()
        body, _, _ = self.backend.call_tool("search_source", dict(
            query=query, projectRoot=self.root, maxResults=limit, maxContextLines=0, deliveryPolicy="direct"))
        hits = body.get("hits", [])
        require(isinstance(hits, list) and type(body["returned"]) is int and body["returned"] == len(hits))
        require(type(body["total"]) is int and body["total"] >= len(hits) and type(body["hasMore"]) is bool)
        require(body["hasMore"] == (body["total"] > len(hits)))
        diagnostics = codes(body)
        limited = {"source.scope_empty", "source.excluded_by_rule", "source.empty_query"}.intersection(diagnostics)
        out.update(scope="current source", status="matches", diagnostics=diagnostics,
                   truncated=bool(body["hasMore"] or body.get("truncated") or limited))
        for hit in hits:
            require(relative(hit["path"]) and type(hit["line"]) is int and hit["line"] > 0)
            snippet = hit["snippet"]
            require(isinstance(snippet, str))
            # Reopen without following symlinks and verify against current bytes.
            # The Java source reader clips at 200 UTF-16 units, then appends an ellipsis.
            raw = source_lines(self.root, hit["path"], {hit["line"]}).get(hit["line"])
            actual = raw.removesuffix(b"\r").decode("utf-8") if raw is not None else None
            if actual is not None and actual != snippet and snippet.endswith("…"):
                prefix = snippet[:-1]
                if actual.startswith(prefix) and len(prefix.encode("utf-16-le")) == 400:
                    actual, snippet = prefix, prefix
                    out.update(status="incomplete", truncated=True)
                    out["diagnostics"].append("lookup.line_clipped")
            if actual != snippet or query not in snippet:
                out["truncated"] = True
                out["diagnostics"].append("lookup.literal_unconfirmed")
                continue
            out["rows"].append(dict(path=hit["path"], line=hit["line"], snippet=snippet))
