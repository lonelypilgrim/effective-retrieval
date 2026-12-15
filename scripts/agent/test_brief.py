"""End-to-end brief mode over ordinary pages and a pinned temporary project."""
import json
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import lookup
from lookup_service import Lookup, encode
import test_callers as fixture


class BriefTest(unittest.TestCase):
    def setUp(self):
        fx = self.fx = fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        fx.backend.native_callers = False
        self.engine = Lookup(str(fx.root), fx.backend)
        self.session = lookup.Session(self.engine)
        self.addCleanup(self.session.selection.close)
        self.receipt = fx.store / "index-publication.json"

    def small(self, name="find_callers", **fields):
        args = dict(fields, brief=True)
        if name != "er_lookup":
            args["name"] = "reset"
        page = self.session.dispatch(name, args)
        budget = min(1200, fields.get("maxBytes", 1200))
        for sorted_keys in (True, False):
            raw = json.dumps(page, sort_keys=sorted_keys, ensure_ascii=False, separators=(",", ":")).encode()
            self.assertLessEqual(len(raw), budget)
            self.assertEqual(json.loads(raw), page)
        self.assertTrue(page["next"])
        return page

    def test_page_identity_and_full_cursor(self):
        args = dict(name="reset", limit=1, maxBytes=2048)
        full = self.session.dispatch("find_callers", args)
        page = self.small(limit=1, maxBytes=2048)
        self.assertEqual(page["status"], "verified")
        self.assertTrue(page["truncated"])
        self.assertEqual(page["omittedOnPage"], 0)
        self.assertEqual(page["target"]["id"], fixture.TARGET)
        self.assertEqual(page["target"]["line"], 5)
        self.assertNotIn("snippet", page["sites"][0])
        for key in ("caller","line","path","proof","producer","startLine","endLine","test",
                    "evidenceIndex","confidence","evidenceConfidence"):
            self.assertEqual(page["sites"][0][key], full["sites"][0][key])
        args["detailFor"] = page["detailFor"]
        self.assertEqual(self.session.dispatch("find_callers", args), full)
        following = self.small(limit=1, maxBytes=2048, cursor=full["cursor"])
        self.assertEqual(following["sites"][0]["line"], 10)
        self.assertNotEqual(page["detailFor"], following["detailFor"])

    def test_exact_proof_decomposition(self):
        edge = self.fx.graph["links"][0]
        prefix = fixture.CALLER + ":calls:" + fixture.TARGET + ":L"
        for suffix in ("51", "051", "51:extra"):
            edge["id"] = prefix + suffix
            self.fx.save()
            row = self.small()["sites"][0]
            proof = prefix+str(row["proofLine"]) if "proofLine" in row else row["proof"]
            self.assertEqual(proof, edge["id"])

    def test_choice_and_unresolved_only_continuation(self):
        selected = self.fx.ask()["target"]
        alternatives = [selected, dict(selected, id="java.method:Other#reset()", owner="Other")]
        choice = dict(status="ambiguous", scope="all", coverage="open", generation="g",
                      choices=alternatives, unresolved=[], truncated=False, next="Select an owner.")
        with patch.object(self.session.services["find_callers"], "call", return_value=choice):
            brief = self.small()
            self.assertEqual(brief["status"], "ambiguous")
            self.assertEqual(len(brief["choices"]), 2)
            self.assertNotIn("target", brief)
            self.assertNotIn("sites", brief)
        extra = fixture.edge()
        extra["confidence"] = "HEURISTIC"
        self.fx.graph["links"].append(extra)
        self.fx.save()
        first = self.fx.ask(limit=2)
        last = self.small(limit=2, cursor=first["cursor"])
        self.assertEqual(last["sites"], [])
        self.assertEqual(last["unresolved"][0]["reason"], "unsupported_proof")
        self.assertEqual(last["omittedOnPage"], 0)
        detail = self.session.dispatch("find_callers", dict(name="reset", limit=2, cursor=first["cursor"],
                                                           detailFor=last["detailFor"]))
        self.assertEqual(last["unresolved"], detail["unresolved"])

    def test_no_calls_and_text_never_become_verified(self):
        miss = self.small(scope="tests")
        self.assertEqual(miss["status"], "no_verified_sites")
        self.assertEqual(miss["scope"], "tests")
        self.assertEqual(miss["recovery"]["cause"], "wrong_scope")
        mixed = self.small("find_usages")
        self.assertEqual(mixed["graph"], "verified")
        self.assertEqual(mixed["groups"][0]["kind"], "verified")
        text = self.small("find_usages", textOnly=True)
        self.assertEqual(text["graph"], "disabled")
        self.assertTrue(text["groups"])
        self.assertTrue(all(group["kind"] == "text" for group in text["groups"]))
        self.assertNotIn("proof", encode(text))

    def test_overflow_never_skips_first_item(self):
        rows = [dict(path="文"*450),dict(path="short")]
        page = dict(status="matches", mode="file", scope="files", rows=rows, truncated=False, next="Open.")
        with patch.object(self.engine, "call", return_value=page):
            self.assertEqual(self.small("er_lookup", query="x")["code"], "brief_unavailable")
            rows.reverse()
            brief = self.small("er_lookup", query="x", maxBytes=1024)
            self.assertEqual(brief["rows"], [{"path":"short"}])
            self.assertEqual(brief["omittedOnPage"], 1)
            self.assertFalse(brief["truncated"])
            self.assertEqual(self.session.dispatch("er_lookup",dict(query="x",maxBytes=1024,
                             detailFor=brief["detailFor"])),page)

    def test_unindexed_file_reply_and_changed_page(self):
        self.receipt.unlink()
        args = dict(query="Desk.java", maxBytes=1024)
        brief = self.small("er_lookup", **args)
        self.assertNotIn("generation", brief)
        args["detailFor"] = brief["detailFor"]
        self.assertEqual(self.session.dispatch("er_lookup", args)["rows"][0]["path"], fixture.PATH)
        (self.fx.root/"Desk.java").write_text("class Other {}")
        self.assertEqual(self.session.dispatch("er_lookup", args)["code"], "detail_changed")

    def test_changed_publication_root_reader_or_args(self):
        token = self.small()["detailFor"]
        args = dict(name="reset", detailFor=token)
        for change in (dict(scope="all"),dict(detailFor="0"*64)):
            self.assertEqual(self.session.dispatch("find_callers", args | change)["code"], "detail_changed")
        self.assertEqual(self.session.dispatch("find_usages", args)["code"], "detail_changed")
        answer = self.fx.ask()
        self.fx.backend.native_callers = True
        with patch.object(self.session.services["find_callers"], "call", return_value=answer):
            self.assertEqual(self.session.dispatch("find_callers", args)["code"], "detail_changed")
        self.fx.backend.native_callers = False
        self.fx.save("second")
        self.assertEqual(self.session.dispatch("find_callers", args)["code"], "detail_changed")
        self.session.selection.close()
        self.assertEqual(self.small()["code"], "project_changed")

    def test_unreadable_and_overlong_publications(self):
        with patch("brief.bounded_file", return_value=None):
            self.assertEqual(self.small("er_lookup", query="Desk.java")["code"], "publication_unavailable")
        for suffix in (b"x", b"y"):
            self.receipt.write_bytes(b"a"*16385+suffix)
            self.assertEqual(self.small("er_lookup", query="Desk.java")["code"], "publication_unavailable")
        self.receipt.unlink()
        self.receipt.symlink_to(self.fx.source)
        self.assertEqual(self.small("er_lookup", query="Desk.java")["code"], "publication_unavailable")

    def test_root_and_receipt_changes_during_one_shot_detail(self):
        from brief import request
        selection = self.session.selection
        args = dict(query="Desk.java", mode="file")
        full = self.session.dispatch("er_lookup", args)
        detail = self.small("er_lookup", **args)["detailFor"]

        def rotate(ordinary):
            self.assertEqual(ordinary, args)
            self.fx.save("rotated")
            return full

        result = request(selection, self.fx.backend, "er_lookup", args | dict(detailFor=detail), rotate)
        self.assertEqual(result["code"], "publication_changed")
        self.assertNotIn("rows", result)
        def replace(ordinary):
            self.fx.root.rename(self.fx.root.with_name(self.fx.root.name+".old"))
            self.fx.root.mkdir()
            return full
        old = self.fx.root.with_name(self.fx.root.name+".old")
        try:
            response = request(selection, self.fx.backend, "er_lookup", args | dict(detailFor=detail), replace)
            self.assertEqual(response["code"], "project_changed")
            self.assertNotIn("rows", response)
        finally:
            if old.is_dir():
                self.fx.root.rmdir()
                old.rename(self.fx.root)

    def test_lookup_leads_require_locations_and_keep_diagnostics(self):
        row = dict(path="src/Desk.java", line=4, endLine=8, score=0.36, id="method:Desk")
        page = dict(status="leads", mode="description", scope="indexed", rows=[row], generation="g",
                    freshness="FRESH", truncated=True, next="Check source.", diagnostics=["lookup.score_filtered"])
        with patch.object(self.engine, "call", return_value=page):
            brief = self.small("er_lookup", query="reset a desk")
            for key in ("status","scope","diagnostics","generation","freshness","rows","truncated"):
                self.assertEqual(brief[key], page[key])
            row.pop("line")
            self.assertEqual(self.small("er_lookup",query="reset a desk")["code"], "brief_unavailable")

    def test_real_cli_file_retry_and_bad_token(self):
        cmd = [sys.executable, "-B", lookup.__file__, "--jar", "unused", "--root", str(self.fx.root), "Desk.java"]
        brief = json.loads(subprocess.check_output(cmd+["--brief"],timeout=15))
        full = json.loads(subprocess.check_output(cmd+["--detail-for",brief["detailFor"]],timeout=15))
        self.assertEqual(full, json.loads(subprocess.check_output(cmd,timeout=15)))
        self.fx.save("replaced")
        failed = subprocess.run(cmd+["--detail-for",brief["detailFor"]],capture_output=True,timeout=15)
        self.assertEqual(failed.returncode,2)
        self.assertEqual(json.loads(failed.stdout)["code"],"detail_changed")
        for extra in (["--brief","--brief"],["--brief","--detail-for",brief["detailFor"]]):
            self.assertEqual(subprocess.run(cmd+extra,capture_output=True,timeout=15).returncode,2)

    def test_invalid_fields(self):
        for extra in (dict(brief=1), dict(brief=None), dict(brief="true"), dict(detailFor="x"),
                      dict(detailFor=None), dict(detailFor="A"*64), dict(brief=False,detailFor="0"*64)):
            with self.subTest(extra=extra):
                result = self.session.dispatch("find_callers", {"name":"reset", **extra})
                self.assertEqual(result["code"], "invalid_request")
        self.assertEqual(self.session.dispatch("er_project",dict(brief=True))["code"],"invalid_request")
        self.fx.backend.bind.assert_not_called()

    def test_invalid_proofs_do_not_terminate_stdio(self):
        self.fx.graph["links"][0]["id"] = 7
        self.fx.save()
        calls = [dict(name=name,arguments=dict(name="reset",brief=True))
                 for name in ("find_callers","find_usages")]
        calls.append(dict(name="er_lookup",arguments=dict(query="Desk.java",brief=True)))
        for batch in (True, False):
            frames = calls
            if not batch:
                frames = [dict(jsonrpc="2.0",id=1,method="initialize",params={"protocolVersion":"2024-11-05"}),
                          dict(jsonrpc="2.0",method="notifications/initialized")]
                frames += [dict(jsonrpc="2.0",id=i,method="tools/call",params=c)
                           for i,c in enumerate(calls,2)]
            sink = io.BytesIO()
            source = io.BytesIO(b"".join(encode(f).encode()+b"\n" for f in frames))
            lookup.serve(self.engine,source,sink,selection=self.session.selection,batch=batch)
            pages = [json.loads(line) for line in sink.getvalue().splitlines()]
            if not batch:
                pages = [json.loads(p["result"]["content"][0]["text"]) for p in pages[1:]]
            self.assertEqual(len(pages), 3)
            for failure in pages[:2]:
                self.assertEqual(failure["status"],"error")
                self.assertLessEqual(len(encode(failure).encode()),1200)
                self.assertEqual(set(failure),{"status","code","next"})
            self.assertEqual(pages[2]["rows"][0]["path"],fixture.PATH)
        self.fx.graph["links"][0]["id"] = "valid"
        self.fx.save("repaired")
        self.assertEqual(self.small()["sites"][0]["proof"], "valid")

    def test_ambiguous_cli_selection_is_bounded(self):
        with tempfile.TemporaryDirectory() as tmp:
            cwd = Path(tmp)
            for i in range(7):
                cwd /= "資"*28
                cwd.mkdir()
                (cwd/"pom.xml").touch()
            cmd = [sys.executable,"-B",lookup.__file__,"--jar","unused","--brief","Desk.java"]
            result = subprocess.run(cmd,cwd=cwd,capture_output=True,timeout=20,
                                    env={k:v for k,v in os.environ.items() if k!="EFFECTIVE_RETRIEVAL_ROOT"})
            self.assertEqual(result.returncode, 2)
            self.assertLessEqual(len(result.stdout.rstrip()), 1200)
            self.assertEqual(json.loads(result.stdout)["code"],"ambiguous_project")
