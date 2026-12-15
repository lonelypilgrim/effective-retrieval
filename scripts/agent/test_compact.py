from contextlib import redirect_stdout, redirect_stderr
from io import StringIO
import tempfile
from unittest.mock import patch
import unittest
from pathlib import Path

import compact


def row(n):
    return {"id": f"method:{n}", "rank": n, "name": f"item{n}", "lines": [n, n]}


def page(*numbers, cursor=None, path="sample.java"):
    return dict(generationId="g", files=[dict(path=path, artifacts=[row(n) for n in numbers])],
                pageInfo=dict(returned=len(numbers), hasMore=bool(cursor), cursor=cursor))


class Service:
    def __init__(self, *pages):
        self.pages = iter(pages)
        self.requests = []

    def search(self, term, **kwargs):
        self.requests.append((term, kwargs))
        return next(self.pages), 1, "wire"


class DisplayTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.source = self.root / "sample.java"
        self.source.write_text("first\nsecond\nthird\n")

    def render(self, *pages, limit=1, cursor=None):
        self.service = Service(*pages)
        return compact.search(self.service, self.root, "g", "topic", pages=limit, cursor=cursor)

    def test_repeated_file_clipped_pages(self):
        first = page(1, 2, cursor="afterA")
        second = page(3, cursor="afterB")
        result = self.render(first, second, limit=2)
        self.assertEqual(result.wire_bytes, 8)
        self.assertEqual(result.text.count("sample.java"), 1)
        for n, preview in enumerate(("first", "second", "third"), 1):
            self.assertEqual(result.text.count(f"  {n}: "), 1)
            self.assertEqual(result.text.count(f"item{n}"), 1)
            self.assertIn(preview, result.text)
        self.assertIn("unverified", result.text)
        self.assertIn("afterB", result.text)
        self.assertNotIn("afterA", result.text)
        self.assertEqual(self.service.requests[1][1]["cursor"], "afterA")
        self.assertEqual(self.service.requests[0][1]["group_by"], "file")
        self.assertIsNone(self.service.requests[0][1]["subject_anchor"])

    def test_explicit_continuation_changed_working_tree(self):
        self.source.write_text("different\n")
        text = self.render(page(1, 2), cursor="afterA").text
        self.assertEqual(self.service.requests[0][1]["cursor"], "afterA")
        self.assertIn("unverified", text)
        self.assertIn("different", text)
        self.assertIn("  2: ", text)
        self.assertIn("unavailable", text)

    def test_flat_matches_grouped_and_preserves_same_line(self):
        grouped = page(1, 2)
        grouped["files"][0]["artifacts"][1]["lines"] = [1, 1]
        flat = dict(generationId="g", pageInfo=grouped["pageInfo"],
                    data=[dict(id=f"method:{n}", rank=n, name=f"item{n}",
                               location=dict(path="sample.java", startLine=1, endLine=1)) for n in (1, 2)])
        result = self.render(flat)
        self.assertEqual(result.text, self.render(grouped).text)
        self.assertEqual(result.text.count("  1: "), 2)

    def test_unavailable_and_unsafe(self):
        external = self.root.parent / (self.root.name + ".outside")
        external.write_text("never-display-this")
        self.addCleanup(external.unlink)
        (self.root / "link").symlink_to(external)
        (self.root / "alias").symlink_to(self.source)
        for path in ("link", "../" + external.name, str(external), "missing", "alias"):
            text = self.render(page(1, path=path)).text
            self.assertIn("unavailable", text)
            self.assertNotIn("never-display-this", text)
            self.assertNotIn("first", text)

    def test_untrusted_text(self):
        self.source.write_text("prefix\x1b[31m" + "b" * 1000 + "never-tail")
        hostile = page(1)
        hostile["files"][0]["artifacts"][0]["name"] = "\nremapped\u202e"
        text = self.render(hostile).text
        self.assertNotIn("\x1b", text)
        self.assertNotIn("\u202e", text)
        self.assertNotIn("\nremapped", text)
        self.assertNotIn("never-tail", text)
        self.assertIn("prefix", text)

    def test_reject_malformed_or_mixed_coverage(self):
        for broken in (dict(page(1), generationId="stale"), dict(page(1), data=[]),
                       dict(page(1), pageInfo={"returned": 0}), page(1, 1),
                       dict(page(1), files=None), dict(page(1), diagnostics="bad"),
                       dict(page(1), pageInfo={"returned": 1, "hasMore": True}),
                       {"generationId": "g"}, {"error": "unavailable"}):
            with self.subTest(broken=broken), self.assertRaises(ValueError):
                self.render(broken)
        for next_page in (page(2, cursor="c"), dict(page(2), generationId="stale"),
                          page(1)):
            with self.assertRaises(ValueError):
                self.render(page(1, cursor="c"), next_page, limit=2)

    def test_reject_cursor_replacement_and_duplicate_flat_rank(self):
        for code in ("search.invalid_cursor", "search.stale_cursor", "search.cursor_parameter_mismatch"):
            with self.assertRaises(ValueError):
                self.render(dict(page(1), diagnostics=[code]), cursor="c")
        with self.assertRaises(ValueError):
            self.render(dict(generationId="g", data=[dict(id="a", rank=1), dict(id="b", rank=1)],
                             pageInfo=dict(returned=2, hasMore=False)))

    def test_empty_refused_and_clipped(self):
        empty = dict(generationId="g", pageInfo=dict(returned=0, hasMore=False))
        self.assertEqual(self.render(empty).status, "empty")
        refused = dict(empty, diagnostics=["search.query_ceiling_exceeded"])
        result = self.render(refused)
        self.assertEqual(result.status, "refused")
        self.assertIn("search.query_ceiling_exceeded", result.text)
        body = page(1)
        del body["pageInfo"]
        response = {"result": body, "truncation": {"droppedResults": 3}}
        self.assertIn("clipped", self.render(response).text)
        with self.assertRaises(ValueError):
            self.render(dict(response, result=empty))

    def test_cli_status_and_cleanup(self):
        binding = {"state": "SUCCEEDED", "freshness": "FRESH", "projectRoot": str(self.root),
                   "artifactGenerationId": "g", "graphGenerationId": "g"}
        args = ["--root", str(self.root), "--jar", "unused.jar", "topic"]
        refused = dict(generationId="g", pageInfo=dict(returned=0, hasMore=False),
                       diagnostics=["search.query_ceiling_exceeded"])
        for change, payload, status in [({}, page(1), 0), ({}, refused, 2),
                                        ({}, dict(refused, diagnostics=["retrieval.not_indexed"]), 3),
                                        ({}, dict(refused, diagnostics=["retrieval.stale_generation"]), 3),
                                        ({}, dict(refused, diagnostics=["retrieval.bm25_suppressed"]), 3),
                                        ({"freshness": "STALE"}, page(1), 3),
                                        ({"state": "FAILED"}, page(1), 3),
                                        ({"projectRoot": "other"}, page(1), 3),
                                        ({"graphGenerationId": "other"}, page(1), 3),
                                        ({}, {"error": "do-not-echo"}, 3)]:
            with self.subTest(change=change, status=status), patch.object(compact, "ERService") as api:
                instance = api.return_value
                instance.bind.return_value = (dict(binding, **change), 0)
                instance.search.return_value = payload, 1, "wire"
                out, err = StringIO(), StringIO()
                with redirect_stdout(out), redirect_stderr(err):
                    self.assertEqual(compact.main(args), status)
                if change:
                    instance.search.assert_not_called()
                if status == 0:
                    self.assertIn("  1: ", out.getvalue())
                if status == 3:
                    self.assertTrue(err.getvalue())
                    self.assertEqual(out.getvalue(), "")
                self.assertNotIn("do-not-echo", out.getvalue() + err.getvalue())
                instance.stop.assert_called_once_with()

    def test_file_only_and_missing_path(self):
        data = page(1)
        entry = data["files"][0]
        del entry["path"]
        del entry["artifacts"][0]["lines"]
        result = self.render(data)
        self.assertIn("[path unavailable]", result.text)
        self.assertIn("  ?: #1 item1", result.text)
        self.assertIn("preview unavailable", result.text)

    def test_approximate_leads_warn(self):
        payload = dict(page(1), noExactMatch=True, diagnostics=["retrieval.bm25_false_positive_risk"])
        result = self.render(payload)
        self.assertEqual(result.status, "leads")
        self.assertIn("no exact match", result.text)
        self.assertIn("false_positive_risk", result.text)

    def test_gateway_withholds_cursor_and_keeps_survivors(self):
        for body in (page(1), dict(generationId="g", data=[dict(id="a", name="item1", rank=1)])):
            body.update(pageInfo=dict(returned=1, hasMore=True), truncated=True,
                        truncation=dict(droppedResults=2), diagnostics=["retrieval.response_truncated"])
            result = self.render(body, limit=2)
            self.assertIn("item1", result.text)
            self.assertIn("Narrow", result.text)
            self.assertEqual(len(self.service.requests), 1)
            with self.assertRaises(ValueError):
                self.render(dict(body, pageInfo=dict(returned=1, hasMore=True, cursor="skip")))
            with self.assertRaises(ValueError):
                self.render(dict(body, truncation=dict(droppedResults=0)))

    def test_zero_survivors_and_suppression_are_not_empty(self):
        minimal = dict(generationId="g", truncated=True, truncation=dict(droppedResults=5))
        empty = dict(generationId="g", pageInfo=dict(returned=0, hasMore=False))
        for data in (minimal, dict(minimal, files=[], pageInfo=dict(returned=0, hasMore=True)),
                     dict(empty, diagnostics=["query_bound.content_tokens_capped"]),
                     dict(empty, diagnostics=["retrieval.bm25_suppressed"])):
            result = self.render(data)
            self.assertEqual("incomplete", result.status)
            self.assertNotIn("No indexed matches", result.text)
            for code in data.get("diagnostics", []):
                self.assertIn(code, result.text)
        for code in ("retrieval.stale_generation", "retrieval.not_indexed"):
            for data in (empty, page(1)):
                with self.assertRaisesRegex(ValueError, code):
                    self.render(dict(data, diagnostics=[code]))

    def test_page_local_advisory_and_global_rank(self):
        first = page(1, cursor="c")
        second = dict(page(2), diagnostics=["retrieval.bm25_false_positive_risk"])
        result = self.render(first, second, limit=2)
        self.assertNotIn("no exact match", result.text)
        self.assertIn("retrieval.bm25_false_positive_risk", result.text)
        for rank in (1, 2):
            third = page(3)
            third["files"][0]["artifacts"][0]["rank"] = rank
            with self.assertRaises(ValueError):
                self.render(page(2, cursor="c"), third, limit=2)
        for cursor in ("bad cursor", "token;next", "bad\n"):
            with self.assertRaises(ValueError):
                self.render(page(1, cursor=cursor))

    def test_followed_clipped_page_with_cursor_is_recovered(self):
        first = dict(page(1, cursor="after"), truncated=True)
        self.assertIn("--cursor=after", self.render(first).text)
        result = self.render(first, page(2), limit=2)
        self.assertNotIn("clipped", result.text)
        self.assertNotIn("--cursor=", result.text)
        self.assertIn("item2", result.text)

    def test_oversized_match_skipped_before_replay_or_at_end(self):
        first = dict(generationId="g", truncated=True, data=[],
                     diagnostics=["RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY"],
                     pageInfo=dict(total=2, returned=0, omittedCount=1, hasMore=True, cursor="skip"))
        partial = self.render(first)
        self.assertEqual("incomplete", partial.status)
        self.assertIn("oversized", partial.text)
        self.assertIn("--cursor=skip", partial.text)
        combined = self.render(first, page(2), limit=2)
        self.assertIn("oversized", combined.text)
        self.assertEqual(1, combined.text.count("item2"))
        self.assertNotIn("--cursor", combined.text)
        self.assertEqual("skip", self.service.requests[1][1]["cursor"])
        last = dict(first, pageInfo=dict(total=1, returned=0, omittedCount=0, hasMore=False, cursor="end"))
        final = self.render(last, limit=2)
        self.assertEqual(1, len(self.service.requests))
        self.assertEqual("incomplete", final.status)
        self.assertIn("oversized", final.text)
        self.assertNotIn("--cursor", final.text)
        for bad in (dict(first, diagnostics=[]), dict(first, truncated=False)):
            with self.assertRaises(ValueError):
                self.render(bad)
