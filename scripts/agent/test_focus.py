"""Focused caller projections against checked publications and exact wire limits."""
import unittest
from unittest.mock import patch

import lookup
from lookup_service import encode, Lookup
import test_callers as fixture


class FocusTest(unittest.TestCase):
    def setUp(self):
        fx = self.fx = fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        fx.backend.native_callers = False
        engine = Lookup(str(fx.root), fx.backend)
        self.full = lookup.Session(engine)
        self.small = lookup.Session(engine, minimal=True)
        for session in (self.full, self.small):
            self.addCleanup(session.selection.close)

    def ask(self, selector="*", session=None, **extra):
        args = dict(name="reset", callerFocus=selector, **extra)
        reply = (session or self.full).dispatch("find_callers", args)
        self.assertLessEqual(len(encode(reply).encode()), 1200)
        return reply

    def plain(self, **extra):
        return self.full.dispatch("find_callers", dict(name="reset", **extra))

    def test_first_complete_line_and_identity(self):
        base = self.plain()
        for session in (self.full, self.small):
            for selector in ("*", "Desk", "demo.Desk", "#run", "Desk#run", "demo.Desk#run"):
                reply = self.ask(selector, session)
                self.assertEqual(reply["status"], "verified", reply)
                self.assertEqual((reply["originalRow"], reply["pageMatches"], reply["omittedOnPage"]), (1,2,1))
                site, = reply["sites"]
                self.assertEqual(site, dict(base["sites"][0], snippet="        reset();", snippetClipped=False))
                for key in ("scope","coverage","generation","verifiedCount","unresolvedCount","truncated"):
                    self.assertEqual(reply[key], base[key])
                self.assertEqual(reply["target"], {"id":fixture.TARGET})
                self.assertEqual(self.plain(detailFor=reply["detailFor"]), base)
                self.assertIn("detailFor", reply["next"])
                self.assertEqual("Restart" in reply["next"], session is self.small)

    def test_page_miss_never_inherits_citation(self):
        for selector in ("#Run","other.Desk","Des","Desk#reset"):
            view = self.ask(selector, limit=1, intent="callers")
            self.assertEqual(view["decision"], "abstain")
            self.assertEqual((view["sites"],view["pageMatches"],view["omittedOnPage"]), ([],0,1))
            self.assertTrue(view["truncated"])
            original = self.plain(limit=1, intent="callers", detailFor=view["detailFor"])
            self.assertEqual(original["decision"],"cite_call")
            second = self.ask("#run", limit=1,intent="callers",cursor=original["cursor"])
            self.assertEqual(second["sites"][0]["line"],10)
            self.assertEqual(second["decision"],"cite_call")

    def test_changed_or_invalid(self):
        token = self.ask(session=self.small)["detailFor"]
        self.assertEqual(self.plain(detailFor="x")["code"],"invalid_request")
        self.assertEqual(self.plain(detailFor="0"*64)["code"],"detail_changed")
        self.assertEqual(self.plain(detailFor=token,scope="tests")["code"],"detail_changed")
        self.fx.save("changed")
        self.assertEqual(self.plain(detailFor=token)["code"],"detail_changed")
        token = self.ask()["detailFor"]
        self.fx.source.write_text(fixture.TEXT+"// drift")
        self.assertEqual(self.plain(detailFor=token)["code"],"detail_changed")
        self.assertEqual(self.ask()["status"],"error")
        with patch.object(type(self.full.selection), "valid", return_value=False):
            self.assertEqual(self.plain(detailFor=token)["status"],"error")
            self.assertEqual(self.ask()["status"],"error")

    def test_decline_before_dispatch(self):
        for s in (self.small, self.full):
            with patch.object(s,"_dispatch",side_effect=AssertionError):
                for bad in (None,False,1,[],{}, "", "x"*257, ".Desk", "a..Desk","Desk#", "#", "#x#y",
                            "x y","*#x","Desk#run()", "Desk\n", "1Desk"):
                    self.assertEqual(self.ask(bad,s)["code"],"invalid_request",bad)
                for key,value in (("intent","declaration"),("callerTable",False),("brief",True),
                                  ("rankFor","foo"),("callerContext","run"),("detailFor","0"*64)):
                    self.assertEqual(self.ask(session=s,**{key:value})["code"],"invalid_request")
                for tool in ("er_lookup","find_usages"):
                    self.assertEqual(s.dispatch(tool,dict(callerFocus="*"))["code"],"invalid_request")
        self.assertEqual(self.ask(session=self.small,limit=1)["code"],"invalid_request")

    def test_clarify_and_absent(self):
        target = self.plain()["target"]
        for session in (self.full,self.small):
            service = session.services["find_callers"]
            for status,choices in (("ambiguous",[target,dict(target,owner="Other")]),("no_target",[])):
                page = dict(status=status,choices=choices,truncated=False,next="Choose a signature.")
                with patch.object(service,"call",return_value=page):
                    result = self.ask("Desk",session)
                    self.assertEqual(result["status"],status)
                    self.assertEqual(len(result["choices"]),len(choices))
                    self.assertNotIn("sites",result)
                    if session is self.small:
                        self.assertIn("Restart",result["next"])

    def check_wire(self, session, expected, serial):
        params = dict(name="find_callers",arguments=dict(name="reset",callerFocus="*"))
        self.assertEqual(session.batch(params),expected)
        if session.state=="new":
            session.request(dict(jsonrpc="2.0",method="initialize",id=1,
                                 params=dict(protocolVersion="2024-11-05")))
            session.request(dict(jsonrpc="2.0",method="notifications/initialized"))
        reply = session.request(dict(jsonrpc="2.0",id=serial,method="tools/call",params=params))
        self.assertEqual(reply["result"]["content"],[dict(type="text",text=encode(expected))])
        self.assertEqual(reply["result"]["isError"],expected["status"]=="error")

    def test_focused_diagnostics(self):
        from compact import IndexUnavailable
        for s in (self.full,self.small):
            for code in ("retrieval.stale_generation","extraction.incomplete","resolve.candidate_scan_truncated"):
                with patch.object(s.services["find_callers"],"run",side_effect=IndexUnavailable(code)):
                    reply = self.ask(session=s)
                    self.assertEqual(reply["status"],"error")
                    self.assertEqual(reply["diagnostics"],[code])
                    self.assertNotIn("retry",reply.get("recovery",{}))
                    self.assertTrue({"sites","detailFor","target"}.isdisjoint(reply))

    def test_exact_budget_includes_final_hint(self):
        page = self.plain()
        page["sites"] = page["sites"][:1]
        site = page["sites"][0]
        line = fixture.TEXT.splitlines()
        def read(args,sources):
            sources[fixture.PATH,fixture.CALLER] = line,8,11
            return page
        for s in (self.full,self.small):
            with patch.object(s.services["find_callers"],"call",side_effect=read):
                line[8] = 'é"\\'
                spare = 1200-len(encode(self.ask(session=s)).encode())
                line[8] += "x"*spare
                exact = self.ask(session=s)
                self.assertEqual(len(encode(exact).encode()),1200)
                self.assertEqual(exact["sites"][0]["snippet"],line[8])
                self.check_wire(s,exact,2)
                line[8] += "x"
                refused = self.ask(session=s)
                self.assertEqual(refused["code"],"focus_too_large")
                self.check_wire(s,refused,3)
                with patch.dict(site,proof=""):
                    self.assertEqual(self.ask(session=s)["code"],"invalid_proof")
            with patch.object(s.services["find_callers"],"call",return_value=page):
                self.assertEqual(self.ask(session=s)["code"],"detail_changed")

    def test_same_line_columns_and_omissions(self):
        import test_columns
        case = test_columns.Columns()
        case.setUp()
        self.addCleanup(case.doCleanups)
        case.install()
        view = case.ask(callerFocus="#run")
        site, = view["sites"]
        self.assertEqual(site["column"],test_columns.LINE.index("left.reset")+6)
        self.assertEqual(site["evidenceIndex"],1)
        self.assertEqual(site["snippet"],test_columns.LINE)
        self.assertEqual((view["pageMatches"],view["omittedOnPage"]),(2,1))
        self.assertEqual(case.ask(detailFor=view["detailFor"]),case.ask())
        extra = fixture.edge()
        extra["confidence"] = "HEURISTIC"
        self.fx.graph["links"].append(extra)
        self.fx.save()
        view = self.ask(intent="callers")
        self.assertEqual((view["unresolvedCount"],view["omittedOnPage"]),(1,2))
        tail = self.ask(limit=2,intent="callers",cursor=self.plain(limit=2,intent="callers")["cursor"])
        self.assertEqual((tail["decision"],tail["sites"],tail["omittedOnPage"]),("abstain",[],1))

    def test_hidden_input_and_changed_reader_on_restart(self):
        token = self.ask(session=self.small)["detailFor"]
        self.assertEqual(self.ask(session=self.small,selection="0"*64)["code"],"invalid_request")
        with patch.object(self.fx.backend,"native_callers",True):
            self.assertEqual(self.plain(detailFor=token)["code"],"detail_changed")

    def test_beyond_clipped_ordinary_snippet(self):
        import hashlib
        fx = self.fx
        source = fixture.TEXT.replace("reset();","reset(); //"+"a"*260)
        fx.source.write_text(source)
        fx.cache["entries"][fixture.PATH]["contentHash"] = "sha256:"+hashlib.sha256(fx.source.read_bytes()).hexdigest()
        fx.save()
        self.assertTrue(self.plain()["sites"][0]["snippetClipped"])
        view = self.ask()
        self.assertEqual(view["sites"][0]["snippet"],source.splitlines()[8])
        fx.source.write_text(source.replace("aa\n","ab\n"))
        self.assertEqual(self.plain(detailFor=view["detailFor"])["code"],"detail_changed")

    def test_error_cause_and_tree_without_hidden_retries(self):
        problem = dict(status="error",code="tree_changed",tree={"status":"changed"},
                       recovery={"cause":"stale_index","retry":{"name":"er_project"}},next="Run er_project.")
        with patch.object(self.small.services["find_callers"],"call",return_value=problem):
            reply = self.ask(session=self.small)
            self.assertEqual(reply["code"],"tree_changed")
            self.assertEqual(reply["tree"],problem["tree"])
            self.assertEqual(reply["recovery"],{"cause":"stale_index"})
            self.assertNotIn("er_project",encode(reply))
            self.assertNotIn("detailFor",reply)

    def test_compressed_proof_recovers_edge_id(self):
        prefix = fixture.CALLER+":calls:"+fixture.TARGET+":L"
        for suffix in ("9", "09"):
            self.fx.graph["links"][0]["id"] = prefix+suffix
            self.fx.save()
            site, = self.ask()["sites"]
            if suffix=="9":
                self.assertEqual(site["proofLine"],9)
                self.assertNotIn("proof",site)
            else:
                self.assertEqual(site["proof"],prefix+suffix)
                self.assertNotIn("proofLine",site)

    def test_multiline_reports_one_physical_line(self):
        import hashlib
        fx = self.fx
        fx.source.write_text(fixture.TEXT.replace("        reset();\n        reset();","        reset(\n        );"))
        fx.cache["entries"][fixture.PATH]["contentHash"] = "sha256:"+hashlib.sha256(fx.source.read_bytes()).hexdigest()
        edge = fixture.edge(lines=(9,))
        edge["evidence"][0]["lineEnd"] = 10
        fx.graph["links"] = [edge]
        fx.save()
        view = self.ask()
        site, = view["sites"]
        self.assertEqual((site["line"],site["endLine"],site["snippet"]),(9,10,"        reset("))
        original = self.plain(detailFor=view["detailFor"])
        self.assertEqual(original["sites"][0]["snippet"],"reset(\n        );")
