"""Policy, inventory and worker boundaries without model installations."""
import contextlib
from dataclasses import replace
import io
import json
import sys
import unittest
from unittest.mock import Mock, patch

import embedding_index as idx
import embedding_runtime as rt
import embedding_worker as worker
import lookup
import semantic
import test_embedding_index as fixtures


class Sizes(unittest.TestCase):
    def test_cap(self):
        for n in (8192,32768):
            self.assertEqual(worker.effective_limit(n),8192)
        for n in (True,8192.,4096,None):
            self.assertRaises(ValueError,worker.effective_limit,n)

    def test_measure_dispatch_only(self):
        stream = Mock(buffer=io.BytesIO(b'{"measure":"exact","index":7}\n{"done":true}\n'))
        encode,measure = Mock(),Mock(return_value=[12000])
        with patch.object(worker,"qwen",return_value=(encode,measure,8192)), \
                patch.object(sys,"stdin",stream),patch.object(sys,"argv",["worker","qwen"]), \
                contextlib.redirect_stdout(io.StringIO()) as out:
            worker.main()
        encode.assert_not_called()
        measure.assert_called_once_with(["exact"],"")
        self.assertEqual([json.loads(line) for line in out.getvalue().splitlines()],
                         [dict(index=7,tokens=12000,limit=8192),dict(done=True)])

    def test_count_contract(self):
        good = dict(index=0,tokens=8192,limit=8192)
        for bad in (None,{},dict(index=False),dict(tokens=0),dict(tokens=1048577),dict(tokens=True),
                    dict(limit=8191),dict(limit=8192.),dict(index=1),dict(vector=[])):
            reply = {**good,**bad} if bad else bad
            with self.subTest(reply=reply),self.assertRaises(ValueError):
                rt.counts(Mock(exchange=Mock(return_value=reply)),("a",))
        channel = Mock()
        channel.exchange.side_effect = [good,dict(good,index=1,tokens=8193)]
        self.assertEqual(rt.counts(channel,("a","b")),(8192,8193))
        self.assertEqual(json.loads(channel.exchange.call_args_list[1].args[0]),dict(index=1,measure="b"))

    def test_no_strict_inference(self):
        with patch.object(rt,"command",return_value=[]),patch.object(rt,"Channel") as factory:
            exchange = factory.return_value.__enter__.return_value.exchange
            exchange.side_effect = [dict(index=i,tokens=8192+i,limit=8192) for i in range(2)]
            self.assertRaisesRegex(rt.InputLimit,"mode=literal",rt.encode,lambda:None,"qwen",("short","long"),(),batch=True)
            self.assertEqual([json.loads(c.args[0])["measure"] for c in exchange.call_args_list],["short","long"])


@unittest.skipUnless(sys.platform=="linux","Linux storage")
class Partial(unittest.TestCase):
    def setUp(self):
        f = fixtures.CacheCases()
        self.addCleanup(f.doCleanups)
        f.setUp()
        self.f = f
        self.store = replace(f.index,partial=True)
        f.policy["scope"] = "indexed-java-cache-partial"
        f.authorize()
        other = dict(f.row,qualifiedName="A#skip()",id="java.method:A#skip()",name="skip",
                     evidence=[dict(f.span,lineStart=3,lineEnd=3)])
        f.graph["artifacts"].append(other)
        f.cache["entries"]["A.java"]["artifactIds"].append(other["id"])
        f.edit(b"class A {\n void run() {}\n void skip() {}\n}")
        count = patch.object(rt,"measure",return_value=(8192,8193))
        self.measure = count.start()
        self.addCleanup(count.stop)

    def test_policy(self):
        f = self.f
        self.assertRaises(ValueError,f.index.refresh)
        self.assertRaises(ValueError,replace,self.store,kind="jaxrs.endpoint")
        self.assertRaises(ValueError,replace,self.store,partial=1)
        self.assertEqual(self.store.preflight(),dict(considered=2,eligible=1,over_limit=1,
                                                  multiple_spans=0,limit=8192,maximum=8193))
        self.assertFalse(f.file.exists())
        self.assertRaises(InterruptedError,self.store.preflight,cancelled=lambda:True)
        page = self.store.refresh()
        self.assertRaises(ValueError,f.index.refresh)
        self.assertTrue(f.file.exists())
        self.assertEqual(page.coverage,dict(considered=2,eligible=1,over_limit=1,
                                            multiple_spans=0,encoded=1,reused=0))
        self.assertEqual(self.store.refresh().reused,1)
        self.assertEqual(f.calls,[(1,0)])
        f.policy["scope"] = "indexed-java-cache"
        f.authorize()
        with patch.object(rt,"encode",side_effect=rt.InputLimit):
            self.assertRaises(rt.InputLimit,f.index.refresh)
        self.assertFalse(f.file.exists())
        self.assertEqual(f.index.refresh().encoded,2)
        f.policy["scope"] = "indexed-java-cache-partial"
        f.authorize()
        self.assertEqual(self.store.refresh().encoded,1)

    def test_strict_counts_and_ambiguous(self):
        f = self.f
        f.policy["scope"] = "indexed-java-cache"
        f.authorize()
        f.row["evidence"].append(dict(f.span,lineEnd=3))
        f.publish()
        self.measure.return_value = (8192,)
        self.assertEqual(f.index.preflight(),dict(considered=2,eligible=1,over_limit=0,
                                                  multiple_spans=1,limit=8192,maximum=8192))
        strict = f.index.refresh()
        self.assertEqual(strict.counts,dict(considered=2,eligible=1,over_limit=0,multiple_spans=1))
        self.assertEqual(strict.coverage,dict(considered=2,encoded=1,reused=0,multiple_spans=1))
        f.policy["scope"] = "indexed-java-cache-partial"
        f.authorize()
        self.assertEqual(self.store.refresh().counts,strict.counts)

    def test_no_replacement(self):
        f = self.f
        self.store.refresh()
        initial = f.file.read_bytes()
        for values in [(8193,8193),(1,),(1,2,3)]:
            self.measure.return_value = values
            self.assertRaises(ValueError,self.store.refresh)
        self.measure.side_effect = OSError()
        self.assertRaises(OSError,self.store.refresh)
        self.measure.side_effect = None
        self.measure.return_value = (1,2)
        with patch.object(rt,"encode",side_effect=ValueError):
            self.assertRaises(ValueError,self.store.refresh)
        self.assertEqual(f.file.read_bytes(),initial)

    def test_commitment(self):
        self.measure.return_value = (1,2)
        self.store.refresh()
        with idx.locked(self.f.area) as fd:
            owner,space,pub,rows,_ = idx.load(fd)
        keys = list(rows)
        for changed in (keys[:1],keys[::-1]):
            self.f.file.write_bytes(idx.frame(owner,space,pub,changed,768,[rows[k] for k in changed]))
            self.assertRaises(ValueError,self.store.query,("find code",))

    def test_render(self):
        self.store.refresh()
        page = self.store.query(("find code",))
        self.assertEqual([d.name for d in page.snapshot.items],["run"])
        for args in ({},dict(cutoff=1)):
            data = semantic.render(page,0,args)
            self.assertEqual(data["coverage"],dict(considered=2,eligible=1,over_limit=1,multiple_spans=0))
            self.assertIn("literal",data["next"])
            if args:
                self.assertEqual((data["status"],data["rows"]),("no_candidates",[]))
        long = replace(page.snapshot.items[0],id="x"*2048)
        huge = replace(page,snapshot=replace(page.snapshot,items=(long,)))
        self.assertEqual(semantic.render(huge,0,dict(maxBytes=1024)),
                         dict(status="error",code="row_too_large",next="Increase maxBytes or use mode=literal."))

    def session(self, minimal=True, index=True):
        session = lookup.Session(lookup.Lookup(str(self.f.root),Mock()),minimal=minimal,
                                 scoped_search=True,semantic_index=self.store if index else None)
        self.addCleanup(session.selection.close)
        session.state = "ready"
        return session

    def listing(self,session):
        return session.request(dict(jsonrpc="2.0",method="tools/list",id=1))["result"]["tools"]

    def test_readiness(self):
        for minimal in (False,True):
            s = self.session(minimal)
            plain = self.listing(self.session(minimal,False))
            self.assertEqual(self.listing(s),plain)
            self.store.refresh()
            with idx.locked(self.f.area):
                self.assertEqual(self.listing(s),plain)
            with patch.object(rt,"encode",side_effect=TimeoutError):
                self.assertEqual(self.listing(s),plain)
            self.assertNotEqual(self.listing(s),plain)
            self.f.file.write_bytes(b"broken")
            self.assertEqual(self.listing(s),plain)
            self.store.purge()

    def test_stale_omission_and_revoke(self):
        s = self.session()
        self.store.refresh()
        self.f.edit(self.f.code.read_bytes().replace(b"skip() {}",b"skip() { int n=1; }"))
        self.assertRaises(ValueError,self.store.query,("find code",))
        self.assertNotIn("semantic",json.dumps(self.listing(s)))
        self.assertEqual(self.store.refresh().reused,1)
        self.assertIn("semantic",json.dumps(self.listing(s)))
        self.f.grant.unlink()
        self.assertNotIn("semantic",json.dumps(self.listing(s)))
        self.assertFalse(self.f.file.exists())

    def test_late_success(self):
        s = self.session()
        with patch.object(idx.Index,"query",return_value=True),patch.object(semantic,"monotonic",side_effect=[0,16]):
            self.assertEqual(self.listing(s),self.listing(self.session(index=False)))

    def test_probe_selection_and_cancellation(self):
        selection = Mock(root=self.f.root)
        selection.valid.return_value = False
        with patch.object(idx.Index,"query") as q:
            self.assertFalse(semantic.available(self.store,selection))
            selection.root = self.f.area
            selection.valid.return_value = True
            self.assertFalse(semantic.available(self.store,selection))
            q.assert_not_called()
            selection.root = self.f.root
            seen = []
            def stalled(*args,cancelled,**kwargs):
                seen.append(cancelled())
                raise InterruptedError()
            q.side_effect = stalled
            with patch.object(semantic,"monotonic",side_effect=[0,15]):
                self.assertFalse(semantic.available(self.store,selection))
            self.assertEqual(seen,[True])

    def test_cli(self):
        self.store.refresh()
        args = ["--root",str(self.f.root),"--jar",str(self.f.code),"--semantic-partial",
                "--semantic-cache",str(self.f.area),"--semantic-encoder","coderank",
                "--mode","semantic","find code"]
        with patch.object(lookup,"Backend"),contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(lookup.main(args),0)
        self.assertEqual(json.loads(out.getvalue())["coverage"]["over_limit"],1)

    def test_startup(self):
        for mode in ("--batch","--mcp"):
            args = [mode,"--root",str(self.f.root),"--jar",str(self.f.code),"--semantic-partial"]
            with contextlib.redirect_stderr(io.StringIO()),self.assertRaises(SystemExit):
                lookup.main(args)
            args += ["--semantic-cache",str(self.f.area),"--semantic-encoder","coderank"]
            with patch.object(lookup,"serve") as serve,patch.object(lookup,"Backend"):
                lookup.main(args)
                self.assertEqual(serve.call_args.kwargs["semantic_index"],self.store)
            with contextlib.redirect_stderr(io.StringIO()),self.assertRaises(SystemExit):
                lookup.main(args+["--semantic-partial"])
        s = self.session()
        msg = dict(name="er_lookup",arguments=dict(mode="semantic",query="find code",partial=True))
        self.assertEqual(s.batch(msg)["code"],"invalid_request")
        self.assertTrue(s.request(dict(jsonrpc="2.0",id=2,method="tools/call",params=msg))["result"]["isError"])
