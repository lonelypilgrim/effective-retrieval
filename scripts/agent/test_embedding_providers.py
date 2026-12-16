"""Authorization, coverage and coherence gates, independent of model installation."""
import gzip
import hashlib
import json
import os
import sys
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import embedding_providers as p


@unittest.skipUnless(sys.platform=="linux","private provider requires Linux")
class Providers(unittest.TestCase):
    def setUp(self):
        self.addCleanup(os.umask, os.umask(0o077))
        area = tempfile.TemporaryDirectory()
        self.addCleanup(area.cleanup)
        home = Path(area.name).resolve()
        self.root = home / "app"
        self.db = self.root / ".effective-retrieval"
        self.db.mkdir(parents=True)
        self.grant = home / "operator" / "grant"
        self.grant.parent.mkdir(mode=0o700)
        self.policy = dict(project=str(self.root), scope="indexed-java", kind="java.method",
                           encoder="coderank", expires=int(time.time()) + 99)
        self.authorize()
        self.code = self.root / "A.java"
        self.code.write_bytes(b"class A {\n void run() {}\n}\n")
        self.span = dict(sourcePath="A.java", producer="java-source", lineStart=2, lineEnd=2)
        self.row = dict(kind="java.method", id="java.method:A#run()", qualifiedName="A#run()",
                        producer="java-source", generationId="artifacts-1", name="run",
                        evidence=[self.span], sourceLocation="A.java")
        self.cache = dict(header=dict(cacheSchemaVersion="173.1", ownerGenerationId="g"),
                          entries={"A.java": dict(artifactIds=[self.row["id"]],
                                   contentHash="sha256:"+hashlib.sha256(self.code.read_bytes()).hexdigest())})
        self.graph = dict(artifactGenerationId="g", graphGenerationId="g", artifacts=[self.row],
                          schemaVersion="graph-snapshot.v1", links=[])
        self.publish()

    def authorize(self):
        self.grant.write_text(json.dumps(self.policy))
        self.grant.chmod(0o600)

    def publish(self, **kw):
        sizes = {}
        for key, file, data in (("graphBytes","graph-snapshot.json",self.graph),
                                ("cacheBytes","fact-cache.json.gz",self.cache)):
            buf = gzip.compress(json.dumps(data).encode())
            (self.db / file).write_bytes(buf)
            sizes[key] = len(buf)
        info = dict(version=1, targetGenerationId="g", phase="COMPLETE", servingEpoch="e",
                    attemptId="a", degradedExtraction=False, **sizes)
        (self.db / "index-publication.json").write_text(json.dumps({**info, **kw}))
        (self.db / "index-manifest.json").write_text(json.dumps(dict(generationId="g", diagnostics=[])))

    def job(self, **kw):
        return p.Job(self.root, self.grant, "coderank", "java.method", **kw)

    def refused(self):
        with self.assertRaises((ValueError,OSError)):
            self.job().snapshot()

    def test_exact(self):
        snap = self.job().snapshot()
        self.assertEqual(snap.excluded, ())
        doc, = snap.items
        self.assertEqual((doc.id,doc.start,doc.end,doc.text),
                         (self.row["id"],2,2,"A.java:A.run()\nclass A:\n void run() {}"))
        self.assertNotEqual(doc.digest,doc.source)
        self.assertEqual(snap,self.job().snapshot())
        self.assertRaises(ValueError,p.registry,[p.JAVA,p.JAVA])

    def test_ambiguous_but_valid(self):
        self.row["evidence"].append(dict(self.span,lineEnd=3))
        self.publish()
        snap = self.job().snapshot()
        self.assertEqual((snap.items,snap.excluded),((),(self.row["id"],)))
        self.span["lineEnd"] = 9
        self.publish()
        self.refused()

    def test_integrity(self):
        for obj,key,value in [(self.row,"qualifiedName","B#run()"),(self.row,"producer","foreign"),
                              (self.row,"evidence",[]),(self.row,"sourceLocation","../A.java"),
                              (self.cache["header"],"ownerGenerationId","b"),
                              (self.cache["entries"]["A.java"],"artifactIds",[]),
                              (self.graph,"graphGenerationId","b"),(self.graph,"artifacts",[self.row]*2)]:
            with self.subTest(key=key), patch.dict(obj,{key:value}):
                self.publish()
                self.refused()
        self.publish(degradedExtraction=True)
        self.refused()

    def test_physical(self):
        self.code.write_text("changed")
        self.refused()
        self.code.unlink()
        self.code.symlink_to(self.grant)
        self.refused()

    def test_external_grant(self):
        for key,value in (("encoder","qwen"),("kind","jaxrs.endpoint"),("cmd","a"),("expires",0),
                          ("scope","all"),("project",str(self.db))):
            with patch.dict(self.policy,{key:value}):
                self.authorize()
                self.refused()
        self.authorize()
        self.grant.chmod(0o644)
        self.refused()
        self.authorize()
        os.link(self.grant,self.root/"grant")
        self.refused()
        self.grant.unlink()
        self.grant.symlink_to(self.root/"grant")
        self.refused()
        self.grant = self.root/"grant"
        self.refused()

    def test_release_rechecks(self):
        for target in (self.grant,self.code,self.db/"index-manifest.json"):
            def mutate(*args):
                target.write_bytes(target.read_bytes())
                return (bytes(3072),), ()
            with patch("embedding_runtime.encode",mutate), self.assertRaises(ValueError):
                self.job().run(())
        def expire(*args):
            self.grant.unlink()
            return (bytes(3072),), ()
        with patch("embedding_runtime.encode",expire), self.assertRaises((OSError,ValueError)):
            self.job().run(())

    def test_bounds(self):
        with self.assertRaises(ValueError):
            self.job().run(("x"*4097,))
        with self.assertRaises(ValueError):
            self.job().run(("x",)*129)
        with self.assertRaises((InterruptedError,ValueError)):
            self.job(cancelled=lambda:True).snapshot()
        self.grant.write_bytes(b" "*4097)
        self.refused()

    def test_project_file_links(self):
        path = self.db/"graph-snapshot.json"
        path.chmod(0o666)
        self.refused()
        path.chmod(0o600)
        os.link(path,self.root/"copy")
        self.refused()

    def test_grant_midflight(self):
        for option in ("expiry","mutation","publication","cancel"):
            self.authorize()
            self.publish()
            called = False
            def interrupt(check,*args):
                nonlocal called
                called = True
                if option == "mutation":
                    self.authorize()
                if option == "publication":
                    self.publish()
                if option == "expiry":
                    with patch("time.time",return_value=self.policy["expires"]):
                        check()
                check()
                self.fail("worker accepted another batch")
            with self.subTest(option=option),patch("embedding_runtime.encode",interrupt):
                job = self.job(cancelled=lambda:option=="cancel" and called)
                with self.assertRaises((ValueError,InterruptedError)):
                    job.run(())
                self.assertTrue(called)

    def test_reject_overlapping_runtime(self):
        with self.assertRaises(ValueError):
            p.separate(Path(p.__file__).resolve().parent,self.grant)
        for mount in (Path("/usr"),Path.home()/"models",Path.home()/".venvs",
                      Path.home()/"llama.cpp/build/bin"):
            with self.assertRaises(ValueError):
                p.separate(mount/"app",self.grant)

    def test_undeclared_file_and_fifo(self):
        source = self.root/"Extra.java"
        source.write_text("class Extra{}")
        self.refused()
        source.unlink()
        self.grant.unlink()
        os.mkfifo(self.grant,0o600)
        self.refused()

    def test_coverage_requires_all_published_ids(self):
        self.graph["artifacts"] = []
        self.publish()
        self.refused()

    def test_empty_input_and_mismatch(self):
        for key, value in [("version",True),("targetGenerationId","wrong"),("graphBytes",1)]:
            self.publish(**{key:value})
            self.refused()
        self.publish()
        with patch("embedding_runtime.encode",return_value=((),())):
            with self.assertRaises(ValueError):
                self.job().run(())

    def test_same_timestamp_grant_write(self):
        job = self.job()
        original = p.read
        def pinned(path, *args, **kwargs):
            raw, pin = original(path,*args,**kwargs)
            return raw, job.authorization if path == self.grant else pin
        def rewrite(check,*args):
            self.grant.write_bytes(self.grant.read_bytes())
            check()
            self.fail("undetected grant modification")
        with patch("embedding_providers.read",pinned), patch("embedding_runtime.encode",rewrite):
            with self.assertRaises(ValueError):
                job.run(())

    def test_result_binds_queries(self):
        with patch("embedding_runtime.encode",return_value=((bytes(3072),),(bytes(3072),)*2)):
            result = self.job().run(("a","b"))
        self.assertEqual(result.query_digests,tuple(hashlib.sha256(t).hexdigest() for t in [b"a",b"b"]))
        snapshot, docs, queries = result
        self.assertEqual((len(snapshot.items),len(docs),len(queries)),(1,1,2))
        self.assertEqual(result.coverage,{"java.method":dict(considered=1,encoded=1,multiple_spans=0)})

    def test_symlinked_environment(self):
        home = self.root.parent / "installation"
        env = home / ".venvs/er-coderank-3c4b608"
        env.parent.mkdir(parents=True)
        env.symlink_to(self.root,target_is_directory=True)
        with patch("pathlib.Path.home",return_value=home):
            self.refused()

    def test_new_file_during_final_graph_decode(self):
        original = p.unpack
        calls = 0
        def decode(data):
            nonlocal calls
            calls += 1
            if calls == 4:
                (self.root/"Extra.java").write_text("class Extra {}")
            return original(data)
        with patch("embedding_providers.unpack",decode), patch("embedding_runtime.encode",
                  return_value=((bytes(3072),),())):
            with self.assertRaises(ValueError):
                self.job().run(())
        self.assertEqual(calls,4)

    def test_frozen_provider(self):
        job = self.job()
        for attr,value in (("encoder","qwen"),("provider",p.ENDPOINT),("kind","jaxrs.endpoint"),
                           ("root",self.db),("expires",2**61),("document_space","foreign")):
            with self.assertRaises(AttributeError):
                setattr(job,attr,value)
        self.assertEqual(job.provider,p.JAVA)
        self.assertEqual(job.document_space,p.runtime.space("coderank","document"))
