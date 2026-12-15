import io
import json
import unittest
from unittest.mock import patch, Mock

import caller_evidence as evidence
import lookup
import test_callers as fixture
from lookup_service import Backend, Lookup


class SessionTest(unittest.TestCase):
    def setUp(self):
        self.fx=fixture.CallerTest()
        self.fx.setUp()
        self.addCleanup(self.fx.doCleanups)
        self.engine=Lookup(str(self.fx.root),self.fx.backend)
        self.session=lookup.Session(self.engine)
        self.addCleanup(self.session.selection.close)

    def call(self,name="find_callers"):
        return self.session.dispatch(name,dict(name="reset"))

    def test_reuse_and_source_edit(self):
        with patch.object(evidence.gzip,"GzipFile",wraps=evidence.gzip.GzipFile) as loader:
            first=self.call()
            self.assertEqual(first["verifiedCount"],2)
            self.assertEqual(first,self.call())
            self.assertEqual(self.call("find_usages")["graph"],"verified")
            self.assertEqual(loader.call_count,2)
            self.fx.source.write_text("reset(); // changed")
            self.assertEqual(self.call()["code"],"source_changed")
            self.assertEqual(self.call("find_usages")["graph"],"source_changed")

    def test_snapshot_content_checked_even_when_size_constant(self):
        for name in ("fact-cache.json.gz","graph-snapshot.json"):
            with self.subTest(name=name):
                self.fx.save()
                self.assertEqual(self.call()["status"],"verified")
                path=self.fx.store/name
                path.write_bytes(b"x"*path.stat().st_size)
                result=self.call()
                self.assertEqual(result["status"],"error")
                self.assertNotIn("sites",result)

    def test_cache_cap(self):
        with patch.object(evidence,"MAX_RETAIN",1), \
             patch.object(evidence.gzip,"GzipFile",wraps=evidence.gzip.GzipFile) as loader:
            self.assertEqual(self.call(),self.call())
            self.assertEqual(loader.call_count,4)

    def test_publication_swap_invalidates_all_tools(self):
        self.call()
        self.call("find_usages")
        self.fx.save("next")
        self.assertEqual(self.call()["status"],"verified")
        self.fx.backend.stop.assert_called_once()
        self.fx.graph["graphGenerationId"]="new"
        self.fx.save("another")
        self.assertEqual(self.call("find_usages")["graph"],"caller_evidence_unavailable")
        self.assertEqual(self.call()["status"],"error")

    def test_midflight_drift_hides_response(self):
        handler=Mock()
        def drift(args):
            self.fx.save("another")
            return dict(status="matches",rows=["private"])
        handler.call.side_effect=drift
        self.session.services["er_lookup"]=handler
        result=self.session.dispatch("er_lookup",dict(query="x"))
        self.assertEqual(result["code"],"publication_changed")
        self.assertNotIn("private",str(result))

    def test_batch_failures_and_recovery(self):
        good=b'{"name":"find_callers","arguments":{"name":"reset"}}'
        bad=[b'{"name":"er_project","name":"er_project"}',b'{"name":"unknown"}',
             b'{"name":"er_project","root":"x"}', b"[]", b"NaN", b"1e999", b"\xff",
             b"x"*70000,b'{"name":"er_lookup","arguments":[]}', b'{"name":"er_project","arguments":{"x":1e999}}']
        data=io.BytesIO(b"\n".join([*bad,good,good]))
        sink=io.BytesIO()
        lookup.serve(self.engine,data,sink,batch=True)
        pages=[json.loads(line) for line in sink.getvalue().splitlines()]
        self.assertEqual(len(pages),len(bad)+2)
        self.assertTrue(all(p["status"]=="error" for p in pages[:-2]))
        self.assertEqual(pages[-2],pages[-1])
        self.assertEqual(pages[-1]["verifiedCount"],2)

    def test_batch_closes_backend_after_write_failure(self):
        source=io.BytesIO(b'{"name":"er_project"}\n')
        output=Mock()
        output.write.side_effect=BrokenPipeError()
        with patch.object(lookup,"Backend",return_value=self.fx.backend), \
             patch.object(lookup.sys,"stdin",Mock(buffer=source)),patch.object(lookup.sys,"stdout",Mock(buffer=output)):
            with self.assertRaises(BrokenPipeError):
                lookup.main(["--jar","unused","--root",str(self.fx.root),"--batch"])
        self.fx.backend.stop.assert_called()

    def test_fast_start_is_opt_in(self):
        normal=Backend(heap="2g")
        tuned=Backend(heap="2g",fast_start=True)
        self.assertIn("-Xms2g",normal.jvm_argv())
        self.assertIn("-Xms128m",tuned.jvm_argv())
        self.assertIn("-Xmx2g",tuned.jvm_argv())
        self.assertIn("-XX:TieredStopAtLevel=1",tuned.jvm_argv())

    def test_carried_calls_need_new_cache_membership_for_every_site(self):
        import copy
        link=self.fx.graph["links"][0]
        link["generationId"]="older-extraction"
        first,second=[dict(copy.deepcopy(link),id=key,evidence=[item]) for key,item in
                      zip((link["id"],"another"),link["evidence"])]
        entry=self.fx.cache["entries"][fixture.PATH]

        def save(raw):
            entry["rawLinks"]=raw
            self.fx.save()
            path=self.fx.store/"index-publication.json"
            info=json.loads(path.read_bytes())
            path.write_text(json.dumps(dict(info,priorGenerationId="previous")))

        save([first,second])
        result=self.call()
        self.assertEqual(result["generation"],"g")
        self.assertEqual([r["line"] for r in result["sites"]],[9,10])
        for invalid in ([first], [first,dict(second,sourceId="unknown")],
                        [first,dict(second,generationId="unrelated")],
                        [first,dict(second,fields={})], [dict(first,id="other"),second]):
            save(invalid)
            self.assertEqual(self.call()["status"],"error")
