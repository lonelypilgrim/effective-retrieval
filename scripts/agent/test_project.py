import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from contextlib import redirect_stdout, redirect_stderr
from unittest.mock import Mock, patch

import lookup
from project import select, Choice, ProjectStatus
from test_lookup import bound
from test_protocol import INIT, READY, rpc


class SelectionTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name).resolve()
        self.root = self.base/"repo"
        self.child = self.root/"a"
        self.child.mkdir(parents=True)
        (self.root/".git").write_text("gitdir: ../other")
        (self.base/"other/.git").mkdir(parents=True)

    def pick(self, root=None, env=None):
        selected = select(root, env, self.child)
        self.addCleanup(selected.close)
        return selected

    def test_worktree_siblings_nested_and_overrides(self):
        (self.root/"pom.xml").touch()
        self.assertEqual(self.pick().root,str(self.root))
        (self.child/"build.gradle.kts").touch()
        with self.assertRaises(Choice) as caught:
            self.pick()
        self.assertEqual(caught.exception.detail["choices"],[str(self.child),str(self.root)])
        self.assertEqual(self.pick(env=str(self.root)).source,"environment")
        self.assertEqual(self.pick(str(self.child),str(self.root)).source,"explicit")
        for invalid in (""," ","/","relative",str(self.base/"unknown")):
            with self.assertRaises(Choice):
                self.pick(env=invalid)

    def test_no_marker_or_link(self):
        (self.root/".git").unlink()
        with self.assertRaises(Choice):
            self.pick()
        (self.root/".git").symlink_to(self.base/"other/.git")
        with self.assertRaises(Choice):
            self.pick()
        (self.root/".effective-retrieval").symlink_to(self.base/"other")
        with self.assertRaises(Choice):
            self.pick(str(self.root))

    def test_depth_refusal_both_surfaces_before_backend(self):
        deep = self.child.joinpath(*(["d"]*64))
        deep.mkdir(parents=True)
        (deep/"pom.xml").touch()
        with patch("project.Path.cwd",return_value=deep), patch.dict(os.environ,{},clear=True), \
             patch.object(lookup,"Backend") as backend:
            for mode in ("--mcp","--project"):
                out,err=io.StringIO(),io.StringIO()
                with redirect_stdout(out),redirect_stderr(err):
                    self.assertEqual(lookup.main(["--jar","unused",mode]),2)
                self.assertEqual(json.loads(err.getvalue() or out.getvalue())["code"],"incomplete_scan")
                if mode=="--mcp":
                    self.assertFalse(out.getvalue())
            backend.assert_not_called()
            self.assertEqual(self.pick(str(deep)).root,str(deep))

    def test_replaced_then_restored_session_stays_invalid(self):
        pin=self.pick()
        engine=Mock(root=pin.root)
        session=lookup.Session(engine,selection=pin)
        session.request(INIT)
        session.request(READY)
        old=self.base/"old"
        self.root.rename(old)
        self.root.mkdir()
        for name in ("er_lookup","find_callers","find_usages","er_project"):
            response=session.request(rpc("tools/call",dict(name=name,arguments={})))
            self.assertEqual(json.loads(response["result"]["content"][0]["text"])["code"],"project_changed")
            if name=="er_lookup":
                self.root.rmdir()
                old.rename(self.root)
        engine.call.assert_not_called()
        engine.backend.bind.assert_not_called()

    def test_close_releases_descriptor(self):
        pin=self.pick()
        fd=pin.fd
        pin.close()
        self.assertFalse(pin.valid())
        with self.assertRaises(OSError):
            os.fstat(fd)

    def test_status_freshness_is_not_cached(self):
        pin=self.pick()
        backend=Mock()
        service=ProjectStatus(pin,backend)
        self.assertEqual(service.call({})["freshness"],"MISSING")
        backend.bind.assert_not_called()
        info=dict(version=1,phase="COMPLETE",degradedExtraction=False,targetGenerationId="g",
                  attemptId="a", servingEpoch=1)
        path=self.root/".effective-retrieval/index-publication.json"
        path.parent.mkdir()
        path.write_text(json.dumps(info))
        for changes,expected in [({},"FRESH"),({"freshness":"STALE"},"STALE"),
                                 ({"projectRoot":"other"},"UNKNOWN"),({"graphGenerationId":"old"},"UNKNOWN")]:
            backend.bind.return_value=bound(**{"projectRoot":pin.root,**changes}),0
            page=service.call({})
            self.assertEqual(page["freshness"],expected)
            self.assertEqual("generation" in page,expected=="FRESH")
        def swap(root):
            path.write_text(json.dumps(dict(info,servingEpoch=2)))
            return bound(projectRoot=root),0
        backend.bind.side_effect=swap
        self.assertEqual(service.call({})["freshness"],"UNKNOWN")
        self.assertEqual(service.call({"root":"other"})["code"],"invalid_request")

    def test_no_reselection_after_environment_or_marker_change(self):
        pin = self.pick()
        engine = Mock(root=pin.root)
        session = lookup.Session(engine,selection=pin)
        session.request(INIT)
        session.request(READY)
        (self.child/"pom.xml").touch()
        with patch.dict(os.environ, {"EFFECTIVE_RETRIEVAL_ROOT":str(self.base/"other")}):
            result = session.request(rpc("tools/call",dict(name="er_project")))
        info = json.loads(result["result"]["content"][0]["text"])
        self.assertEqual(info,dict(status="selected",root=pin.root,source="inferred",freshness="MISSING"))
        engine.backend.bind.assert_not_called()

    def test_invalid_configuration_never_starts_backend(self):
        for bad in ("",str(self.root/".git"),str(self.root/"absent")):
            with patch.dict(os.environ,{"EFFECTIVE_RETRIEVAL_ROOT":bad}), patch.object(lookup,"Backend") as backend, \
                 redirect_stdout(io.StringIO()):
                self.assertEqual(lookup.main(["--jar","unused","--project"]),2)
                backend.assert_not_called()

    def test_marker_links_cannot_bypass_validation_with_explicit_root(self):
        other=self.base/"other/pom.xml"
        other.touch()
        (self.root/"pom.xml").symlink_to(other)
        with self.assertRaises(Choice):
            self.pick(str(self.root))

    def test_bounded_safe_choice_list(self):
        paths=[self.root]
        for i in range(8):
            path=paths[-1]/str(i)
            path.mkdir()
            (path/"pom.xml").touch()
            paths.append(path)
        for mode in ("--project","--mcp"):
            out,err=io.StringIO(),io.StringIO()
            with patch.dict(os.environ,{},clear=True),patch("project.Path.cwd",return_value=paths[-1]), \
                 redirect_stdout(out),redirect_stderr(err):
                self.assertEqual(lookup.main(["--jar","unused",mode]),2)
            options=json.loads((err.getvalue() or out.getvalue()).encode("utf-8"))
            self.assertEqual(options["choices"],list(map(str,paths[:0:-1])))
            self.assertEqual(options["omitted"],1)
        unsafe = Choice("ambiguous_project",[Path("bad\udcff"),self.root])
        self.assertEqual(unsafe.detail["choices"],[str(self.root)])
        self.assertEqual(unsafe.detail["omitted"],1)


class HealthTest(unittest.TestCase):
    def setUp(self):
        import test_callers as f
        self.fx = fx = f.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        self.pin = select(str(fx.root))
        self.addCleanup(self.pin.close)
        self.service = ProjectStatus(self.pin,fx.backend)
        self.manifest = fx.store/"index-manifest.json"
        self.manifest.write_text(json.dumps(dict(generationId="g",diagnostics=[])))
        self.config = fx.root/"b/src/main/resources/app.yml"
        self.config.parent.mkdir(parents=True)
        self.mapper = self.config.with_name("FooMapper.xml")
        self.config.write_text("key: true")
        self.mapper.write_text("<mapper/>")

    def health(self,**args):
        return self.service.call(dict(health=True,**args))

    def test_modules_and_counts(self):
        self.assertNotIn("links",self.service.call({}))
        page = self.health()
        self.assertEqual(page["java"],dict(status="current",files=1))
        self.assertEqual(page["links"],"stored")
        base = page["observation"]
        self.assertEqual(page["modules"],{".":dict(calls=1),"b":dict(calls=0)})
        self.mapper.write_text("<mapper>other</mapper>")
        self.config.write_text("key: next")
        self.fx.graph["links"]=[]
        self.fx.save()
        changed=self.health(baseline=base)
        self.assertEqual(changed["modules"]["b"],dict(state="present",changed=["mapper","config"],calls=0,delta=0))
        self.assertEqual(changed["modules"]["."],dict(state="present",changed=[],calls=0,delta=-1))
        self.mapper.unlink()
        self.config.unlink()
        self.assertEqual(self.health(baseline=base)["modules"]["b"],dict(state="removed"))

    def test_published_current_does_not_certify_tree(self):
        base = self.health()["observation"]
        self.fx.source.write_text("class Desk {}")
        page = self.health(baseline=base)
        self.assertEqual(page["freshness"],"FRESH")
        self.assertEqual(page["java"]["counts"]["changed"],1)
        self.assertEqual(page["modules"]["."]["changed"],["java"])
        self.assertNotIn("observation",page)
        self.fx.source.unlink()
        self.assertEqual(self.health()["java"]["counts"]["removed"],1)

    def test_damaged_graph_is_not_zero(self):
        base = self.health()["observation"]
        (self.fx.store/"graph-snapshot.json").write_bytes(b"invalid")
        self.fx.source.write_text("class Desk {}")
        page = self.health(baseline=base)
        self.assertEqual(page["java"]["status"],"changed")
        self.assertEqual(page["links"],"unavailable")
        self.assertNotIn("observation",page)
        self.assertEqual(page["modules"]["."],dict(state="present",changed=["java"]))
        self.assertEqual(page["lead"],dict(name="find_usages",required=["name"],arguments=dict(textOnly=True)))

    def test_wrong_generation_or_path(self):
        edge=self.fx.graph["links"][0]
        for gen,path in (("wrong",edge["fields"]["sourcePath"]),("g","../bad.java"),("g","missing.java")):
            edge["generationId"]=gen
            edge["fields"]["sourcePath"]=path
            self.fx.save()
            page=self.health()
            self.assertEqual(page["links"],"unavailable")
            self.assertNotIn("calls",page["modules"]["."])
            self.assertNotIn("observation",page)

    def test_link_failure_and_degraded(self):
        self.manifest.write_text(json.dumps(dict(generationId="g",diagnostics=[
            dict(code="index.extractor_failed",severity="ERROR")])))
        self.assertEqual(self.health()["links"],"failed_extraction")
        path=self.fx.store/"index-publication.json"
        path.write_text(json.dumps(dict(json.loads(path.read_text()),degradedExtraction=True)))
        page=self.health()
        self.assertEqual(page["links"],"degraded")
        self.assertNotIn("observation",page)

    def test_partial_stale_and_no_index(self):
        binding=self.fx.backend.bind.return_value[0]
        binding.update(completeness=dict(partialWalk=True))
        self.assertEqual(self.health()["links"],"partial")
        binding.update(freshness="STALE")
        self.assertEqual(self.health()["links"],"unavailable")
        (self.fx.store/"index-publication.json").unlink()
        page=self.health()
        self.assertEqual(page["freshness"],"MISSING")
        self.assertNotIn("observation",page)
        self.assertTrue(page["lead"]["arguments"]["textOnly"])

    def test_incomplete_scan_cannot_emit_deletions(self):
        base = self.health()["observation"]
        self.config.unlink()
        self.mapper.unlink()
        self.config.symlink_to(self.fx.source)
        page=self.health(baseline=base)
        self.assertIn("linked_or_special",page["limits"])
        self.assertNotIn("modules",page)
        self.assertNotIn("observation",page)

    def test_baseline_validation(self):
        base=self.health()["observation"]
        for bad in (None,[],{},dict(base,root="a"*64),dict(base,extra=True),
                    dict(base,modules={"../outside":base["modules"]["."]}),
                    dict(base,modules={".":dict(base["modules"]["."],calls=True)})):
            self.assertEqual(self.health(baseline=bad)["code"],"invalid_baseline")
        for args in (dict(health=1),dict(baseline=base),dict(health=True,root="x")):
            self.assertEqual(self.service.call(args)["code"],"invalid_request")

    def test_publication_swap(self):
        def swap(root):
            self.fx.save("next")
            return bound(projectRoot=root),0
        self.fx.backend.bind.side_effect=swap
        self.assertEqual(self.health()["code"],"publication_changed")

    def test_unbound_cache_only_comparison(self):
        self.fx.backend.bind.side_effect=OSError("unavailable")
        self.fx.source.unlink()
        page=self.health()
        self.assertEqual(page["freshness"],"UNKNOWN")
        self.assertEqual(page["java"]["against"],"unbound_cache")
        self.assertEqual(page["java"]["counts"]["removed"],1)
        self.assertNotIn("observation",page)
        self.assertNotIn("calls",page["modules"]["b"])

    def test_refuse_large_inventory_and_ignore_unreadable_config(self):
        for i in range(63):
            p=self.fx.root/str(i)/"pom.xml"
            p.parent.mkdir()
            p.write_text("config")
        page=self.health()
        self.assertIn("modules",page["limits"])
        self.assertNotIn("observation",page)
        with patch("project.MAX_FILE",2):
            capped=self.health()
            self.assertIn("config_bytes",capped["limits"])
            self.assertNotIn("modules",capped)
            self.assertEqual(capped["java"]["status"],"current")

    def test_second_scan_read_failure_suppresses_comparison(self):
        base=self.health()["observation"]
        with patch("working_tree.scan",return_value=([],{},["inaccessible"])):
            result=self.health(baseline=base)
        self.assertEqual(result["java"],dict(status="incomplete",limits=["inaccessible"]))
        self.assertNotIn("modules",result)
        self.assertNotIn("observation",result)
