"""Explicit decisions must never turn a candidate or a lead into a citation."""
import hashlib
import unittest
from unittest.mock import patch

import brief
import caller_evidence
import callers
import decisions
from lookup import Session
from lookup_service import Lookup
import test_callers as f
from recovery import recover
from usages import Usages


class DecisionsTest(unittest.TestCase):
    def setUp(self):
        self.fx = f.CallerTest()
        self.fx.setUp()
        self.addCleanup(self.fx.doCleanups)
        self.ask = self.fx.ask

    def overload(self):
        other = "java.method:demo.Desk#reset(String)"
        fx = self.fx
        fx.source.write_text(f.TEXT.replace("void reset() {", "void reset(String s) {} void reset() {"))
        entry = fx.cache["entries"][f.PATH]
        entry["contentHash"] = "sha256:"+hashlib.sha256(fx.source.read_bytes()).hexdigest()
        entry["artifactIds"].append(other)
        fx.graph["artifacts"].append(f.artifact(other,3,5))
        fx.graph["artifacts"][0] = f.artifact(f.TARGET,5,7)
        fx.save()
        self.rows = [f.ref(other,3,5), dict(f.ref(start=5),rank=2)]

        def resolve(tool, args):
            self.assertEqual(tool,"resolve_symbol")
            if "#" in args["name"]:
                match, = [row for row in self.rows if row["qualifiedName"] == args["name"]]
                return f.page(unique=match),0,""
            if not self.rows:
                return f.page(noExactMatch=True),0,""
            if len(self.rows)==1:
                return f.page(unique=self.rows[0]),0,""
            if args["callerPage"]=="first":
                return f.page(candidates=self.rows[:1],omittedCount=1,truncated=True,nextCallerPage="last"),0,""
            self.assertEqual(args["callerPage"],"last")
            return f.page(candidates=self.rows[1:],omittedCount=0,truncated=False),0,""

        fx.backend.call_tool.side_effect = resolve

    def test_annotated_declaration_without_calls_and_no_default_change(self):
        with patch.object(caller_evidence.Evidence,"sites",side_effect=AssertionError("walk")):
            page = self.ask(intent="declaration")
        self.assertEqual((page["status"],page["decision"],page["target"]["line"]),
                         ("declaration","cite_declaration",5))
        self.assertNotIn("sites",page)
        self.assertNotIn("verifiedCount",page)
        self.assertEqual(page["coverage"],"open")
        self.assertEqual(page["generation"],"g")
        legacy = self.ask()
        self.assertNotIn("decision",legacy)
        self.assertNotIn("intent",legacy)
        self.assertEqual(legacy["verifiedCount"],2)

    def test_late_overload_pagination_and_choice(self):
        self.overload()
        args = dict(intent="callers",limit=1,path=f.PATH,line=5)
        first = self.ask(**args)
        second = self.ask(**args,cursor=first["cursor"])
        for page in (first,second):
            self.assertEqual((page["status"],page["decision"]),("ambiguous","clarify"))
            self.assertNotIn("target",page)
            self.assertNotIn("sites",page)
        self.assertIn("selection",first["next"])
        self.assertIn("cursor",first["next"])
        for table in (True,False):
            view = brief.render(first,"0"*64,1200,table=table)
            self.assertIn("selection",view["next"])
            self.assertIn("cursor",view["next"])
            self.assertIn("detailFor",view["next"])
        a,b = first["choices"]+second["choices"]
        self.assertNotEqual(a["selection"],b["selection"])
        self.assertEqual([a["signature"],b["signature"]],["reset(String)","reset()"])
        self.assertEqual(self.ask(**args,selection=a["selection"])["decision"],"abstain")
        page = self.ask(**args,selection=b["selection"])
        self.assertEqual(page["decision"],"cite_call")
        self.assertEqual(page["sites"][0]["line"],9)
        following = self.ask(**args,selection=b["selection"],cursor=page["cursor"])
        self.assertEqual([row["line"] for row in following["sites"]],[10])
        self.assertFalse(following["truncated"])
        self.assertEqual(following["decision"],"cite_call")
        self.assertEqual(self.ask(**args,selection=b["selection"],cursor=first["cursor"])["code"],
                         "invalid_cursor")
        self.assertEqual(self.ask(intent="declaration",signature="reset()")["target"]["id"],f.TARGET)

    def test_selection_is_not_an_ordinal(self):
        self.overload()
        token = self.ask(intent="declaration")["choices"][0]["selection"]
        self.assertRegex(token,"^[a-f0-9]{64}$")
        request = dict(intent="declaration",selection=token)
        for change in [dict(intent="callers"),dict(owner="Desk"),dict(limit=1),dict(selection="0"*64)]:
            self.assertEqual(self.ask(**(request|change))["code"],"invalid_selection")
        self.fx.save("different")
        self.assertEqual(self.ask(**request)["code"],"invalid_selection")
        token = self.ask(intent="declaration")["choices"][0]["selection"]
        for _ in range(2):
            self.rows.pop()
            self.assertEqual(self.ask(intent="declaration",selection=token)["code"],"invalid_selection")

    def test_arguments_are_opt_in_and_local_to_callers(self):
        for args in [dict(intent="any"),dict(selection="1"*64),dict(intent="declaration",scope="all"),
                     dict(intent="callers",selection="A"*64),dict(intent="callers",selection=None)]:
            self.assertEqual(self.ask(**args)["code"],"invalid_request")
        self.assertEqual(Usages(str(self.fx.root),self.fx.backend).call(
            dict(name="reset",intent="callers"))["code"],"invalid_request")
        self.fx.backend.bind.assert_not_called()

    def test_selection_bound_to_root_reader_and_complete_inventory(self):
        options = [dict(id="a",line=1),dict(id="b",line=2)]
        args = dict(name="reset",intent="callers")
        receipt = dict(targetGenerationId="g")
        token = decisions.choose(options,args,"/one",receipt,False)[0]["selection"]
        for rows,root,pub,native in [
                (options,"/two",receipt,False),(options,"/one",receipt,True),
                (options,"/one",dict(targetGenerationId="h"),False),
                ([options[0],dict(id="c",line=2)],"/one",receipt,False)]:
            with self.assertRaisesRegex(caller_evidence.Unavailable,"invalid_selection"):
                decisions.choose(rows,dict(args,selection=token),root,pub,native)

    def test_abstain_and_refuse(self):
        for args, reason in [(dict(owner="Wrong"),"no_target"),(dict(scope="tests"),"no_verified_sites")]:
            page = self.ask(intent="callers",**args)
            self.assertEqual((page["decision"],page["status"]),("abstain",reason))
            self.assertEqual(page["diagnostics"],["lookup.scope_mismatch"])
            self.assertEqual(recover("find_callers",args,page)["next"],page["next"])
        self.fx.backend.call_tool.return_value = f.page(diagnostics=[dict(code="resolve.candidate_scan_truncated")],
                                                       unique=f.ref()),0,""
        page = self.ask(intent="declaration")
        self.assertEqual(page["status"],"error")
        self.assertNotIn("decision",page)
        self.fx.backend.call_tool.return_value = f.page(unique=f.ref()),0,""
        self.fx.source.write_text("class X {}")
        self.assertEqual(self.ask(intent="declaration")["code"],"source_changed")

    def test_unresolved_only_tail_cannot_cite(self):
        self.fx.graph["links"].extend([dict(f.edge(),confidence="HEURISTIC")]*3)
        self.fx.save()
        args = dict(intent="callers",limit=2,maxBytes=2048)
        first = self.ask(**args)
        self.assertEqual(first["decision"],"cite_call")
        self.assertLessEqual(len(callers.encode(first).encode()),2048)
        tail = self.ask(**args,cursor=first["cursor"])
        self.assertEqual(tail["sites"],[])
        self.assertEqual(tail["decision"],"abstain")
        self.assertIn("cursor",tail["next"])
        self.assertEqual(tail["unresolved"][0]["reason"],"unsupported_proof")
        last = self.ask(**args,cursor=tail["cursor"])
        self.assertEqual(last["decision"],"abstain")
        self.assertFalse(last["truncated"])
        self.fx.graph["links"][0]["id"] = " "
        self.fx.save()
        self.assertEqual(self.ask(**args)["status"],"error")

    def test_mixed_then_unresolved_in_brief_and_detail(self):
        self.fx.graph["links"].extend([dict(f.edge(),confidence="HEURISTIC")]*2)
        self.fx.save()
        session = Session(Lookup(str(self.fx.root),self.fx.backend))
        self.addCleanup(session.selection.close)
        args = dict(name="reset",intent="callers",limit=3)
        first = session.dispatch("find_callers",args)
        self.assertEqual(first["decision"],"cite_call")
        self.assertEqual(len(first["sites"]),2)
        self.assertEqual(len(first["unresolved"]),1)
        args["cursor"] = first["cursor"]
        little = session.dispatch("find_callers",dict(args,brief=True))
        detail = session.dispatch("find_callers",dict(args,detailFor=little["detailFor"]))
        for p in (little,detail):
            self.assertEqual((p["status"],p["decision"]),("verified","abstain"))
            self.assertEqual(p["sites"],[])
            self.assertEqual(p["unresolved"][0]["reason"],"unsupported_proof")
        dropped = dict(args)
        del dropped["intent"]
        self.assertEqual(session.dispatch("find_callers",dropped)["code"],"invalid_cursor")

    def test_brief_choices_and_ordinary_byte_limit(self):
        self.overload()
        full = self.ask(intent="declaration",maxBytes=2048)
        small = brief.render(full,"a"*64,1200)
        self.assertEqual(small["decision"],"clarify")
        self.assertEqual(small["omittedOnPage"],0)
        for row,detail in zip(small["choices"],full["choices"],strict=True):
            for field in ("owner","signature","path","line","selection"):
                self.assertEqual(row[field],detail[field])
        self.assertLessEqual(len(callers.encode(small).encode()),1200)
        self.assertLessEqual(len(callers.encode(full).encode()),2048)
