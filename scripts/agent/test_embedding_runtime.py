"""Worker response and fault boundaries. No model required."""
import sys
import time
import unittest
import io
import contextlib

import embedding_runtime as r


class Runtime(unittest.TestCase):
    def test_order_shape_and_norm(self):
        good = dict(index=2, vector=[1.,0.], tokens=3)
        self.assertEqual(len(r.vector(good,2,2)),8)
        for change in (dict(index=True),dict(index=1),dict(tokens=8193),dict(tokens=0),
                       dict(vector=[1]),dict(vector=[False,1]),dict(vector=[0.,0.]),
                       dict(vector=[float("nan"),1]),dict(vector=[1.,.1]),dict(extra=1)):
            with self.subTest(change=change),self.assertRaises(ValueError):
                r.vector({**good,**change},2,2)

    def test_space(self):
        self.assertNotEqual(r.space("coderank","query"),r.space("coderank","document"))
        self.assertNotEqual(r.space("coderank","query"),r.space("qwen","query"))
        with self.assertRaises((KeyError,ValueError)):
            r.space("local","document")

    def test_no_partial_result(self):
        for stmt in ["pass","print('unredacted')","print('x'*1100000)", "raise RuntimeError('unredacted')"]:
            with self.subTest(stmt=stmt), contextlib.redirect_stderr(io.StringIO()) as err:
                with self.assertRaises((ValueError,OSError)) as caught:
                    with r.Channel([sys.executable,"-c",stmt],lambda:None) as worker:
                        worker.exchange(b"{}\n")
                self.assertNotIn("unredacted",str(caught.exception)+err.getvalue())
                self.assertIsNotNone(worker.proc.poll())

    def test_interrupt_hang(self):
        for exception in (TimeoutError,InterruptedError):
            start = time.monotonic()
            def check():
                if time.monotonic()-start>.3:
                    raise exception()
            with self.assertRaises(exception):
                with r.Channel([sys.executable,"-c","import time; time.sleep(60)"],check) as worker:
                    worker.exchange(b"{}\n")
            self.assertLess(time.monotonic()-start,6)
            self.assertIsNotNone(worker.proc.poll())

    def test_wrong_digest(self):
        from pathlib import Path
        with self.assertRaises(ValueError):
            r.verify(Path(__file__),"0"*64)
        with self.assertRaises(ValueError):
            r.command("unknown")
