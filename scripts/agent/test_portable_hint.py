from types import SimpleNamespace
import unittest
from unittest.mock import Mock

import behavior
from lookup_service import encode
import semantic


class PortableHint(unittest.TestCase):
    query = "Where do we discard a parcel during shipment?"

    def page(self,body):
        src = "@Override\nvoid shipment(\n String id) {\n"+body+"\n}"
        doc = SimpleNamespace(id="java.method:Shop#shipment(String)",name="shipment",
                              path="Shop.java",start=10,end=10+src.count("\n"),text="path\nclass Shop:\n"+src)
        return SimpleNamespace(binding="a",snapshot=SimpleNamespace(items=(doc,),excluded=()),
                               queries=(b"\0\0\x80?",),documents=(b"\0\0\x80?",))

    def row(self,body,**options):
        args = dict(mode="semantic",query=self.query,statementWindow=True)
        args.update(options)
        reply = semantic.render(self.page(body),0,args)
        self.assertLessEqual(len(encode(reply).encode()),args.get("maxBytes",4096))
        return reply["rows"][0]

    def test_encoder_allowlist(self):
        base = dict(description="",inputSchema=dict(properties=dict(mode=dict(enum=["literal"]))))
        for encoder in ("coderank","qwen","other"):
            props = semantic.advertise(base,encoder)["inputSchema"]["properties"]
            self.assertEqual("statementWindow" in props,encoder!="other")
            self.assertEqual("statement" in props,encoder=="coderank")
            self.assertFalse(semantic.valid(dict(mode="semantic",query=self.query,statement=True,statementWindow=True)))
            store = Mock(encoder=encoder,root="here")
            store.query.return_value = {"status":"ok"}
            for value in (False,1,"true",None,True):
                args = dict(query=self.query,mode="semantic",statementWindow=value)
                r = semantic.suggest(store,Mock(root="here"),args)
                self.assertEqual(r["status"]=="ok",value is True and encoder!="other")
            self.assertEqual(store.query.call_count,int(encoder!="other"))
        self.assertEqual(set(behavior.TOOL["inputSchema"]["properties"]),{"query"})
        self.assertNotIn("statement",base["inputSchema"]["properties"])

    def test_split_role_and_annotated_coordinates(self):
        lines = ["    parcels","      .remove(","        trackingId", "      );"]
        hint = self.row("if (open) {\n"+"\n".join(lines)+"\n}")["statement"]
        self.assertEqual(hint,dict(source=lines[1],operation="remove",line=15,guard=True,
                                   role="receiver",confidence="HEURISTIC",
                                   window=dict(start=14,end=17,lines=lines)))
        single = self.row("{\n queue.remove(parcel);\n}")["statement"]
        self.assertFalse(single["guard"])
        self.assertEqual(single["role"],"argument")
        self.assertNotIn("window",single)
        for header in ("while (ready) {","for (Item item : items) {","if (go) {\n} else {"):
            self.assertTrue(self.row(header+"\nparcels.remove(id);\n}")["statement"]["guard"])

    def test_reject_competitors_unsupported_context_and_noisy_source(self):
        call = "parcels.remove(id);"
        for body in ("parcels.remove(parcel);","store.remove(make(parcel));","parcels.remove(find(id));",
                     "parcels.remove(\n id);\n"+call,"if (\n ready)\n"+call,
                     "if (ready)\n"+call,"synchronized (this) {\n"+call+"\n}",
                     "try {\n"+call+"\n} finally {}","while (ready)\n{\n"+call+"\n}",
                     "parcels.remove(\n x,\n y,\n z\n);","parcels.remove(\n id); // \u202e",
                     "parcels.remove(\n id); // "+"x"*640,
                     "String s = \""+call+"\";","// "+call,"if (ready) "+call,
                     "x =\n"+call, "/*"+call+"*/","parcels.remove(\n id); "+call):
            with self.subTest(body=body):
                self.assertNotIn("statement",self.row(body))
        for prefix in ("unless", "if", "without","never","otherwise","or"):
            self.assertNotIn("statement",self.row(call,query=self.query+" "+prefix+" ready"))

    def test_budget_and_paging(self):
        body = "parcels.remove(\n"+" "*420+"id);"
        row = self.row(body,maxBytes=1024)
        self.assertTrue(row["statementClipped"])
        self.assertNotIn("statement",row)
        self.assertEqual(len(self.row(body)["statement"]["window"]["lines"]),2)
        page = self.page(body)
        d = page.snapshot.items[0]
        page.snapshot.items += (SimpleNamespace(**dict(vars(d),id="java.method:Shop#other()")),)
        page.documents *= 2
        args = dict(query=self.query,mode="semantic",limit=1)
        first = semantic.render(page,0,args)
        second = semantic.render(page,0,dict(args,statementWindow=True))
        self.assertEqual(first["rows"][0]["id"],second["rows"][0]["id"])
        self.assertNotIn("statement",first["rows"][0])
        self.assertNotEqual(first["semanticCursor"],second["semanticCursor"])
        with self.assertRaises(semantic.Stale):
            semantic.render(page,0,dict(args,semanticCursor=second["semanticCursor"]))

        with self.assertRaises(semantic.Stale):
            semantic.render(page,0,dict(args,statement=True,semanticCursor=second["semanticCursor"]))
        page.snapshot.items[1].id = "java.method:Shop#shipment(int)"
        family = semantic.render(page,0,dict(args,statementWindow=True))["rows"][0]["family"]
        with self.assertRaises(semantic.Stale):
            semantic.render(page,0,dict(args,statement=True,family=family))

    def test_only_semantic_mode(self):
        from contextlib import redirect_stderr
        from io import StringIO
        import lookup
        err = StringIO()
        with self.assertRaises(SystemExit), redirect_stderr(err):
            lookup.main(["--jar","unused","--mode","literal","--statement-window","thing"])
        self.assertIn("Choose one of",err.getvalue())

    def test_direct_object_and_direction(self):
        self.assertNotIn("statement",self.row("queue.remove(parcel.id);"))
        self.assertNotIn("statement",self.row("parcel.queue.remove(id);"))
        self.assertEqual(self.row("this.parcels.remove(id);")["statement"]["role"],"receiver")
        for direction,other in (("read","write"),("write","read")):
            q = f"Where do we release the {direction} lock during upload?"
            for expr in (direction+"Buffer.release();",other+"Lock.unlock();",
                         "queue.release("+direction+"Buffer, lock);","locks.unlock();"):
                self.assertNotIn("statement",self.row(expr,query=q.replace("upload","shipment")))
            for body,role in ((direction+"Lock.unlock();","receiver"),
                              ("queue.release("+direction+"Lock);","argument")):
                self.assertEqual(self.row(body,query=q.replace("upload","shipment"))["statement"]["role"],role)

    def test_opposite_direction_does_not_depend_on_call_order(self):
        q = "Where do we release the read lock during shipment?"
        read, write = "readLock.unlock();","writeLock.unlock();"
        for calls,n in [([read,write],13),([write,read],14)]:
            hint = self.row("\n".join(calls),query=q)["statement"]
            self.assertEqual((hint["line"],hint["source"]),(n,read))
        self.assertNotIn("statement",self.row("\n".join([read,write,read]),query=q))
