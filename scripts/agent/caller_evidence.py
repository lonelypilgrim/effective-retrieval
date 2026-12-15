"""Bounded, read-only adapter for the local ER graph publication and Java source evidence."""
import gzip
import hashlib
import io
import json
import re

from compact import bounded_file, require
from lookup_service import relative

MAX_RETAIN = 16 * 1024 * 1024
MAX_SNAPSHOT = 192 * 1024 * 1024
MAX_FILE = 2 * 1024 * 1024
MAX_TOTAL = 32 * 1024 * 1024
CONFIDENCE = ("EXACT", "INFERRED")


class Unavailable(ValueError):
    pass


def distinct(items):
    result = dict(items)
    require(len(result) == len(items))
    return result


def parse(data):
    return json.loads(data.decode("utf-8"), object_pairs_hook=distinct)


def publication(root, generation):
    raw = bounded_file(root, ".effective-retrieval/index-publication.json", 16384)
    if not raw or len(raw) > 16384:
        raise Unavailable("publication_unavailable")
    info = parse(raw)
    if (info.get("version") == 1 and info.get("phase") == "COMPLETE"
            and info.get("targetGenerationId") == generation and info.get("degradedExtraction") is True):
        raise Unavailable("incomplete_extraction")
    if (info["version"] != 1 or info["phase"] != "COMPLETE" or info["targetGenerationId"] != generation
            or not info["attemptId"] or not info["servingEpoch"] or info["degradedExtraction"] is not False):
        raise Unavailable("publication_changed")
    return info


def snapshot(root, name, size, reuse=None):
    require(type(size) is int and size > 0)
    if size > MAX_SNAPSHOT:
        raise Unavailable("snapshot_limit")
    raw = bounded_file(root, ".effective-retrieval/" + name, size)
    require(raw and len(raw) == size)
    if reuse is not None:
        # Only two fixed file names. Always reread the complete compressed bytes.
        key = (root, hashlib.sha256(raw).digest())
        if name in reuse and reuse[name][0] == key:
            return reuse[name][1]
        reuse.pop(name, None)
    with gzip.GzipFile(fileobj=io.BytesIO(raw)) as stream:
        data = stream.read(MAX_SNAPSHOT + 1)
    if len(data) > MAX_SNAPSHOT:
        raise Unavailable("snapshot_limit")
    result = parse(data)
    if reuse is not None and len(data) <= MAX_RETAIN:
        reuse[name] = key, result
    return result


# The Java producer supplies identity and ranges. These lexical checks only locate
# a declaration or invocation inside a matching, hash-checked source range.
IGNORED = re.compile(r'""".*?"""|//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'', re.S)


def strip_noise(text):
    return IGNORED.sub(lambda m: re.sub(r"[^\n]", " ", m[0]), text)


def declaration(text, name):
    # Remove annotation names and balanced arguments without changing line offsets.
    code = text  # Already masked with full-file lexical context.
    # Ranges have line granularity. A previous member can end on the same
    # line as the annotation or modifiers opening the selected declaration.
    if "\n" in code:
        first = code.partition("\n")[0]
        depth = offset = 0
        for token in re.finditer(r"[{};]", first):
            depth = max(0, depth + (token[0] == "{") - (token[0] == "}"))
            if not depth and re.compile(r"\s*[@\w$<]").match(first, token.end()):
                offset = token.end()
        code = code[offset:]
    pos = 0
    while match := re.search(r"@[\w$.]+\s*", code[pos:]):
        start, end = pos + match.start(), pos + match.end()
        if re.search("[{;]", code[pos:start]):
            break
        if code[end:end+1] == "(":
            depth = 1
            end += 1
            while depth and end < len(code):
                depth += (code[end] == "(") - (code[end] == ")")
                end += 1
            require(not depth)
        code = code[:start] + re.sub(r"[^\n]", " ", code[start:end]) + code[end:]
        pos = end
    header = re.split(r"[{;]", code, maxsplit=1)[0]
    found = list(re.finditer(r"(?<![\w$])" + re.escape(name) + r"\s*\(", header))
    if len(found) != 1:
        raise Unavailable("declaration_unconfirmed")
    return header[:found[0].start()].count("\n")


def target_proof(fields, identity, confidence):
    count, ids = fields.get("candidateCount"), fields.get("candidateIds")
    if type(count) is not int:
        return False
    # JavaCallResolver.withRetarget and .minted deliberately clear heuristic
    # candidates. The direct edge and mandatory resolution are checked separately.
    lane = fields.get("targetPrecision")
    if lane in ("bytecode-confirmed", "bytecode-minted"):
        expected = "EXACT" if lane == "bytecode-confirmed" else "INFERRED"
        return (fields.get("resolutionStrategy") == lane and confidence == expected
                and count == 0 and ids == [])
    return count == 1 and ids == [identity]


def position(row, field):
    value = row[field]
    require(type(value) is int and value > 0)
    return value


class Evidence:
    def __init__(self, root, generation, info, reuse=None):
        self.root = root
        self.generation = generation
        cache = snapshot(root, "fact-cache.json.gz", info["cacheBytes"], reuse)
        require(cache["header"]["ownerGenerationId"] == generation)
        require(cache["header"]["cacheSchemaVersion"] == "173.1")
        self.files = {path:(entry["contentHash"], set(entry.get("artifactIds", [])))
                      for path, entry in cache["entries"].items() if path.endswith(".java")}
        self.carried = {}
        if info.get("priorGenerationId"):
            for path,entry in cache["entries"].items():
                if path in self.files:
                    self.carried[path] = entry.get("rawLinks",[])
        del cache
        graph = snapshot(root, "graph-snapshot.json", info["graphBytes"], reuse)
        require(graph["schemaVersion"] == "graph-snapshot.v1")
        require(graph["artifactGenerationId"] == graph["graphGenerationId"] == generation)
        self.methods = {}
        for row in graph["artifacts"]:
            if row["kind"] == "java.method":
                require(row["id"] not in self.methods)
                self.methods[row["id"]] = row
        self.links = graph["links"]
        require(isinstance(self.links, list))
        self.sources = {}
        self.masked = {}
        self.remaining = MAX_TOTAL
        self.outside_scope = False

    def source(self, path, identity):
        require(relative(path) and path.endswith(".java") and path in self.files)
        digest, ids = self.files[path]
        require(identity in ids)
        if path not in self.sources:
            raw = bounded_file(self.root, path, min(self.remaining, MAX_FILE))
            if raw is None or len(raw) > MAX_FILE or len(raw) > self.remaining:
                raise Unavailable("source_unavailable")
            if "sha256:" + hashlib.sha256(raw).hexdigest() != digest:
                raise Unavailable("source_changed")
            self.remaining -= len(raw)
            source = raw.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")
            self.sources[path] = source.split("\n")
            self.masked[path] = strip_noise(source).split("\n")
        return self.sources[path]

    def method(self, identity):
        row = self.methods[identity]
        path = row["sourceLocation"]
        # JavaDeclarationArtifactFactory tags declarations with a fixed extractor version.
        # The snapshot, cache owner and resolver carry the current publication ID.
        require(row["generationId"] == "artifacts-1")
        require(row["producer"] == "java-source" and identity == "java.method:" + row["qualifiedName"])
        require(row["qualifiedName"].split("#",1)[1].startswith(row["name"]+"("))
        source = self.source(path, identity)
        ranges = {(position(e,"lineStart"), position(e,"lineEnd")) for e in row["evidence"]
                  if e.get("sourcePath") == path and e.get("producer") == "java-source"}
        require(len(ranges) == 1)
        start, end = ranges.pop()
        require(start <= end <= len(source))
        return row, source, start, end

    def target(self, selected):
        row, _, start, end = self.method(selected["id"])
        lines = self.masked[row["sourceLocation"]]
        require((row["sourceLocation"], start, end) == (selected["path"], selected["start"], selected["end"]))
        line = start + declaration("\n".join(lines[start-1:end]), row["name"])
        return dict(selected, line=line)

    def confirm_extraction(self, edge):
        if edge["generationId"] == self.generation:
            return
        # IndexingCoordinator.reloadNonClosureBoundedLinks reuses extraction IDs.
        # Graph assembly may group several raw invocation references into one edge.
        path = self.methods[edge["sourceId"]]["sourceLocation"]
        require(isinstance(edge["generationId"],str) and edge["generationId"])
        keys = ("sourceId","targetId","type","producer","generationId","confidence","fields")
        matches = [link for link in self.carried.get(path,[])
                   if all(link.get(k)==edge[k] for k in keys)]
        require(any(link["id"]==edge["id"] and link["evidence"] and
                    link["evidence"][0] in edge["evidence"] for link in matches))
        require(all(any(item in link["evidence"] for link in matches) for item in edge["evidence"]))

    def sites(self, target, scope):
        verified, unresolved, seen = [], [], set()
        for edge in self.links:
            if edge["type"] != "calls" or edge["targetId"] != target["id"]:
                continue
            self.confirm_extraction(edge)
            caller = edge["sourceId"]
            method = self.methods.get(caller, {})
            test = method.get("fields", {}).get("testScope")
            if type(test) is bool and scope != "all" and test != (scope == "tests"):
                self.outside_scope = True
                continue
            reason = dict(caller=caller, reason="unsupported_proof")
            fields = edge.get("fields", {})
            if (type(test) is not bool or edge.get("producer") != "java-source"
                    or edge.get("confidence") not in CONFIDENCE or not edge.get("id")
                    or fields.get("callKind") != "method" or fields.get("invocationForm") != "direct"
                    or fields.get("targetResolution") != "must" or not edge.get("evidence")
                    or not fields.get("sourcePath")
                    or not target_proof(fields, target["id"], edge["confidence"])):
                unresolved.append(reason)
                continue
            row, lines, start, end = self.method(caller)
            path = row["sourceLocation"]
            for index, item in enumerate(edge["evidence"]):
                a, b = item.get("lineStart"), item.get("lineEnd")
                if (type(a) is not int or type(b) is not int or not start <= a <= b <= end
                        or item.get("sourcePath") != path or fields["sourcePath"] != path
                        or item.get("producer") != "java-source" or item.get("precision") != "EXACT_RANGE"
                        or item.get("confidence") not in CONFIDENCE):
                    unresolved.append(reason)
                    continue
                text = "\n".join(self.masked[path][a-1:b])
                pattern = r"(?<![\w$])" + re.escape(target["name"]) + r"\s*\("
                matches = list(re.finditer(pattern, text))
                if len(matches) != 1 or (caller == target["id"] and a <= target["line"] <= b):
                    unresolved.append(dict(caller=caller, reason="indistinct_site"))
                    continue
                key = caller, path, a, b
                if key in seen:
                    continue
                seen.add(key)
                line = a + text[:matches[0].start()].count("\n")
                snippet = "\n".join(lines[line-1:b]).strip()
                verified.append(dict(caller=caller, path=path, startLine=a, line=line, endLine=b, test=test,
                                     snippet=snippet[:240], snippetClipped=len(snippet)>240,
                                     proof=edge["id"], evidenceIndex=index, producer="java-source",
                                     confidence=edge["confidence"], evidenceConfidence=item["confidence"]))
        verified.sort(key=lambda x:(x["path"],x["line"],x["endLine"],x["caller"]))
        return verified, sorted(unresolved,key=lambda x:x["caller"])
