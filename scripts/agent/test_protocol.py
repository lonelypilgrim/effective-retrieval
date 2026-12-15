import io
import json
import unittest
from contextlib import redirect_stderr, redirect_stdout
from unittest.mock import Mock, patch

import lookup
from lookup_service import Lookup
from test_lookup import ROOT, bound, symbol


def rpc(method, params=None, i=1):
    return dict(jsonrpc="2.0", id=i, method=method, params=params or {})


INIT = rpc("initialize", dict(protocolVersion="2024-11-05", capabilities={},
                              clientInfo=dict(name="test", version="1")))
READY = dict(jsonrpc="2.0", method="notifications/initialized")
CALL = rpc("tools/call", dict(name="er_lookup", arguments=dict(query="X")), 3)


class ProtocolTest(unittest.TestCase):
    def setUp(self):
        self.backend = Mock()
        self.backend.bind.return_value = bound(), 0
        self.backend.call_tool.return_value = symbol(), 0, ""
        self.lookup = Lookup(ROOT, self.backend)

    def invoke(self, *messages):
        frames = [m if isinstance(m, bytes) else json.dumps(m).encode() for m in messages]
        source = io.BytesIO(b"\n".join(frames) + b"\n")
        sink = io.BytesIO()
        lookup.serve(self.lookup, source, sink)
        return [json.loads(line) for line in sink.getvalue().splitlines()]

    def test_protocol_and_schema(self):
        hello, listed, call = self.invoke(INIT, READY, rpc("tools/list", i=2), CALL)
        self.assertEqual(hello["result"]["protocolVersion"], "2024-11-05")
        self.assertEqual(listed["id"], 2)
        tool, callers, usages, project = listed["result"]["tools"]
        self.assertEqual(project["name"], "er_project")
        self.assertEqual(usages["name"], "find_usages")
        self.assertEqual(callers["name"], "find_callers")
        self.assertEqual(tool["name"], "er_lookup")
        self.assertFalse(tool["inputSchema"]["additionalProperties"])
        self.assertEqual(tool["inputSchema"]["required"], ["query"])
        self.assertEqual(call["id"], 3)
        self.assertEqual(json.loads(call["result"]["content"][0]["text"]), self.lookup.call(dict(query="X")))

    def test_recovery_and_notifications(self):
        bad = rpc("tools/call", dict(name="er_lookup", arguments={"query":"X", "root":"/secret"}))
        ignored = {k: v for k, v in CALL.items() if k != "id"}
        result = self.invoke(INIT, READY, ignored, b"{", b"x"*70000, b"\xff", [], rpc("unknown"),
                             rpc("tools/call", dict(name="unknown")), bad, CALL)
        self.assertEqual([row["error"]["code"] for row in result[1:-2]],
                         [-32700, -32600, -32700, -32600, -32601, -32602])
        self.assertTrue(result[-2]["result"]["isError"])
        self.assertNotIn("secret", json.dumps(result))
        self.assertEqual(result[-1]["id"], 3)
        self.backend.bind.assert_called_once()

    def test_requires_handshake(self):
        result = self.invoke(CALL, INIT, CALL, READY, rpc("ping"))
        self.assertIn("error", result[0])
        self.assertIn("error", result[2])
        self.assertEqual(result[-1]["result"], {})
        self.backend.bind.assert_not_called()

    def test_cli_equivalence_and_shutdown(self):
        out = io.StringIO()
        with patch.object(lookup, "Backend", return_value=self.backend), redirect_stdout(out):
            code = lookup.main(["--root", ROOT, "--jar", "er.jar", "X"])
        self.assertEqual(code, 0)
        self.backend.stop.assert_called_once()
        self.assertEqual(json.loads(out.getvalue()), self.lookup.call(dict(query="X")))

    def test_duplicate_cli_settings_are_rejected_before_start(self):
        for extra in (["--mode", "literal", "--mode=symbol"], ["--root=/other"], ["--jar", "other"]):
            with patch.object(lookup, "Backend") as constructor, redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as exc:
                    lookup.main(["--root", ROOT, "--jar", "er.jar", *extra, "X"])
                self.assertEqual(exc.exception.code, 2)
                constructor.assert_not_called()

    def test_guide_is_opt_in_and_schema_is_unchanged(self):
        from guidance import GUIDE, EXAMPLES
        from lookup_service import request
        default = lookup.Session(self.lookup).request(INIT)["result"]
        self.assertNotIn("instructions", default)
        session = lookup.Session(self.lookup, guide=True)
        self.assertEqual(session.request(INIT)["result"]["instructions"], GUIDE)
        session.request(READY)
        self.assertEqual(session.request(rpc("tools/list"))["result"]["tools"][0], lookup.TOOL)
        self.assertEqual([request(x)[0] for x in EXAMPLES], ["symbol", "file", "literal", "description"])
        self.assertIn("read directly", GUIDE)
        self.assertIn("grep for exhaustive text", GUIDE)
        with patch.object(lookup, "Backend") as backend, redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit):
                lookup.main(["--root", ROOT, "--jar", "unused", "--agent-guide", "X"])
            backend.assert_not_called()

    def test_opt_in_guide_from_main(self):
        from guidance import GUIDE
        incoming = io.BytesIO((json.dumps(INIT) + "\n").encode())
        outgoing = io.BytesIO()
        with patch.object(lookup, "Backend", return_value=self.backend), \
                patch.object(lookup.sys, "stdin", Mock(buffer=incoming)), \
                patch.object(lookup.sys, "stdout", Mock(buffer=outgoing)):
            code = lookup.main(["--root", ROOT, "--jar", "unused", "--mcp", "--agent-guide"])
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(outgoing.getvalue())["result"]["instructions"], GUIDE)
        self.backend.stop.assert_called_once()

    def test_caller_tool_and_cli_dispatch_identically(self):
        args = dict(name="reset", owner="Desk", signature="reset()", scope="tests", limit=1)
        with patch.object(lookup, "Callers") as factory:
            call = factory.return_value.call
            call.return_value = dict(status="verified", sites=[dict(line=3)])
            response = self.invoke(INIT, READY, rpc("tools/call", dict(name="find_callers",arguments=args)))[1]
            call.assert_called_once_with(args)
            call.reset_mock()
            out = io.StringIO()
            with patch.object(lookup, "Backend",return_value=self.backend), redirect_stdout(out):
                code = lookup.main(["--root", ROOT, "--jar", "unused", "--callers", "reset",
                                    "--owner", "Desk", "--signature", "reset()", "--scope", "tests", "--limit", "1"])
            self.assertEqual(0, code)
            call.assert_called_once_with(args)
            self.assertEqual(json.loads(out.getvalue()), json.loads(response["result"]["content"][0]["text"]))

    def test_caller_inputs_do_not_cross_tools(self):
        for extra in (["--callers","reset","X"],["--callers","reset","--mode","literal"],
                      ["X","--owner","Desk"],["--mcp","--callers","reset"]):
            with patch.object(lookup,"Backend") as api, redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit):
                    lookup.main(["--root",ROOT,"--jar","unused",*extra])
                api.assert_not_called()
        bad = rpc("tools/call",dict(name="find_callers",arguments=dict(name="reset",root="other")))
        result = self.invoke(INIT,READY,bad)[1]["result"]
        self.assertTrue(result["isError"])
        self.assertEqual(json.loads(result["content"][0]["text"])["code"], "invalid_request")

    def test_usage_options_stay_on_usage_requests(self):
        for extra in (["--usages","reset","--callers","reset"],
                      ["--usages","reset","--scope","tests"],
                      ["--callers","reset","--text-only"],["X","--text-only"],
                      ["--mcp","--usages","reset"],["--usages","reset","X"]):
            with self.subTest(args=extra), patch.object(lookup,"Backend") as api, redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit):
                    lookup.main(["--root",ROOT,"--jar","unused",*extra])
                api.assert_not_called()
        for args in (dict(name="reset",unpaged=True),dict(name="reset",observe="bad")):
            call=rpc("tools/call",dict(name="find_usages",arguments=args))
            reply=self.invoke(INIT,READY,call)[1]["result"]
            self.assertTrue(reply["isError"])
            self.assertEqual(json.loads(reply["content"][0]["text"])["code"],"invalid_request")
