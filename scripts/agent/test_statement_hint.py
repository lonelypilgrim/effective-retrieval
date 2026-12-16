import unittest
from types import SimpleNamespace
from unittest.mock import Mock

import semantic
from lookup_service import encode


class Statement(unittest.TestCase):
    def setUp(self):
        self.doc = SimpleNamespace(id="java.method:A#store()",name="store",path="A.java",start=10,end=12,
                                   text="header\nclass A:\nvoid store(){\n  parcels.remove(id);\n}")
        self.page = SimpleNamespace(binding="x",snapshot=SimpleNamespace(items=(self.doc,),excluded=()),
                                    queries=(b"\0\0\x80?",),documents=(b"\0\0\x80?",))
        self.args = dict(mode="semantic",query="Where do we discard the parcel during store?")

    def test_hint(self):
        plain = semantic.render(self.page,0,self.args)
        self.assertNotIn("statement",plain["rows"][0])
        hinted = semantic.render(self.page,0,dict(self.args,statement=True))
        hint = hinted["rows"][0]["statement"]
        self.assertEqual((hint["source"],hint["line"]),("  parcels.remove(id);",11))
        self.assertEqual(hint["confidence"],"HEURISTIC")
        self.assertEqual(hint["role"],"receiver")
        self.assertNotIn("statement",plain["rows"][0])

    def test_permission(self):
        store = Mock(encoder="qwen")
        for value in [1,False,"true",True,None]:
            result = semantic.suggest(store,None,dict(self.args,statement=value))
            self.assertEqual(result["status"],"error")
        store.query.assert_not_called()

    def test_bounded(self):
        self.doc.text=self.doc.text.replace("(id)","("+"x"*500+")")
        result = semantic.render(self.page,0,dict(self.args,statement=True,maxBytes=1024))
        self.assertLessEqual(len(encode(result).encode()),1024)
        self.assertNotIn("statement",result["rows"][0])


    def test_reject_ambiguous_or_unsafe_source(self):
        for body in ["new Runnable() {\n public void run(){\n parcels.remove(id);\n }\n};",
                     "class Local {\nvoid run(){\n parcels.remove(id);\n}\n}",
                     "work(() -> {\n parcels.remove(id);\n});",
                     "parcels.remove(id); // \u2028", "parcels.remove(id); // \u202e"]:
            with self.subTest(body=body):
                self.doc.text = "header\nclass A:\nvoid store(){\n"+body+"\n}"
                self.doc.end = 12 + body.count("\n")
                self.assertNotIn("statement",semantic.render(
                    self.page,0,dict(self.args,statement=True))["rows"][0])
        # Projection strips trailing whitespace on the final physical line.
        self.doc.text = "header\nclass A:\nvoid store(){ parcels.remove(id); }   ".rstrip()
        self.doc.end = 10
        self.assertNotIn("statement",semantic.render(
            self.page,0,dict(self.args,statement=True))["rows"][0])

    def test_long_block_sequence(self):
        from statement_hint import locate
        body = "{}"*1500+"\nparcels.remove(id);"
        result = locate("store",10,body,self.args["query"])
        self.assertFalse(result["guard"])
        self.assertEqual(result["line"],11)
