"""Scoped Java text is evidence of observed bytes only."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import lookup
import working_tree


class ScopedSearch(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name).resolve()
        (self.root/"src").mkdir()
        self.a=self.root/"src/A.java"
        self.a.write_bytes("start\r\ntwo\rα pay pay\nfour\nfive\nsix\n".encode())
        self.args=dict(query="pay",mode="literal",sourceScope="src")

    def session(self,**settings):
        engine=lookup.Lookup(str(self.root),None)
        s=lookup.Session(engine,**settings)
        self.addCleanup(s.selection.close)
        return s

    def query(self,**kw):
        if not hasattr(self,"client"):
            self.client=self.session(scoped_search=True)
        req=dict(self.args,**kw)
        result=self.client.dispatch("er_lookup",req)
        if type(req.get("maxBytes",1200)) is int and req.get("maxBytes",1200)>=1024:
            self.assertLessEqual(len(lookup.encode(result).encode()),req.get("maxBytes",1200))
        return result

    def test_opt_in_context_and_parity(self):
        s=self.session()
        self.assertNotIn("sourceScope",s.tools[0]["inputSchema"]["properties"])
        self.assertEqual(s.dispatch("er_lookup",self.args)["code"],"invalid_request")
        expected=self.query()
        self.assertEqual(expected["status"],"matches")
        row,=expected["rows"]
        self.assertEqual((row["path"],row["line"],row["snippet"],row["start"],row["lines"]),
                         ("src/A.java",3,"α pay pay",1,["start","two","α pay pay","four","five"]))
        self.assertEqual((expected["remaining"],expected["skipped"],expected["truncated"]),(0,0,False))
        for minimal in [False,True]:
            server=self.session(minimal=minimal,scoped_search=True)
            fields=server.tools[0]["inputSchema"]["properties"]
            for key in ("sourceScope","sourceCursor","expandMatch","limit","maxBytes"):
                self.assertIn(key,fields)
            server.request(dict(jsonrpc="2.0",method="initialize",id=0,
                                params=dict(protocolVersion="2024-11-05")))
            server.request(dict(jsonrpc="2.0",method="notifications/initialized"))
            call=dict(name="er_lookup",arguments=self.args)
            reply=server.request(dict(jsonrpc="2.0",method="tools/call",params=call,id=1))
            self.assertEqual(json.loads(reply["result"]["content"][0]["text"]),expected)
            self.assertEqual(server.batch(call),expected)
        cmd=[sys.executable,"-B",lookup.__file__,"--root",str(self.root),"--jar","unused",
             "--scoped-search","--mode","literal","--source-scope","src","pay"]
        self.assertEqual(json.loads(subprocess.check_output(cmd)),expected)

    def test_invalid_fields_and_no_source_leak(self):
        for kw in (dict(query=" "),dict(query="a\nb"),dict(query="a\u2028b"),dict(query="\0"),
                   dict(query="\udabc"),dict(query="a"*1025),dict(mode="file"),dict(brief=True),
                   dict(limit=True),dict(limit=21),dict(maxBytes=1023),dict(maxBytes=32769),
                   dict(expandMatch=1),dict(sourceCursor="1.x"),dict(sourceScope=None)):
            with self.subTest(kw=kw):
                self.assertEqual(self.query(**kw)["code"],"invalid_request")
        for scope in ("", "/src","../src","src/.","src/../x","src//A.java","src/","src\\X",".git","src/build"):
            self.assertEqual(self.query(sourceScope=scope)["code"],"invalid_request")
        self.assertEqual(self.query(sourceScope="missing")["code"],"scope_unavailable")
        self.assertEqual(self.query(query="PAY")["status"],"no_candidates")

    def test_file_scope_and_ignored_files(self):
        (self.root/"src2").mkdir()
        (self.root/"src2/A.java").write_text("pay outside")
        (self.root/"src/.private.java").write_text("pay secret")
        (self.root/"src/archive.txt").write_text("pay text")
        (self.root/"src/build").mkdir()
        (self.root/"src/build/A.java").write_text("pay build")
        (self.root/".gitignore").write_text("*.java")
        for scope,count in [(".",2),("src",1),("src/A.java",1)]:
            self.assertEqual(self.query(sourceScope=scope)["observed"],count)
        self.assertEqual(self.query(sourceScope="src/archive.txt")["code"],"scope_unavailable")
        with patch.object(working_tree,"MAX_ENTRIES",1):
            self.assertEqual(self.query(sourceScope=".")["code"],"scope_unavailable")
            self.assertEqual(self.query(sourceScope="src/A.java")["observed"],1)

    def test_unsafe_inputs_skipped(self):
        outside=self.root/"elsewhere"
        outside.write_text("pay secret")
        os.link(outside,self.root/"src/hard.java")
        (self.root/"src/link.java").symlink_to(outside)
        (self.root/"linked").symlink_to(self.root/"src")
        os.mkfifo(self.root/"src/pipe.java")
        for i,data in enumerate([b"pay\0",b"pay\xff","pay\u202e".encode(),b"pay"*700000]):
            (self.root/f"src/file{i}.java").write_bytes(data)
        r=self.query()
        self.assertEqual(r["status"],"incomplete")
        self.assertEqual(r["observed"],1)
        self.assertEqual(set(r["diagnostics"]),{"linked_or_special","unsupported_file","encoding","unsafe_text"})
        for scope in ("linked","linked/A.java","src/link.java","src/hard.java","src/pipe.java"):
            self.assertEqual(self.query(sourceScope=scope)["code"],"scope_unavailable")
        self.assertNotIn("secret",str(r))

    def test_rotation_replay_and_expansion(self):
        self.a.write_text("pay1\npay2\npay3\n")
        b=self.root/"src/B.java"
        b.write_text("pay4\npay5")
        self.a.with_name("C.java").write_text("other")
        r=self.query(limit=2)
        self.assertEqual([v["snippet"] for v in r["rows"]],["pay1","pay4"])
        self.assertNotIn("lines",r["rows"][0])
        cur=r["sourceCursor"]
        ref=r["rows"][1]["expandMatch"]
        one=self.query(limit=2,expandMatch=ref)
        self.assertEqual([v["lines"] for v in one["rows"]],[["pay4","pay5"]])
        self.assertNotIn("sourceCursor",one)
        self.assertEqual(self.query(limit=2,sourceCursor=cur,expandMatch=ref)["code"],"invalid_request")
        page=self.query(limit=2,sourceCursor=cur)
        last=self.query(limit=2,sourceCursor=page["sourceCursor"])
        self.assertEqual([v["snippet"] for v in page["rows"]+last["rows"]],["pay2","pay5","pay3"])
        self.assertEqual([v["remaining"] for v in (r,page,last)],[3,1,0])
        for edit in (dict(limit=1),dict(query="pay1"),dict(sourceScope="."),dict(maxBytes=1500),
                     dict(sourceCursor=ref),dict(sourceCursor="1."+cur.split(".")[1])):
            self.assertEqual(self.query(**dict(dict(limit=2,sourceCursor=cur),**edit))["code"],"stale_search")
        self.a.with_name("C.java").write_text("OTHER")
        for kwargs in (dict(sourceCursor=cur),dict(expandMatch=ref)):
            self.assertEqual(self.query(limit=2,**kwargs)["code"],"stale_search")

    def test_defer_skip_and_recover(self):
        self.a.write_text("pay"+"王"*180+"\npay"+"王"*180+"\npay"+"λ"*1200+"\npay tail\n")
        r=self.query(maxBytes=1024)
        self.assertEqual(([v["line"] for v in r["rows"]],r["skipped"]),([1],0))
        self.assertEqual(self.query(maxBytes=1024,expandMatch=r["rows"][0]["expandMatch"])["code"],
                         "increase_max_bytes")
        lines=[]
        skips=0
        for _ in range(4):
            lines.extend(v["line"] for v in r["rows"])
            skips+=r["skipped"]
            if not r["remaining"]:
                break
            r=self.query(maxBytes=1024,sourceCursor=r["sourceCursor"])
        self.assertEqual((lines,skips),([1,2,4],1))
        self.assertEqual([v["line"] for v in self.query(maxBytes=32768)["rows"]],[1,2,3,4])

    def test_caps_and_change_before_release(self):
        self.a.write_text("pay\n"*101)
        (self.root/"src/B.java").write_text("pay too")
        self.assertEqual(self.query()["observed"],101)
        with patch.object(working_tree,"MAX_MATCHES",2):
            r=self.query()
            self.assertEqual([v["path"] for v in r["rows"]],["src/A.java","src/B.java"])
            self.assertEqual((r["observed"],r["diagnostics"]),(2,["matches"]))
        with patch.object(working_tree,"MAX_TOTAL",7):
            self.assertIn("bytes",self.query()["diagnostics"])
        real=working_tree.paths
        count=0
        def swap(*args,**kwargs):
            nonlocal count
            count+=1
            if count==2:
                self.a.write_text("changed")
            return real(*args,**kwargs)
        with patch.object(working_tree,"paths",side_effect=swap):
            self.assertEqual(self.query()["code"],"stale_search")
    def test_repeated_path_is_shared_only_on_overflow(self):
        leaf="Long"*28+".java"
        self.a.rename(self.root/"src"/leaf)
        path="src/"+leaf
        (self.root/path).write_text("".join("pay"+str(i)+" abcdefghijklmnopqrs\n" for i in range(8)))
        first=self.query(maxBytes=1200)
        group,=first["groups"]
        self.assertEqual(group["path"],path)
        self.assertEqual([row["line"] for row in group["rows"]],list(range(1,9)))
        self.assertEqual(first["remaining"],0)
        opened=self.query(expandMatch=group["rows"][5]["expandMatch"])
        self.assertEqual((opened["rows"][0]["path"],opened["rows"][0]["line"]),(path,6))

    def test_scope_warnings_do_not_escape_and_links_are_rejected(self):
        (self.root/"other.java").symlink_to(self.a)
        self.assertEqual(self.query()["diagnostics"],[])
        with patch("scoped_search.bounded_file",return_value=None):
            self.assertEqual(self.query()["diagnostics"],["inaccessible"])
        self.assertEqual(self.query(query="pay",sourceScope=".")["diagnostics"],["linked_or_special"])
    def test_exact_component_spelling_even_on_aliasing_filesystems(self):
        # Simulate a filesystem accepting a different spelling at open time.
        (self.root/"build").mkdir()
        (self.root/"build/Bad.java").write_text("pay hidden")
        real=os.open
        def insensitive(name,*args,**kwargs):
            if name in ("BUILD","SRC","a.java"):
                name={"BUILD":"build","SRC":"src","a.java":"A.java"}[name]
            return real(name,*args,**kwargs)
        self.client=self.session(scoped_search=True)
        with patch("os.open",side_effect=insensitive),patch("scoped_search.bounded_file") as read:
            for scope in ("BUILD","BUILD/Bad.java","SRC/A.java","src/a.java"):
                self.assertEqual(self.query(sourceScope=scope)["code"],"scope_unavailable")
            read.assert_not_called()

    def test_mode_specific_defaults_and_cli_replay(self):
        self.a.write_text("pay\n"*22)
        for minimal in (True,False):
            s=self.session(scoped_search=True,minimal=minimal)
            fields=s.tools[0]["inputSchema"]["properties"]
            self.assertNotIn("default",fields["maxBytes"])
            self.assertNotIn("default",fields["limit"])
            self.assertEqual(s.dispatch("er_lookup",self.args),self.query(maxBytes=1200,limit=20))
        old=self.session().tools[0]["inputSchema"]["properties"]
        self.assertEqual((old["limit"]["default"],old["maxBytes"]["default"]),(5,4096))
        cmd=[sys.executable,"-B",lookup.__file__,"--root",str(self.root),"--jar","unused",
             "--scoped-search","--mode","literal","--source-scope","src","pay"]
        page=self.query()
        for key,flag in [("sourceCursor","--source-cursor"),("expandMatch","--expand-match")]:
            token=page[key] if key=="sourceCursor" else page.get("rows",[])[0][key] if "rows" in page else page["groups"][0]["rows"][0][key]
            self.assertEqual(json.loads(subprocess.check_output(cmd+[flag,token])),self.query(**{key:token}))
