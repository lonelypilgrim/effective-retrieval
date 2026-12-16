import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import Mock,patch

import lookup
import semantic as s


def sample(size=25):
    def doc(i):
        owner = "Alpha" if i<2 else f"Other{i}"
        body = ("@Visible\nvoid run(){}" if i==0 else "void run(int x){}") if i<2 else "字"*120
        return SimpleNamespace(id=f"java.method:{owner}#run({i})",path=f"{owner}.java",
                               start=2,end=2+body.count("\n"),text="header\nclass:\n"+body)
    items = tuple(doc(i) for i in range(size))
    return SimpleNamespace(snapshot=SimpleNamespace(items=items,excluded=("skip",)),binding="test",
                           documents=tuple(b"\0\0\x80?" for _ in items),queries=(b"\0\0\x80?",))


class Semantic(unittest.TestCase):
    def setUp(self):
        self.page = sample()
        self.args = dict(mode="semantic",query="do work")

    def render(self,**kwargs):
        return s.render(self.page,0,dict(self.args,**kwargs))

    def test_order_and_family(self):
        result = self.render(cutoff=1)
        self.assertEqual(len(result["rows"]),5)
        self.assertTrue(result["candidateCapReached"])
        self.assertEqual(result["excluded"],1)
        row = result["rows"][0]
        self.assertEqual(row["id"],"java.method:Alpha#run(0)")
        self.assertEqual((row["path"],row["start"],row["end"]),("Alpha.java",2,3))
        self.assertEqual(row["preview"],"@Visible")
        self.assertTrue(row["clipped"])
        self.assertEqual(row["overloads"],2)
        self.assertTrue(result["rows"][1]["id"].startswith("java.method:Other"))
        self.assertTrue(result["rows"][1]["clipped"])
        group = self.render(cutoff=1,family=row["family"])
        self.assertEqual([r["id"] for r in group["rows"]],[d.id for d in self.page.snapshot.items[:2]])
        self.assertFalse(group["rows"][1]["clipped"])
        self.assertRaises(s.Stale,self.render,family=row["family"])

    def test_cursor(self):
        cursor = self.render(limit=1)["semanticCursor"]
        page = self.render(limit=1,semanticCursor=cursor)
        self.assertEqual(page["rows"][0]["id"],self.render()["rows"][1]["id"])
        for arg in [dict(limit=2),dict(query="another task",limit=1),dict(limit=1,cutoff=0)]:
            with self.assertRaises(s.Stale):
                self.render(semanticCursor=cursor,**arg)
        self.page.binding = "other"
        self.assertRaises(s.Stale,self.render,limit=1,semanticCursor=cursor)

    def test_bounded(self):
        for n in [1024,1100,1800,4096,32768]:
            first = self.render(maxBytes=n)
            self.assertTrue(first["rows"])
            self.assertLessEqual(len(lookup.encode(first).encode()),n)
        self.page.snapshot.items[0].id += "x"*1500
        self.assertEqual(self.render(maxBytes=1024)["code"],"row_too_large")

    def test_negative_and_empty(self):
        self.page.queries = (b"\0\0\x80\xbf",)
        self.assertEqual(self.render(cutoff=-1)["rows"][0]["score"],-1)
        result = self.render(cutoff=0)
        self.assertEqual(result["rows"],[])
        self.assertEqual(result["status"],"no_candidates")

    def test_modes(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name).resolve()
        index = Mock(root=root)
        engine = lookup.Lookup(str(root),Mock())
        before = copy.deepcopy(lookup.TOOL)
        for minimal in (True,False):
            session = lookup.Session(engine,minimal=minimal,semantic_index=index)
            self.addCleanup(session.selection.close)
            self.assertIn("semantic",session.tools[0]["inputSchema"]["properties"]["mode"]["enum"])
            for values in [dict(query="run"),dict(query=" Wrong "),dict(limit=True),dict(limit=6),
                           dict(cutoff=False),dict(cutoff=1.1),dict(cutoff=float("nan")),dict(family=[]),
                           dict(maxBytes=1023),dict(semanticCursor="bad"),dict(project="foreign")]:
                self.assertEqual(session.dispatch("er_lookup",{**self.args,**values})["status"],"error")
            index.query.assert_not_called()
            plain = lookup.Session(engine,minimal=minimal)
            self.addCleanup(plain.selection.close)
            self.assertNotIn("semantic",plain.tools[0]["inputSchema"]["properties"]["mode"]["enum"])
            self.assertEqual(plain.dispatch("er_lookup",self.args)["status"],"error")
        self.assertEqual(before,lookup.TOOL)


@unittest.skipUnless(sys.platform=="linux","Linux index")
class Active(unittest.TestCase):
    def setUp(self):
        from test_embedding_index import CacheCases
        case = CacheCases()
        case.setUp()
        self.addCleanup(case.doCleanups)
        self.case = case
        case.index.refresh()
        self.session = lookup.Session(lookup.Lookup(str(case.root),Mock()),semantic_index=case.index)
        self.addCleanup(self.session.selection.close)

    def call(self,**kw):
        return self.session.dispatch("er_lookup",dict(query="do work",mode="semantic",**kw))

    def test_busy_corrupt_and_regular(self):
        import embedding_index as idx
        with idx.locked(self.case.area):
            self.assertEqual(self.call()["status"],"error")
        self.assertEqual(len(self.call()["rows"]),1)
        self.case.file.write_bytes(b"wrong")
        self.assertNotIn("rows",self.call())
        self.assertEqual(self.case.file.read_bytes(),b"wrong")
        self.assertEqual(self.session.dispatch("er_lookup",dict(query="A.java"))["rows"][0]["path"],"A.java")

    def test_malformed_entries_survive_batch(self):
        self.case.cache["entries"] = []
        self.case.publish()
        def batch(**args):
            return self.session.batch(dict(name="er_lookup",arguments=args))
        reply = batch(mode="semantic",query="do work")
        self.assertEqual(reply["status"],"error")
        self.assertNotIn("rows",reply)
        self.assertEqual(batch(query="A.java")["rows"],[{"path":"A.java"}])

    def test_corruption_during_render(self):
        render = s.render
        def change(*args,**kwargs):
            result = render(*args,**kwargs)
            self.case.file.write_bytes(b"corrupt")
            return result
        with patch.object(s,"render",change):
            self.assertNotIn("rows",self.call())

    def test_publication_during_render(self):
        render = s.render
        def change(*args,**kwargs):
            result = render(*args,**kwargs)
            self.case.publish(servingEpoch="other")
            return result
        with patch.object(s,"render",change):
            self.assertNotIn("rows",self.call())

    def test_edit_during_render(self):
        render = s.render
        def change(*args,**kwargs):
            result = render(*args,**kwargs)
            self.case.code.write_text("different")
            return result
        with patch.object(s,"render",change):
            self.assertNotIn("rows",self.call())
        self.assertNotIn("rows",self.call())

    def test_grant_during_continuation(self):
        case = self.case
        other = dict(case.row,name="two",qualifiedName="A#two()",id="java.method:A#two()")
        case.graph["artifacts"].append(other)
        case.cache["entries"]["A.java"]["artifactIds"].append(other["id"])
        case.edit(b"class A {\n void run() {} void two() {}\n}")
        case.index.refresh()
        cursor = self.call(limit=1)["semanticCursor"]
        render = s.render
        def revoke(*args,**kw):
            result = render(*args,**kw)
            case.grant.unlink()
            return result
        with patch.object(s,"render",revoke):
            self.assertNotIn("rows",self.call(limit=1,semanticCursor=cursor))
        self.assertFalse(case.file.exists())
