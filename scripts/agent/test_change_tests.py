"""Checked static test paths on the opt-in private companion."""
import copy
import json
import unittest
from unittest.mock import patch

import change_tests as ct
from lookup import Session
from lookup_service import Lookup, encode
import test_callers as fixture

GEN = "g"
ROOT = "java.method:p.Book#save()"
VIA = "java.method:p.Desk#relay()"
METHOD = "java.method:p.BookTest#check()"
TEST = "test.junit.method:p.BookTest#check"
PATH = "src/test/java/p/BookTest.java"
ASK = dict(name="save",owner="p.Book")


def target(key):
    owner, sig = key.split(":")[1].split("#")
    return dict(id=key,name=sig[:-2],signature=sig,owner=owner,path=owner+".java",start=3,end=9,line=3)


def call(key,test):
    return dict(caller=key,path=PATH if test else target(key)["path"],line=7,startLine=7,endLine=7,
                test=test,producer="java-source",proof=key+":edge",evidenceIndex=0,
                confidence="INFERRED",evidenceConfidence="EXACT")


def responses():
    stamp = dict(artifactGenerationId=GEN,graphGenerationId=GEN)
    rec = dict(testId=TEST,testClass="p.BookTest",method="check",tier="call-evidence",confidence="EXACT",
               sourcePath=PATH,coversArtifacts=[dict(artifactId=ROOT,tier="call-evidence")])
    identity = dict(sourceId=TEST,targetId=METHOD,linkType="same_method_as",confidence="EXACT",evidenceRefs=["ev"])
    ev = dict(id="ev",artifactId=TEST,confidence="EXACT",producer="tests-junit",
              precision="EXACT_RANGE",sourcePath=PATH,lineStart=5,lineEnd=9)
    return dict(impact=dict(originArtifactId=ROOT,originLocation=dict(path="p.Book.java",startLine=3),
                            impacted=[dict(id=METHOD)],freshnessState="CURRENT",pageInfo=dict(hasMore=False)),
                recommend_tests=dict(stamp,status="ok",changeSet=[ROOT],directEvidenceTests=[rec],
                                     truncated=False,radiusTruncated=False),
                get_artifact=dict(generation=dict(stamp,freshness="FRESH"),truncated=False,
                                  result=dict(id=TEST,name="check",kind="test.junit.method",generationId="artifacts-1",
                                              producer="tests-junit",location=dict(path=PATH,startLine=5,endLine=9))),
                explain_related={"from":TEST,"to":METHOD,"generationId":GEN,"freshness":"FRESH","truncated":False,
                                 "paths":[dict(hops=[identity])],"evidencePacket":[ev]})


class ChangeTest(unittest.TestCase):
    def setUp(self):
        self.fx=fixture.CallerTest()
        self.fx.setUp()
        self.addCleanup(self.fx.doCleanups)
        self.api=self.fx.backend
        self.api.check_tree=False
        self.api.native_callers=False
        self.service=ct.ChangeTests(str(self.fx.root),self.api)
        self.data=responses()
        self.pages={ROOT:[call(METHOD,True)]}
        self.api.call_tool.side_effect=self.tool
        self.read=patch.object(ct.Callers,"call",autospec=True,side_effect=self.page)
        self.stub=self.read.start()
        self.addCleanup(self.read.stop)

    def tool(self,name,args):
        if name=="explain_related":
            self.assertEqual(args["maxDepth"],1)
            self.assertEqual(args["allowedLinkTypes"],["same_method_as"])
        data=copy.deepcopy(self.data[name])
        if name=="recommend_tests" and args["artifactIds"]==[VIA]:
            data["changeSet"]=[VIA]
            data["directEvidenceTests"][0]["coversArtifacts"][0]["artifactId"]=VIA
        return data,0,encode(data)

    def page(self,service,args,*,window=None):
        self.assertTrue(service.force_check)
        self.assertEqual(args["intent"],"callers")
        key=ROOT if args["name"]=="save" else VIA
        sites=self.pages[key]
        return dict(status="verified" if sites else "no_verified_sites",generation=GEN,target=target(key),
                    sites=sites,tree=dict(status="current"),truncated=False,unresolvedCount=0)

    def ask(self):
        reply=self.service.call(ASK)
        self.assertFalse(self.api.check_tree)
        return reply

    def test_direct(self):
        r=self.ask()
        self.assertEqual((r["status"],r["execution"],r["coverage"]),("paths","unknown","open"))
        self.assertEqual(r["origin"]["id"],ROOT)
        p,=r["paths"]
        self.assertEqual(p["kind"],"direct")
        self.assertEqual(p["test"]["id"],TEST)
        self.assertEqual(p["test"]["method"],METHOD)
        self.assertEqual(p["test"]["path"],PATH)
        self.assertEqual(p["test"]["start"],5)
        self.assertEqual(p["test"]["end"],9)
        self.assertEqual(p["calls"],[dict(call(METHOD,True),callee=ROOT)])
        self.assertEqual(self.ask(),r)

    def test_via(self):
        self.pages={ROOT:[call(VIA,False)],VIA:[call(METHOD,True)]}
        r=self.ask()
        p,=r["paths"]
        self.assertEqual(p["kind"],"via")
        self.assertEqual(p["intermediate"],target(VIA))
        self.assertEqual([(c["caller"],c["callee"]) for c in p["calls"]],[(METHOD,VIA),(VIA,ROOT)])
        self.assertEqual(self.stub.call_args_list[1].args[-1]["signature"],"relay()")

    def test_rejections(self):
        for field,key,value in [("impact","originArtifactId",VIA),("impact","generationId","stale"),("impact","freshnessState","STALE"),
                                ("recommend_tests","artifactGenerationId","old"),
                                ("recommend_tests","graphGenerationId","old"),
                                ("recommend_tests","changeSet",[VIA]),("explain_related","generationId","old"),
                                ("explain_related","from",METHOD),("explain_related","to",ROOT),
                                ("explain_related","truncated",True),("get_artifact","truncated",True)]:
            with self.subTest(field=field,key=key):
                self.data=responses()
                self.data[field][key]=value
                self.assertFalse(self.ask().get("paths"))
        self.data=responses()
        self.data["get_artifact"]["generation"]["graphGenerationId"]="other"
        self.assertFalse(self.ask().get("paths"))

    def test_wrong_identity_or_witness(self):
        for change in [dict(producer="other"),dict(sourcePath="other.java"),dict(artifactId=METHOD),
                       dict(lineStart=6),dict(lineEnd=True),dict(confidence="INFERRED"),dict(id="absent")]:
            self.data=responses()
            self.data["explain_related"]["evidencePacket"][0].update(change)
            self.assertFalse(self.ask().get("paths"),change)
        for change in [dict(sourceId=METHOD),dict(targetId=ROOT),dict(linkType="calls"),dict(reversed=True),
                       dict(evidenceRefs=[]),dict(confidence="INFERRED"),dict(evidenceRefs=["ev","missing"])]:
            self.data=responses()
            self.data["explain_related"]["paths"][0]["hops"][0].update(change)
            self.assertFalse(self.ask().get("paths"),change)

    def test_name_and_reference_do_not_certify(self):
        for change in [dict(testId="test.junit.method:q.BookTest#check"),dict(testClass="Other"),
                       dict(method="missing"),dict(confidence="HEURISTIC"),dict(sourcePath="x.java"),
                       dict(coversArtifacts=[dict(artifactId=VIA)]),dict(tier="reference")]:
            self.data=responses()
            self.data["recommend_tests"]["directEvidenceTests"][0].update(change)
            self.assertFalse(self.ask().get("paths"),change)
        self.data=responses()
        self.pages[ROOT]=[]
        r=self.ask()
        self.assertEqual(r["status"],"no_verified_path")
        self.assertEqual(r["suggestions"][0]["id"],TEST)

    def test_publication_changed(self):
        def moved(*args):
            self.fx.save("next")
            return self.tool(*args)
        self.api.call_tool.side_effect=moved
        self.assertEqual(self.ask()["status"],"error")

    def test_invalid(self):
        for args in [None,{},dict(ASK,line=7),dict(ASK,scope="tests"),dict(ASK,signature="other()")]:
            self.assertEqual(self.service.call(args)["code"],"invalid_request")
        self.stub.assert_not_called()

    def test_limits_and_no_projection(self):
        self.pages[ROOT]=[call(METHOD,True)]*7
        self.pages[ROOT][0]["proof"]="a"*35000
        reply=self.ask()
        self.assertLessEqual(len(encode(reply).encode()),32768)
        self.assertTrue(reply.get("limits") or reply["status"]=="error")
        engine=Lookup(str(self.fx.root),self.api)
        s=Session(engine)
        self.addCleanup(s.selection.close)
        self.assertNotIn("find_change_tests",s.services)
        s=Session(engine,change_tests=True)
        self.addCleanup(s.selection.close)
        s.state="ready"
        self.stub.reset_mock()
        self.api.reset_mock()
        for extra in [dict(brief=False),dict(brief=True),dict(detailFor="f"*64)]:
            msg=dict(name="find_change_tests",arguments=dict(ASK,**extra))
            self.assertEqual(s.batch(msg)["code"],"invalid_request")
            reply=s.request(dict(jsonrpc="2.0",method="tools/call",id=3,params=msg))
            self.assertTrue(reply["result"]["isError"])
        self.stub.assert_not_called()
        self.api.call_tool.assert_not_called()

    def test_bounded_suggestions_and_whole_paths(self):
        self.data["recommend_tests"]["extendedTests"]=[
            dict(testId="other"+str(i),sourcePath="Test.java",tier="reference") for i in range(80)]
        r=self.ask()
        self.assertEqual(len(r["suggestions"]),32)
        self.assertIn("suggestions",r["limits"])
        self.assertEqual(len(r["paths"]),1)
        for item in r["suggestions"]:
            item["path"]="a"*2048
        clipped=ct.bounded(r)
        self.assertLessEqual(len(encode(clipped).encode()),32768)
        self.assertIn("response_bytes",clipped["limits"])
        self.assertEqual(clipped["paths"][0]["calls"],[dict(call(METHOD,True),callee=ROOT)])

    def test_intermediate_must_be_same_caller(self):
        self.pages={ROOT:[dict(call(VIA,False),path="Wrong.java")],VIA:[call(METHOD,True)]}
        reply=self.ask()
        self.assertEqual(reply["paths"],[])
        self.assertEqual(reply["limits"],["unresolved_intermediate"])
        self.assertEqual(reply["callers"][0]["caller"],VIA)

    def test_refuse_late_drift_and_stale_child(self):
        self.pages={ROOT:[call(VIA,False)],VIA:[call(METHOD,True)]}
        origin=self.page(self.service.callers,dict(intent="callers",name="save"))
        via=self.page(self.service.callers,dict(intent="callers",name="relay"))
        self.stub.side_effect=[origin,dict(via,generation="old")]
        self.assertEqual(self.ask()["status"],"error")
        self.stub.side_effect=[origin,via,dict(status="error",code="tree_changed")]
        reply=self.ask()
        self.assertEqual(reply["code"],"tree_changed")
        self.assertNotIn("paths",reply)

    def test_retained_document_provenance_needs_current_identity_and_incremental_commit(self):
        earlier = "generation-11111111-1111-4111-8111-111111111111"
        prior = "generation-22222222-2222-4222-8222-222222222222"
        path = self.fx.store/"index-publication.json"
        base = json.loads(path.read_bytes())
        manifest = self.fx.store/"index-manifest.json"
        for mode in ("ok","missing_prior","full","invalid","wrong_range","stale","failed","mixed","wrong_gen"):
            with self.subTest(mode=mode):
                info = dict(base,priorGenerationId=prior) if mode!="missing_prior" else base
                path.write_text(json.dumps(info))
                diagnostics = [dict(code="index.incremental_reindex",severity="INFO")] if mode!="full" else []
                if mode=="mixed":
                    diagnostics.append(dict(code="index.incremental_fallback",severity="INFO"))
                if mode=="failed":
                    diagnostics.append(dict(code="index.extractor_failed",severity="ERROR"))
                manifest.write_text(json.dumps(dict(generationId="other" if mode=="wrong_gen" else GEN,
                                                    diagnostics=diagnostics)))
                self.data=responses()
                record=self.data["get_artifact"]
                record["result"]["generationId"]=earlier if mode!="invalid" else "generation-old"
                if mode=="wrong_range":
                    record["result"]["location"]["startLine"]=4
                if mode=="stale":
                    record["generation"]["artifactGenerationId"]=earlier
                reply=self.ask()
                if mode=="ok":
                    self.assertEqual(reply["paths"][0]["test"]["id"],TEST)
                else:
                    self.assertFalse(reply.get("paths"))

    def grouped(self,**extra):
        return self.service.call(dict(ASK,groupedTests=True,**extra))

    def repeated(self,n=10):
        self.pages[ROOT] = [dict(call(METHOD,True),column=i+1,evidenceIndex=i) for i in range(n)]

    def test_grouped_attempts_and_complete_replay(self):
        self.repeated()
        flat = self.ask()
        self.assertEqual(len(flat["paths"]),3)
        self.assertEqual(flat,self.service.call(dict(ASK,groupedTests=False)))
        with patch.object(self.service,"prove",wraps=self.service.prove) as proof:
            first = self.grouped()
            self.assertEqual(first["distinctTests"],1)
            self.assertEqual(first["pathCount"],10)
            self.assertEqual(first["identityChecks"],1)
            second = self.service.call(dict(siteCursor=first["siteCursor"],groupedTests=True,
                                            owner=ASK["owner"],name=ASK["name"]))
            self.assertNotIn("siteCursor",second)
            self.assertEqual(proof.call_count,first["identityChecks"]+second["identityChecks"])
            self.assertEqual(proof.call_count,2)
        paths = [dict(p,test=g["test"]) for r in (first,second) for g in r["groups"] for p in g["paths"]]
        self.assertEqual(paths[:3],flat["paths"])
        self.assertEqual([p["calls"][0]["column"] for p in paths],list(range(1,11)))
        self.assertEqual([p["calls"][0]["evidenceIndex"] for p in paths],list(range(10)))
        self.assertEqual({r["coverage"] for r in (first,second)},{"open"})

    def test_grouped_positive_cache_only_and_per_site_span(self):
        self.repeated(6)
        for i in (0,1,3):
            self.pages[ROOT][i].update(startLine=4,line=4,endLine=4)
        r = self.grouped()
        self.assertEqual(r["identityChecks"],3)
        self.assertEqual(r["pathCount"],3)
        self.assertEqual([p["calls"][0]["column"] for p in r["groups"][0]["paths"]],[3,5,6])
        self.assertIn("identity_unconfirmed",r["limits"])
        self.data["explain_related"]["truncated"] = True
        self.assertEqual(self.grouped()["groups"],[])

    def test_grouped_distinct_before_repeats(self):
        self.repeated(3)
        other = METHOD.replace("check","another")
        self.pages[ROOT].append(call(other,True))
        recs = self.data["recommend_tests"]["directEvidenceTests"]
        recs.append(dict(recs[0],testId=TEST.replace("check","another"),method="another"))
        def prove(gen,row,site):
            return dict(id=row["testId"],method=site["caller"],path=PATH,start=5,end=9)
        with patch.object(self.service,"prove",side_effect=prove),patch.object(ct,"PAGE_PATHS",2):
            self.assertEqual(len(self.ask()["paths"]),3)
            r = self.grouped()
            self.assertEqual((r["distinctTests"],r["pathCount"],r["identityChecks"]),(2,4,2))
            self.assertEqual([g["test"]["method"] for g in r["groups"]],[METHOD,other])

    def test_grouped_byte_paging_and_stale_cursor(self):
        self.repeated(4)
        for i,s in enumerate(self.pages[ROOT]):
            s["proof"] = str(i)+"雪"*4000
        args = dict(groupedTests=True,**ASK)
        rows = []
        first = self.grouped()
        cursor = first["siteCursor"]
        for i in range(4):
            result = self.service.call(dict(reversed(list(args.items()))))
            self.assertLessEqual(len(encode(result).encode()),ct.CAP)
            rows.extend(p["calls"][0]["column"] for g in result["groups"] for p in g["paths"])
            if "siteCursor" not in result:
                break
            args["siteCursor"] = result["siteCursor"]
        self.assertEqual(rows,[1,2,3,4])
        for changes in (dict(siteCursor="0"*64),dict(siteCursor=cursor,owner="other")):
            refused = self.service.call({**ASK,"groupedTests":True,**changes})
            self.assertEqual(refused["status"],"error")
            self.assertNotIn("groups",refused)
        self.api.native_callers=True
        self.assertEqual(self.grouped(siteCursor=cursor)["status"],"error")
        self.api.native_callers=False
        self.pages[ROOT][0]["proof"] = "x"*40000
        self.assertEqual(self.grouped(siteCursor=cursor)["status"],"error")
        self.assertEqual(self.grouped()["code"],"response_limit")

    def test_grouped_closing_drift_and_schema(self):
        for values in (dict(groupedTests=1),dict(siteCursor="x"),dict(groupedTests=True,siteCursor=None)):
            self.assertEqual(self.service.call(dict(ASK,**values))["code"],"invalid_request")
        self.stub.assert_not_called()
        self.assertEqual(ct.TOOL["inputSchema"]["properties"]["groupedTests"]["type"],"boolean")
        origin=self.page(self.service.callers,dict(intent="callers",name="save"))
        self.stub.side_effect=[origin,dict(status="error",code="tree_changed")]
        self.assertEqual(self.grouped(),dict(status="error",code="tree_changed"))
