import contextlib
import io
import json
import sys
import time
import unittest
from unittest.mock import patch

import doctor
import lookup
from lookup_service import Lookup, encode
import test_callers as f


class Catalog(unittest.TestCase):
    def setUp(self):
        fx = self.fx = f.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        fx.backend.native_callers = False
        self.engine = Lookup(str(fx.root),fx.backend)

    def test_presentation_independent(self):
        for minimal in (False,True):
            for compact in (False,True):
                def create(**kw):
                    s = lookup.Session(self.engine,minimal=minimal,caller_answers=compact,**kw)
                    self.addCleanup(s.selection.close)
                    return s
                base = create()
                names = [t["name"] for t in base.tools]
                self.assertEqual(names[:2],["er_lookup","find_callers"])
                old = encode(base.tools)
                for first in (False,True):
                    for wording in (False,True):
                        s = create(callers_first=first,caller_description=wording,task_guide=True)
                        self.assertEqual([t["name"] for t in s.tools],names[1:2]+names[:1]+names[2:] if first else names)
                        for tool in s.tools:
                            prior = base.tools[names.index(tool["name"])]
                            self.assertEqual(tool["inputSchema"],prior["inputSchema"])
                            self.assertEqual(tool!=prior,wording and tool["name"]=="find_callers")
                        args = dict(name="reset")
                        self.assertEqual(s.dispatch("find_callers",args),base.dispatch("find_callers",args))
                self.assertEqual(encode(base.tools),old)

    def test_startup_conflicts(self):
        with contextlib.redirect_stderr(io.StringIO()):
            for option in ("--caller-description","--callers-first"):
                for flags in (["--batch"],["--mcp",option],["--mcp","--task-guide","--agent-guide"],
                              ["--mcp","--minimal-tools","--agent-guide"],["--callers","reset"]):
                    with self.assertRaises(SystemExit):
                        lookup.main(["--jar","unused",option]+flags)

    def test_evidence_and_identity(self):
        args = dict(name="reset",owner="Desk")
        page = self.fx.ask(intent="callers",limit=1)
        page["tree"] = dict(status="current")
        self.assertTrue(doctor.proved(page,args,"g"))
        for change in (dict(status="ambiguous"),dict(decision="abstain"),dict(tree=dict(status="changed")),
                       dict(generation="wrong"),dict(target=dict(id="java.method:wrong.Other#reset()")),
                       dict(verifiedCount=0),dict(sites=[])):
            self.assertFalse(doctor.proved(page|change,args,"g"))
        site = page["sites"][0]
        for edit in (dict(snippetClipped=True),dict(path="../A.java"),dict(line=True),dict(line=0),
                     dict(caller="unknown"),dict(snippet=""),dict(proof="")):
            self.assertFalse(doctor.proved(dict(page,sites=[site|edit]),args,"g"))
        del site["proof"]
        site["proofLine"]=9
        self.assertTrue(doctor.proved(page,args,"g"))
        site["snippetClipped"]=True
        self.assertFalse(doctor.proved(page,args,"g"))

    def test_fixed_error_output(self):
        for bad in (["--bad","secret"],["--root","secret"],["--help","secret"]):
            out,err = io.StringIO(),io.StringIO()
            with contextlib.redirect_stdout(out),contextlib.redirect_stderr(err):
                self.assertEqual(doctor.main(bad),2)
            self.assertFalse(err.getvalue())
            self.assertNotIn("secret",out.getvalue())
            self.assertEqual(json.loads(out.getvalue())["status"],"error")

    def test_untrusted_catalog_and_protocol(self):
        catalog = [lookup.TOOL,lookup.CALLERS_TOOL]
        for rows in (catalog+[dict(name="secret")],catalog*2,[{}]):
            out = {}
            with self.assertRaises(ValueError):
                doctor.catalog(dict(tools=rows),out)
            self.assertNotIn("secret",encode(out))
        for raw in (b'{"a":0,"a":1}', b'{"n":NaN}', b'{"n":1e999}', b'[]', b'\xff'):
            with self.assertRaises(ValueError):
                doctor.parse(raw)
        for bad in (dict(id=True),dict(jsonrpc="1.0"),dict(error={"message":"secret"}),dict(id=3)):
            with self.assertRaises(ValueError):
                doctor.rpc_result(dict(jsonrpc="2.0",id=1,result={})|bad,1)


    def test_catalog_mismatch_and_missing_tool(self):
        from unittest.mock import MagicMock
        health = dict(status="selected",root="fixed",generation="g",links="stored",limits=[],
                      freshness="FRESH",java={"status":"current"})
        page = self.fx.ask(intent="callers",limit=1)
        page["tree"] = dict(status="current")
        base = lookup.Session(self.engine)
        self.addCleanup(base.selection.close)
        for tools,flags,ready in ((base.tools,[],True),(base.tools,["--minimal-tools"],False),
                                  (base.tools,["--caller-answers"],False),([lookup.TOOL],[],False)):
            h,m = MagicMock(),MagicMock()
            h.__enter__.return_value.read.return_value = health
            m.__enter__.return_value.frames = 125
            rpc = m.__enter__.return_value.call
            rpc.side_effect = [dict(protocolVersion=doctor.VERSION,capabilities=dict(tools={})),
                               dict(tools=tools),dict(isError=False,content=[dict(type="text",text=encode(page))])]
            result = {}
            with patch.object(doctor,"Child",side_effect=[h,m]):
                self.assertEqual(doctor.observe([],flags,{"name":"reset"},"fixed",result,0),ready)
            self.assertNotIn("fixed",encode(result))
            self.assertNotIn("reset",encode(result))
            if len(tools)==1:
                self.assertEqual(result["query"],"not_visible")
                self.assertEqual(rpc.call_count,2)

    def test_malformed_identity_and_proof(self):
        page = self.fx.ask(intent="callers",limit=1)
        page["tree"] = dict(status="current")
        for key in ("java.method:bad owner#reset()","java.method:foo#reset()junk()"):
            self.assertFalse(doctor.proved(dict(page,target={"id":key}),dict(name="reset"),"g"))
        for edit in (dict(proofLine=1,proof="wrong"),dict(path="a/\u202e.java"),dict(snippet="   ")):
            self.assertFalse(doctor.proved(dict(page,sites=[page["sites"][0]|edit]),dict(name="reset"),"g"))

    @unittest.skipUnless(sys.platform=="linux","Linux only")
    def test_empty_root_never_launches(self):
        out = io.StringIO()
        with patch.object(doctor,"Child",side_effect=AssertionError),contextlib.redirect_stdout(out):
            code = doctor.main(["--root","","--jar",__file__,"--name","reset"])
        self.assertEqual(code,2)
        self.assertEqual(json.loads(out.getvalue())["stage"],"input")

    def test_compact_profile_must_receive_compact_answer(self):
        page = self.fx.ask(intent="callers")
        page["tree"] = dict(status="current")
        args = dict(name="reset")
        self.assertTrue(doctor.proved(page,args,"g"))
        self.assertFalse(doctor.proved(page,args,"g",True))
        single = dict(page,lineOnly=True,sites=page["sites"][:1])
        self.assertTrue(doctor.proved(single,args,"g",True))
        for change in (dict(decision=None),dict(lineOnly=False),dict(sites=page["sites"]),
                       dict(sites=[dict(page["sites"][0],snippet="call\nmore")])):
            self.assertFalse(doctor.proved(single|change,args,"g",True))


@unittest.skipUnless(sys.platform=="linux","Linux process group contract")
class Pipes(unittest.TestCase):
    def test_timeout_frame_and_cleanup(self):
        for code in ("import time; time.sleep(15)","print('x'*262144)","print('bad')","pass"):
            start = time.monotonic()
            with self.assertRaises((ValueError,TimeoutError)):
                with doctor.Child([sys.executable,"-c",code],start+0.4) as child:
                    child.read()
            self.assertLess(time.monotonic()-start,3)
            self.assertIsNotNone(child.proc.poll())

    def test_noisy_child_and_extra_output(self):
        code = "import sys; sys.stderr.write('secret'*50000); print('{}'); print('{}')"
        with self.assertRaises(ValueError):
            with doctor.Child([sys.executable,"-c",code],time.monotonic()+3) as child:
                child.read()
        with self.assertRaises(ValueError):
            with doctor.Child([sys.executable,"-c","import time; time.sleep(15)"],time.monotonic()+3) as child:
                child.send(dict(name="a"*4096))
