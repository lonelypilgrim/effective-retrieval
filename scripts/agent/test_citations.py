"""Role-bound citations in an isolated, local session."""
import contextlib
import io
import json
import sys
import unittest
from unittest.mock import patch

import lookup
from lookup_service import Lookup, encode
import test_callers as f


class Corrections(unittest.TestCase):
    def setUp(self):
        self.fx = f.CallerTest()
        self.fx.setUp()
        self.addCleanup(self.fx.doCleanups)
        self.engine = Lookup(str(self.fx.root),self.fx.backend)

    def test_opt_in(self):
        with patch.object(sys,"platform","darwin"), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(ValueError):
                lookup.Session(self.engine,checked_citations=True)
            regular = lookup.Session(self.engine)
            regular.selection.close()
            self.assertNotIn("cite_source",regular.services)
            with self.assertRaises(SystemExit):
                lookup.main(["--jar","unused","--batch","--checked-citations"])
        with contextlib.redirect_stderr(io.StringIO()):
            for flags in (["--callers","reset"],["--batch","--source-refs"]):
                with self.assertRaises(SystemExit):
                    lookup.main(["--jar","unused","--checked-citations"]+flags)

    @unittest.skipUnless(sys.platform=="linux","Linux only")
    def test_exact_recipe_without_retrieval(self):
        literal = dict(query="private input",mode="literal",fileMatch="exact",limit=20)
        suffix = dict(name="reset",signature="(String)",owner="Desk",scope="tests")
        for minimal in (False,True):
            for answers in (False,True):
                s = lookup.Session(self.engine, checked_citations=True,minimal=minimal,caller_answers=answers)
                self.addCleanup(s.selection.close)
                with patch.object(s,"_dispatch",side_effect=AssertionError), \
                        patch.object(s.refs,"issue",side_effect=AssertionError):
                    page = s.dispatch("er_lookup",literal)
                    self.assertEqual(page["code"],"invalid_request")
                    self.assertNotIn("private input",encode(page))
                    if minimal:
                        self.assertNotIn("repair",page)
                    else:
                        self.assertIn("confirm",page["next"].lower())
                        self.assertEqual(page["repair"],dict(tool="er_lookup",remove="fileMatch",
                                                             preserveOtherArguments=True))
                    page = s.dispatch("find_callers",suffix)
                    self.assertEqual(page["code"],"invalid_request")
                    if minimal and not answers:
                        self.assertNotIn("repair",page)
                    else:
                        self.assertEqual(page["repair"],dict(tool="find_callers",field="signature",
                                                             prependFrom="name",preserveOtherArguments=True))
                        self.assertNotIn("reset",encode(page))
                    for edit in (dict(scope="none"), dict(signature="(a)("), dict(intent="callers"),
                                 dict(cursor="x"), dict(selection="0"*64), dict(callers=True),
                                 dict(limit=2), dict(callerFocus="*"), dict(owner=[]),dict(brief=True)):
                        bad = s.dispatch("find_callers", suffix|edit)
                        self.assertEqual(bad["code"],"invalid_request")
                        self.assertNotIn("repair",bad)
                for edit in (dict(limit=21),dict(fileCursor="x"),dict(minScore=0),dict(query=[]),
                             dict(fileMatch="partial"),dict(mode="symbol"),dict(unknown="x")):
                    page = s.dispatch("er_lookup",literal|edit)
                    self.assertEqual(page["code"],"invalid_request")
                    self.assertNotIn("repair",page)
        self.assertEqual(suffix["signature"],"(String)")
        self.assertEqual(literal["fileMatch"],"exact")


@unittest.skipUnless(sys.platform=="linux","Linux inventory")
class Checked(unittest.TestCase):
    def setUp(self):
        from test_source_refs import References
        fx = self.fx = References()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        self.addCleanup(fx.refs.selection.close)
        self.graph = fx.pub.parent/"graph-snapshot.json"
        self.graph.write_bytes(b"graph")
        self.graph.chmod(0o600)
        fx.pub.write_text(encode(dict(json.loads(fx.pub.read_text()),graphBytes=5)))
        self.engine = Lookup(str(fx.root),None)
        self.s = self.session()

    def session(self, **flags):
        s = lookup.Session(self.engine,checked_citations=True,**flags)
        self.addCleanup(s.selection.close)
        return s

    def page(self):
        return dict(status="verified",generation="g",target=dict(id=f.TARGET,path="A.java",line=1),
                    sites=[dict(path="A.java",line=2,caller=f.CALLER,proof="edge",column=1,evidenceIndex=0)])

    def issue(self, s=None, page=None, **args):
        s = s or self.s
        with patch.object(s,"retrieve",return_value=self.page() if page is None else page):
            return s.dispatch("find_callers",dict(name="reset",**args))

    def cite(self, row, role=None, s=None):
        return (s or self.s).dispatch("cite_source",dict(ref=row["sourceRef"],role=role or row["sourceRole"]))

    def test_roles_open_and_proof(self):
        page = self.issue()
        target,site = page["target"],page["sites"][0]
        self.assertEqual(len(site["sourceRef"]),32)
        self.assertEqual(self.cite(target)["id"], f.TARGET)
        self.assertEqual(self.cite(target,"call")["code"], "stale_reference")
        self.assertEqual(self.cite(site,s=self.session())["code"], "stale_reference")
        answer = self.cite(site)
        self.assertEqual(answer,dict(status="citation",path="A.java",line=2,generation="g",role="call",
                                     snippet="call();",execution="unknown",dispatch="unknown",coverage="open",
                                     caller=f.CALLER,callee=f.TARGET,proof="edge",column=1,evidenceIndex=0))
        opened = self.s.dispatch("open_source",dict(ref=site["sourceRef"],before=0,after=0))
        self.assertEqual(opened["lines"],["call();"])
        self.assertEqual(self.cite(site),answer)
        for args in (dict(path="A.java"),dict(role="test",line=2),dict(ref="0"*16),dict(role=[])):
            req = dict(ref=site["sourceRef"],role="call") | args
            self.assertEqual(self.s.dispatch("cite_source",req)["code"],"invalid_request")

    def test_compact_proof_budget_hidden_and_unsafe(self):
        for minimal in (False,True):
            s = self.session(caller_answers=True,minimal=minimal)
            page = self.page()
            page["target"] = dict(id=f.TARGET)
            site = page["sites"][0]
            site.pop("proof")
            site.update(proofLine=7,snippet="call();",snippetClipped=False)
            first = self.issue(s,page)
            expected = f.CALLER+":calls:"+f.TARGET+":L7"
            self.assertEqual(self.cite(first["sites"][0],s=s)["proof"],expected)
            self.assertNotIn("sourceRef",first["target"])
            saved = s.refs.entries.copy()
            page["pad"] = "x"*(1201-len(encode(first).encode())-len(',"pad":""'))
            self.assertTrue(page["pad"])
            self.assertEqual(self.issue(s,page),page)
            self.assertEqual(s.refs.entries,saved)
            del page["pad"]
            self.assertEqual(self.issue(s,page,detailFor="a"*64),page)
            self.assertEqual(s.refs.entries,saved)
        page = self.page()
        page["sites"][0]["line"]=3
        unsafe = self.issue(page=page)["sites"][0]
        if "sourceRef" in unsafe:
            self.assertEqual(self.cite(unsafe)["code"],"unsafe_display")

    def test_collision_capacity_and_expiry(self):
        import source_refs
        old = self.issue()["target"]
        with patch("secrets.token_hex",return_value=old["sourceRef"]):
            self.assertEqual(self.issue()["status"],"error")
        self.assertFalse(self.s.refs.entries)
        with patch("secrets.token_hex",return_value="1"*32):
            self.assertEqual(self.issue()["status"],"error")
        self.assertFalse(self.s.refs.entries)
        with patch.object(source_refs,"CAPACITY",2):
            old = self.issue()["sites"][0]
            with patch("time.monotonic",return_value=1):
                fresh = self.issue()["sites"][0]
                self.assertEqual(self.cite(old)["code"],"stale_reference")
                self.assertEqual(self.cite(fresh)["status"],"citation")
            with patch("time.monotonic",return_value=601):
                self.assertEqual(self.cite(fresh)["code"],"stale_reference")

    def test_graph_and_source_changes(self):
        site = self.issue()["sites"][0]
        self.graph.write_bytes(b"hparg")
        self.assertEqual(self.cite(site)["code"],"stale_reference")
        site = self.issue()["sites"][0]
        self.fx.source.write_text("one\nother();\n")
        self.assertEqual(self.cite(site)["code"],"tree_incomplete")
        self.assertFalse(self.s.refs.entries)

    def test_route_and_shared_test_path(self):
        s = self.session(service_flows=True, change_tests=True)
        case = dict(status="candidates",generation="g",endpoint="spring.endpoint:demo",
                    handler=self.page()["target"],candidates=[self.page()["sites"][0]])
        with patch.object(s,"retrieve",return_value=case):
            page = s.dispatch("trace_service_candidates",dict(route="/demo",verb="GET"))
        self.assertNotIn("sourceRef",page["candidates"][0])
        handler = page["handler"]
        self.assertEqual(self.cite(handler,s=s)["role"],"handler")
        self.assertEqual(self.cite(handler,"call",s)["code"],"stale_reference")
        shared = dict(self.page()["sites"][0],callee=f.TARGET)
        tests = dict(generation="g",status="paths",paths=[
            dict(test=dict(id="test.junit.method:demo.Desk#"+name,path="A.java",start=1),
                 calls=[shared]) for name in ("first","second")])
        with patch.object(s,"retrieve",return_value=tests):
            page = s.dispatch("find_change_tests",dict(name="reset"))
        a,b = page["paths"]
        self.assertEqual(self.cite(a["test"],s=s)["role"],"test")
        self.assertEqual(a["calls"][0]["sourceRef"],b["calls"][0]["sourceRef"])
        self.assertEqual(self.cite(b["calls"][0],s=s)["role"],"call")

    def test_hidden_ambiguous_and_accounting(self):
        for status in ("ambiguous","no_target","error"):
            page = self.page()
            page["status"] = status
            self.assertEqual(self.issue(page=page),page)
        self.assertFalse(self.s.refs.entries)
        page = self.page()
        page["sites"] = [dict(page["sites"][0],evidenceIndex=i) for i in range(65)]
        reply = self.issue(page=page,maxBytes=65536)
        self.assertEqual(len(self.s.refs.entries),64)
        self.assertIn("sourceRef",reply["sites"][62])
        self.assertNotIn("sourceRef",reply["sites"][63])
        self.assertNotIn("sourceRole",reply["sites"][64])
        self.assertNotIn("sourceRef",page["sites"][0])

    def test_exact_size_citation_and_expiry_during_read(self):
        page = self.page()
        site = page["sites"][0]
        site["proof"] = 'é"'
        first = self.issue(page=page)["sites"][0]
        spare = 1200-len(encode(self.cite(first)).encode())
        site["proof"] += "x"*spare
        exact = self.issue(page=page)["sites"][0]
        self.assertEqual(len(encode(self.cite(exact)).encode()),1200)
        site["proof"] += "x"
        large = self.issue(page=page)["sites"][0]
        rejected = self.cite(large)
        self.assertEqual(rejected["code"],"response_limit")
        self.assertNotIn("snippet",rejected)
        with patch("time.monotonic",side_effect=[1,float("inf")]):
            self.assertEqual(self.cite(first)["code"],"stale_reference")

    def test_alias_across_roles_refuses_and_clears(self):
        self.issue()
        row = self.page()["sites"][0]
        row.update(id=f.TARGET)
        malformed = dict(status="verified",generation="g",target=row,sites=[row])
        self.assertEqual(self.issue(page=malformed)["code"],"tree_incomplete")
        self.assertFalse(self.s.refs.entries)

    def test_mutation_during_issue_and_resolution(self):
        import citations
        site = self.issue()["sites"][0]
        def mutate(value):
            self.graph.write_bytes(b"graph")
            return True
        with patch.object(citations.caller_answers,"displayable",side_effect=mutate):
            self.assertEqual(self.cite(site)["code"],"tree_incomplete")
        self.assertFalse(self.s.refs.entries)
        with patch.object(self.s,"retrieve",side_effect=lambda *a:mutate(None) and self.page()):
            reply = self.s.dispatch("find_callers",dict(name="reset"))
        self.assertEqual(reply["code"],"tree_incomplete")
        self.assertFalse(self.s.refs.entries)

    def test_compact_hint_can_yield_space_without_losing_evidence(self):
        s = self.session(minimal=True,caller_answers=True)
        page = self.page()
        page["target"] = dict(id=f.TARGET)
        page.update(next="Open coverage. Repeat with cursor for more or add detailFor for this page.",
                    cursor="1."+"0"*64, detailFor="1"*64, lineOnly=True, decision="cite_call")
        page["sites"][0].update(snippet="call();",snippetClipped=False)
        page["pad"] = "x"*(1138-len(encode(page).encode())-len(',"pad":""'))
        result = self.issue(s,page)
        self.assertLessEqual(len(encode(result).encode()),1200)
        self.assertIn("cursor",result["next"])
        self.assertIn("detailFor",result["next"])
        self.assertEqual(result["cursor"],page["cursor"])
        self.assertEqual(result["detailFor"],page["detailFor"])
        self.assertEqual(self.cite(result["sites"][0],s=s)["status"],"citation")
        page["pad"] += "x"*60
        self.assertEqual(self.issue(s,page),page)
        self.assertEqual(len(s.refs.entries),1)

    def test_ordinary_views_never_issue(self):
        page = self.page()
        for args in (dict(brief=True),dict(callerFocus="*"),dict(flexible=True),
                     dict(detailFor="a"*64),dict(callerTable=True),dict(rankFor="reset")):
            with patch("source_refs.inventory",side_effect=AssertionError):
                self.assertEqual(self.issue(page=page,**args),page)
            self.assertFalse(self.s.refs.entries)
