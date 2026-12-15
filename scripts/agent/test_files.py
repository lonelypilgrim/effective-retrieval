from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from lookup_service import Lookup, encode


class FilesTest(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root=Path(temp.name).resolve()
        self.names=["X.java","mod/X.java","lib/mod/X.java","AX.java","lib/Box.java",
                    "lib/A B.txt","λ/a[1].py","*.txt",".env","pkg/target/X.java","out/X.java"]
        for name in self.names:
            file=self.root/name
            file.parent.mkdir(exist_ok=True,parents=True)
            file.touch()
        self.backend=Mock()
        self.lookup=Lookup(str(self.root),self.backend)

    def ask(self,query="X.java", **args):
        result=self.lookup.call(dict(query=query,**args))
        self.backend.bind.assert_not_called()
        return result

    def hits(self,query,**args):
        page=self.ask(query,**args)
        return [x["path"] for x in page["rows"]]

    def test_exact_before_partial(self):
        expected=["X.java","lib/mod/X.java","mod/X.java"]
        self.assertEqual(self.hits("X.java"),expected+["AX.java"])
        self.assertEqual(self.hits("X.java",fileMatch="exact"),expected)
        self.assertEqual(self.hits("mod/X.java"),["mod/X.java","lib/mod/X.java"])
        self.assertEqual(self.hits("d/X",fileMatch="partial"),expected[1:])
        self.assertEqual(self.hits("x.java",fileMatch="exact"),[])
        result=self.ask()
        self.assertIn("target",result["excludedDirectories"])
        self.assertNotIn("generation",result)

    def test_glob_components_and_spaces(self):
        all_java=["AX.java","X.java","lib/Box.java","lib/mod/X.java","mod/X.java"]
        for q in ("*.java","**/*.java","**/**/**/**/*.java"):
            self.assertEqual(self.hits(q),all_java)
        self.assertEqual(self.hits("*/X.java"),["mod/X.java"])
        self.assertEqual(self.hits("lib/**/?.java"),["lib/mod/X.java"])
        self.assertEqual(self.hits("*.txt",fileMatch="exact"),["*.txt"])
        self.assertEqual(self.hits("A B",mode="file"),["lib/A B.txt"])
        self.assertEqual(self.hits("λ/a[1].p?",mode="file"),["λ/a[1].py"])

    def test_cursor_replay_and_drift(self):
        token=self.ask(limit=1)["fileCursor"]
        args=dict(limit=1,fileCursor=token)
        second=self.ask(**args)
        self.assertEqual(second,self.ask(**args))
        self.assertEqual(second["rows"],[{"path":"lib/mod/X.java"}])
        for change in [dict(query="A.java"),dict(fileMatch="exact"),dict(limit=2),dict(fileCursor=token+"x")]:
            self.assertEqual(self.ask(**{**args,**change})["code"],"invalid_file_cursor")
        (self.root/"link").symlink_to(self.root/"X.java")
        self.assertEqual(self.ask(**args)["code"],"invalid_file_cursor")
        (self.root/"link").unlink()
        (self.root/"AX.java").unlink()
        self.assertEqual(self.ask(**args)["code"],"invalid_file_cursor")

    def test_later_oversized_path(self):
        long="z/"+("界"*70+"/")*5+"X.java"
        with patch("working_tree.paths",return_value=["X.java",long]):
            first=self.ask(limit=1,maxBytes=1024)
            self.assertLessEqual(len(encode(first).encode()),1024)
            second=self.ask(limit=1,maxBytes=1024,fileCursor=first["fileCursor"])
            self.assertEqual(second["code"],"increase_max_bytes")
            self.assertEqual(self.hits("X.java",maxBytes=4096),["X.java",long])

    def test_partial_inventory(self):
        with patch("working_tree.MAX_ENTRIES",1):
            result=self.ask()
        self.assertEqual(result["status"],"incomplete")
        self.assertIn("entries",result["diagnostics"])

    def test_invalid_options(self):
        for query in ("../foo","/root","a//b","a\\b",".","a\tb","*/"*65+"x"):
            self.assertEqual(self.ask(query,mode="file")["code"],"invalid_request")
        for args in (dict(fileMatch="bad"),dict(mode="literal",fileMatch="auto"),
                     dict(fileCursor=3),dict(fileMatch="indexed",fileCursor="1"),dict(fileMatch=[])):
            self.assertEqual(self.ask(**args)["code"],"invalid_request")

    def test_partial_directory_with_final_slash(self):
        self.assertEqual(self.hits("mod/"),["lib/mod/X.java","mod/X.java"])
        self.assertEqual(self.hits("mod/",fileMatch="partial"),["lib/mod/X.java","mod/X.java"])
        for bad in ("../","/","a//","a/../"):
            self.assertEqual(self.ask(bad,fileMatch="partial")["code"],"invalid_request")
        self.assertEqual(self.ask("mod/",fileMatch="exact")["code"],"invalid_request")

    def test_explicit_glob_depth_without_wildcards(self):
        with patch("working_tree.paths",return_value=[]) as scan:
            self.assertEqual(self.ask("a/"*63+"b",fileMatch="glob")["status"],"no_candidates")
            scan.reset_mock()
            self.assertEqual(self.ask("a/"*64+"b",fileMatch="glob")["code"],"invalid_request")
            scan.assert_not_called()
