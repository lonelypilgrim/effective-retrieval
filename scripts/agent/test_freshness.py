"""Working tree comparisons through the private companion API."""
import base64
import hashlib
import json
import os
import unittest
from unittest.mock import patch

import test_callers as f
from lookup import Session
from lookup_service import Lookup
from usages import Usages


class FreshnessTest(unittest.TestCase):
    def setUp(self):
        self.fx = f.CallerTest()
        self.fx.setUp()
        self.addCleanup(self.fx.doCleanups)
        self.backend = self.fx.backend
        self.backend.native_callers = False
        self.backend.check_tree = True
        self.new = self.fx.root/"New.java"
        self.manifest = self.fx.store/"index-manifest.json"
        self.manifest.write_text(json.dumps(dict(generationId="g",diagnostics=[])))
        self.session = Session(Lookup(str(self.fx.root), self.backend))
        self.addCleanup(self.session.selection.close)

    def test_same_size_timestamp_preserved(self):
        path = self.fx.source
        stat = path.stat()
        path.write_text(f.TEXT.replace("run()", "new()"))
        os.utime(path, ns=(stat.st_atime_ns, stat.st_mtime_ns))
        self.assertEqual(path.stat().st_size, stat.st_size)
        self.assertEqual(path.stat().st_mtime_ns, stat.st_mtime_ns)
        r = self.fx.ask()
        self.assertEqual(r["code"], "tree_changed")
        self.assertEqual(r["tree"]["changed"], [f.PATH])
        self.assertEqual(r["tree"]["removed"], [])
        self.assertNotIn("sites", r)

    def test_added_moved_and_disabled(self):
        clean = self.fx.ask()
        self.assertEqual(clean["tree"]["status"], "current")
        self.assertEqual(clean["status"], "verified")
        self.new.write_text("class New { void call(Desk x) { x.reset(); } }")
        added = self.fx.ask()
        self.assertEqual(added["code"], "tree_changed")
        self.assertEqual(added["tree"]["added"], ["New.java"])
        self.assertNotIn("sites", added)
        self.backend.check_tree = False
        legacy = self.fx.ask()
        self.assertEqual(legacy["status"], "verified")
        self.assertNotIn("tree", legacy)
        self.backend.check_tree = True
        self.fx.source.replace(self.new)
        moved = self.fx.ask()
        self.assertEqual(moved["tree"]["removed"], [f.PATH])
        self.assertEqual(moved["tree"]["added"], ["New.java"])
        self.new.unlink()
        self.assertEqual(self.fx.ask()["tree"]["removed"], [f.PATH])

    def test_stale_text_survives(self):
        self.new.write_text("class New { void call(Desk x) { x.reset(); } }")
        reply = Usages(str(self.fx.root),self.backend).call(dict(name="reset"))
        self.assertEqual(reply["graph"], "tree_changed")
        self.assertEqual(reply["tree"]["added"], ["New.java"])
        self.assertEqual(reply["status"], "incomplete")
        self.assertTrue(all(g["kind"]=="text" for g in reply["groups"]))
        self.assertIn("New.java",[g["path"] for g in reply["groups"]])
        self.assertNotIn("target",reply)

    def test_brief_and_cursor_revalidate(self):
        def ask(**kwargs):
            return self.session.dispatch("find_callers",dict(name="reset",intent="callers",**kwargs))
        brief = ask(brief=True)
        cursor = ask(limit=1)["cursor"]
        self.new.write_text("class New {}")
        self.assertEqual(ask(detailFor=brief["detailFor"])["code"], "detail_changed")
        self.assertEqual(ask(limit=1,cursor=cursor)["code"], "tree_changed")
        short = ask(brief=True)
        self.assertEqual(short["code"], "tree_changed")
        self.assertLessEqual(len(json.dumps(short).encode()),1200)
        self.assertNotIn("target",short)

    def test_incomplete_is_not_removal(self):
        for key in ["MAX_TOTAL","MAX_FILE","MAX_DEPTH","MAX_ENTRIES"]:
            with self.subTest(key=key),patch("working_tree."+key,0):
                r = self.fx.ask()
                self.assertEqual(r["code"], "tree_incomplete")
                self.assertTrue(r["tree"]["limits"])
                self.assertNotIn("removed",r["tree"])
        self.new.symlink_to(self.fx.source)
        r = self.fx.ask()
        self.assertIn("linked_or_special",r["tree"]["limits"])
        self.assertNotIn("sites",r)

    def test_extra_paths_are_bounded(self):
        for i in range(100):
            (self.fx.root/("LongName"*20+str(i)+".java")).write_text("class Test {}")
        r = self.fx.ask(maxBytes=2048)
        self.assertEqual(r["tree"]["counts"]["added"],100)
        self.assertGreater(r["tree"]["omitted"],0)
        self.assertEqual(r["tree"]["omitted"]+len(r["tree"]["added"]),100)
        self.assertLess(len(json.dumps(r).encode()),2048)

    def test_no_target_checks_tree_before_lookup(self):
        self.new.write_text("class New { void other() {} }")
        self.assertEqual(self.fx.ask(name="other")["code"], "tree_changed")
        self.backend.call_tool.assert_not_called()

    def test_bad_cache_is_not_clean(self):
        for malformed in ({}, {"entries":{f.PATH:{"contentHash":"bad"}}},
                          {"entries":{"../Bad.java":self.fx.cache["entries"][f.PATH]}}):
            self.fx.cache = {"header":self.fx.cache["header"], **malformed}
            self.fx.save()
            self.assertEqual(self.fx.ask()["code"], "tree_incomplete")

    def test_native_inventory_is_bound_and_exclusive(self):
        self.backend.native_callers = True
        self.backend.evidence_pin = None
        self.new.write_text("class New {}")
        request = dict(rootHash=hashlib.sha256(str(self.fx.root).encode()).hexdigest(),
                       ids=[],generation="g",relation="inventory")
        data = dict(ids=[],generation="g",rootHash=request["rootHash"],digests=["a"*64,"b"*64],
                    files={f.PATH:self.fx.cache["entries"][f.PATH]["contentHash"]},artifacts=[],links=[])
        def reply(**kwargs):
            raw = json.dumps(dict(data,**kwargs)).encode()
            self.backend.call_tool.return_value = {"payload":base64.b64encode(raw).decode()},0,""
            return self.fx.ask()
        self.assertEqual(reply()["code"],"tree_changed")
        self.backend.call_tool.assert_called_once_with("incoming_evidence", request)
        for bad in [dict(ids=["x"]),dict(generation="stale"),dict(rootHash="b"*64),
                    dict(digests=["c"*64,"b"*64]),dict(links=[{}]),dict(artifacts=[{}]),
                    dict(files={"../a.java":"sha256:"+"a"*64}),dict(extra=1)]:
            self.assertEqual(reply(**bad)["code"],"tree_incomplete")

    def test_publication_swap_during_tree_read(self):
        import callers
        original = callers.compare_tree
        def replaced(root,files):
            observed = original(root,files)
            self.fx.save("new-publication")
            return observed
        with patch("callers.compare_tree",replaced):
            r = self.fx.ask()
        self.assertEqual(r["status"], "error")
        self.assertNotIn("sites",r)
        self.backend.call_tool.assert_not_called()

    def test_added_file_invalidates_selection(self):
        from test_decisions import DecisionsTest
        fixture = DecisionsTest()
        fixture.fx = self.fx
        fixture.overload()
        args = dict(intent="callers")
        token = self.fx.ask(**args)["choices"][1]["selection"]
        self.assertEqual(self.fx.ask(**args,selection=token)["decision"],"cite_call")
        self.new.write_text("class New {}")
        changed = self.fx.ask(**args,selection=token)
        self.assertEqual(changed["code"],"tree_changed")
        self.assertNotIn("sites",changed)

    def test_unsupported_bytes_do_not_yield_partial_inventory(self):
        for raw in [b"\x00", b"\xff"]:
            self.new.write_bytes(raw)
            reply=self.fx.ask()
            self.assertEqual(reply["code"],"tree_incomplete")
            self.assertNotIn("sites",reply)
            self.assertNotIn("added",reply["tree"])

    def test_retained_edge_cannot_certify_an_edited_receiver(self):
        fx=self.fx
        source=f.TEXT.replace("void run()", "void run(Desk a, Other b)").replace(
            "        reset();\n        reset();", "        b.reset();\n        // moved")
        fx.source.write_text(source)
        entry=fx.cache["entries"][f.PATH]
        entry["contentHash"]="sha256:"+hashlib.sha256(fx.source.read_bytes()).hexdigest()
        edge=f.edge(lines=[9])
        edge["generationId"]="old"
        edge["evidence"][0]["snippet"]="a.reset()"
        entry["rawLinks"]=[edge]
        fx.graph["links"]=[edge]
        fx.save()
        stamp=fx.store/"index-publication.json"
        stamp.write_text(json.dumps(dict(json.loads(stamp.read_text()),priorGenerationId="old")))
        diagnostic=dict(code="index.extractor_failed",severity="ERROR",
                        details=dict(pluginId="java-source",declaredLinkTypes=["calls"],
                                     reinstatedLinkCount=1,reinstatedFromChangedFiles=1))

        def tool(name, args):
            if name=="resolve_symbol":
                return f.page(unique=f.ref()),0,""
            self.assertEqual(name,"incoming_evidence")
            inventory=args["relation"]=="inventory"
            members=fx.graph["artifacts"] if fx.graph["links"] else fx.graph["artifacts"][:1]
            data=dict(ids=args["ids"],generation="g",rootHash=args["rootHash"],digests=["a"*64,"b"*64],
                      files={f.PATH:entry["contentHash"]},artifacts=[] if inventory else members,
                      links=[] if inventory else fx.graph["links"])
            return dict(payload=base64.b64encode(json.dumps(data).encode()).decode()),0,""

        self.backend.call_tool.side_effect=tool
        self.backend.evidence_pin=None
        for native in (False,True):
            self.backend.native_callers=native
            entry["rawLinks"]=[edge]
            fx.graph["links"]=[edge]
            fx.save()
            stamp.write_text(json.dumps(dict(json.loads(stamp.read_text()),priorGenerationId="old")))
            self.manifest.write_text(json.dumps(dict(generationId="g",diagnostics=[diagnostic])))
            self.backend.check_tree=False
            self.assertEqual(fx.ask()["status"],"verified")
            self.backend.check_tree=True
            refused=fx.ask()
            self.assertEqual(refused["code"],"tree_incomplete")
            self.assertEqual(refused["tree"]["limits"],["failed_link_extraction"])
            self.assertNotIn("sites",refused)
            usage=Usages(str(fx.root),self.backend).call(dict(name="reset"))
            self.assertTrue(usage["groups"])
            self.assertEqual({g["kind"] for g in usage["groups"]},{"text"})
            fx.graph["links"]=[]
            entry["rawLinks"]=[]
            fx.save("relinked")
            self.manifest.write_text(json.dumps(dict(generationId="g",diagnostics=[])))
            self.assertEqual(fx.ask()["status"],"no_verified_sites")

    def test_manifest_must_be_present_bound_and_complete(self):
        for raw in ("", "{}", '{"generationId":"old","diagnostics":[]}',
                    '{"generationId":"g","diagnostics":null}'):
            self.manifest.write_text(raw)
            self.assertEqual(self.fx.ask()["code"],"tree_incomplete")
        self.manifest.unlink()
        self.assertEqual(self.fx.ask()["code"],"tree_incomplete")

    def test_diagnostic_examples_are_bounded_and_do_not_expose_bytes(self):
        for i in range(60):
            (self.fx.root/("Ü"*65+str(i)+".java")).write_bytes(b"PRIVATE\x00")
        self.new.write_bytes(b"\xff")
        response = self.fx.ask()
        tree = response["tree"]
        self.assertEqual(response["code"],"tree_incomplete")
        self.assertEqual(tree["limits"],["encoding","unsupported_file"])
        self.assertIn(dict(path="New.java",reason="encoding"), tree["examples"])
        self.assertTrue(any(e["reason"]=="binary" for e in tree["examples"]))
        self.assertNotIn("PRIVATE",json.dumps(response))
        self.assertNotIn("sites",response)
        self.assertLessEqual(len(json.dumps(tree,ensure_ascii=False).encode()),720)
        self.assertLessEqual(len(json.dumps(response,ensure_ascii=False).encode()),1200)

    def test_oversize_and_read_failure(self):
        self.new.write_bytes(b"x"*100)
        with patch("working_tree.MAX_FILE",99):
            self.assertIn(dict(path="New.java",reason="file_bytes"),self.fx.ask()["tree"]["examples"])
        import working_tree
        read = working_tree.bounded_file
        with patch("working_tree.bounded_file",lambda r,p,m:None if p=="New.java" else read(r,p,m)):
            result = self.fx.ask()
            self.assertIn(dict(path="New.java",reason="inaccessible"),result["tree"]["examples"])
            self.assertNotIn("removed",result["tree"])

    def test_excluded_or_untrusted_inventory_paths(self):
        from working_tree import compare_tree
        for path,why in (("target/F.java","generated"),(".private/F.java","hidden"),
                         ("/tmp/Secrets.java",None),("../Secrets.java",None),("bad\nname.java",None)):
            result = compare_tree(str(self.fx.root),{path:"sha256:"+"0"*64})
            self.assertEqual(result["limits"],["inventory_scope"])
            self.assertEqual(result.get("excluded"),why)
            self.assertNotIn(path,str(result))

    def test_reuse_requires_equal_inventory_and_publication(self):
        from callers import TreeWindow
        for key in ("root","gen","info","published"):
            state = TreeWindow()
            args = dict(root=str(self.fx.root),gen="g",info={"epoch":"e"},
                        published={f.PATH:self.fx.cache["entries"][f.PATH]["contentHash"]})
            self.assertEqual("current",state.check(**args)["status"])
            if key=="published":
                args[key]["Other.java"]="sha256:"+"0"*64
            elif key=="info":
                args[key]["epoch"]="changed"
            else:
                args[key]+="changed"
            with self.assertRaises(ValueError):
                state.check(**args)

    def test_abort_or_mid_request_edit_never_delivers_paths(self):
        from change_tests import ChangeTests
        service = ChangeTests(str(self.fx.root),self.backend)
        def edit(result,first,window):
            result["paths"] = [{"test":"partial"}]
            stat = self.fx.source.stat()
            self.fx.source.write_text(f.TEXT.replace("run()", "new()"))
            os.utime(self.fx.source, ns=(stat.st_atime_ns,stat.st_mtime_ns))
        def abort(*args):
            edit(*args)
            raise ValueError("interrupted")
        for callback in (edit,abort):
            self.fx.source.write_text(f.TEXT)
            with patch.object(service,"compose",side_effect=callback) as compose:
                r = service.call(dict(name="reset"))
                compose.assert_called_once()
                self.assertEqual(r["code"],"tree_changed" if callback is edit else "change_evidence_unavailable")
                self.assertNotIn("paths",r)
            self.assertEqual(service.call(dict(name="reset"))["code"],"tree_changed")

    def test_intermediate_lookup_still_checks_link_health(self):
        from callers import TreeWindow
        args = dict(name="reset")
        state = TreeWindow()
        self.assertEqual(self.fx.service.call(args,window=state)["status"],"verified")
        self.manifest.write_text(json.dumps(dict(generationId="g",diagnostics=[
            dict(code="index.extractor_failed",severity="ERROR")])))
        failed = self.fx.service.call(args,window=state)
        self.assertEqual(failed["tree"]["limits"],["failed_link_extraction"])
        self.assertNotIn("sites",failed)
        self.assertEqual(self.fx.ask(window={})["code"],"invalid_request")

    def test_reason_codes_survive_long_paths_and_example_limit(self):
        for i in range(4):
            (self.fx.root/f"Bad{i}.java").write_bytes(b"\xff")
        long_name = "L"*199+".java"
        (self.fx.root/long_name).write_bytes(b"\x00")
        (self.fx.root/"Oversize.java").write_bytes(b"x"*2049)
        with patch("working_tree.MAX_FILE",2048):
            tree = self.fx.ask()["tree"]
        self.assertEqual(tree["reasons"],["binary","encoding","file_bytes"])
        self.assertEqual(len(tree["examples"]),4)
        self.assertNotIn(long_name,str(tree))
        self.assertNotIn("Oversize.java",str(tree))
        self.assertLessEqual(len(json.dumps(tree).encode()),720)
