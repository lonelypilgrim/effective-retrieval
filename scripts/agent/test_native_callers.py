"""The projection must meet the same source checks as a full local snapshot."""
import base64
import hashlib
import json
import unittest
from unittest.mock import patch

import caller_evidence
import test_callers as fixture
from agent_transport import ERService
from usages import Usages


class NativeTest(unittest.TestCase):
    def setUp(self):
        case = self.case = fixture.CallerTest()
        case.setUp()
        self.addCleanup(case.doCleanups)
        self.root_hash = hashlib.sha256(str(case.root).encode()).hexdigest()
        self.backend = case.backend
        self.backend.native_callers = True
        self.backend.evidence_pin = None
        self.backend.call_tool.side_effect = self.tool
        self.mutate = lambda result: None
        self.requests = []
        guard = patch.object(caller_evidence, "snapshot", side_effect=AssertionError("bulk snapshot"))
        guard.start()
        self.addCleanup(guard.stop)

    def tool(self, name, args):
        if name == "resolve_symbol":
            return fixture.page(unique=fixture.ref()), 0, ""
        self.assertEqual(name, "incoming_evidence")
        self.requests.append(args)
        self.assertEqual(args["rootHash"], self.root_hash)
        self.assertEqual(args["generation"], "g")
        self.assertEqual(args["ids"], [fixture.TARGET])
        data = dict(rootHash=self.root_hash, generation="g", ids=[fixture.TARGET], digests=["a"*64, "b"*64],
                    artifacts=self.case.graph["artifacts"], links=self.case.graph["links"],
                    files={fixture.PATH:self.case.cache["entries"][fixture.PATH]["contentHash"]})
        if "relation" not in args:
            data.update(artifacts=data["artifacts"][:1],links=[])
        self.mutate(data)
        payload = base64.b64encode(json.dumps(data).encode()).decode()
        return dict(payload=payload), 0, ""

    def test_declaration_and_invalid_selection_skip_incoming_edges(self):
        self.assertEqual(self.case.ask(intent="declaration")["decision"],"cite_declaration")
        self.assertEqual(self.case.ask(intent="callers",selection="b"*64)["code"],"invalid_selection")
        self.assertEqual(len(self.requests),2)
        self.assertTrue(all("relation" not in req for req in self.requests))
        self.assertEqual(self.case.ask(intent="callers")["decision"],"cite_call")
        self.assertEqual(self.requests[-1]["relation"],"calls")

    def test_entrypoint_is_explicit(self):
        old = ERService(jar="er.jar")
        new = ERService(jar="er.jar", native_callers=True)
        self.assertEqual(old.jvm_argv()[-1], "io.effective.retrieval.mcp.McpServerMain")
        self.assertEqual(new.jvm_argv()[-1], "io.effective.retrieval.mcp.CompanionServer")
        self.assertEqual(old.jvm_argv()[:-1], new.jvm_argv()[:-1])

    def test_source_checks_and_paging(self):
        first = self.case.ask(path=fixture.PATH, line=5, limit=1)
        self.assertEqual(first["status"], "verified")
        self.assertEqual(self.requests[-1]["relation"], "calls")
        self.assertEqual(first["target"]["line"], 5)
        self.assertEqual(first["verifiedCount"], 2)
        second = self.case.ask(path=fixture.PATH, line=5, limit=1, cursor=first["cursor"])
        self.assertFalse(second["truncated"])
        self.assertEqual([(r["line"], r["evidenceIndex"]) for r in first["sites"]+second["sites"]],
                         [(9,0),(10,1)])
        self.assertEqual(self.case.ask(path=fixture.PATH, line=3)["status"], "no_target")
        self.assertEqual(self.case.ask(scope="tests")["status"], "no_verified_sites")
        self.assertEqual(self.case.ask(owner="Unrelated")["status"], "no_target")
        self.assertEqual(self.case.ask(signature="reset(int)")["status"], "no_target")

    def test_cursor_is_bound_to_native_mode(self):
        self.backend.native_callers = False
        with patch.object(caller_evidence, "snapshot", side_effect=[self.case.cache, self.case.graph]):
            page = self.case.ask(limit=1)
        self.backend.native_callers = True
        self.assertEqual(self.case.ask(limit=1, cursor=page["cursor"])["code"], "invalid_cursor")

    def test_stale_source_is_never_quoted(self):
        self.case.source.write_text("class Replacement {}")
        self.assertEqual(self.case.ask()["code"], "source_changed")

    def test_snapshot_digests_survive_child_failure_until_publication_changes(self):
        self.assertEqual(self.case.ask()["status"], "verified")
        for digests in (["b"*64, "a"*64], ["a"*64, "c"*64], [], [None, "b"*64]):
            with self.subTest(digests=digests):
                self.mutate = lambda r: r.update(digests=digests)
                self.assertEqual(self.case.ask()["status"], "error")
        self.mutate = lambda r: None
        self.assertEqual(self.case.ask()["status"], "verified")
        self.assertEqual(self.backend.stop.call_count, 4)

    def test_projection_cannot_change_request_or_omit_membership(self):
        for key, value in [("rootHash","other"), ("generation","later"), ("ids",[]),
                           ("files",{}), ("artifacts",[]), ("links",None)]:
            with self.subTest(field=key):
                self.mutate = lambda r: r.update({key:value})
                self.assertEqual(self.case.ask()["status"], "error")
        self.mutate = lambda r: r.pop("links")
        self.assertEqual(self.case.ask()["status"], "error")
        self.mutate = lambda r: r["artifacts"].append(r["artifacts"][0])
        self.assertEqual(self.case.ask()["status"], "error")

    def test_bad_reply_is_not_an_empty_answer(self):
        for failure in ({"status":"unavailable"}, {"payload":"%"}, {"payload":"e30="},
                        {"payload":None}, {"truncation":{}}, {"deferred":True}):
            with self.subTest(reply=failure):
                def reply(name, args):
                    if name == "resolve_symbol":
                        return self.tool(name, args)
                    return failure, 0, ""
                self.backend.call_tool.side_effect = reply
                result = self.case.ask()
                self.assertEqual(result["status"], "error")
                self.assertNotIn("sites", result)

    def test_incremental_proof_requires_service_corroboration(self):
        self.case.graph["links"][0]["generationId"] = "older"
        self.assertEqual(self.case.ask()["status"], "error")

    def test_changed_generation_during_read(self):
        self.mutate = lambda r: self.case.save("changed")
        self.assertEqual(self.case.ask()["status"], "error")
        self.backend.stop.assert_called_once()
        self.mutate = lambda r: None
        self.assertEqual(self.case.ask()["verifiedCount"], 2)

    def test_usage_fallback_retains_text_only(self):
        usages = Usages(str(self.case.root), self.backend)
        self.assertEqual(usages.call({"name":"reset"})["graph"], "verified")
        self.mutate = lambda r: r.pop("files")
        result = usages.call({"name":"reset"})
        self.assertEqual(result["graph"], "caller_evidence_unavailable")
        self.assertEqual([group["kind"] for group in result["groups"]], ["text"])

    def test_either_bytecode_marker_requires_a_matching_pair(self):
        for lane, confidence in [("bytecode-confirmed","EXACT"), ("bytecode-minted","INFERRED")]:
            with self.subTest(lane=lane):
                link = fixture.edge()
                self.case.graph["links"] = [link]
                link["confidence"] = confidence
                link["fields"].update(targetPrecision="exact-member", resolutionStrategy=lane)
                self.assertEqual(self.case.ask()["verifiedCount"], 0)
                link["fields"].update(targetPrecision=lane, candidateCount=0, candidateIds=[])
                self.assertEqual(self.case.ask()["verifiedCount"], 2)
                link["fields"].update(resolutionStrategy="wrong")
                self.assertEqual(self.case.ask()["verifiedCount"], 0)
