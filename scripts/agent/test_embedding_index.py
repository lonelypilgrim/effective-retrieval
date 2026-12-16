"""Private cache lifecycle and refusal controls."""
import hashlib
import os
from pathlib import Path
import struct
import sys
import unittest
from unittest.mock import patch

import embedding_index as idx
import embedding_runtime as rt
import test_embedding_providers as fixtures


def unit(width, n):
    return bytes(4*n)+struct.pack("<f",1.)+bytes(4*(width-n-1))


@unittest.skipUnless(sys.platform=="linux","Linux private index")
class CacheCases(unittest.TestCase):
    authorize = fixtures.Providers.authorize
    publish = fixtures.Providers.publish

    def setUp(self):
        fixtures.Providers.setUp(self)
        self.area = self.grant.parent
        self.grant = self.grant.rename(self.area/"grant.json")
        self.policy["scope"] = "indexed-java-cache"
        self.authorize()
        self.index = idx.Index(self.root,self.area,"coderank")
        self.file = self.area/idx.ACTIVE
        self.pending = self.area/idx.PENDING
        self.calls = []

        def fake(check,encoder,docs,queries,**kw):
            check()
            self.calls.append((len(docs),len(queries)))
            def vectors(texts):
                return tuple(unit(rt.ENCODERS[encoder][0],sum(t.encode())%200) for t in texts)
            return vectors(docs),vectors(queries)
        self.fake = fake
        mock = patch("embedding_runtime.encode",fake)
        mock.start()
        self.addCleanup(mock.stop)

    def edit(self, code):
        self.code.write_bytes(code)
        entry, = self.cache["entries"].values()
        entry["contentHash"] = "sha256:"+hashlib.sha256(code).hexdigest()
        self.publish()

    def test_noop_edit_branch_and_move(self):
        original = self.code.read_bytes()
        first = self.index.refresh()
        self.assertEqual((first.encoded,first.reused),(1,0))
        data = self.file.read_bytes()
        self.assertNotIn(b"java.method",data)
        self.assertNotIn(b"run()",data)
        self.assertEqual(self.file.stat().st_mode&0o777,0o600)
        self.assertEqual(self.index.refresh().reused,1)
        self.assertEqual(self.calls,[(1,0)])
        self.edit(original.replace(b"{}",b"{ int z=1; }"))
        with self.assertRaises(ValueError):
            self.index.query(("where",))
        changed = self.index.refresh()
        self.assertEqual(changed.encoded,1)
        self.index.purge()
        self.assertEqual(changed.documents,self.index.refresh().documents)
        self.edit(original)
        self.assertEqual(first.documents,self.index.refresh().documents)
        self.span.update(lineStart=3,lineEnd=3)
        self.edit(b"\n"+original)
        moved = self.index.refresh()
        self.assertEqual((moved.encoded,moved.snapshot.items[0].start),(0,3))
        self.assertNotEqual(first.binding,moved.binding)
        self.code = self.code.rename(self.root/"Moved.java")
        self.cache["entries"]["Moved.java"] = self.cache["entries"].pop("A.java")
        self.span["sourcePath"] = self.row["sourceLocation"] = "Moved.java"
        self.publish()
        self.assertEqual(self.index.refresh().encoded,1)
        self.code.unlink()
        self.graph["artifacts"] = []
        self.cache["entries"] = {}
        self.publish()
        self.assertEqual(self.index.refresh().documents,())
        self.assertNotIn(first.documents[0],self.file.read_bytes())

    def test_unsafe_scope_or_missing(self):
        self.policy["scope"] = "indexed-java"
        self.authorize()
        with self.assertRaises(ValueError):
            self.index.refresh()
        self.assertFalse(self.file.exists())
        self.assertFalse(self.calls)

    def test_policy(self):
        a = self.index.refresh()
        space = rt.space
        with patch.object(rt,"space",lambda enc,role:space(enc,role)+("!" if role=="query" else "")):
            b = self.index.query(("where",))
            self.assertNotEqual(a.binding,b.binding)
            self.assertEqual((b.reused,len(b.queries)),(1,1))
        self.policy["encoder"] = "qwen"
        self.authorize()
        c = idx.Index(self.root,self.area,"qwen").refresh()
        self.assertEqual((c.encoded,len(c.documents[0])),(1,4096))

    def test_revocation_and_cleanup(self):
        self.index.refresh()
        self.grant.unlink()
        with patch("os.unlink",side_effect=PermissionError()):
            with self.assertRaises(idx.CleanupError):
                self.index.query(("where",))
        self.assertTrue(self.file.exists())
        with self.assertRaises((ValueError,OSError)):
            self.index.refresh()
        self.assertFalse(self.file.exists())

    def test_interrupt(self):
        self.index.refresh()
        self.edit(b"class A {\n void run() { int z=1; }\n}")
        with self.assertRaises(InterruptedError):
            self.index.refresh(cancelled=lambda:True)
        self.assertTrue(self.file.exists())
        def revoke(check,*args,**kwargs):
            self.grant.unlink()
            check()
        with patch.object(rt,"encode",revoke),self.assertRaises((OSError,ValueError)):
            self.index.refresh()
        self.assertFalse(self.file.exists() or self.pending.exists())

    def test_locked_and_corrupt(self):
        with idx.locked(self.area):
            with self.assertRaises(BlockingIOError):
                self.index.refresh()
        self.index.refresh()
        self.pending.write_bytes(b"partial")
        self.pending.chmod(0o600)
        self.index.refresh()
        self.assertFalse(self.pending.exists())
        self.file.write_bytes(self.file.read_bytes()[:-1])
        with self.assertRaises(ValueError):
            self.index.query(("where",))
        self.index.purge()
        self.file.symlink_to(self.code)
        with self.assertRaises((ValueError,OSError)):
            self.index.refresh()
        self.assertTrue(self.file.is_symlink() and self.code.exists())

    def test_disk_errors(self):
        with patch("os.replace",side_effect=OSError()),self.assertRaises(OSError):
            self.index.refresh()
        self.assertFalse(self.pending.exists() or self.file.exists())
        real = os.fsync
        def fail_directory(fd):
            if self.file.exists():
                raise OSError()
            real(fd)
        with patch("os.fsync",fail_directory), self.assertRaises(OSError):
            self.index.refresh()
        self.assertEqual(len(self.index.query(("where",)).documents),1)

    def test_replaced_directory(self):
        original = self.area.with_name("old")
        def replace_area(fd):
            if self.pending.exists():
                self.area.rename(original)
                self.area.mkdir(mode=0o700)
        with patch("os.fsync",replace_area),self.assertRaises((ValueError,OSError)):
            self.index.refresh()
        self.assertEqual(list(self.area.iterdir()),[])
        self.assertFalse((original/idx.ACTIVE).exists())

    def test_corrupt_vectors(self):
        for values in ((),(bytes(3072),),(bytes(8),),(unit(768,0),)*2):
            with patch.object(rt,"encode",return_value=(values,())),self.assertRaises(ValueError):
                self.index.refresh()
            self.assertFalse(self.file.exists())

    def test_preserve_valid_cache_on_bad_selection(self):
        self.index.refresh()
        before = self.file.read_bytes()
        with self.assertRaises(ValueError):
            idx.Index(self.root,self.area,"qwen").query(("x",))
        self.assertEqual(self.file.read_bytes(),before)

    def test_expiry_and_bad_storage(self):
        self.index.refresh()
        self.policy["expires"] = 1
        self.authorize()
        with self.assertRaises(ValueError):
            self.index.query(("where",))
        self.assertFalse(self.file.exists())
        extra = self.area/"personal"
        extra.write_bytes(b"unchanged")
        with self.assertRaises(ValueError):
            self.index.purge()
        self.assertEqual(extra.read_bytes(),b"unchanged")

    def test_changed_grant_wrong_client(self):
        self.index.refresh()
        self.policy["encoder"] = "qwen"
        self.authorize()
        with self.assertRaises(ValueError):
            self.index.query(("where",))
        self.assertFalse(self.file.exists())

    def test_cancel_before_rename(self):
        before = self.index.refresh()
        data = self.file.read_bytes()
        self.edit(b"class A {\n void run() { int z=1; }\n}")
        with self.assertRaises(InterruptedError):
            self.index.refresh(cancelled=self.pending.exists)
        self.assertFalse(self.pending.exists())
        self.assertEqual(data,self.file.read_bytes())
        self.assertNotEqual(before.binding,self.index.refresh().binding)

    def test_changed_document_policy(self):
        self.index.refresh()
        space = rt.space
        with patch.object(rt,"space",lambda enc,role:space(enc,role)+"!"):
            with self.assertRaises(ValueError):
                self.index.query(("one",))
            self.assertEqual(self.index.refresh().encoded,1)

    def test_startup_grant_replacement(self):
        self.index.refresh()
        self.calls.clear()
        original = idx.StorageJob.__post_init__
        def replace(job):
            new = self.grant.with_suffix(".tmp")
            new.write_bytes(self.grant.read_bytes())
            new.chmod(0o600)
            new.replace(self.grant)
            original(job)
        with patch.object(idx.StorageJob,"__post_init__",replace), self.assertRaises(ValueError):
            self.index.query(("where",))
        self.assertFalse(self.calls)
        self.assertFalse(self.file.exists())

    def test_budget(self):
        with patch.object(idx,"MAX_BYTES",512),self.assertRaises(ValueError):
            self.index.refresh()
        self.assertFalse(self.file.exists() or self.pending.exists())


class Batch(unittest.TestCase):
    def test_positions_and_limits(self):
        row = dict(index=0,vector=[0.,1.],tokens=1)
        for rows in ([],[row,row],[dict(row,index=1),row],[row,dict(row,index=1,tokens=8192)]):
            with self.assertRaises(ValueError):
                rt.batch_rows(rows,0,2,2)
        valid = [row,dict(row,index=1)]
        self.assertEqual(len(rt.batch_rows(valid,0,2,2)),2)
        frame = tuple("x"*n for n in [10,4,8,2,10000,500,2000]*6)
        groups = list(rt.groups(frame))
        self.assertEqual(sorted(i for group in groups for i in group),list(range(len(frame))))
        self.assertTrue(all(len(g)<=16 for g in groups))

    def test_restore_order_and_split(self):
        docs = ("x","yyy","zz")
        class Worker:
            def exchange(self,request):
                import json
                data = json.loads(request)
                if len(data["texts"])>1:
                    return dict(split=data["index"])
                v = [0.,0.,0.]
                v[len(data["texts"][0])-1] = 1.
                return [dict(index=data["index"],vector=v,tokens=4)]
        self.assertEqual(rt.batch_documents(Worker(),docs,3),
                         [unit(3,0),unit(3,2),unit(3,1)])
