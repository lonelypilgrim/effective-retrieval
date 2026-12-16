import io
import json
import unittest
import tempfile
from pathlib import Path
from contextlib import redirect_stdout
from unittest.mock import Mock, patch

from lookup import Session, main, serve
from lookup_service import Lookup, encode, request
from recovery import recover
import test_callers as fixture
from test_lookup import bound, ROOT
from test_protocol import rpc, INIT, READY


class RecoveryTest(unittest.TestCase):
    def lookup(self,args,page):
        return recover("er_lookup",args,page)

    def test_wrong_scope_and_incomplete_before_clean_miss(self):
        for diag,cause in [(["source.excluded_by_rule"],"wrong_scope"),
                           (["extraction.incomplete","source.scope_empty"],"incomplete_extraction"),
                           (["extraction.incomplete","retrieval.stale_generation"],"stale_index"),
                           (["lookup.score_filtered"],"wrong_scope"),([],"no_match")]:
            page=dict(status="no_candidates",mode="description",diagnostics=diag,rows=[])
            answer=self.lookup(dict(query="missing"),page)
            self.assertEqual(answer["recovery"]["cause"],cause)
        partial=self.lookup(dict(query="X"),dict(status="incomplete",mode="file",rows=[],truncated=True))
        self.assertEqual(partial["recovery"]["cause"],"incomplete_search")

    def test_real_binding_signals_and_no_automatic_retry(self):
        for attrs,cause in [(dict(freshness="STALE",degradedExtraction=True),"stale_index"),
                            (dict(completeness=dict(partialWalk=True)),"incomplete_extraction"),
                            (dict(freshness="UNKNOWN"),"unavailable")]:
            b=Mock()
            b.bind.return_value=bound(**attrs),0
            b.call_tool.return_value=dict(generationId="g",noExactMatch=True),0,""
            engine=Session(Lookup(ROOT,b))
            result=engine.dispatch("er_lookup",dict(query="Wrong"))
            self.assertEqual(result["recovery"]["cause"],cause)
            self.assertLessEqual(b.call_tool.call_count,1)
            b.bind.assert_called_once()

    def test_description_fallback_copies_no_score_or_query_value(self):
        args=dict(query="private phrase",mode="description",minScore=.9)
        result=self.lookup(args,dict(status="no_candidates",mode="description",rows=[]))
        recipe=result["recovery"]["retry"]
        retry={k:args[k] for k in recipe["copy"] if k in args}
        retry.update(recipe["set"])
        self.assertEqual(request(retry)[:2],("literal",args["query"]))
        self.assertNotIn("minScore",retry)
        self.assertNotIn(args["query"],encode(result))
        self.assertEqual(result["recovery"]["kind"],"text_lead")

    def test_error_redaction(self):
        page=Session(Lookup(ROOT,Mock())).dispatch("er_lookup",dict(query="secret",mode="invalid"))
        self.assertEqual(page["recovery"]["cause"],"invalid_arguments")
        self.assertNotIn("secret",encode(page))
        self.assertNotIn("retry",page["recovery"])

    def test_evidence_and_continuation_unchanged(self):
        for page in [dict(status="verified",sites=[{"proof":"id"}]),
                     dict(status="no_verified_sites",cursor="more",unresolved=[dict(reason="unknown")]),
                     dict(status="matches",rows=[dict(path="p")])]:
            self.assertEqual(page,recover("find_callers",{},page.copy()))
        for code in ("source_changed","publication_changed"):
            page=recover("find_usages",{},dict(status="error",code=code))
            self.assertEqual(page["recovery"]["cause"],"stale_index")

    def test_caller_filter_and_incomplete_proof(self):
        fx=fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        engine=Session(Lookup(str(fx.root),fx.backend))
        page=engine.dispatch("find_callers",dict(name="reset",owner="Other"))
        self.assertEqual(page["recovery"]["cause"],"wrong_scope")
        self.assertEqual(page["recovery"]["retry"]["name"],"find_usages")
        fx.graph["links"][0]["confidence"]="HEURISTIC"
        fx.save()
        page=engine.dispatch("find_callers",dict(name="reset"))
        self.assertEqual(page["recovery"]["cause"],"incomplete_search")
        self.assertEqual(page["verifiedCount"],0)
        self.assertTrue(page["unresolved"])

    def test_byte_budget_preserves_scope(self):
        page=dict(status="no_candidates",scope="s"*850,mode="symbol",rows=[])
        result=self.lookup(dict(query="Unknown",maxBytes=1024),page)
        self.assertLessEqual(len(encode(result).encode()),1024)
        self.assertEqual(result["scope"],page["scope"])
        self.assertEqual(result["recovery"]["cause"],"no_match")

    def test_file_miss_all_transports(self):
        fixture_root = tempfile.TemporaryDirectory()
        self.addCleanup(fixture_root.cleanup)
        root = str(Path(fixture_root.name).resolve())
        args=dict(query="MissingClass570",fileMatch="exact")
        out=io.StringIO()
        with redirect_stdout(out):
            self.assertEqual(main(["--root",root,"--jar","unused","--file-match","exact",args["query"]]),0)
        cli=json.loads(out.getvalue())
        call=dict(name="er_lookup",arguments=args)
        for batch in (True,False):
            messages=[call] if batch else [INIT,READY,rpc("tools/call",call)]
            source=io.BytesIO(b"\n".join(json.dumps(m).encode() for m in messages))
            sink=io.BytesIO()
            serve(Lookup(root,Mock()),source,sink,batch=batch)
            response=json.loads(sink.getvalue().splitlines()[-1])
            self.assertEqual(cli,response if batch else json.loads(response["result"]["content"][0]["text"]))
        self.assertEqual(cli["recovery"]["retry"]["set"]["fileMatch"],"partial")

    def test_explicit_status_and_stale_diagnostic(self):
        fx=fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        for reply in (dict(freshness="STALE"),dict(diagnostics=["retrieval.stale_generation"])):
            fx.backend.call_tool.return_value=dict(generationId="g",noExactMatch=True,**reply),0,""
            engine=Session(Lookup(str(fx.root),fx.backend))
            for op,args in (("er_lookup",dict(query="Gone")),("find_callers",dict(name="Gone"))):
                page=engine.dispatch(op,args)
                self.assertEqual(page["recovery"]["cause"],"stale_index")

    def test_production_edges_excluded_by_test_filter(self):
        fx=fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        engine=Session(Lookup(str(fx.root),fx.backend))
        page=engine.dispatch("find_callers",dict(name="reset",scope="tests"))
        self.assertEqual(page["recovery"]["cause"],"wrong_scope")
        self.assertEqual(page["scope"],"tests")
        self.assertEqual(page["sites"],[])
        self.assertEqual(page["recovery"]["retry"]["set"],dict(textOnly=True))

    def test_degraded_and_stale_preserve_graph_codes(self):
        fx=fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        marker=fx.store/"index-publication.json"
        info=json.loads(marker.read_text())
        info["degradedExtraction"]=True
        marker.write_text(json.dumps(info))
        engine=Session(Lookup(str(fx.root),fx.backend))
        binding=fx.backend.bind.return_value[0]
        for state,fresh,expected,why in [
                ("SUCCEEDED","FRESH","publication_changed","incomplete_extraction"),
                ("FAILED","PARTIAL","caller_evidence_unavailable","incomplete_extraction"),
                ("FAILED","STALE","caller_evidence_unavailable","stale_index")]:
            binding.update(state=state,freshness=fresh)
            for op,key in [("find_callers","code"),("find_usages","graph")]:
                p=engine.dispatch(op,dict(name="Gone"))
                self.assertEqual(p[key],expected)
                self.assertEqual(p["recovery"]["cause"],why)
            if state=="FAILED":
                p=engine.dispatch("er_lookup",dict(query="Gone"))
                self.assertEqual(p["code"],"index_unavailable")
                self.assertEqual(p["recovery"]["cause"],why)
        binding.update(state="FAILED",freshness="PARTIAL",artifactGenerationId="other")
        p=engine.dispatch("er_lookup",dict(query="Gone"))
        self.assertEqual(p["recovery"]["cause"],"unavailable")

    def test_inventory_truncated(self):
        fx=fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        engine=Session(Lookup(str(fx.root),fx.backend))
        for hints in [dict(diagnostics=["resolve.candidate_scan_truncated"]),dict(truncation=dict(droppedResults=3))]:
            fx.backend.call_tool.return_value=fixture.page(noExactMatch=True,**hints),0,""
            for op,key in [("find_callers","code"),("find_usages","graph")]:
                p=engine.dispatch(op,dict(name="Gone"))
                self.assertEqual(p[key],"caller_evidence_unavailable")
                self.assertEqual(p["recovery"]["cause"],"incomplete_search")

    def test_excluded_basename(self):
        fixture_root = tempfile.TemporaryDirectory()
        self.addCleanup(fixture_root.cleanup)
        root = str(Path(fixture_root.name).resolve())
        engine=Session(Lookup(root,Mock()))
        for query in (".gitignore","src/.env"):
            p=engine.dispatch("er_lookup",dict(query=query,fileMatch="exact"))
            self.assertEqual(p["recovery"]["cause"],"wrong_scope")
            self.assertNotIn("retry",p["recovery"])

    def test_graph_diagnostic_never_displaces_text(self):
        from usages import render
        graph=dict(status="error",code="caller_evidence_unavailable")
        leads=[dict(path="Foo.java",line=4,text="x"*800)]
        original=render(graph,leads,1,[],10,8192)
        size=len(encode(original).encode())
        graph["diagnostics"]=["retrieval.stale_generation"]
        self.assertEqual(render(graph,leads,1,[],10,size),original)

    def test_signature_retry_is_explicit_redacted_and_preserves_filters(self):
        fx=fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        session=Session(Lookup(str(fx.root),fx.backend))
        self.addCleanup(session.selection.close)
        for view in ({},{"brief":True},{"callerTable":True},{"callerContext":"private"}):
            for length in (2048,2049):
                args=dict(name="secret",owner="PrivateOwner",signature="("+"Z"*(length-8)+")",
                          scope="tests",intent="callers",limit=1,**view)
                original=args.copy()
                page=session.dispatch("find_callers",args)
                self.assertEqual(page["code"],"invalid_request")
                self.assertEqual(args,original)
                self.assertLessEqual(len(encode(page).encode()),1200)
                for value in ("secret","PrivateOwner","ZZZZ"):
                    self.assertNotIn(value,encode(page))
                if length==2048:
                    self.assertEqual(page["repair"],dict(tool="find_callers",field="signature",
                                     prependFrom="name",preserveOtherArguments=True))
                else:
                    self.assertNotIn("repair",page)
        fx.backend.bind.assert_not_called()
        fx.backend.call_tool.assert_not_called()
        for selection in ({},{"inspectRows":[1]}):
            page=session.dispatch("find_callers",dict(name="reset",signature="()",detailFor="0"*64,**selection))
            self.assertEqual(page["status"],"error")
            self.assertNotIn("repair",page)
            self.assertNotIn("ranges",page)
        args=dict(name="reset",signature="()",intent="callers",owner="Desk",scope="production")
        reply=session.dispatch("find_callers",args)
        self.assertIn("save(int)",reply["next"])
        repair=reply["repair"]
        args[repair["field"]] = args[repair["prependFrom"]]+args[repair["field"]]
        valid=session.dispatch(repair["tool"],args)
        self.assertEqual(valid["scope"],"production")
        self.assertEqual(valid["verifiedCount"],2)

    def test_invalid_request_never_invents_a_target(self):
        fx=fixture.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        for extra in (dict(intent="find"),dict(intent="declaration",scope="production"),
                      dict(callers={"scope":"tests"}),dict(scope="test"),dict(signature="other(int)"),
                      dict(signature="(x)("),dict(cursor="token"),dict(intent="callers",selection="f"*64),
                      dict(name=None),dict(name="bad name"),dict(signature=["()"])):
            page=fx.service.call(dict({"name":"reset","signature":"()"},**extra))
            self.assertEqual(page["code"],"invalid_request")
            self.assertNotIn("repair",page)
        fx.backend.bind.assert_not_called()
        fx.backend.call_tool.assert_not_called()
