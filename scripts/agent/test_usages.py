import os
from unittest.mock import patch
import unittest

import test_callers as fixture
from lookup_service import encode
from usages import Usages
import working_tree


def rows(page):
    return [(group["kind"], group["path"], site["line"])
            for group in page["groups"] for site in group["rows"]]


class UsageTest(unittest.TestCase):
    def setUp(self):
        self.fx = fixture.CallerTest()
        self.fx.setUp()
        self.addCleanup(self.fx.doCleanups)
        self.tool = Usages(str(self.fx.root), self.fx.backend)
        self.extra = self.fx.root/"Another.java"
        self.extra.write_text("reset(); reset();\nresetNow();\nmy$reset();\n// reset\nRESET();\n")

    def ask(self, **args):
        return self.tool.call({"name":"reset", **args})

    def test_verified_first_and_deduplicated(self):
        result = self.ask()
        flat = rows(result)
        self.assertEqual(flat[:2], [("verified", fixture.PATH,9),("verified",fixture.PATH,10)])
        self.assertEqual(flat[2:4], [("text","Another.java",1),("text","Another.java",4)])
        self.assertEqual(len(flat),len({(p,n) for _,p,n in flat}))
        self.assertEqual(result,self.ask())
        self.assertEqual(rows(self.ask(limit=1)),flat[:1])
        self.assertEqual(self.ask(limit=1)["omitted"],len(flat)-1)

    def test_text_only_disables_backend_and_disallows_options(self):
        result = self.ask(textOnly=True)
        self.fx.backend.bind.assert_not_called()
        self.assertEqual(result["graph"],"disabled")
        self.assertTrue(all(kind=="text" for kind,_,_ in rows(result)))
        for invalid in (dict(textOnly=1),dict(scope="tests"),dict(line=1),dict(cursor="x"),
                        dict(name="../"),dict(limit=51),dict(root="/"),dict(maxBytes=200)):
            self.assertEqual(self.ask(**invalid)["code"],"invalid_request")

    def test_fresh_source_after_graph_change(self):
        self.ask()
        self.fx.source.write_text("reset(); // now\n")
        result = self.ask()
        self.assertEqual(result["graph"],"source_changed")
        self.assertIn(("text",fixture.PATH,1),rows(result))
        self.assertNotIn("proof",encode(result))
        self.assertNotIn("Guard",encode(result))
        self.fx.source.unlink()
        self.assertFalse(any(p==fixture.PATH for _,p,_ in rows(self.ask())))

    def test_disagreement_between_reads_returns_no_evidence(self):
        with patch("working_tree.bounded_file", return_value=b"reset(); // stale"):
            result = self.ask()
        self.assertEqual(result["code"],"source_changed")
        self.assertNotIn("stale",encode(result))

    def test_multiline_and_indistinct_calls(self):
        link=fixture.edge(lines=(9,))
        link["evidence"][0]["lineEnd"]=10
        self.fx.graph["links"]=[link]
        self.fx.replace_source(fixture.TEXT.replace("        reset();\n        reset();","        this\n          .reset();"))
        flat=rows(self.ask())
        self.assertEqual([(k,n) for k,p,n in flat if p==fixture.PATH and n>=9],[("verified",10)])
        self.fx.graph["links"]=[fixture.edge(lines=(9,9))]
        self.fx.replace_source(fixture.TEXT.replace("reset();","reset(); reset();"))
        result=self.ask()
        self.assertGreater(result["unresolvedCount"],0)
        self.assertEqual(rows(result).count(("text",fixture.PATH,9)),1)

    def test_skip_links_hidden_generated_binary_and_special(self):
        for directory in ("target","build","node_modules","out",".local"):
            d = self.fx.root/directory
            d.mkdir()
            (d/"Ignored.java").write_text("reset(); // private")
        (self.fx.root/"Link.java").symlink_to(self.extra)
        (self.fx.root/"dir").symlink_to(self.fx.root)
        (self.fx.root/"Bad.java").write_bytes(b"reset();\0")
        os.mkfifo(self.fx.root/"Pipe.java")
        result=self.ask(textOnly=True)
        self.assertNotIn("private",encode(result))
        self.assertEqual({p for _,p,n in rows(result)}, {"Another.java",fixture.PATH})
        self.assertTrue(result["limits"])

    def test_partial_and_empty(self):
        for name in ("MAX_ENTRIES","MAX_DEPTH","MAX_FILE","MAX_TOTAL","MAX_MATCHES"):
            with self.subTest(name=name), patch.object(working_tree,name,1):
                self.assertTrue(self.ask(textOnly=True)["limits"])
        empty = self.ask(name="unknown",textOnly=True)
        self.assertEqual(empty["status"],"empty")
        self.assertFalse(empty["limits"])

    def test_budget_and_no_proof_for_text(self):
        self.extra.write_text(("reset() "+"界"*230+"\n")*100)
        result=self.ask(limit=50,maxBytes=2048)
        self.assertLessEqual(len(encode(result).encode()),2048)
        self.assertTrue(result["truncated"])
        self.assertEqual(rows(result)[:2], [("verified",fixture.PATH,9),("verified",fixture.PATH,10)])
        for group in self.ask(textOnly=True)["groups"]:
            self.assertTrue(all("proof" not in s and "caller" not in s for s in group["rows"]))

    def test_oversized_verified_prefix_cannot_be_replaced_by_leads(self):
        self.fx.graph["links"][0]["id"]="x"*4096
        self.fx.save()
        result=self.ask(maxBytes=2048)
        self.assertEqual(result["code"],"increase_max_bytes")
        self.assertNotIn("groups",result)
        self.assertEqual(rows(self.ask(maxBytes=8192))[0],("verified",fixture.PATH,9))

    def test_exhausted_publication_keeps_current_leads_only(self):
        self.fx.graph["graphGenerationId"]="other"
        self.fx.save()
        result=self.ask()
        self.assertEqual(result["graph"],"caller_evidence_unavailable")
        self.assertIn(("text",fixture.PATH,9),rows(result))
        self.assertTrue(all(kind=="text" for kind,_,_ in rows(result)))
        self.assertNotIn("target",result)

    def test_indexed_java_fifo_is_never_opened(self):
        self.fx.source.unlink()
        os.mkfifo(self.fx.source)
        with patch("compact.os.open",wraps=os.open) as opened:
            result = self.ask()
        self.assertNotIn(self.fx.source.name, [call.args[0] for call in opened.call_args_list])
        self.assertIn("linked_or_special",result["limits"])
        self.assertTrue(all(kind=="text" for kind,_,_ in rows(result)))

    def test_java_carriage_return_line_numbers(self):
        self.extra.write_bytes(b"reset();\rreset();\r\nreset();\n")
        self.fx.replace_source(fixture.TEXT.replace("\n","\r"))
        flat = rows(self.ask())
        self.assertEqual([n for _,p,n in flat if p=="Another.java"],[1,2,3])
        self.assertEqual(flat[:2],[("verified",fixture.PATH,9),("verified",fixture.PATH,10)])
