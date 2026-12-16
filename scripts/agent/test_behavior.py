import contextlib
import io
import json
import sys
import time
import unittest
from unittest.mock import Mock, patch

import lookup
import semantic
import test_embedding_index as fixtures
import test_semantic as samples

NAME = "search_code_by_behavior"
ASK = dict(query="run the task")


class Budget(unittest.TestCase):
    def test_project_before_sizing(self):
        import behavior
        page = samples.sample()
        page.snapshot.items[0].path = "x"*3560
        self.assertEqual(semantic.render(page,0,ASK)["code"],"row_too_large")
        trial = behavior.render(page,0,ASK)
        row, = trial["rows"]
        self.assertTrue(trial["truncated"])
        self.assertNotIn("family",row)
        self.assertNotIn("semanticCursor",trial)
        self.assertEqual(row["path"],"x"*3560)
        self.assertLessEqual(len(lookup.encode(trial).encode()),4096)

    def test_visible_prefix(self):
        import behavior
        page = samples.sample()
        original = semantic.render(page,0,ASK)
        for doc in page.snapshot.items:
            doc.path = "字"*220
        trial = behavior.render(page,0,ASK)
        self.assertLessEqual(len(lookup.encode(trial).encode()),4096)
        self.assertTrue(trial["truncated"])
        self.assertLess(len(trial["rows"]),5)
        self.assertTrue(trial["rows"])
        self.assertEqual([x["id"] for x in trial["rows"]],
                         [x["id"] for x in original["rows"]][:len(trial["rows"])])
        self.assertEqual(trial["rows"][0]["overloads"],2)
        self.assertNotIn("family",trial["rows"][0])
        self.assertNotIn("semanticCursor",trial)
        page.snapshot.items[0].path = "字"*2000
        self.assertEqual(behavior.render(page,0,ASK)["code"],"row_too_large")
        self.assertEqual(behavior.render(page,0,ASK,ordered=[])["status"],"no_candidates")


@unittest.skipUnless(sys.platform=="linux","Linux source inventory")
class Behavior(unittest.TestCase):
    def setUp(self):
        self.f = fixtures.CacheCases()
        self.addCleanup(self.f.doCleanups)
        self.f.setUp()
        self.store = self.f.index
        self.store.refresh()
        self.engine = lookup.Lookup(str(self.f.root),Mock())

    def session(self,**kw):
        settings = dict(behavior_search=True,semantic_index=self.store,source_refs=True)
        s = lookup.Session(self.engine,**{**settings,**kw})
        s.state = "ready"
        self.addCleanup(s.selection.close)
        return s

    def catalog(self,s):
        return s.request(dict(jsonrpc="2.0",id=1,method="tools/list"))["result"]["tools"]

    def ref(self,s):
        result = s.batch(dict(name=NAME,arguments=ASK))
        self.assertEqual(result["confidence"],"HEURISTIC")
        self.assertEqual(len(s.refs.entries),1)
        row, = result["rows"]
        self.assertEqual((row["path"],row["start"],row["end"]),("A.java",2,2))
        self.assertRegex(row["sourceRef"],"^[0-9a-f]{16}$")
        return dict(ref=row["sourceRef"],before=0,after=12)

    def test_catalog(self):
        for minimal in (True,False):
            s = self.session(minimal=minimal)
            plain = self.session(minimal=minimal,behavior_search=False,semantic_index=None)
            self.assertNotIn(NAME,json.dumps(self.catalog(plain)))
            self.f.calls.clear()
            action, = [t for t in self.catalog(s) if t["name"]==NAME]
            self.assertEqual(self.f.calls,[(0,1)])
            self.assertFalse(action["inputSchema"]["additionalProperties"])
            self.assertEqual(action["inputSchema"]["required"],["query"])
            with fixtures.idx.locked(self.f.area):
                self.assertEqual(self.catalog(s),self.catalog(plain))
                self.assertEqual(s.dispatch(NAME,ASK)["status"],"error")
            self.assertNotIn(NAME,json.dumps(self.catalog(self.session(behavior_search=False))))

    def test_contract(self):
        for key in ("source_refs","semantic_index"):
            self.assertRaises(ValueError,self.session,**{key:None})
        s = self.session()
        self.f.calls.clear()
        for args in (None,[],{},dict(query=True),dict(query="x"),dict(query=" bad"),
                     dict(query="a\nb"),dict(query="a "*550+"b"),dict(ASK,mode="semantic"),dict(ASK,limit=5)):
            self.assertEqual(s.dispatch(NAME,args)["status"],"error")
        self.assertFalse(s.refs.entries)
        self.assertEqual(self.f.calls,[])
        base = ["--behavior-search","--batch","--source-refs","--semantic-encoder","coderank",
                "--semantic-cache",str(self.f.area),"--root",str(self.f.root),"--jar",str(self.f.code)]
        for bad in [base+["--behavior-search"],base[:2]+base[3:],base[:3]+base[7:],base[0:1]+base[2:]]:
            with contextlib.redirect_stderr(io.StringIO()),self.assertRaises(SystemExit):
                lookup.main(bad)
        with patch.object(lookup,"Backend"),patch.object(lookup,"serve") as serve:
            self.assertEqual(lookup.main(base),0)
            self.assertIs(serve.call_args.kwargs["behavior_search"],True)

    def test_open(self):
        s = self.session()
        ref = self.ref(s)
        data = s.dispatch("open_source",ref)
        self.assertEqual(data["line"],2)
        self.assertIn("run",data["lines"][0])
        self.assertEqual(self.session().dispatch("open_source",ref)["status"],"error")
        self.f.calls.clear()
        for bad in (dict(ref,after=13),dict(ref,path="A.java"),dict(ref,ref=[])):
            self.assertEqual(s.dispatch("open_source",bad)["status"],"error")
        self.assertFalse(self.f.calls)
        with fixtures.idx.locked(self.f.area):
            self.assertEqual(s.dispatch("open_source",ref)["status"],"error")
        self.f.calls.clear()
        with patch("behavior.monotonic",return_value=time.monotonic()+601):
            self.assertEqual(s.dispatch("open_source",ref)["status"],"error")

        self.assertEqual(self.f.calls,[])
        now = time.monotonic()
        with patch("behavior.monotonic",side_effect=[now,now+601]):
            self.assertEqual(s.dispatch("open_source",ref)["status"],"error")
        self.assertEqual(self.f.calls,[(0,1)])

    def test_revocation(self):
        s = self.session()
        ref = self.ref(s)
        other = s.refs.issue("find_callers",{},lambda:dict(status="declaration",generation="g",
                             target=dict(path="A.java",line=2)))["target"]["sourceRef"]
        self.f.grant.unlink()
        self.assertEqual(s.dispatch("open_source",ref)["status"],"error")
        self.assertEqual(s.dispatch("open_source",dict(ref=other))["line"],2)
        self.assertEqual(s.dispatch(NAME,ASK)["status"],"error")

    def test_stale(self):
        s = self.session()
        ref = self.ref(s)
        self.f.edit(b"class A {\n void run() { int v=1; }\n}")
        self.store.refresh()
        self.assertEqual(s.dispatch("open_source",ref)["status"],"error")
        s = self.session()
        ref = self.ref(s)
        self.f.root.rename(self.f.root.with_name("moved"))
        self.f.root.mkdir()
        self.assertEqual(s.dispatch("open_source",ref)["status"],"error")
        self.assertEqual(s.dispatch(NAME,ASK)["status"],"error")

    def test_capacity_and_atomicity(self):
        s = self.session()
        with patch("source_refs.CAPACITY",1):
            ref = self.ref(s)
            second = self.ref(s)
            self.assertNotEqual(ref,second)
            self.assertEqual(s.dispatch("open_source",ref)["status"],"error")
        s = self.session()
        page = self.store.query(("run the task",))
        def fail(index,queries,*,project):
            project(page,lambda:None)
            raise OSError()
        with patch.object(fixtures.idx.Index,"query",fail):
            self.assertEqual(s.dispatch(NAME,ASK)["status"],"error")
        self.assertFalse(s.refs.entries)

    def test_partial(self):
        self.f.policy["scope"] = "indexed-java-cache-partial"
        self.f.authorize()
        self.store = fixtures.idx.Index(self.f.root,self.f.area,"coderank",partial=True)
        with patch.object(fixtures.rt,"measure",return_value=(99,)):
            self.store.refresh()
        result = self.session().dispatch(NAME,ASK)
        self.assertEqual(result["coverage"]["eligible"],1)
        self.assertIn("literal",result["next"])
