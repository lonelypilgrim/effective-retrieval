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

    def table(self, **fields):
        page = self.session.dispatch("find_callers",dict(name="reset",callerTable=True,**fields))
        self.assertLessEqual(len(encode(page).encode()),1200)
        return page

    def test_table_contract_and_dispatch(self):
        for tool in self.session.tools:
            prop = tool["inputSchema"]["properties"].get("callerTable")
            if tool["name"] == "find_callers":
                self.assertEqual(prop["type"],"boolean")
            else:
                self.assertIsNone(prop)
                self.assertEqual(self.session.dispatch(tool["name"],dict(callerTable=True))["code"],"invalid_request")
        for extra in (dict(callerTable=1),dict(callerTable=None),dict(callerTable="true"),
                      dict(callerTable=False,brief=False),dict(callerTable=True,detailFor="0"*64)):
            self.assertEqual(self.session.dispatch("find_callers",dict(name="reset",**extra))["code"],"invalid_request")
        self.fx.backend.bind.assert_not_called()
        self.assertEqual(self.table(maxBytes=1200)["code"],"invalid_request")
        ordinary = self.session.dispatch("find_callers",dict(name="reset"))
        self.assertEqual(self.session.dispatch("find_callers",dict(name="reset",callerTable=False)),ordinary)
        self.session.state = "ready"
        params = dict(name="find_callers",arguments=dict(name="reset",callerTable=True))
        response = self.session.request(dict(method="tools/call",jsonrpc="2.0",id=2,params=params))
        self.assertEqual(response["result"]["content"][0]["text"],encode(self.table()))
        self.assertEqual(self.session.batch(params),self.table())

    def test_table_repeated_calls_and_literal_proof(self):
        full = self.fx.ask()
        original = full["sites"][0]
        proof = fixture.CALLER + ":calls:" + fixture.TARGET + ":L9"
        full["sites"] = [dict(original,column=5,proof=proof),
                         dict(original,column=15,proof="other|雪:L09",evidenceIndex=1),
                         dict(full["sites"][1],confidence="EXACT")]
        full.update(verifiedCount=3,unresolvedCount=1,unresolved=[dict(caller="other",reason="unsupported_proof")],
                    tree=dict(status="current"))
        with patch.object(self.session.services["find_callers"],"call",return_value=full):
            table = self.table()
        self.assertEqual(table["tree"],full["tree"])
        self.assertEqual(table["omittedOnPage"],0)
        self.assertEqual(table["unresolved"],full["unresolved"])
        self.assertEqual(table["siteCommon"]["producer"],"java-source")
        self.assertTrue(set(table["siteCommon"]).isdisjoint(table["siteFields"]))
        for cells,expected in zip(table["siteRows"],full["sites"],strict=True):
            row = dict(table["siteCommon"])
            row.update({k:v for k,v in zip(table["siteFields"],cells,strict=True) if v is not None})
            if "proofLine" in row:
                row["proof"] = row["caller"]+":calls:"+table["target"]["id"]+":L"+str(row.pop("proofLine"))
            self.assertEqual(row,{k:v for k,v in expected.items() if k not in ("snippet","snippetClipped")})

    def test_table_utf8_and_no_skipping(self):
        page = self.fx.ask()
        row = page["sites"][0]
        page.update(sites=[row],verifiedCount=1)
        with patch.object(self.session.services["find_callers"],"call",return_value=page):
            row["path"] = "雪.java"
            row["path"] += "x"*(1200-len(encode(self.table()).encode()))
            self.assertEqual(len(encode(self.table()).encode()),1200)
            row["path"] += "y"
            self.assertEqual(self.table()["code"],"brief_unavailable")
            page.update(sites=[dict(row,path="a"),row,dict(row,path="b")],verifiedCount=3)
            table = self.table()
            self.assertEqual(table["omittedOnPage"],2)
            self.assertEqual(len(table["siteRows"]),1)
            self.assertFalse(table["truncated"])
            page["sites"][-1]["proof"] = " "
            self.assertEqual(self.table()["code"],"invalid_proof")

    def test_table_detail_and_second_page(self):
        first = self.table(limit=1)
        self.assertEqual(first["omittedOnPage"],0)
        self.assertTrue(first["truncated"])
        self.assertIn("detailFor",first["next"])
        self.assertIn("cursor",first["next"])
        args = dict(name="reset",limit=1,detailFor=first["detailFor"])
        detail = self.session.dispatch("find_callers",args)
        self.assertEqual(detail,self.fx.ask(limit=1))
        self.assertEqual(self.session.dispatch("find_callers",args),detail)
        last = self.table(limit=1,cursor=detail["cursor"])
        self.assertEqual(last["siteRows"][0][last["siteFields"].index("line")],10)
        self.assertEqual(self.session.dispatch("find_callers",args|dict(limit=2))["code"],"detail_changed")
        with patch.object(self.session.services["find_callers"],"call",return_value=detail):
            self.fx.backend.native_callers = True
            self.assertEqual(self.session.dispatch("find_callers",args)["code"],"detail_changed")
            self.fx.backend.native_callers = False
            detail["sites"][0]["snippet"] = "other"
            self.assertEqual(self.session.dispatch("find_callers",args)["code"],"detail_changed")
        self.fx.save("new")
        self.assertEqual(self.session.dispatch("find_callers",args)["code"],"detail_changed")
        self.session.selection.close()
        self.assertEqual(self.table()["code"],"project_changed")

    def test_table_abstention_and_choice(self):
        no_calls = self.table(intent="callers",scope="tests")
        self.assertEqual(no_calls["decision"],"abstain")
        self.assertNotIn("siteRows",no_calls)
        target = self.fx.ask()["target"]
        choice = dict(status="ambiguous",scope="all",coverage="open",generation="g",
                      choices=[target,dict(target,id="other",signature="reset(int)")],
                      truncated=True,cursor="opaque",next="Choose.",unresolved=[])
        with patch.object(self.session.services["find_callers"],"call",return_value=choice):
            table = self.table()
            self.assertEqual(table["choices"],choice["choices"])
            self.assertIn("callerTable",table["next"])
            self.assertNotIn("siteRows",table)
            choice.update(choices=[],diagnostics=["長"*500])
            self.assertEqual(self.table()["code"],"brief_unavailable")
        self.fx.backend.check_tree = True
        self.assertEqual(self.table()["code"],"tree_incomplete")
        self.fx.backend.check_tree = False
        self.fx.graph["links"][0]["confidence"]="HEURISTIC"
        self.fx.save()
        page = self.table(intent="callers")
        self.assertEqual(page["decision"],"abstain")
        self.assertEqual(page["unresolved"][0]["reason"],"unsupported_proof")
        self.assertNotIn("siteRows",page)

    def test_table_rechecks_tree_and_refuses_hidden_lead_overflow(self):
        self.fx.backend.check_tree = True
        manifest = self.fx.store/"index-manifest.json"
        manifest.write_text(encode(dict(generationId="g",diagnostics=[])))
        current = self.table()
        self.assertEqual(current["tree"]["status"],"current")
        (self.fx.root/"Extra.java").write_text("class Extra {}")
        self.assertEqual(self.table()["code"],"tree_changed")
        request = dict(name="reset",detailFor=current["detailFor"])
        self.assertEqual(self.session.dispatch("find_callers",request)["code"],"detail_changed")
        self.fx.backend.check_tree = False
        page = self.fx.ask()
        page.update(unresolved=[dict(caller="長"*500,reason="unsupported_proof")],unresolvedCount=1)
        with patch.object(self.session.services["find_callers"],"call",return_value=page):
            table = self.table()
            self.assertEqual(table["omittedOnPage"],1)
            self.assertEqual(table["unresolved"],[])
            self.assertIn("detailFor",table["next"])
            page.update(sites=[],verifiedCount=0,status="no_verified_sites")
            self.assertEqual(self.table()["code"],"brief_unavailable")

    def test_table_cli_rejects_other_commands_and_conflicting_views(self):
        cmd = [sys.executable,"-B",lookup.__file__,"--jar","unused","--caller-table"]
        for flags in (["Desk.java"],["--usages","reset"],["--project"],["--callers","reset","--brief"],
                      ["--callers","reset","--detail-for","0"*64],["--callers","reset","--caller-table"]):
            result = subprocess.run(cmd+flags,capture_output=True,timeout=10)
            self.assertEqual(result.returncode,2)
            self.assertEqual(result.stdout,b"")
            self.assertIn(b"error:",result.stderr)

    def test_table_non_site_instructions_precede_size_check(self):
        page = dict(status="ambiguous",scope="all",generation="g",coverage="open",truncated=True,
                    cursor="opaque",next="Choose.",unresolved=[],choices=[self.fx.ask()["target"]])
        with patch.object(self.session.services["find_callers"],"call",return_value=page):
            choice = page["choices"][0]
            choice["owner"] += "x"*(1200-len(encode(self.table()).encode()))
            self.assertEqual(len(encode(self.table()).encode()),1200)
            choice["owner"] += "x"
            self.assertEqual(self.table()["code"],"brief_unavailable")
            self.assertEqual(self.small()["status"],"ambiguous")

    def context(self, query="reset", **fields):
        return self.session.dispatch("find_callers",dict(name="reset",callerContext=query,**fields))

    def test_context_short_method_and_replay(self):
        for query in ("unrelated", "雪"*256):
            view = self.context(query,limit=1)
            self.assertEqual(view["windows"],[[1,8,fixture.TEXT.splitlines()[7:11]]])
            self.assertLessEqual(len(encode(view).encode()),1200)
            self.assertIn("cursor",view["next"])
            self.assertNotIn("callerTable",view["next"])
            self.assertEqual(view["siteRows"],self.table(limit=1)["siteRows"])
            ordinary = self.fx.ask(limit=1)
            self.assertEqual(self.session.dispatch("find_callers",dict(
                name="reset",limit=1,detailFor=view["detailFor"])),ordinary)
        self.assertNotIn("windows",self.context(scope="tests"))
        self.assertEqual(self.context()["next"],"Expand.")

    def test_context_competing_cues_and_unicode(self):
        lines = ["雪"*32]*21
        lines[5],lines[10],lines[15] = "beforeGuard", "run();", "afterGuard"
        for cue,expected in [("before",6),("after",16)]:
            page = dict(siteRows=[["a",11,"b"]],pad="a"*600)
            result = lookup.brief.with_context(page,cue,{("a","b"):(lines,1,21)},1200)
            (row,start,source), = result["windows"]
            self.assertEqual(row,1)
            self.assertEqual(source,lines[start-1:start-1+len(source)])
            self.assertIn(11,range(start,start+len(source)))
            self.assertIn(expected,range(start,start+len(source)))
            self.assertLessEqual(len(encode(result).encode()),1200)
        lines[10] = "雪"*500
        page = dict(siteRows=[["a",11,"b"]])
        self.assertNotIn("windows",lookup.brief.with_context(page,"雪",{("a","b"):(lines,1,21)},1200))

    def test_context_sites_keep_columns_at_budget(self):
        full = self.fx.ask()
        for i,row in enumerate(full["sites"]):
            row.update(column=5+i*10,line=9)
        def ordinary(args,sources=None):
            if sources is not None:
                sources[fixture.PATH,fixture.CALLER] = (["x"*300]*11,8,11)
            return full
        with patch.object(self.session.services["find_callers"],"call",side_effect=ordinary):
            full["sites"][0]["proof"] += "雪"
            full["sites"][0]["proof"] += "x"*(1200-len(encode(self.table()).encode()))
            table = self.table()
            self.assertEqual(len(encode(table).encode()),1200)
            result = self.context()
            self.assertLessEqual(len(encode(result).encode()),1200)
            self.assertNotIn("windows",result)
            self.assertEqual(result["omittedOnPage"],0)
            self.assertEqual(len(result["siteRows"]),2)
            self.assertEqual({**result,"next":table["next"]},table)
            self.assertEqual(self.session.dispatch("find_callers",dict(name="reset",
                             detailFor=result["detailFor"])),full)
            full["sites"][0]["proof"] += "x"*500
            self.assertEqual(self.context()["code"],"brief_unavailable")
            self.assertNotIn("callerTable",self.context()["next"])

    def test_context_two_callers(self):
        page = dict(siteRows=[["a",1,"f"],["b",2,"g"]])
        sources = {("b","g"):(["ignored","second"],2,2),("a","f"):(["first"],1,1)}
        result = lookup.brief.with_context(page,"no cue",sources,1200)
        self.assertEqual(result["windows"],[[1,1,["first"]],[2,2,["second"]]])

    def test_context_validation_before_reads(self):
        session = lookup.Session(self.engine,selection=self.session.selection,change_tests=True,service_flows=True)
        with patch.object(lookup,"bounded_file",side_effect=AssertionError), \
             patch.object(lookup.brief,"publication",side_effect=AssertionError):
            for tool in session.tools:
                advertised = "callerContext" in tool["inputSchema"]["properties"]
                self.assertEqual(advertised,tool["name"]=="find_callers")
                if not advertised:
                    self.assertEqual(session.dispatch(tool["name"],dict(callerContext="q"))["code"],
                                     "invalid_request")
            for q in (None,True,"","  ","\n","a"*257,{},["a"],"a\x00","\ud800"):
                self.assertEqual(self.context(q)["code"],"invalid_request")
            for flag in ("brief","callerTable","detailFor"):
                self.assertEqual(self.context(**{flag:False})["code"],"invalid_request")

    def test_context_stale_and_publication_drift(self):
        with patch.object(lookup.brief,"publication",side_effect=["a","b"]):
            self.assertEqual(self.context()["code"],"publication_changed")
        self.fx.source.write_text(fixture.TEXT.replace("reset();","secret();"))
        changed = self.context()
        self.assertEqual(changed["status"],"error")
        self.assertNotIn("windows",changed)
        self.assertNotIn("secret",encode(changed))

    def test_context_ambiguous(self):
        page = dict(status="ambiguous",scope="all",generation="g",coverage="open",truncated=False,
                    next="Choose.",unresolved=[],choices=[self.fx.ask()["target"]])
        with patch.object(self.session.services["find_callers"],"call",return_value=page):
            view = self.context()
            self.assertEqual(view["choices"],self.table()["choices"])
            self.assertNotIn("windows",view)
            self.assertNotIn("callerTable",view["next"])
            self.assertIn("Choose",view["next"])

    def inspect(self,positions,**fields):
        args = dict(name="reset",detailFor=self.table(**fields)["detailFor"],**fields)
        return self.session.dispatch("find_callers",dict(args,inspectRows=positions))

    def test_inspect_share_and_recover(self):
        args = dict(path=fixture.PATH,line=5)
        result = self.inspect([2,1],**args)
        self.assertEqual(result["ranges"],[dict(path=fixture.PATH,first=8,lines=fixture.TEXT.splitlines()[7:11])])
        self.assertEqual(result["inspected"],[dict(position=n,site=self.fx.ask(**args)["sites"][n-1],
                                                  range=1) for n in (2,1)])
        self.assertEqual(result["coverage"],"open")
        self.assertEqual(result["omittedOnPage"],0)
        self.assertEqual(self.inspect([2])["omittedOnPage"],1)
        page = self.inspect([1],limit=1,**args)
        self.assertTrue(page["truncated"])
        self.assertNotIn("cursor",page)
        self.assertIn("inspectRows",page["next"])
        self.assertIn("cursor",page["next"])
        ordinary = self.session.dispatch("find_callers",dict(args,name="reset",limit=1,detailFor=page["detailFor"]))
        self.assertEqual(ordinary,self.fx.ask(limit=1,**args))
        last = self.inspect([1],cursor=ordinary["cursor"],limit=1,**args)
        self.assertEqual(last["inspected"][0]["site"]["line"],10)
        self.assertEqual(self.inspect([2],limit=1)["code"],"invalid_request")

    def test_inspect_positions_on_filtered_cursor(self):
        page = self.fx.ask()
        sites = page["sites"]
        page["sites"] = [dict(row,column=i+1) for i,row in enumerate(sites*2)]
        page["verifiedCount"] = 4
        import callers
        service = self.session.services["find_callers"]
        args = dict(name="reset",path=fixture.PATH,line=5,limit=2)
        def replay(plain,sources=None):
            if sources is not None:
                sources[fixture.PATH,fixture.CALLER] = (fixture.TEXT.splitlines(),8,11)
            meta = {k:v for k,v in page.items() if k not in ("sites","unresolved")}
            return callers.paginate(meta,page["sites"],[],"sites",plain.get("cursor"),"id",2,8192)
        with patch.object(service,"call",side_effect=replay):
            args["cursor"] = replay(args)["cursor"]
            args["detailFor"] = self.session.dispatch("find_callers",dict(args,callerTable=True))["detailFor"]
            for pos,path,code in (([2,1],fixture.PATH,None),([2,2],fixture.PATH,"invalid_request"),
                                  ([2,1],"Other.java","detail_changed")):
                view = self.session.dispatch("find_callers",dict(args,inspectRows=pos,path=path))
                if code:
                    self.assertEqual(view["code"],code)
                    self.assertNotIn("ranges",view)
                else:
                    self.assertEqual([x["site"]["column"] for x in view["inspected"]],[4,3])

    def test_inspect_boundary_and_paths(self):
        page = self.fx.ask()
        page["sites"][1]["path"] = "Other.java"
        lines = ["雪"]*11
        sources = {(p,fixture.CALLER):(lines,8,11) for p in ("Other.java",fixture.PATH)}
        def render(cap):
            return lookup.brief.inspect_sites(page,[1,2],sources,"f"*64,cap)
        result = render(8192)
        self.assertEqual(len(result["ranges"]),2)
        self.assertEqual([r["range"] for r in result["inspected"]],[1,2])
        size = len(encode(result).encode())
        self.assertEqual(result,render(size))
        self.assertEqual(render(size-1)["code"],"inspection_too_large")
        lines[10] = "雪"*4000
        self.assertNotIn("ranges",render(8192))
        self.assertNotIn("雪",encode(render(8192)))

    def test_inspection_overlap_and_unresolved(self):
        page = self.fx.ask()
        lines = list(map(str,range(1,21)))
        sources = {(fixture.PATH,fixture.CALLER):(lines,1,20)}
        result = lookup.brief.inspect_sites(page,[1,2],sources,"f"*64,8192)
        self.assertEqual([r["lines"] for r in result["ranges"]],[lines[2:15],lines[3:16]])
        page.update(sites=[],unresolved=[dict(reason="unsupported_proof")])
        refused = lookup.brief.inspect_sites(page,[1],sources,"f"*64,8192)
        self.assertEqual(refused["code"],"invalid_request")
        self.assertNotIn("ranges",refused)

    def test_inspect_validation(self):
        token = self.table()["detailFor"]
        valid = dict(name="reset",detailFor=token,inspectRows=[1])
        with patch.object(lookup.brief,"publication",side_effect=AssertionError):
            for value in (0,[0],[True],[],None,[1,1],[51],[1,2,3,4,5],["1"],[{}],"1"):
                page = self.session.dispatch("find_callers",dict(valid,inspectRows=value))
                self.assertEqual(page["code"],"invalid_request")
            for name,args in (("find_usages",valid),("find_callers",dict(inspectRows=[1],name="reset")),
                              ("find_callers",dict(valid,brief=False)),("find_callers",dict(valid,callerTable=True))):
                self.assertEqual(self.session.dispatch(name,args)["code"],"invalid_request")
        with patch.object(lookup,"select",side_effect=AssertionError),patch("sys.stderr",io.StringIO()):
            with self.assertRaises(SystemExit):
                lookup.main(["--jar","x","--callers","reset","--inspect-rows","0","--detail-for",token])
        for extra in (dict(scope="tests"),dict(limit=1),dict(detailFor="0"*64)):
            self.assertEqual(self.session.dispatch("find_callers",dict(valid,**extra))["code"],"detail_changed")
        self.assertEqual(self.session.dispatch("find_callers",dict(valid,inspectRows=[1,3]))["code"],"invalid_request")
        self.fx.save("new")
        self.assertEqual(self.session.dispatch("find_callers",valid)["code"],"detail_changed")
        valid["detailFor"] = self.table()["detailFor"]
        self.fx.source.write_text("secret")
        failure = self.session.dispatch("find_callers",valid)
        self.assertEqual(failure["code"],"detail_changed")
        self.assertNotIn("ranges",failure)

    def rank(self,query,**args):
        return self.session.dispatch("find_callers",dict(name="reset",rankFor=query,**args))

    def install_cues(self):
        import hashlib
        text = fixture.TEXT.replace("        reset();\n        reset();",
            '        amber.reset(); /* snowDrift */\n        snowDrift.reset(); // amber')
        self.fx.source.write_text(text)
        digest = hashlib.sha256(self.fx.source.read_bytes()).hexdigest()
        self.fx.cache["entries"][fixture.PATH]["contentHash"] = "sha256:"+digest
        self.fx.save()

    def test_rank_positions_and_replay(self):
        self.install_cues()
        page = self.rank("snow drift")
        self.assertEqual(page.pop("relevance"),dict(scope="page",status="matched",order=[2,1]))
        args = dict(name="reset",detailFor=page.pop("detailFor"))
        self.assertEqual(page,self.fx.ask())
        self.assertEqual(self.session.dispatch("find_callers",args),page)
        inspected = self.session.dispatch("find_callers",dict(args,inspectRows=[2]))
        self.assertEqual(inspected["inspected"][0]["site"],page["sites"][1])
        self.fx.save("drift")
        self.assertEqual(self.session.dispatch("find_callers",args)["code"],"detail_changed")
        self.fx.source.write_text("changed")
        self.assertEqual(self.rank("amber")["code"],"source_changed")

    def test_rank_neutral_and_partial(self):
        self.install_cues()
        for query,status in (("reset","ambiguous"),("amber snow","ambiguous"),("other","no_match")):
            self.assertEqual(self.rank(query)["relevance"],dict(scope="page",status=status))
        self.assertEqual(self.rank("amber",scope="tests")["relevance"]["status"],"no_match")
        first = self.rank("snow",limit=1)
        self.assertEqual(first["relevance"],dict(scope="page",status="no_match"))
        self.assertTrue(first["truncated"])
        last = self.rank("snow",limit=1,cursor=first["cursor"])
        self.assertEqual(last["relevance"]["order"],[1])
        self.assertEqual(first["sites"]+last["sites"],self.fx.ask()["sites"])
        self.assertNotIn("relevance",self.rank("snow",intent="declaration"))
        self.assertNotIn("relevance",self.rank("snow",owner="Other"))

    def test_rank_combination_and_uncertainty(self):
        rows = [dict(path="p",line=i) for i in (1,2,3)]
        masked = {("p",1):"amber birch",("p",2):"amber",("p",3):"birch"}
        self.assertEqual(lookup.brief.relevance(rows,"amber birch",masked),
                         dict(scope="page",status="ambiguous"))
        del masked["p",1]
        self.assertEqual(lookup.brief.relevance(rows,"birch",masked)["status"],"unavailable")

    def test_rank_overflow_keep_cursor_and_operational_errors(self):
        first = self.rank("reset",limit=1,maxBytes=2048)
        args = dict(limit=1,cursor=first["cursor"],maxBytes=2048)
        last = self.fx.ask(**args)
        last["pad"] = "x"*(2010-len(encode(last)))
        with patch.object(self.session.services["find_callers"],"call",return_value=last):
            error = self.rank("reset",**args)
            self.assertEqual(error["code"],"ranking_too_large")
            self.assertIn("rankFor",error["next"])
            self.assertEqual(self.session.dispatch("find_callers",dict(name="reset",**args)),last)
        failure = dict(status="error",code="source_changed",next="x"*1400)
        with patch.object(self.session.services["find_callers"],"call",return_value=failure):
            self.assertEqual(self.rank("reset"),self.session.dispatch("find_callers",dict(name="reset")))

    def test_rank_validation(self):
        session = lookup.Session(self.engine,selection=self.session.selection,change_tests=True,service_flows=True)
        with patch.object(lookup.brief,"publication",side_effect=AssertionError):
            for tool in session.tools:
                self.assertEqual("rankFor" in tool["inputSchema"]["properties"],tool["name"]=="find_callers")
                if tool["name"]!="find_callers":
                    self.assertEqual(session.dispatch(tool["name"],dict(rankFor="a"))["code"],"invalid_request")
            for q in (True,None,{},[],"","  ","!!!","\t","a"*257,"\ud800"):
                self.assertEqual(self.rank(q)["code"],"invalid_request")
            for view in ("callerContext","callerTable","detailFor","inspectRows","brief"):
                self.assertEqual(self.rank("q",**{view:False})["code"],"invalid_request")

    def test_rank_neutral_at_lexical_limits(self):
        from callers import RankLines
        from types import SimpleNamespace
        lines = RankLines()
        evidence = SimpleNamespace(uncertain={"p":4},masked={"p":[
            "reset(amber);","reset(amber);"+"x"*4096,"reset(amber); reset(birch);","reset(amber);"]})
        for i in range(1,5):
            lines.collect(evidence,dict(path="p",line=i),"reset")
        self.assertEqual(lines,{("p",1):"reset(amber);"})

    def test_rank_preserves_unresolved_only_page(self):
        self.fx.graph["links"][0]["confidence"]="HEURISTIC"
        self.fx.save()
        page = self.rank("reset")
        self.assertTrue(page["unresolved"])
        self.assertEqual(page.pop("relevance"),dict(scope="page",status="no_match"))
        detail = page.pop("detailFor")
        self.assertEqual(self.session.dispatch("find_callers",dict(name="reset",detailFor=detail)),page)
