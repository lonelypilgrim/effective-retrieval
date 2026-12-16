import gzip
import hashlib
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from lookup_service import encode
import source_refs as sr
from project import select


@unittest.skipUnless(sys.platform=="linux","Linux watch contract")
class References(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        idx = self.root/".effective-retrieval"
        idx.mkdir(mode=0o700)
        self.source = self.root/"A.java"
        self.source.write_text("one\ncall();\nthree // \u202e\n")
        hashes = {"A.java":dict(contentHash="sha256:"+hashlib.sha256(self.source.read_bytes()).hexdigest())}
        cache = gzip.compress(encode(dict(header=dict(ownerGenerationId="g",cacheSchemaVersion="173.1"),
                                         entries=hashes)).encode())
        (idx/"fact-cache.json.gz").write_bytes(cache)
        self.pub = idx/"index-publication.json"
        self.pub.write_text(encode(dict(version=1,phase="COMPLETE",targetGenerationId="g",attemptId="a",
                                        servingEpoch=1,degradedExtraction=False,cacheBytes=len(cache))))
        (idx/"index-manifest.json").write_text(encode(dict(generationId="g",diagnostics=[])))
        for p in [self.source,*idx.iterdir()]:
            p.chmod(0o600)
        self.refs = sr.References(select(str(self.root)))

    def page(self):
        return dict(generation="g",status="verified",target=dict(path="A.java",line=1),
                    sites=[dict(path="A.java",line=2)],cursor="untouched",truncated=True)

    def issue(self):
        return self.refs.issue("find_callers",{},self.page)["sites"][0]["sourceRef"]

    def test_window(self):
        key = self.issue()
        data = self.refs.open(dict(ref=key))
        self.assertEqual(data["lines"],["one","call();","three // \\u202e",""])
        self.assertEqual((data["start"],data["line"],data["path"]),(1,2,"A.java"))
        self.assertEqual(self.refs.open(dict(ref=key,before=0,after=0))["lines"],["call();"])
        self.assertEqual(sr.References(select(str(self.root))).open(dict(ref=key))["status"],"error")
        for extra in (dict(ref="../A.java"),dict(path="A.java"),dict(before=True),dict(after=13)):
            self.assertEqual(self.refs.open({"ref":key,**extra})["status"],"error")

    def test_budget(self):
        page = self.page()
        before = encode(page)
        result = self.refs.issue("find_callers",dict(maxBytes=len(before)),lambda:page)
        self.assertEqual(encode(result),before)

    def test_stale_and_excluded(self):
        page = self.page()
        page["target"]["path"] = "target/A.java"
        self.assertNotIn("sourceRef",self.refs.issue("find_callers",{},lambda:page)["target"])
        key = self.issue()
        self.source.write_text("two\ncall();\nthree // \u202e\n")
        self.assertEqual(self.refs.open(dict(ref=key))["status"],"error")
        self.assertEqual(self.refs.issue("find_callers",{},self.page)["status"],"error")

    def test_unsafe_tree(self):
        p = self.root/"B.java"
        for make in (lambda:p.symlink_to(self.source),lambda:os.link(self.source,p),lambda:p.write_bytes(b"\0")):
            make()
            self.assertEqual(self.refs.issue("find_callers",{},self.page)["status"],"error")
            p.unlink()

    def test_watch(self):
        for path in [self.pub,self.source]:
            def change():
                path.write_bytes(path.read_bytes())
                return self.page()
            self.assertEqual(self.refs.issue("find_callers",{},change)["status"],"error")
            key = self.issue()
            def mutate(text):
                change()
                return text
            with patch.object(sr,"plain",side_effect=mutate):
                result = self.refs.open(dict(ref=key))
            self.assertEqual(result["status"],"error")
            self.assertNotIn("lines",result)

    def test_expiry_and_eviction(self):
        with patch.object(sr.time,"monotonic",return_value=1):
            key = self.issue()
        with patch.object(sr.time,"monotonic",return_value=601):
            self.assertEqual(self.refs.open(dict(ref=key))["status"],"error")
        key = self.issue()
        with patch.object(sr,"CAPACITY",2):
            newer = self.issue()
        self.assertEqual(self.refs.open(dict(ref=key))["status"],"error")
        self.assertEqual(self.refs.open(dict(ref=newer))["line"],2)

    def test_watch_failure_and_omission(self):
        key = self.issue()
        with patch.object(sr,"CAPACITY",2):
            self.test_budget()
        self.assertIn(key,self.refs.entries)
        with patch.object(sr,"changes",side_effect=OSError()):
            self.assertEqual(self.refs.open(dict(ref=key))["status"],"error")
            self.assertEqual(self.refs.issue("find_callers",{},self.page)["status"],"error")

    def test_large_reply(self):
        key = self.issue()
        with patch.object(sr,"plain",return_value="x"*5000):
            self.assertEqual(self.refs.open(dict(ref=key))["code"],"response_limit")

    def test_publication_replaced(self):
        key = self.issue()
        other = self.pub.with_name("replacement")
        other.write_bytes(self.pub.read_bytes())
        other.chmod(0o600)
        other.replace(self.pub)
        fresh = self.issue()
        self.assertEqual(self.refs.open(dict(ref=key))["status"],"error")
        self.assertEqual(self.refs.open(dict(ref=fresh))["line"],2)

    def test_mapped_change(self):
        import mmap
        with self.source.open("r+b") as stream, mmap.mmap(stream.fileno(),0) as data:
            def change():
                data[0:3] = b"two"
                return self.page()
            result = self.refs.issue("find_callers",{},change)
            self.assertEqual(result["status"],"error")
            self.assertIn("full",result["next"])
            data[0:3] = b"one"
            key = self.issue()
            with patch.object(sr,"plain",side_effect=lambda line:change() and line):
                self.assertEqual(self.refs.open(dict(ref=key))["status"],"error")

    def test_shared_bridge(self):
        bridge = dict(path="A.java",line=2)
        def page():
            return dict(status="paths",generation="g",paths=[
                dict(test=dict(path="A.java",start=i),calls=[bridge]) for i in (1,3)])
        page = self.refs.issue("find_change_tests",{},page)
        self.assertEqual(len({p["calls"][0]["sourceRef"] for p in page["paths"]}),1)
        self.assertEqual(len(self.refs.entries),3)
