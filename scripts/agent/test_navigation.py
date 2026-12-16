"""Navigation requires scoped, fresh and attributable physical evidence."""
import contextlib
import io
import json
import sys
import time
import unittest
from unittest.mock import patch

import lookup
import test_callers as f


@unittest.skipUnless(sys.platform=="linux","checked Linux inventories")
class Navigation(unittest.TestCase):
    def setUp(self):
        self.fx = fx = f.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        (fx.store/"index-manifest.json").write_text(json.dumps(dict(generationId="g",diagnostics=[])))
        self.engine = lookup.Lookup(str(fx.root),fx.backend)
        self.s = self.session()

    def session(self,**kw):
        s = lookup.Session(self.engine,**{**dict(java_navigation=True,source_refs=True),**kw})
        self.addCleanup(s.selection.close)
        s.state = "ready"
        return s

    def file(self,s=None,**kw):
        result = (s or self.s).dispatch("er_lookup",dict(query="Desk.java",**kw))
        self.assertLessEqual(len(lookup.encode(result).encode()),kw.get("maxBytes",4096))
        return result["rows"][0]

    def nav(self,**kw):
        reply = self.s.dispatch("navigate_java",kw)
        self.assertLessEqual(len(lookup.encode(reply).encode()),4096)
        return reply

    def test_catalog(self):
        self.assertRaises(ValueError,self.session,source_refs=False)
        self.assertRaises(ValueError,self.session,checked_citations=True)
        self.assertRaises(ValueError,self.session,caller_answers=True)
        self.assertNotIn("fileRef",self.file(self.session(java_navigation=False)))
        for minimal in (True,False):
            s = self.session(minimal=minimal)
            self.assertIn("fileRef",self.file(s))
            response = s.request(dict(id=1,jsonrpc="2.0",method="tools/list"))
            self.assertIn("navigate_java",[t["name"] for t in response["result"]["tools"]])
        for opts,hint in (
            (["--batch"],"Use --java-navigation with --source-refs."),
            (["--source-refs"],"Use --source-refs with Linux --batch or --mcp."),
            (["--mcp","--source-refs","--java-navigation"],"Supply --java-navigation only once."),
            (["--batch","--source-refs","--caller-answers"],"Choose --caller-answers or --source-refs."),
            (["--batch","--source-refs","--checked-citations"],"Use --checked-citations in Linux batch or MCP without --source-refs.")):
            with contextlib.redirect_stderr(io.StringIO()) as err,self.assertRaises(SystemExit) as caught:
                lookup.main(["--jar",str(self.fx.source),"--java-navigation",*opts])
            self.assertEqual(caught.exception.code,2)
            self.assertTrue(err.getvalue().strip().endswith(hint))

    def test_mixed_columns(self):
        site = dict(caller=f.CALLER,path=f.PATH,line=9,proof="one",confidence="INFERRED")
        with patch("caller_evidence.Evidence.sites",return_value=([site,dict(site,column=9)],[])):
            page = self.nav(fileRef=self.file()["fileRef"],name="reset")
        self.assertEqual([r.get("column") for r in page["rows"]],[None,9])
        self.assertIn("indistinct_column",page["limits"])

    def test_overlap(self):
        edge = f.edge(lines=(9,9))
        edge["evidence"][0]["lineStart"] = 8
        self.fx.graph["links"] = [edge]
        self.fx.save()
        reply = self.nav(name="reset",fileRef=self.file()["fileRef"])
        self.assertEqual([r["line"] for r in reply["rows"]],[5,9])
        self.assertEqual(set(self.s.refs.entries),{r["sourceRef"] for r in reply["rows"]})

    def test_file_budget(self):
        import hashlib
        for i in range(20):
            name = "Desk"+str(i)+"X"*67+".java"
            (self.fx.root/name).write_bytes(b"// file")
            self.fx.cache["entries"][name] = dict(contentHash="sha256:"+hashlib.sha256(b"// file").hexdigest(),
                                                   artifactIds=[])
        self.fx.save()
        args = dict(mode="file",query="Desk",limit=20,maxBytes=1024)
        plain = self.session(java_navigation=False).dispatch("er_lookup",args)
        result = self.s.dispatch("er_lookup",args)
        self.assertIn("fileCursor",result)
        self.assertLessEqual(len(lookup.encode(result).encode()),1024)
        shown = {r.pop("fileRef") for r in result["rows"] if "fileRef" in r}
        self.assertLess(len(shown),len(result["rows"]))
        self.assertEqual(result,plain)
        self.assertEqual(set(self.s.navigation.handles),shown)

    def test_physical(self):
        ref = self.file(maxBytes=1024)["fileRef"]
        data = self.nav(name="reset",fileRef=ref)
        self.assertEqual([(r["role"],r["line"]) for r in data["rows"]],
                         [("declaration",5),("invocation",9),("invocation",10)])
        for row in data["rows"]:
            self.assertEqual(row["id"],f.TARGET)
            page = self.s.dispatch("open_source",dict(ref=row["sourceRef"],before=0,after=0))
            self.assertEqual(page["lines"],[f.TEXT.splitlines()[row["line"]-1]])
        self.assertEqual(self.nav(name="RESET",fileRef=ref)["status"],"no_verified_sites")
        self.assertEqual(self.nav(test="run",fileRef=ref)["status"],"no_confirmed_test")
        self.assertEqual(self.session().dispatch("navigate_java",dict(fileRef=ref,name="run"))["status"],"error")

    def test_stale_and_binary(self):
        ref = self.file()["fileRef"]
        row = self.nav(fileRef=ref,name="run")["rows"][0]
        self.fx.save(epoch="new")
        self.assertEqual(self.s.dispatch("open_source",dict(ref=row["sourceRef"]))["status"],"error")
        self.assertEqual(self.nav(fileRef=ref,name="run")["status"],"error")
        ref = self.file()["fileRef"]
        self.fx.source.write_bytes(b"\0")
        self.assertNotIn("fileRef",self.file())
        self.assertEqual(self.nav(fileRef=ref,name="run")["status"],"error")
        self.assertEqual(self.nav(test="run")["status"],"error")
        (self.fx.store/"index-manifest.json").unlink()
        self.assertNotIn("fileRef",self.file())

    def test_invalid_and_eviction(self):
        with patch("source_refs.CAPACITY",1):
            ref = self.file()["fileRef"]
            latest = self.file()["fileRef"]
            self.assertEqual(self.nav(fileRef=ref,name="run")["status"],"error")
        for values in ({},dict(name="run"),dict(fileRef=latest),dict(fileRef=[],name="x"),
                       dict(test=None),dict(test="a()"),dict(test="x",path=f.PATH),
                       dict(test="x",name="A.run"),dict(test="x",name="a"*257)):
            self.assertEqual(self.nav(**values)["code"],"invalid_request")
        with patch("navigation.monotonic",return_value=time.monotonic()+601):
            self.assertEqual(self.nav(fileRef=latest,name="run")["status"],"error")

    def test_wrong_target_and_same_line(self):
        edge = self.fx.graph["links"][0]
        edge["fields"]["targetResolution"] = "may"
        self.fx.save()
        page = self.nav(fileRef=self.file()["fileRef"],name="reset")
        self.assertEqual([r["role"] for r in page["rows"]],["declaration"])
        self.assertTrue(page["limits"])
        edge["fields"]["targetResolution"] = "must"
        edge["evidence"][1]["lineStart"] = edge["evidence"][1]["lineEnd"] = 9
        self.fx.save()
        page = self.nav(fileRef=self.file()["fileRef"],name="reset")
        self.assertLessEqual(len([r for r in page["rows"] if r["line"]==9]),1)

    def test_proven_columns(self):
        import test_columns as columns
        columns.Columns.install(self)
        data = self.nav(fileRef=self.file()["fileRef"],name="reset")
        calls = [r for r in data["rows"] if r["role"]=="invocation"]
        self.assertEqual([(r["column"],r["evidenceIndex"]) for r in calls],
                         [(columns.LINE.index("left.reset")+6,1),(columns.LINE.index("right.reset")+7,0)])
        self.assertTrue(all(r["line"]==9 for r in calls))
        columns.Columns.install(self,snippets=("left.reset()","left.reset()"))
        data = self.nav(fileRef=self.file()["fileRef"],name="reset")
        self.assertFalse([r for r in data["rows"] if r["role"]=="invocation"])
        self.assertTrue(data["limits"])

    def test_excess_work(self):
        edge = self.fx.graph["links"][0]
        edge["evidence"] *= 2049
        self.fx.save()
        page = self.nav(fileRef=self.file()["fileRef"],name="reset")
        self.assertEqual(page["status"],"error")
        self.assertFalse(self.s.refs.entries)

    def test_test_requires_exact_proof(self):
        tid = "test.junit.method:demo.Desk#run"
        artifact = dict(id=tid,kind="test.junit.method",name="run",producer="tests-junit",sourceLocation=f.PATH)
        self.fx.graph["artifacts"].append(artifact)
        self.fx.graph["artifacts"][1]["fields"]["testScope"] = True
        self.fx.cache["entries"][f.PATH]["artifactIds"].append(tid)
        self.fx.save()
        with patch("change_tests.ChangeTests.prove",return_value=None):
            self.assertEqual(self.nav(test="run")["status"],"no_confirmed_test")
        with patch("change_tests.ChangeTests.prove",return_value=dict(id=tid,path=f.PATH,start=8,end=9)):
            data = self.nav(test=tid,name="reset")
            self.assertEqual([r["line"] for r in data["rows"]],[8,9])
            self.assertEqual(data["rows"][0]["testStart"],8)
        self.fx.graph["artifacts"].append(dict(artifact,id="test.junit.method:demo.Other#run"))
        self.fx.save()
        self.assertEqual(self.nav(test="run")["status"],"ambiguous")
        self.assertEqual(self.nav(test="unknown")["status"],"no_confirmed_test")

    def test_combined_profile(self):
        from unittest.mock import Mock
        s = self.session(semantic_index=Mock(encoder="qwen"),behavior_search=True)
        row = s.dispatch("navigate_java",dict(fileRef=self.file(s)["fileRef"],name="run"))["rows"][0]
        self.assertEqual(s.dispatch("open_source",dict(ref=row["sourceRef"]))["line"],8)

    def test_size_and_limits(self):
        import navigation as nav
        first = dict(path="x"*4096,line=2,id=f.TARGET,role="declaration")
        self.assertEqual(nav.bounded("matches","g",[first],[])["code"],"row_too_large")
        many = [dict(first,path="A.java",line=i) for i in range(1,80)]
        data = nav.bounded("matches","g",many,[])
        self.assertTrue(data["truncated"])
        self.assertLessEqual(len(data["rows"]),20)
        self.assertFalse(nav.supported(dict(name="A",qualifiedName="p.A#A()")))
        self.assertFalse(nav.supported(dict(name="<init>",qualifiedName="p.A#<init>()")))
