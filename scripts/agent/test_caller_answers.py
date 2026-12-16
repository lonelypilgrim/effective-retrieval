"""Opt-in one-call answers over checked fixture publications."""
import contextlib
import io
import json
import unittest
from unittest.mock import patch

import lookup
from lookup_service import Lookup, encode
import test_callers as f
import test_columns as columns


class Answers(unittest.TestCase):
    def setUp(self):
        fx = self.fx = f.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        fx.backend.native_callers = False

    def session(self, minimal=False, enabled=True, fx=None):
        fx = fx or self.fx
        engine = Lookup(str(fx.root), fx.backend)
        session = lookup.Session(engine, minimal=minimal, caller_answers=enabled)
        self.addCleanup(session.selection.close)
        session.request(dict(jsonrpc="2.0", id=1, method="initialize",
                             params=dict(protocolVersion="2024-11-05")))
        session.request(dict(jsonrpc="2.0", method="notifications/initialized"))
        return session

    def ask(self, session, **extra):
        args = dict(name="reset") | extra
        message = dict(name="find_callers", arguments=args)
        answer = session.batch(message)
        self.assertLessEqual(len(encode(answer).encode()), 8192 if "detailFor" in args else 1200)
        wire = session.request(dict(jsonrpc="2.0", id=2, method="tools/call", params=message))["result"]
        self.assertEqual(wire["content"], [dict(type="text", text=encode(answer))])
        self.assertEqual(wire["isError"], answer["status"] == "error")
        return answer

    def test_invocation_and_detail(self):
        for small in (False, True):
            s = self.session(small)
            first = self.ask(s)
            self.assertEqual(first["decision"], "cite_call", first)
            self.assertEqual((first["verifiedCount"], first["unresolvedCount"], first["scope"],
                              first["coverage"], first["generation"]), (2, 0, "all", "open", "g"))
            self.assertTrue(first["truncated"])
            self.assertEqual(first["target"]["id"], f.TARGET)
            site, = first["sites"]
            self.assertEqual((site["caller"], site["path"], site["line"], site["snippet"],
                              site["proof"]), (f.CALLER, f.PATH, 9, "        reset();", f.edge()["id"]))
            self.assertTrue(first["lineOnly"])
            self.assertEqual(self.ask(s, detailFor=first["detailFor"]), self.fx.ask(intent="callers", limit=1))
            last = self.ask(s, cursor=first["cursor"])
            self.assertEqual(last["sites"][0]["line"], 10)
            self.assertNotIn("cursor", last)
            self.assertEqual(self.ask(s, cursor=first["cursor"], detailFor=last["detailFor"])["sites"][0]["line"], 10)
            self.assertEqual(self.ask(s, scope="tests")["decision"], "abstain")
            self.assertEqual(self.ask(s, owner="Other")["decision"], "abstain")
            self.assertEqual(self.ask(s, scope="production", owner="Desk", signature="reset()")["decision"], "cite_call")

    def test_control_conflicts_and_default(self):
        for small in (False, True):
            s = self.session(small)
            old = self.session(small, False)
            def schema(session):
                return next(t["inputSchema"] for t in session.tools if t["name"] == "find_callers")
            self.assertEqual(set(schema(s)["properties"]),
                             {"name","owner","scope","signature","selection","detailFor","cursor"})
            self.assertIn("callerFocus", schema(old)["properties"])
            self.assertNotIn("lineOnly", self.ask(old))
            self.assertEqual(self.ask(old)["sites"][0]["snippet"], "reset();")
            with patch.object(s, "_dispatch", side_effect=AssertionError):
                for bad in (dict(limit=1), dict(brief=True), dict(intent="callers"), dict(path=f.PATH,line=5),
                            dict(callerFocus="*"), dict(signature="()"), dict(detailFor=[]), dict(selection=False),
                            dict(scope="bad"), dict(name=None), dict(owner=""), dict(maxBytes=8192)):
                    self.assertEqual(self.ask(s, **bad)["code"], "invalid_request")
        with self.assertRaises(ValueError):
            lookup.Session(s.engine, selection=s.selection, caller_answers=True, source_refs=True)

    def test_cli(self):
        base = ["--root",str(self.fx.root),"--jar","unused","--caller-answers"]
        with contextlib.redirect_stderr(io.StringIO()):
            for extra in (["--source-refs","--batch"], ["--callers","reset","--limit","1"],
                          ["--project"], ["--caller-answers","--batch"], ["--usages","reset"]):
                with self.assertRaises(SystemExit):
                    lookup.main(base+extra)
        with patch.object(lookup, "Backend", return_value=self.fx.backend):
            def run(code, *args):
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    self.assertEqual(lookup.main(base+["--callers","reset",*args]), code)
                return json.loads(out.getvalue())
            first = self.ask(self.session())
            self.assertEqual(run(0), first)
            self.fx.source.write_text(f.TEXT+"// changed")
            self.assertEqual(run(2, "--detail-for", first["detailFor"])["code"], "detail_changed")

    def test_drift(self):
        s = self.session(True)
        page = self.ask(s)
        for bad in (dict(scope="all"), dict(owner="Desk"), dict(cursor=page["cursor"])):
            self.assertEqual(self.ask(s, detailFor=page["detailFor"], **bad)["code"], "detail_changed")
        self.assertEqual(self.ask(s, scope="production", cursor=page["cursor"])["code"], "invalid_cursor")
        self.fx.save("replacement")
        self.assertEqual(self.ask(s, detailFor=page["detailFor"])["code"], "detail_changed")
        token = self.ask(s)["detailFor"]
        self.fx.source.write_text(f.TEXT+"// changed")
        self.assertEqual(self.ask(s, detailFor=token)["code"], "detail_changed")
        self.assertEqual(self.ask(s)["code"], "source_changed")

    def test_columns_and_unresolved(self):
        case = columns.Columns()
        case.setUp()
        self.addCleanup(case.doCleanups)
        case.install()
        s = self.session(fx=case.fx)
        a = self.ask(s)
        b = self.ask(s, cursor=a["cursor"])
        self.assertEqual([(v["sites"][0]["column"], v["sites"][0]["evidenceIndex"]) for v in (a,b)],
                         [(columns.LINE.index("left.reset")+6,1), (columns.LINE.index("right.reset")+7,0)])
        case.install(snippets=("left.reset()",))
        s = self.session(fx=case.fx)
        rejected = self.ask(s)
        self.assertEqual((rejected["decision"], rejected["unresolvedCount"]), ("abstain",1))
        self.assertFalse(rejected["sites"])

    def test_exact_budget_and_invalid_line(self):
        s = self.session()
        page = self.fx.ask(limit=1, intent="callers")
        lines = f.TEXT.splitlines()
        def read(args, sources=None):
            if sources is not None:
                sources[f.PATH, f.CALLER] = lines,8,11
            return page
        with patch.object(s.services["find_callers"], "call", side_effect=read):
            lines[8] = 'reset(); // é"\\'
            lines[8] += "x"*(1200-len(encode(self.ask(s)).encode()))
            exact = self.ask(s)
            self.assertEqual(len(encode(exact).encode()), 1200)
            self.assertEqual(exact["sites"][0]["snippet"], lines[8])
            lines[8] += "x"
            large = self.ask(s)
            self.assertEqual(large["code"], "answer_too_large")
            self.assertNotIn("sites", large)
            self.assertEqual(large["cursor"], page["cursor"])
            self.assertEqual(self.ask(s, detailFor=large["detailFor"]), page)
            lines[8] = "reset(); // \u202e"
            self.assertEqual(self.ask(s)["code"], "unsafe_display")
            lines[8] = "reset();"
            with patch.dict(page["sites"][0], proof=""):
                self.assertEqual(self.ask(s)["code"], "invalid_proof")
            with patch.dict(page, sites=page["sites"]*2):
                self.assertEqual(self.ask(s)["status"], "error")
        with patch.object(s.services["find_callers"], "call", return_value=page):
            self.assertEqual(self.ask(s)["code"], "detail_changed")

    def test_cli_ambiguous_project_stays_bounded(self):
        out = io.StringIO()
        failure = lookup.Choice("ambiguous_project", ["/root/"+"p"*800]*3)
        with patch.object(lookup, "select", side_effect=failure), contextlib.redirect_stdout(out):
            self.assertEqual(lookup.main(["--jar","unused","--caller-answers","--callers","reset"]), 2)
        self.assertEqual(json.loads(out.getvalue())["code"], "ambiguous_project")
        self.assertLessEqual(len(out.getvalue().encode()), 1201)

    def test_multiline_and_tree_revalidation(self):
        import hashlib
        fx = self.fx
        text = f.TEXT.replace("        reset();\n        reset();", "        reset(\n            );")
        fx.source.write_text(text)
        fx.cache["entries"][f.PATH]["contentHash"]="sha256:"+hashlib.sha256(fx.source.read_bytes()).hexdigest()
        link = f.edge(lines=[9])
        link["evidence"][0]["lineEnd"] = 10
        fx.graph["links"] = [link]
        fx.save()
        s = self.session(True)
        view = self.ask(s)
        self.assertEqual(view["sites"][0]["snippet"],"        reset(")
        self.assertEqual(view["sites"][0]["endLine"],10)
        self.assertTrue(view["lineOnly"])
        full = self.ask(s, detailFor=view["detailFor"])
        self.assertEqual(full["sites"][0]["snippet"],"reset(\n            );")
        fx.backend.check_tree = True
        with patch("callers.compare_tree", return_value=dict(status="changed")), \
                patch("callers.link_health",return_value=True), patch("callers.published_hashes",return_value={}):
            denied = self.ask(s)
            self.assertEqual(denied["code"], "tree_changed")
            self.assertNotIn("find_usages",denied["next"])
            self.assertNotIn("sites",denied)
            self.assertEqual(self.ask(s, detailFor=view["detailFor"])["code"], "detail_changed")

    def test_minimal_selected_call_cursor_and_detail(self):
        import test_decisions
        case = test_decisions.DecisionsTest()
        case.setUp()
        self.addCleanup(case.doCleanups)
        case.overload()
        case.fx.backend.native_callers = False
        s = self.session(True, fx=case.fx)
        first = self.ask(s)
        self.assertEqual(first["decision"], "clarify")
        second = self.ask(s, cursor=first["cursor"])
        choice, = second["choices"]
        self.assertEqual(choice["signature"], "reset()")
        selection = choice["selection"]
        call = self.ask(s, selection=selection)
        self.assertEqual(call["sites"][0]["line"], 9)
        args = dict(selection=selection, cursor=call["cursor"])
        later = self.ask(s, **args)
        self.assertEqual(later["sites"][0]["line"], 10)
        detail = self.ask(s, **args, detailFor=later["detailFor"])
        self.assertEqual(detail, case.ask(intent="callers", limit=1, **args))
        self.assertEqual(self.ask(s, selection=selection, detailFor=later["detailFor"])["code"], "detail_changed")
        self.assertEqual(self.ask(s, cursor=call["cursor"])["code"], "invalid_cursor")
