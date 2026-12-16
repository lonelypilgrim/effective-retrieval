"""Do not split ambiguous call sites by position alone."""
import hashlib
import unittest

import test_callers as f
from lookup import Session
from lookup_service import Lookup

LINE='        String s = "🌍 reset()";\tleft.reset(); right.reset(); // x.reset()'


class Columns(unittest.TestCase):
    def setUp(self):
        self.fx = f.CallerTest()
        self.fx.setUp()
        self.addCleanup(self.fx.doCleanups)
        self.fx.backend.native_callers=False
        self.session=Session(Lookup(str(self.fx.root),self.fx.backend))
        self.addCleanup(self.session.selection.close)

    def install(self,line=LINE,snippets=("right.reset()","left.reset()")):
        fx=self.fx
        fx.source.write_text(f.TEXT.replace("        reset();\n        reset();",
                                           line+"\n        // next").replace(
                                               "void run()","void run(Desk left, Desk right)"))
        entry=fx.cache["entries"][f.PATH]
        entry["contentHash"]="sha256:"+hashlib.sha256(fx.source.read_bytes()).hexdigest()
        edge=f.edge(lines=[9]*len(snippets))
        edge["fields"].update(targetPrecision="exact-member",resolutionStrategy="exact-member")
        for item,s in zip(edge["evidence"],snippets):
            item["snippet"]=s
        fx.graph["links"]=[edge]
        fx.save()
        return edge

    def ask(self,**args):
        return self.session.dispatch("find_callers",dict(name="reset",intent="callers") | args)

    def test_method_columns_not_receiver_columns_and_original_indices(self):
        edge=self.install()
        self.assertEqual(self.fx.ask()["status"],"no_verified_sites")
        page=self.ask()
        expected=[(LINE.index("left.reset")+6,1),(LINE.index("right.reset")+7,0)]
        self.assertEqual(page["decision"],"cite_call")
        self.assertEqual(page["verifiedCount"],2)
        self.assertEqual([(s["column"],s["evidenceIndex"]) for s in page["sites"]],expected)
        self.assertEqual([(s["proof"],s["line"]) for s in page["sites"]],[(edge["id"],9)]*2)
        self.assertFalse(page["unresolved"])
        first=self.ask(limit=1)
        last=self.ask(limit=1,cursor=first["cursor"])
        self.assertEqual(first["sites"]+last["sites"],page["sites"])
        self.assertFalse(last["truncated"])
        self.assertEqual(self.ask(scope="tests")["decision"],"abstain")
        self.fx.source.write_text(f.TEXT)
        self.assertEqual(self.ask()["code"],"source_changed")

    def test_refuse_ambiguous_or_partial_proof(self):
        for line,snips in [
            (LINE,("left.reset()",)),(LINE,("right.reset()",)*2),(LINE,("left.reset()","other.reset()")),
            (LINE,("left.reset()",None)),(LINE,("left.reset()",42)),(LINE,("left.reset()","reset()")),
            ("left.reset(); left.reset();",("left.reset()",)*2),
            ("obj.left.reset(); right.reset();",("left.reset()","right.reset()")),
            ("obj . left.reset(); right.reset();",("left.reset()","right.reset()")),
            ("aleft.reset(); right.reset();",("left.reset()","right.reset()")),
            ("left.reset(); right.reset(); reset();",("left.reset()","right.reset()")),
            ("left.reset(0); right.reset();",("left.reset()","right.reset()")),
            ("left.reset(); right.reset(); a.reset();",("left.reset()","right.reset()")),
        ]:
            with self.subTest(line=line,snips=snips):
                edge=self.install(line,snips)
                for i,part in enumerate(edge["evidence"]):
                    part["contentHash"]="sha256:"+hashlib.sha256(
                        ("left.reset()" if i==0 else "right.reset()").encode()).hexdigest()
                self.fx.save()
                self.assertEqual(self.ask()["sites"],[])

    def test_escaped_text_block_delimiter_never_exposes_literal_sites(self):
        edge=self.install()
        text=self.fx.source.read_text().replace(LINE,
            '        String p = """\n' + '        \\"""\n' +
            'left.reset(); right.reset(); """; left.reset(); right.reset(); String q = """\n' +
            '        words\n        """;')
        self.fx.source.write_text(text)
        self.fx.cache["entries"][f.PATH]["contentHash"]="sha256:"+hashlib.sha256(text.encode()).hexdigest()
        self.fx.graph["artifacts"][1]["evidence"][0]["lineEnd"]=15
        for row in edge["evidence"]:
            row.update(lineStart=11,lineEnd=11)
        self.fx.save()
        self.assertEqual(self.ask()["decision"],"abstain")
        self.assertEqual(self.ask()["sites"],[])
        text=text.replace("left.reset(); right.reset();","getDesk().reset();")
        self.fx.source.write_text(text)
        self.fx.cache["entries"][f.PATH]["contentHash"]="sha256:"+hashlib.sha256(text.encode()).hexdigest()
        edge.update(confidence="HEURISTIC",evidence=edge["evidence"][:1])
        edge["evidence"][0].update(confidence="HEURISTIC",snippet="getDesk().reset()")
        edge["fields"].update(targetPrecision="method-chain-receiver",resolutionStrategy="method-chain-receiver")
        self.fx.save("chain")
        self.assertNotIn("path",self.ask()["unresolved"][0])

    def test_whole_group_fails_on_one_bad_row(self):
        for change in [dict(producer="other"),dict(confidence="HEURISTIC"),dict(sourcePath="wrong.java"),
                       dict(lineEnd=10),dict(precision="FILE_LEVEL")]:
            edge=self.install()
            edge["evidence"][0].update(change)
            self.fx.save()
            self.assertFalse(self.ask()["sites"])
        edge=self.install()
        edge["fields"]["resolutionStrategy"]="method-chain-receiver"
        self.fx.save()
        self.assertFalse(self.ask()["sites"])

    def chain(self):
        chain=f.edge(lines=(10,))
        chain.update(confidence="HEURISTIC")
        chain["fields"].update(targetPrecision="method-chain-receiver",resolutionStrategy="method-chain-receiver")
        chain["evidence"][0]["confidence"]="HEURISTIC"
        self.fx.graph["links"].append(chain)
        self.fx.source.write_text(self.fx.source.read_text().replace("// next","getDesk().reset();"))
        self.fx.cache["entries"][f.PATH]["contentHash"]="sha256:"+hashlib.sha256(self.fx.source.read_bytes()).hexdigest()
        self.fx.save()
        return chain

    def test_brief_detail_and_uncitable_tail(self):
        edge=self.install()
        edge["id"]="e"*260
        self.chain()
        small=self.ask(limit=2,brief=True)
        self.assertEqual(len(small["sites"]),1)
        self.assertEqual(small["omittedOnPage"],1)
        full=self.ask(limit=2,detailFor=small["detailFor"])
        self.assertEqual(full["sites"][0]["column"],small["sites"][0]["column"])
        self.assertEqual([r["evidenceIndex"] for r in full["sites"]],[1,0])
        self.assertEqual([r["proof"] for r in full["sites"]],[edge["id"]]*2)
        for brief in (False,True):
            tail=self.ask(limit=2,cursor=full["cursor"],brief=brief)
            self.assertEqual(tail["decision"],"abstain")
            self.assertEqual(tail["verifiedCount"],2)
            self.assertEqual(tail["sites"],[])
            lead,=tail["unresolved"]
            self.assertEqual((lead["path"],lead["line"],lead["confidence"],lead["reason"]),
                             (f.PATH,10,"HEURISTIC","method_chain_receiver"))

    def test_unconfirmed_chain_is_not_located(self):
        for change in [dict(candidateCount=2),dict(targetResolution="may"),dict(invocationForm="methodRef")]:
            self.install()
            chain=self.chain()
            chain["fields"].update(change)
            self.fx.save()
            self.assertNotIn("path",self.ask()["unresolved"][0])
        self.install()
        self.chain()
        self.fx.graph["links"].pop(0)
        self.fx.save()
        self.fx.source.write_text(f.TEXT)
        self.assertEqual(self.ask()["code"],"source_changed")

    def test_invalid_request_repair(self):
        for args in [dict(intent="test"),dict(intent="declaration",scope="tests"),dict(callers="tests")]:
            page=self.ask(**args)
            self.assertEqual(page["code"],"invalid_request")
            for key in ("intent","declaration","callers","scope"):
                self.assertIn(key,page["next"])

    def test_ranking_never_assigns_another_columns_cue(self):
        self.install()
        first=self.ask(limit=1,rankFor="right")
        last=self.ask(limit=1,cursor=first["cursor"],rankFor="right")
        for page in (first,last,self.ask(rankFor="left")):
            self.assertEqual(page["relevance"],dict(scope="page",status="unavailable"))
        self.assertEqual(first["sites"]+last["sites"],self.ask()["sites"])
