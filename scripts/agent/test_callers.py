import gzip
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import callers
import caller_evidence as evidence

PATH = "src/main/java/demo/Desk.java"
TARGET = "java.method:demo.Desk#reset()"
CALLER = "java.method:demo.Desk#run()"
TEXT = '''package demo;
class Desk {
    @Guard(value="reset()")
    @Deprecated
    void reset() {
        reset();
    }
    void run() {
        reset();
        reset();
    }
}
'''


def ref(identity=TARGET, start=3, end=7):
    owner, signature = identity.removeprefix("java.method:").split("#")
    return dict(artifactId=identity, name=signature.split("(")[0], qualifiedName=owner+"#"+signature,
                kind="java.method", confidence="EXACT", location=dict(path=PATH, startLine=start, endLine=end),
                callerTarget=dict(owner=owner, signature=signature), rank=1)


def edge(source=CALLER, lines=(9, 10)):
    return dict(id="edge"+source, generationId="g", sourceId=source, targetId=TARGET, type="calls", producer="java-source",
                confidence="INFERRED", fields=dict(invocationForm="direct", targetResolution="must",
                callKind="method", candidateIds=[TARGET], candidateCount=1, sourcePath=PATH),
                evidence=[dict(sourcePath=PATH, lineStart=n, lineEnd=n, producer="java-source",
                               snippet="reset()", precision="EXACT_RANGE", confidence="INFERRED") for n in lines])


def artifact(identity, start, end, test=False):
    row = ref(identity, start, end)
    return dict(id=identity, generationId="artifacts-1", name=row["name"], qualifiedName=row["qualifiedName"], sourceLocation=PATH,
                kind="java.method", producer="java-source", fields=dict(testScope=test),
                evidence=[dict(sourcePath=PATH, lineStart=start, lineEnd=end, producer="java-source")])


def page(**keys):
    return dict(generationId="g", freshness="CURRENT", **keys)


class CallerTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.store = self.root / ".effective-retrieval"
        self.store.mkdir()
        self.source = self.root / PATH
        self.source.parent.mkdir(parents=True)
        self.source.write_text(TEXT)
        self.graph = dict(schemaVersion="graph-snapshot.v1", graphGenerationId="g", artifactGenerationId="g",
                          artifacts=[artifact(TARGET,3,7),artifact(CALLER,8,11)], links=[edge()])
        self.cache = dict(header=dict(cacheSchemaVersion="173.1", ownerGenerationId="g"), entries={PATH:dict(
            contentHash="sha256:"+hashlib.sha256(self.source.read_bytes()).hexdigest(),artifactIds=[TARGET,CALLER])})
        self.save()
        self.backend = Mock()
        self.backend.bind.return_value = dict(projectRoot=str(self.root), freshness="FRESH",
            state="SUCCEEDED", graphGenerationId="g", artifactGenerationId="g"), 0
        self.backend.call_tool.return_value = page(unique=ref()), 0, ""
        self.service = callers.Callers(str(self.root), self.backend)

    def save(self, epoch="attempt"):
        info = dict(version=1,phase="COMPLETE",targetGenerationId="g",degradedExtraction=False,
                    attemptId=epoch,servingEpoch=epoch)
        for name, data, key in [("graph-snapshot.json", self.graph, "graphBytes"),
                                ("fact-cache.json.gz", self.cache,"cacheBytes")]:
            raw = gzip.compress(json.dumps(data).encode())
            (self.store/name).write_bytes(raw)
            info[key] = len(raw)
        (self.store/"index-publication.json").write_text(json.dumps(info))

    def ask(self, **args):
        return self.service.call({"name":"reset", **args})

    def test_all_sites_annotation_and_recursive(self):
        self.graph["links"].append(edge(TARGET,(6,)))
        self.save()
        result = self.ask(path=PATH, line=5)
        self.assertEqual(result["target"]["line"], 5)
        self.assertEqual(sorted(r["line"] for r in result["sites"]), [6,9,10])
        self.assertTrue(all(r["snippet"]=="reset();" and r["path"]==PATH for r in result["sites"]))
        self.assertEqual(self.ask(path=PATH,line=3)["status"], "no_target")

    def test_filters_by_artifact_not_filename(self):
        self.assertEqual(self.ask(scope="tests")["sites"], [])
        self.graph["artifacts"][1]["fields"]["testScope"] = True
        self.save()
        self.assertEqual(len(self.ask(scope="tests")["sites"]), 2)
        self.assertEqual(self.ask(scope="production")["sites"], [])

    def test_walk_replay_and_drift(self):
        first = self.ask(limit=1)
        token = first["cursor"]
        second = self.ask(limit=1,cursor=token)
        self.assertEqual([first["sites"][0]["line"], second["sites"][0]["line"]], [9,10])
        self.assertNotIn("cursor", second)
        self.assertEqual(second, callers.Callers(str(self.root),self.backend).call(
            dict(name="reset",limit=1,cursor=token)))
        for bad in (dict(limit=2,cursor=token),dict(scope="tests",limit=1,cursor=token),
                    dict(limit=1,cursor="9"+token[1:]),dict(limit=1,cursor=token+"x")):
            self.assertEqual(self.ask(**bad)["status"], "error")
        self.save("next")
        self.assertEqual(self.ask(limit=1,cursor=token)["status"], "error")

    def test_mid_request_publication_swap(self):
        def change(*args, **kwargs):
            self.save("replacement")
            return page(unique=ref()), 0, ""
        self.backend.call_tool.side_effect = change
        result = self.ask()
        self.assertEqual(result["status"], "error")
        self.assertNotIn("reset();", json.dumps(result))

    def test_weak_sites_do_not_receive_credit(self):
        for change in [dict(confidence="HEURISTIC"),dict(producer="other"),
                       dict(fields=dict(invocationForm="direct",targetResolution="may")),
                       dict(evidence=[]),dict(evidence=[dict(edge()["evidence"][0],lineStart=2)]),
                       dict(evidence=[dict(edge()["evidence"][0],sourcePath="../outside.java")])]:
            self.graph["links"]=[dict(edge(),**change)]
            self.save()
            result = self.ask()
            self.assertEqual(result["sites"], [])
            self.assertTrue(result["unresolved"])
        self.graph["links"]=[edge(lines=(9,9,10))]
        self.save()
        self.assertEqual([x["line"] for x in self.ask()["sites"]], [9,10])

    def test_invalid_source_or_header(self):
        self.source.write_text(TEXT.replace("reset();","secret();"))
        result = self.ask()
        self.assertEqual(result["status"], "error")
        self.assertNotIn("secret", json.dumps(result))
        self.source.write_text(TEXT)
        self.graph["artifactGenerationId"] = "different"
        self.save()
        self.assertEqual(self.ask()["status"], "error")
        self.graph["artifactGenerationId"] = "g"
        self.cache["header"]["ownerGenerationId"] = "other"
        self.save()
        self.assertEqual(self.ask()["status"], "error")

    def test_no_file_link_or_unbounded_reads(self):
        with patch.object(evidence,"MAX_TOTAL",10):
            self.assertEqual(self.ask()["status"], "error")
        dest = self.root/"elsewhere.java"
        self.source.rename(dest)
        self.source.symlink_to(dest)
        self.assertEqual(self.ask()["status"], "error")
        (self.store/"index-publication.json").unlink()
        self.assertEqual(self.ask()["status"], "error")

    def test_last_declaration_page_and_cycle(self):
        other = ref("java.method:demo.Desk#reset(String)")
        a = page(candidates=[other],omittedCount=1,truncated=True,nextCallerPage="next")
        b = page(candidates=[dict(ref(),rank=2)],omittedCount=0,truncated=False)
        self.backend.call_tool.side_effect = [(r,0,"") for r in (a,b,page(unique=ref()))]
        self.assertEqual(len(self.ask(owner="Desk",signature="reset()")["sites"]),2)
        self.backend.call_tool.side_effect = [(a,0,""),(a,0,"")]
        self.assertEqual(self.ask()["status"], "error")

    def test_no_silent_widening(self):
        for args in [dict(owner="desk"),dict(signature="reset(String)"),dict(name="Reset")]:
            self.assertEqual(self.ask(**args)["status"],"no_target")
        for args in [dict(root="x"),dict(line=5),dict(owner=".."),dict(signature="abc(int)"),
                     dict(name=""),dict(limit=True),dict(maxBytes=1024),dict(scope="some")]:
            self.assertEqual(self.ask(**args)["code"],"invalid_request")

    def test_cursor_included_in_byte_budget(self):
        rows = [dict(snippet="x"*490, line=i) for i in range(10)]
        meta = dict(status="verified",target=dict(id="foo"),generation="g")
        result = callers.paginate(meta,rows,[], "sites", "", "identity", 10,2048)
        self.assertLessEqual(len(callers.encode(result).encode()),2048)
        self.assertEqual(len(result["sites"]),3)
        self.assertTrue(result["cursor"])

    def test_must_edges_need_matching_evidence(self):
        for key in ("candidateCount", "candidateIds", "sourcePath"):
            with self.subTest(key=key):
                link = edge()
                del link["fields"][key]
                self.graph["links"] = [link]
                self.save()
                result = self.ask()
                self.assertEqual(result["status"], "no_verified_sites")
                self.assertEqual(result["unresolvedCount"], 1)

    def test_mixed_generation_within_snapshot(self):
        self.graph["links"][0]["generationId"] = "old"
        self.save()
        self.assertEqual(self.ask()["status"], "error")
        self.graph["links"] = [edge()]
        self.graph["artifacts"][0]["generationId"] = "old"
        self.save()
        self.assertEqual(self.ask()["status"], "error")

    def replace_source(self, value):
        self.source.write_text(value)
        self.cache["entries"][PATH]["contentHash"] = "sha256:"+hashlib.sha256(self.source.read_bytes()).hexdigest()
        self.save()

    def test_invocation_name_after_receiver(self):
        link = edge(lines=(9,))
        link["evidence"][0]["lineEnd"] = 10
        self.graph["links"] = [link]
        self.replace_source(TEXT.replace("        reset();\n        reset();", "        this\n            .reset();"))
        site, = self.ask()["sites"]
        self.assertEqual((site["startLine"], site["line"], site["endLine"]), (9, 10, 10))
        self.assertIn(".reset()", site["snippet"])

    def test_colocated_calls_disclose_uncertainty(self):
        self.replace_source(TEXT.replace("        reset();", "        reset(); reset();"))
        result = self.ask()
        self.assertEqual(result["verifiedCount"], 0)
        self.assertEqual(result["unresolvedCount"], 2)
        self.assertEqual(result["unresolved"][0]["reason"], "indistinct_site")

    def test_previous_declaration_before_annotation(self):
        for prefix in ("int x = reset(); ", "void reset(String s) {} "):
            with self.subTest(prefix=prefix):
                self.replace_source(TEXT.replace("@Guard", prefix+"@Guard"))
                self.assertEqual(self.ask(line=3,path=PATH)["status"], "no_target")
                self.assertEqual(self.ask(line=5,path=PATH)["target"]["line"], 5)

    def test_bytecode_resolved_targets_have_no_heuristic_candidates(self):
        for provenance, confidence, expected in (
            ("bytecode-confirmed","EXACT",2), ("bytecode-minted","INFERRED",2),
            ("unknown","EXACT",0), ("exact-member","INFERRED",0),
            ("bytecode-confirmed","INFERRED",0), ("bytecode-minted","HEURISTIC",0)
        ):
            with self.subTest(provenance=provenance, confidence=confidence):
                link = edge()
                link["confidence"] = confidence
                for item in link["evidence"]:
                    item["confidence"] = confidence
                link["fields"].update(targetPrecision=provenance, resolutionStrategy=provenance,
                                      candidateIds=[], candidateCount=0)
                self.graph["links"] = [link]
                self.save()
                self.assertEqual(self.ask()["verifiedCount"], expected)

    def test_unbounded_name_inventory_reports_actual_limit(self):
        self.backend.call_tool.side_effect = [
            (page(candidates=[dict(ref(), rank=i+1)], omittedCount=16-i,
                  truncated=True, nextCallerPage=str(i)), 0, "") for i in range(16)]
        reply = self.ask(owner="demo.Desk",signature="reset()")
        self.assertEqual(reply["code"],"declaration_limit")
        self.assertIn("16 pages",reply["next"])
        self.assertNotIn("sites",reply)

    def test_body_statements_on_declaration_line_do_not_hide_header(self):
        for body in ("void reset() { one(); two(); }", "void reset() { one(); two();\n}"):
            with self.subTest(body=body):
                self.assertEqual(evidence.declaration(body, "reset"), 0)

    def test_multiline_comment_ending_inside_declaration_range(self):
        text = TEXT.replace("class Desk {", "class Desk { /*").replace("@Guard", " * reset() { */ @Guard")
        self.replace_source(text)
        self.assertEqual(self.ask(line=3,path=PATH)["status"], "no_target")
        self.assertEqual(self.ask(line=5,path=PATH)["target"]["line"], 5)

    def test_multiline_comment_ending_on_invocation_line(self):
        text = TEXT.replace("void run() {", "void run() { /*").replace("        reset();\n        reset();",
            "        reset(); */ reset();\n        reset();")
        self.replace_source(text)
        self.assertEqual([r["line"] for r in self.ask()["sites"]], [9, 10])
