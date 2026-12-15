import json
import tempfile
from pathlib import Path
import unittest
from unittest.mock import Mock

from lookup_service import Backend, Lookup, encode, route


ROOT = str(Path.cwd().resolve())


def bound(**changes):
    return {**dict(projectRoot=ROOT, state="SUCCEEDED", freshness="FRESH",
                   artifactGenerationId="g", graphGenerationId="g"), **changes}


def symbol(**changes):
    row = dict(artifactId="type:x.X", name="X", confidence="EXACT", rank=1,
               location=dict(path="src/X.java", startLine=2, endLine=10))
    return {**dict(unique=row, generationId="g", freshness="CURRENT"), **changes}


def search(*paths, **changes):
    rows = [dict(path=path, artifacts=[dict(id=f"x{i}", name="X", lines=[2, 3],
                                            rank=i, score=1/i, confidence="INFERRED")])
            for i, path in enumerate(paths, 1)]
    return {**dict(files=rows, generationId="g", pageInfo=dict(returned=len(rows), hasMore=False)),
            **changes}


def literal(*snippets):
    return dict(total=len(snippets), returned=len(snippets), hasMore=False,
                hits=[dict(path="X.java", line=n, snippet=t) for n, t in enumerate(snippets, 1)])


class LookupTest(unittest.TestCase):
    def setUp(self):
        self.backend = Mock()
        self.backend.bind.return_value = bound(), 0
        self.backend.call_tool.return_value = symbol(), 0, ""
        self.lookup = Lookup(ROOT, self.backend)

    def ask(self, query="X", **options):
        return self.lookup.call(dict(query=query, **options))

    def test_routing(self):
        for query, mode in [("X", "symbol"), ("a.b.Name", "symbol"), ("String#length", "symbol"),
                            ("Order.java", "file"), ("src/order", "file"),
                            ("find a missing widget", "description"), ("doIt();", "literal")]:
            self.assertEqual(route(query, "auto"), (mode, query))
        self.assertEqual(route('" text "', "auto"), ("literal", " text "))
        self.assertEqual(route('" text "', "literal"), ("literal", '" text "'))
        self.assertEqual(route("Order.java", "symbol"), ("symbol", "Order.java"))

    def test_invalid_arguments_never_bind(self):
        for bad in (None, [], {}, {"query": False}, {"query": " \t"}, {"query": "x" * 1025},
                    {"query": "x\nx"}, {"query": '""'}, {"query": "x", "limit": True},
                    {"query": "X", "root": "/tmp"}, {"query": "X", "minScore": 0},
                    {"query": "x", "mode": []}, {"query": "x", "mode": "other"},
                    {"query": "x", "maxBytes": 10}, {"query": "x", "maxBytes": 50000},
                    {"query": "x", "limit": 21}, {"query": "x", "limit": 0},
                    {"query": "../src/X.java"}, {"query": "/etc/passwd"}, {"query": "x//y"},
                    {"query": "x y", "minScore": float("nan")}):
            with self.subTest(bad=bad):
                self.assertEqual(self.lookup.call(bad)["code"], "invalid_request")
        self.backend.bind.assert_not_called()

    def test_symbol_identity_and_missing_location(self):
        result = self.ask()
        self.assertEqual(result["status"], "resolved")
        self.assertEqual(result["generation"], "g")
        self.assertEqual(result["rows"][0]["id"], "type:x.X")
        self.assertEqual(result["rows"][0]["line"], 2)
        self.assertEqual(result["rows"][0]["path"], "src/X.java")
        one = symbol()["unique"]
        del one["location"]
        self.backend.call_tool.return_value = dict(candidates=[one], omittedCount=2,
                                                  generationId="g", freshness="CURRENT"), 0, ""
        result = self.ask(limit=1)
        self.assertEqual(result["status"], "ambiguous")
        self.assertTrue(result["truncated"])
        self.assertNotIn("line", result["rows"][0])
        self.assertNotIn("path", result["rows"][0])

    def test_no_resolution(self):
        self.backend.call_tool.return_value = dict(noExactMatch=True, generationId="g",
                                                  diagnostics=[dict(code="resolve.no_match")]), 0, ""
        result = self.ask()
        self.assertEqual(result["status"], "no_candidates")
        self.assertIn("resolve.no_match", result["diagnostics"])
        self.assertTrue(result["noExactMatch"])

    def test_filename_filters_by_components(self):
        paths = ("aX.java", "src/X.java", "src/X.java", "src/x.java", "other/X.java")
        self.backend.search.return_value = search(*paths), 0, ""
        result = self.ask("X.java",fileMatch="indexed")
        self.assertEqual([x["path"] for x in result["rows"]], ["src/X.java", "other/X.java"])
        self.assertTrue(all("line" not in x for x in result["rows"]))
        self.assertEqual(self.ask("src/X.java",fileMatch="indexed")["rows"], [{"path": "src/X.java"}])
        self.assertEqual(self.ask("rc/X.java",fileMatch="indexed")["status"], "no_candidates")
        self.assertIn("page", result["scope"])

    def test_literal_preserves_spaces_and_reports_unverified_hits(self):
        self.fixture("foo\n foo \n")
        self.backend.call_tool.return_value = literal("foo", " foo "), 0, ""
        result = self.ask(" foo ", mode="literal")
        self.assertEqual(result["rows"], [dict(path="X.java", line=2, snippet=" foo ")])
        self.assertTrue(result["truncated"])
        self.assertNotIn("generation", result)
        self.assertEqual(self.backend.call_tool.call_args.args[1]["query"], " foo ")
        self.backend.call_tool.return_value = literal("foo"), 0, ""
        self.assertEqual(self.ask('" foo "')["status"], "incomplete")
        self.backend.call_tool.return_value = literal(), 0, ""
        self.assertEqual(self.ask('" foo "')["status"], "no_candidates")

    def test_treat_descriptions_as_leads_even_at_unit_score(self):
        self.backend.search.return_value = search("X.java", "Y.java"), 0, ""
        result = self.ask("unseen behavior", minScore=0.8)
        self.assertEqual(result["status"], "leads")
        self.assertEqual([(r["rank"], r["score"]) for r in result["rows"]], [(1, 1.0)])
        self.assertIn("lookup.score_filtered", result["diagnostics"])
        self.assertEqual(self.ask("unseen behavior", limit=1)["truncated"], True)

    def test_byte_limit_does_not_split_codepoints_or_rows(self):
        self.backend.search.return_value = search("λ" * 1600), 0, ""
        result = self.ask("long path", maxBytes=1024)
        self.assertEqual(result["status"], "incomplete")
        self.assertTrue(result["truncated"])
        self.assertEqual(result["rows"], [])
        self.assertLessEqual(len(encode(result).encode()), 1024)

    def test_stale_and_wrong_root(self):
        for bad in (bound(projectRoot="/other"), bound(state="FAILED"), bound(freshness="STALE"),
                    bound(graphGenerationId="foreign")):
            self.backend.bind.return_value = bad, 0
            self.assertEqual(self.ask()["code"], "index_unavailable")
        self.backend.call_tool.assert_not_called()

    def test_generation_drift_and_recovery(self):
        self.backend.call_tool.side_effect = [(symbol(generationId="next"), 0, ""), (symbol(), 0, "")]
        self.assertEqual(self.ask()["status"], "error")
        self.backend.stop.assert_called_once()
        self.assertEqual(self.ask()["status"], "resolved")

    def test_invalid_projection(self):
        for page in [dict(), symbol(freshness="STALE"), symbol(unique={}),
                     symbol(candidates=[]), symbol(unique=dict(artifactId="x", location={"path": "../x"}))]:
            self.backend.call_tool.return_value = page, 0, ""
            self.assertEqual(self.ask()["status"], "error")

    def test_strict_transport_rejects_error_and_mixed_blocks(self):
        backend = Backend()
        backend.bind = self.backend.bind
        backend.stop = Mock()
        engine = Lookup(ROOT, backend)
        block = dict(type="text", text=json.dumps(symbol()))
        for envelope in (dict(isError=True, content=[block]), dict(content=[block, block]),
                         dict(content=[dict(type="text", text="secret")]), {}):
            backend._rpc = Mock(side_effect=[envelope, dict(content=[block])])
            result = engine.call(dict(query="X"))
            self.assertEqual(result["status"], "error")
            self.assertNotIn("secret", encode(result))
            backend.stop.assert_called_once()
            backend.stop.reset_mock()
            self.assertEqual(engine.call(dict(query="X"))["status"], "resolved")

    def test_missing_or_renormalized_root_is_never_a_miss(self):
        self.backend.call_tool.return_value = literal(), 0, ""
        for path in (str(Path(__file__).resolve()), ROOT + " "):
            result = Lookup(path, self.backend).call({"query":"foo", "mode":"literal"})
            self.assertEqual(result["code"], "project_unavailable")
        self.backend.call_tool.assert_not_called()

    def test_coverage_limits_and_conflicting_metadata(self):
        self.backend.call_tool.return_value = dict(literal(), diagnostics=[dict(code="source.scope_empty")]), 0, ""
        self.assertEqual(self.ask('"literal"')["status"], "incomplete")
        self.backend.call_tool.return_value = dict(literal(), hasMore=True), 0, ""
        self.assertEqual(self.ask('"literal"')["status"], "error")
        self.backend.search.return_value = search("A", "B"), 0, ""
        self.assertEqual(self.ask("missing.java",fileMatch="indexed")["status"], "no_candidates")
        self.backend.search.return_value = search("A", diagnostics=["retrieval.not_indexed"]), 0, ""
        self.assertEqual(self.ask("A.java",fileMatch="indexed")["code"], "index_unavailable")

    def fixture(self, content):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        base = Path(temp.name).resolve()
        project = base / "project"
        project.mkdir()
        self.lookup = Lookup(str(project), self.backend)
        source = project / "X.java"
        source.write_text(content)
        return source

    def test_unavailable_and_capped_scan(self):
        for page in (symbol(), dict(generationId="g", noExactMatch=True)):
            page["diagnostics"] = [dict(code="resolve.candidate_scan_truncated")]
            self.backend.call_tool.return_value = page, 0, ""
            result = self.ask()
            self.assertEqual(result["status"], "incomplete")
            self.assertTrue(result["truncated"])
            self.assertNotIn("noExactMatch", result)
        self.backend.call_tool.return_value = dict(diagnostics=[dict(code="resolve.index_unavailable")]), 0, ""
        self.assertEqual(self.ask()["code"], "index_unavailable")

    def test_link_escape_changed_line_and_clipping(self):
        text = "query" + "X"*200
        file = self.fixture(text)
        self.backend.call_tool.return_value = literal(text[:200]+"…"), 0, ""
        result = self.ask('"query"')
        self.assertTrue(result["truncated"])
        self.assertEqual(result["status"], "incomplete")
        self.assertEqual(result["rows"][0]["snippet"], text[:200])
        self.assertEqual(self.ask('"…"')["rows"], [])
        file.write_text("query different")
        self.assertEqual(self.ask('"query"')["rows"], [])
        outside = file.parents[1] / "outside.java"
        file.rename(outside)
        file.symlink_to(outside)
        self.backend.call_tool.return_value = literal("query different"), 0, ""
        result = self.ask('"query"')
        self.assertEqual(result["rows"], [])
        self.assertNotIn("different", encode(result))

    def test_malformed_confidence_is_not_echoed_and_can_recover(self):
        for meta in ({"debug":"secret"}, {"countsByBand":{"EXACT":-1}}, {"highest":"EXACT"}):
            self.backend.search.return_value = search("X.java", responseConfidence=meta), 0, ""
            result = self.ask("class X")
            self.assertEqual(result["code"], "incomplete_response")
            self.assertNotIn("secret", encode(result))
        valid = dict(highest="INFERRED", lowest="INFERRED", countsByBand=dict(INFERRED=1))
        self.backend.search.return_value = search("X.java", responseConfidence=valid), 0, ""
        self.assertEqual(self.ask("class X")["responseConfidence"], valid)

    def test_marked_graph_only_and_mixed_confidence(self):
        for meta in (dict(excludedGraphRows=2), dict(highest="INFERRED", lowest="INFERRED",
                    countsByBand=dict(INFERRED=1), excludedGraphRows=1)):
            self.backend.search.return_value = search("A", "B", noExactMatch=True, responseConfidence=meta), 0, ""
            result = self.ask("unknown behavior")
            self.assertEqual(result["status"], "leads")
            self.assertTrue(result["noExactMatch"])
            self.assertEqual(len(result["rows"]), 2)
            self.assertEqual(result["responseConfidence"], meta)
        for count in (False, True, 0, -1, "2"):
            self.backend.search.return_value = search("A", responseConfidence=dict(excludedGraphRows=count)), 0, ""
            self.assertEqual(self.ask("unknown behavior")["code"], "incomplete_response")
