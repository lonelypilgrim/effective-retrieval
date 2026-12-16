"""Contracts for the opt-in discovery profile."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock

import guidance
import lookup


class Minimal(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.backend = Mock()
        self.engine = lookup.Lookup(str(self.root), self.backend)

    def session(self, **options):
        s = lookup.Session(self.engine, **options)
        self.addCleanup(s.selection.close)
        return s

    def rpc(self, s, method, **params):
        return s.request(dict(jsonrpc="2.0",id=1,method=method,params=params))

    def start(self, s):
        info = self.rpc(s,"initialize",protocolVersion="2024-11-05")["result"]
        s.request(dict(jsonrpc="2.0",method="notifications/initialized"))
        return info

    def test_catalog_is_closed_and_independent(self):
        s = self.session(minimal=True)
        self.assertNotIn("instructions",self.start(s))
        listing = self.rpc(s,"tools/list")["result"]["tools"]
        self.assertEqual([r["name"] for r in listing],["er_lookup","find_callers"])
        for row,fields in zip(listing,[["query","mode"],["name","owner","scope","callerFocus"]],strict=True):
            schema=row["inputSchema"]
            self.assertEqual(set(schema["properties"]),set(fields))
            self.assertEqual(schema["required"],fields[:1])
            self.assertFalse(schema["additionalProperties"])
        self.assertEqual(listing[1]["inputSchema"]["properties"]["scope"]["enum"],["all","tests","production"])
        self.assertEqual(listing[0]["inputSchema"]["properties"]["mode"]["enum"],list(lookup.MODES))
        self.assertIn("error",self.rpc(s,"initialize",protocolVersion="2024-11-05"))
        self.assertEqual(set(s.services),{"er_lookup","find_callers"})
        self.assertIn("cursor",self.session().tools[1]["inputSchema"]["properties"])

    def test_no_dispatch_on_unknown_or_invalid(self):
        s = self.session(minimal=True)
        self.start(s)
        s._dispatch=Mock()
        for tool in ("er_project","find_usages","trace_service_candidates","find_change_tests"):
            self.assertEqual(self.rpc(s,"tools/call",name=tool)["error"]["code"],-32602)
            self.assertEqual(s.batch(dict(name=tool))["code"],"invalid_request")
        for name,args in [
            ("er_lookup",{}),("er_lookup",{"query":" "}),("er_lookup",{"query":"é"*1025}),
            ("er_lookup",{"query":"ok","mode":"unsafe"}),("er_lookup",{"query":"ok","brief":True}),
            ("find_callers",{"name":"go","cursor":"x"}),("find_callers",{"name":"a"*2049}),
            ("find_callers",{"name":" "}),("find_callers",{"name":"go","scope":"both"}),
            ("find_callers",{"name":"go","owner":None}),("find_callers",None)]:
            call=dict(name=name,arguments=args)
            self.assertEqual(s.batch(call)["code"],"invalid_request")
            result=self.rpc(s,"tools/call",**call)["result"]
            self.assertTrue(result["isError"])
            self.assertEqual(json.loads(result["content"][0]["text"])["code"],"invalid_request")
        s._dispatch.assert_not_called()

    def test_boundaries_preserve_the_request(self):
        s=self.session(minimal=True)
        s._dispatch=Mock(return_value=dict(status="resolved",rows=[dict(line=1)]))
        for name,args in [("er_lookup",dict(query="é"*1024)),("find_callers",dict(name="a"*2048))]:
            s._dispatch.reset_mock()
            self.assertEqual(s.dispatch(name,args)["rows"],[dict(line=1)])
            self.assertEqual(s._dispatch.call_count,1)
            self.assertEqual(s._dispatch.call_args.args[:2],(name,args))

    def test_denied_recovery_and_cursor_preserve_evidence(self):
        s=self.session(minimal=True)
        self.start(s)
        for name,args,page in [
            ("er_lookup",dict(query="T"),dict(status="error",code="index_unavailable")),
            ("find_callers",dict(name="x"),dict(status="no_target",verifiedCount=0)),
            ("er_lookup",dict(query="*.java",mode="file"),dict(status="no_candidates",mode="file",fileMatch="glob")),
            ("find_callers",dict(name="g"),dict(status="ambiguous",choices=[dict(line=4)])),
            ("er_lookup",dict(query="Q"),dict(status="error",code="tree_changed",diagnostics=["tree_changed"])),
            ("find_callers",dict(name="go"),dict(status="verified",cursor="token",truncated=True,sites=[dict(proof="p")]))]:
            s._dispatch=Mock(return_value=dict(page,next="Use hidden action."))
            request=dict(name=name,arguments=args)
            batch=s.batch(request)
            answer=self.rpc(s,"tools/call",**request)["result"]
            self.assertEqual(json.loads(answer["content"][0]["text"]),batch)
            self.assertEqual({k:batch[k] for k in page},page)
            self.assertNotIn("retry",batch.get("recovery",{}))
            if page["status"] in ("no_target","no_candidates","error"):
                expected = {"index_unavailable":"unavailable","tree_changed":"stale_index"}
                self.assertEqual(batch["recovery"],{"cause":expected.get(page.get("code"),"no_match")})
            self.assertIn("Restart",batch["next"])
            self.assertLessEqual(len(batch["next"].encode()),64)
            self.assertEqual(s._dispatch.call_count,2)

    def test_headroom_never_slices_a_field(self):
        for name,budget in (("er_lookup",4096),("find_callers",8192)):
            page=dict(status="ambiguous",generation="é",truncated=True,choices=[])
            for slack in (0,25,80):
                page["generation"]="é"
                page["generation"]+="x"*(budget-slack-len(lookup.encode(page).encode()))
                out=guidance.minimal_page(name,page)
                self.assertEqual(out["generation"],page["generation"])
                self.assertEqual(out["truncated"],True)
                self.assertLessEqual(len(lookup.encode(out).encode()),budget)
                self.assertEqual("next" in out,slack>0)
                if slack==25:
                    self.assertEqual(out["next"],"Restart full.")

    def test_guidance_is_independent(self):
        for minimal in (False,True):
            info=self.start(self.session(minimal=minimal,task_guide=True))
            self.assertEqual(info["instructions"],guidance.TASK_GUIDE)
            self.assertIn('find_callers {"name":"save","owner":"Invoice"}',info["instructions"])
            self.assertIn('er_lookup {"query":"Invoice"}',info["instructions"])
        self.assertEqual(self.start(self.session(guide=True))["instructions"],lookup.GUIDE)

    def test_startup_conflicts_before_serving(self):
        for flags in ("--minimal-tools T","--batch --task-guide","--mcp --task-guide --agent-guide",
                      "--mcp --minimal-tools --agent-guide","--batch --minimal-tools --change-tests",
                      "--mcp --minimal-tools --service-flows"):
            p=subprocess.run([sys.executable,"-B",lookup.__file__,"--jar","unused","--root",str(self.root),
                              *flags.split()],input=b"",capture_output=True,timeout=10)
            self.assertEqual((p.returncode,p.stdout),(2,b""))
            self.assertIn(b"error:",p.stderr)
